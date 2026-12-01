import CoreAPI
import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// One photo to the server: the journal says `video` or `sending`, the bytes go out, the journal says `accepted`, and only then what
/// is to be done after. Whatever ends it in between is found in the journal, and the server is asked before anything is sent again.
struct Transfer: Sendable {
  let context: UploadContext
  let job: UploadJob
  let deviceId: String
  /// What the account has left; nil: no limit, or not known.
  let room: Int64?
  /// The library's own word on sizes was wrong before.
  let distrustsSizes: Bool

  private var account: AccountKey { context.account }
  private var journal: Journal { context.journal }
  private var session: Session { context.session }

  func run() async -> UploadEnd {
    do {
      return try await upload()
    } catch is CancellationError {
      try? await journal.withdrawn(account, job.key)
      return .withdrawn
    } catch let error as JournalError {
      context.log("stopped", error)
      return .journalBroken
    } catch OriginalError.noAccess {
      try? await journal.withdrawn(account, job.key)
      return .noAccess
    } catch OriginalError.inCloud {
      try? await journal.withdrawn(account, job.key)
      return .needsStaging(isInCloud: true)
    } catch let error as AppError {
      context.log("an upload", error)
      if (try? await journal.withdrawn(account, job.key)) == nil { return .journalBroken }
      if case .unauthorized = error { return .unauthorized }
      return .noServer
    } catch {
      // The library could not be read, or the database. It says nothing about the photo.
      context.log("an upload", error)
      do {
        try await fail(.unreadable, .checking)
        return .failed
      } catch {
        return .journalBroken
      }
    }
  }

  private func upload() async throws -> UploadEnd {
    guard let original = try await context.originals.photo(job.key) else { return try await gaveUp(.gone, .failed) }
    if original.photo.version != job.item.version { return try await gaveUp(.changed, .failed) }
    // Hashed anew since it was planned: the plan has it under its new bytes.
    guard let item = try await context.facts.find(job.key), item.sha1 == job.sha1 else { return .outdated }
    if let end = try await sizeEnd(original) { return end }

    var videoId: RemoteId?
    if job.item.isLivePhoto {
      switch try await video(original) {
      case let .on(id): videoId = id
      case .none: break
      case let .end(end): return end
      }
    }
    if case let .attachVideo(to) = job.item.task { return try await attach(videoId, to) }
    return try await photo(original, videoId)
  }

  /// What has to be known before anything goes out.
  private func sizeEnd(_ original: OriginalPhoto) async throws -> UploadEnd? {
    if job.staged == nil {
      var parts: [OriginalPart] = job.item.isLivePhoto && job.pairedSha1 != nil ? [.pairedVideo] : []
      if case .upload = job.item.task { parts.append(.photo) }
      if distrustsSizes || parts.contains(where: { original.sizes[$0] == nil }) { return .needsStaging(isInCloud: false) }
    }
    if let room, let size = size(.photo, original), case .upload = job.item.task, size > room { return .noRoom(size) }
    return nil
  }

  private func size(_ part: OriginalPart, _ original: OriginalPhoto) -> Int64? {
    guard let staged = job.staged else { return original.sizes[part] }
    return part == .photo ? staged.photo.size : staged.video?.size
  }

  // The video of a Live Photo

  private enum Video { case on(RemoteId), none, end(UploadEnd) }

  private func video(_ original: OriginalPhoto) async throws -> Video {
    guard let sha1 = try await videoBytes() else { return .none }
    var answer = job.videoAnswer
    if answer == nil {
      let asked = Box<CheckAnswer?>(nil)
      let outcome = try await context.sessions.run(session, work: { [context] in try await context.server.check([sha1]).first ?? nil }) { found in
        asked.value = found
      }
      if outcome == .dropped { return .end(.sessionOver) }
      answer = asked.value
    }
    switch answer {
    case let .has(id, isTrashed): return try await isSame(sha1, id, isTrashed)
    case .refused, nil: return .none
    case .wanted: break
    }
    guard let size = job.staged?.video?.size ?? original.sizes[.pairedVideo] else { return .end(.needsStaging(isInCloud: false)) }
    let name = UploadFields.videoName(original.photo.name)
    try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .video, request: UUID().uuidString)
    if let why = try await context.reasonToStop(job.item, job.kind) { return .end(try await gaveUp(why, .checking)) }
    let sent = Box<Sent?>(nil)
    let outcome = try await context.sessions.run(session, work: { [self] in
      try await send(
        .pairedVideo, sha1, name, UploadFields.video(original, deviceId: deviceId), size, job.staged?.video, step: .sendingVideo
      )
    }) { result in sent.value = result }
    guard outcome == .committed, let result = sent.value else { return .end(.sessionOver) }
    await context.steps("video: noted")
    switch result {
    case let .taken(id, isCreated): return isCreated ? .on(id) : try await isSame(sha1, id, false)
    // A photo is not left behind for its video, which is repaired later.
    case .refused(.tooLarge, _), .refused(.rejected, _):
      if case .upload = job.item.task { return .none }
      return .end(try await note(result, .pairedVideo, size))
    default: return .end(try await note(result, .pairedVideo, size))
    }
  }

  /// Nil for a photo that calls itself a Live Photo and has no video.
  private func videoBytes() async throws -> Data? {
    if let known = job.pairedSha1 { return known }
    if job.staged != nil { return nil }
    do {
      return try await digest(context, job.key, .pairedVideo, network: false)
    } catch OriginalError.gone {
      return nil
    }
  }

  /// What the server has instead of the video's bytes is no video of this photo.
  private func isSame(_ sha1: Data, _ id: RemoteId, _ isTrashed: Bool) async throws -> Video {
    let found = Box<Accepted?>(nil)
    let outcome = try await context.sessions.run(session, work: { [context, session] in
      try await context.settler.resolve(session, context.server, [(sha1, id, isTrashed)]).first
    }) { accepted in found.value = accepted }
    if outcome == .dropped { return .end(.sessionOver) }
    return found.value?.relation == .same ? .on(id) : .none
  }

  /// The photo is on the server, and its video now is. A phase of its own, which may be done twice.
  private func attach(_ videoId: RemoteId?, _ photo: RemoteId) async throws -> UploadEnd {
    guard let videoId else {
      try await fail(.rejected, .failed, Backoff.rejected)
      return .failed
    }
    let outcome: Outcome
    do {
      outcome = try await context.sessions.run(session, work: { [context] in
        await context.steps("attach: before")
        try await context.server.attach(video: videoId, to: photo)
        await context.steps("attach: after")
      }) { [self] in
        // Where nothing had to be sent there is no attempt yet.
        try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .video, request: "")
        try await journal.attached(account, job.key, now: context.now())
      }
    } catch let error as AppError {
      switch error {
      case let .validation(message):
        try await fail(.rejected, .failed, Backoff.rejected, message)
        return .failed
      case .forbidden, .gone, .unsupported:
        try await fail(.rejected, .failed, Backoff.rejected)
        return .failed
      default: throw error
      }
    }
    if outcome == .dropped { return .sessionOver }
    context.kept.drop(job.key)
    context.board.uploaded(job.item.row, job.sha1)
    return .uploaded(0)
  }

  // The photo

  private func photo(_ original: OriginalPhoto, _ videoId: RemoteId?) async throws -> UploadEnd {
    guard let size = size(.photo, original) else { return .needsStaging(isInCloud: false) }
    try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .sending, request: UUID().uuidString)
    if let why = try await context.reasonToStop(job.item, job.kind) { return try await gaveUp(why, .checking) }
    let fields = UploadFields.photo(original, deviceId: deviceId, videoId: videoId)
    let end = Box(UploadEnd.sessionOver)
    let outcome = try await context.sessions.run(session, work: { [self] in
      try await send(.photo, job.sha1, original.photo.name, fields, size, job.staged?.photo, step: .sending)
    }) { [self] sent in
      // In the session and before anybody else's turn: what came of it is on disk before anything is made of it.
      let noted = try await note(sent, .photo, size)
      end.value = noted
    }
    if outcome == .dropped { return .sessionOver }
    let ended = end.value
    // Whatever comes of it: the photo is there.
    if case .uploaded = ended { await followUp() }
    return ended
  }

  private func followUp() async {
    do {
      try await context.followUp()
    } catch {
      context.log("after an upload", error)
    }
  }

  // Sending one file

  private enum Event: Sendable {
    case answered(ServerAnswer)
    case notAnswered(UploadFailure)
    case whole
    case unread(any Error)
    /// The library gives no bytes, or the server takes none.
    case hungry, stuck
    case stopped(GaveUp)
  }

  private struct Mismatch: Error { let actual: Data }
  private struct Moved: Error { let why: GaveUp }

  private func send(
    _ part: OriginalPart, _ sha1: Data, _ name: String, _ fields: [(String, String)], _ size: Int64, _ staged: StagedFile?,
    step: RunningUpload.Step
  ) async throws -> Sent {
    let form = UploadForm(fields: fields, fileName: name)
    let body = UploadBody(length: form.length(of: size))
    let sink = Sink(body, size)
    let (events, post) = AsyncStream<Event>.makeStream()
    let onAnyNetwork = try await mayUseAnyNetwork()
    await context.steps("upload \(part): before")
    context.board.show(job.item, job.kind, step, total: size)
    let tasks = [
      Task { [context, job] in
        do {
          let answer = try await context.server.upload(form, body, sha1: sha1, onAnyNetwork: onAnyNetwork) { sent in
            context.board.show(job.item, job.kind, step, sent: min(max(0, sent - Int64(form.head.count)), size), total: size)
          }
          post.yield(.answered(answer))
        } catch let failure as UploadFailure {
          post.yield(.notAnswered(failure))
        } catch {
          // Cancelled.
        }
      },
      Task {
        do {
          try await read(part, sha1, staged, form, sink)
          post.yield(.whole)
        } catch is UploadBody.Over {
          // Whoever sends it says why.
        } catch is CancellationError {
        } catch {
          post.yield(.unread(error))
        }
      },
      Task { await watch(sink) { post.yield($0) } },
      Task { if let why = await context.untilStopped(job.item, job.kind) { post.yield(.stopped(why)) } },
    ]
    defer {
      sink.stop()
      for task in tasks { task.cancel() }
      body.end()
    }
    for await event in events {
      switch event {
      case .whole: continue
      case let .answered(answer):
        await context.steps("upload \(part): after")
        return switch answer {
        case let .taken(id, isCreated): .taken(id, isCreated: isCreated)
        case let .refused(why, message): .refused(why, message)
        case .unknown: .unknown
        }
      case let .notAnswered(failure):
        switch failure.extent {
        case .networkCosts: return .networkCosts
        case .nothing:
          if case .unauthorized = failure.error { return .notSent(isUnauthorized: true) }
          return .notSent(isUnauthorized: false)
        case .unknown: return .unknown
        }
      case let .unread(error): return .givenUp(Self.reason(error), actual: (error as? Mismatch)?.actual)
      case .hungry: return .givenUp(.unreadable, actual: nil)
      case .stuck: return .unknown
      case let .stopped(why): return .aborted(why)
      }
    }
    throw CancellationError()
  }

  private func mayUseAnyNetwork() async throws -> Bool {
    if try await journal.isRequested(account, job.key) { return true }
    let rules = try await context.gates.now().rules
    return job.item.type == .video ? rules.videosOnCellular : rules.photosOnCellular
  }

  private static func reason(_ error: any Error) -> GaveUp {
    switch error {
    case is Mismatch: return .changed
    case let moved as Moved: return moved.why
    case is UploadBody.WrongLength: return .wrongSize
    case let error as OriginalError:
      return switch error {
      case .inCloud: .inCloud
      case .noNetwork, .noSpace: .cloud
      case .gone: .gone
      case .noAccess: .noAccess
      case .unreadable: .unreadable
      }
    default: return .unreadable
    }
  }

  /// All of it, and its end only if the file was what it is said to be, and still is.
  private func read(_ part: OriginalPart, _ sha1: Data, _ staged: StagedFile?, _ form: UploadForm, _ sink: Sink) async throws {
    try sink.body.write(form.head)
    if let staged {
      try await onThread { try staged.read { try sink.take($0) } }
    } else {
      try await context.originals.read(job.key, part, network: false, progress: { _ in }) { try sink.take($0) }
    }
    let actual = try sink.end()
    guard let now = try await context.originals.photo(job.key) else { throw Moved(why: .gone) }
    if now.photo.version != job.item.version { throw Moved(why: .changed) }
    if actual != sha1 { throw Mismatch(actual: actual) }
    if sink.isStopped { throw Moved(why: .withdrawn) }
    try await onThread {
      try sink.body.write(form.tail)
      try sink.body.finish()
    }
  }

  /// Nothing moves: the library gives nothing to a connection that waits, or the connection takes nothing.
  private func watch(_ sink: Sink, _ post: (Event) -> Void) async {
    var beats = -1, taken: Int64 = -1, quiet = 0
    while (try? await context.clock.sleep(for: context.limits.stall)) != nil {
      let now = (beats: sink.beats, taken: sink.body.taken)
      if now.taken == sink.body.length { return }
      if now.beats == beats, now.taken == taken {
        quiet += 1
        if sink.body.isHungry { return post(.hungry) }
        // A slow line gets twice the time.
        if quiet > 1 { return post(.stuck) }
      } else {
        quiet = 0
      }
      (beats, taken) = now
    }
  }

  // What came of it

  private func note(_ sent: Sent, _ part: OriginalPart, _ size: Int64) async throws -> UploadEnd {
    await context.steps("note: before")
    switch sent {
    case let .taken(id, isCreated): return try await taken(id, isCreated, size)
    case let .notSent(isUnauthorized):
      try await journal.withdrawn(account, job.key)
      return isUnauthorized ? .unauthorized : .noServer
    case .networkCosts:
      try await journal.withdrawn(account, job.key)
      return .networkCosts
    case .unknown:
      // The first time it may go again at once, after it was asked about: a connection that was none any more says nothing.
      try await fail(.failed, .checking) { tries, _ in tries <= 1 ? 0 : Backoff.wait(tries - 1) }
      return .trouble
    case let .givenUp(why, actual):
      // The photo did not change and is not what it was hashed as: an inherited hash, or an edit that moved nothing.
      if let actual, part == .photo {
        _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: actual, paired: job.pairedSha1)
      } else if let actual, !job.item.isInherited {
        _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: job.sha1, paired: actual)
      }
      return try await gaveUp(why, .failed)
    case let .aborted(why): return try await gaveUp(why, .checking)
    case let .refused(why, message): return try await refused(why, message)
    }
  }

  private func taken(_ id: RemoteId, _ isCreated: Bool, _ size: Int64) async throws -> UploadEnd {
    if job.item.isInherited, isCreated {
      // Every byte was read on the way.
      _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: job.sha1, paired: job.pairedSha1)
    }
    // Not created: it may be another asset that the server keeps instead. Looked up with the next check of what is accepted.
    let accepted = Accepted(
      sha1: job.sha1, id: id, relation: isCreated ? .same : .unknown, isTrashed: false, acceptedAt: context.now(),
      syncedAt: context.sync.status.value.completedAt, absentAt: nil
    )
    try await journal.accept(account, accepted, [job.key], followups(job.item, accepted))
    context.kept.drop(job.key)
    context.board.uploaded(job.item.row, job.sha1)
    return .uploaded(isCreated ? size : 0)
  }

  private func gaveUp(_ why: GaveUp, _ phase: AttemptPhase) async throws -> UploadEnd {
    switch why {
    case .withdrawn, .inCloud, .wrongSize, .noAccess:
      try await journal.withdrawn(account, job.key)
      context.board.tile(job.item.row, nil)
      return switch why {
      case .inCloud, .wrongSize: .needsStaging(isInCloud: why == .inCloud)
      case .noAccess: .noAccess
      default: .withdrawn
      }
    // The index will say so too, or that it is there after all.
    case .gone: try await fail(.gone, phase)
    case .changed: try await fail(.changed, phase) { _, changes in Backoff.wait(changes) }
    case .unreadable: try await fail(.unreadable, phase)
    case .cloud: try await fail(.cloud, phase)
    }
    if why == .changed || why == .gone { context.kept.drop(job.key) }
    if why == .gone || why == .unreadable { try await manualFailed(why == .gone ? .gone : .unreadable) }
    return why == .unreadable || why == .cloud ? .failed : .outdated
  }

  private func refused(_ why: Refusal, _ message: String?) async throws -> UploadEnd {
    let text = ServerText.lines(message)
    switch why {
    case .unauthorized, .quota:
      try await journal.withdrawn(account, job.key)
      context.board.tile(job.item.row, nil)
      return why == .quota ? .quota : .unauthorized
    case .mismatch:
      try await fail(.changed, .failed) { _, changes in Backoff.wait(changes) }
      return .failed
    case .tooLarge, .rejected:
      let error: UploadError = why == .tooLarge ? .tooLarge : .rejected
      try await fail(error, .failed, Backoff.rejected, text)
      try await manualFailed(error, text)
      context.kept.drop(job.key)
      // Not this photo's fault when it is one after the other.
      return .trouble
    }
  }

  private func manualFailed(_ error: UploadError, _ text: String? = nil) async throws {
    try await journal.manualFailed(account, job.key, error, text)
  }

  private func fail(_ error: UploadError, _ phase: AttemptPhase, _ first: Int64 = Backoff.first, _ text: String? = nil) async throws {
    try await fail(error, phase, text) { tries, _ in Backoff.wait(tries, from: first) }
  }

  private func fail(
    _ error: UploadError, _ phase: AttemptPhase, _ text: String? = nil, wait: @escaping @Sendable (_ tries: Int, _ changes: Int) -> Int64
  ) async throws {
    try await journal.failed(
      account, job.key, job.item.version, sha1: job.sha1, phase: phase, error, text, now: context.now(), wait: wait
    )
    context.board.tile(job.item.row, .failed)
  }
}

/// What is left to do once the server has `accepted` for a photo. Stacking only where the server has these very bytes: what it keeps
/// instead of them is no edit of anything.
func followups(_ item: BackupItem, _ accepted: Accepted) -> [Followup] {
  if accepted.relation == .other { return [] }
  var out: [Followup] = []
  if let previous = item.previousSha1, previous != accepted.sha1 { out.append(.stack(previous: previous)) }
  return out + [.remember(item.device)]
}

/// Takes the bytes of one file, counts and digests them, and hands them on. From one thread at a time.
private final class Sink: Sendable {
  private struct State {
    var sha1 = Insecure.SHA1()
    var count: Int64 = 0
    var beats = 0
    var isStopped = false
  }

  let body: UploadBody
  private let size: Int64
  private let state = Mutex(State())

  init(_ body: UploadBody, _ size: Int64) {
    self.body = body
    self.size = size
  }

  var beats: Int { state.withLock { $0.beats } }
  var isStopped: Bool { state.withLock { $0.isStopped } }
  func stop() { state.withLock { $0.isStopped = true } }

  func take(_ data: Data) throws {
    let fits = state.withLock { state in
      state.sha1.update(data: data)
      state.count += Int64(data.count)
      state.beats += 1
      return state.count <= size
    }
    if !fits { throw UploadBody.WrongLength() }
    try body.write(data)
    state.withLock { $0.beats += 1 }
  }

  func end() throws -> Data {
    try state.withLock { state in
      if state.count != size { throw UploadBody.WrongLength() }
      return Data(state.sha1.finalize())
    }
  }
}
