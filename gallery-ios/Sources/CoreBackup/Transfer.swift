import CoreAPI
import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// One photo to the server: its files are read, the journal says `video` or `sending`, the bytes go out, the journal says
/// `accepted`, and only then what is to be done after. Whatever ends it in between is found in the journal, and the server is
/// asked before anything is sent again.
struct Transfer: Sendable {
  let context: UploadContext
  let job: UploadJob
  let deviceId: String
  /// What the account has left; nil: no limit, or not known.
  let room: Int64?
  /// Its files are for the system to send.
  let handsOver: Bool
  /// Read here, and gone with this.
  private let own = Box<StagedPhoto?>(nil)

  init(context: UploadContext, job: UploadJob, deviceId: String, room: Int64?, handsOver: Bool = false) {
    self.context = context
    self.job = job
    self.deviceId = deviceId
    self.room = room
    self.handsOver = handsOver
  }

  private var account: AccountKey { context.account }
  private var journal: Journal { context.journal }
  private var session: Session { context.session }
  private var staged: StagedPhoto? { job.staged ?? own.value }
  private var isRepair: Bool { job.item.task != .upload }

  func run() async -> UploadEnd {
    let end = await ending()
    own.value?.delete()
    return end
  }

  private func ending() async -> UploadEnd {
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
    if case let .attachVideo(to) = job.item.task { return try await repair(original, to) }

    if let end = try await stage() { return end }
    guard let photo = staged?[.photo] else { return try await gaveUp(.unreadable, .failed) }
    let video = staged?[.pairedVideo]
    if photo.sha1 != job.sha1 {
      // It did not change and is not what it was hashed as: an inherited hash, or an edit that moved nothing.
      _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: photo.sha1, paired: video?.sha1)
      return try await gaveUp(.changed, .failed)
    }
    if item.isInherited || item.isLivePhoto && item.pairedSha1 != video?.sha1 {
      // Every byte was read here.
      _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: photo.sha1, paired: video?.sha1)
    }
    if job.item.isLivePhoto, video == nil, try await !isWithoutMotion() { return try await noMotion() }
    if let room, photo.size > room {
      try await journal.withdrawn(account, job.key)
      return .noRoom(photo.size)
    }
    var videoId: RemoteId?
    if job.item.isLivePhoto, let video {
      switch try await send(video, original) {
      case let .on(id): videoId = id
      case .none: break
      case let .end(end): return end
      }
    }
    return try await send(photo, original, videoId)
  }

  /// Nil once its files are here.
  private func stage() async throws -> UploadEnd? {
    if staged != nil { return nil }
    try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .reading, request: "")
    let preparing = Preparing(
      context: context, item: job.item, kind: job.kind, parts: Preparing.parts(of: job.item), network: false
    )
    let end = await preparing.run()
    switch end {
    case let .staged(photo):
      own.value = photo
      return nil
    case .full, .inCloud, .noSpace, .noAccess:
      try await journal.withdrawn(account, job.key)
      switch end {
      case .full: return .needsReading(isInCloud: false)
      case .inCloud: return .needsReading(isInCloud: true)
      case .noSpace: return .noSpace
      default: return .noAccess
      }
    case .withdrawn: return try await gaveUp(.withdrawn, .checking)
    case .noNetwork: return try await gaveUp(.cloud, .failed)
    case let .failed(error):
      return try await gaveUp(
        error == .gone ? .gone : error == .changed ? .changed : error == .cloud ? .cloud : .unreadable, .failed)
    case let .broken(error): throw error
    }
  }

  // The video of a Live Photo

  private enum Video { case on(RemoteId), none, end(UploadEnd) }

  /// The server has the photo and no video for it.
  private func repair(_ original: OriginalPhoto, _ photo: RemoteId) async throws -> UploadEnd {
    if !job.item.isInherited, let known = job.item.pairedSha1, case let .has(id, isTrashed) = job.videoAnswer {
      // Nothing has to be read.
      switch try await isSame(known, id, isTrashed) {
      case let .on(video): return try await attach(video, photo)
      case .none: return try await attach(nil, photo)
      case let .end(end): return end
      }
    }
    if let end = try await stage() { return end }
    guard let video = staged?[.pairedVideo] else { return try await noMotion() }
    if !job.item.isInherited, job.item.pairedSha1 != video.sha1 {
      _ = try await context.device.storeChecksum(job.key, job.item.version, sha1: job.sha1, paired: video.sha1)
    }
    switch try await send(video, original) {
    case let .on(id): return try await attach(id, photo)
    case .none: return try await attach(nil, photo)
    case let .end(end): return end
    }
  }

  /// The user chose that this version goes without its video.
  private func isWithoutMotion() async throws -> Bool {
    try await journal.withoutMotion(account)[job.key] == job.item.version
  }

  /// Its photo was read and its video could not be, which is not iCloud's or the network's doing: nothing of it goes, and the
  /// user is asked. Looked at again after six hours, then once a day, in case it comes back.
  private func noMotion() async throws -> UploadEnd {
    try await fail(.noMotion, .failed, Backoff.rejected)
    try await manualFailed(.noMotion)
    context.kept.drop(job.key)
    return .failed
  }

  private func send(_ video: StagedFile, _ original: OriginalPhoto) async throws -> Video {
    var answer = job.item.pairedSha1 == video.sha1 || job.staged != nil ? job.videoAnswer : nil
    if answer == nil {
      let asked = Box<CheckAnswer?>(nil)
      let outcome = try await context.sessions.run(session, work: { [context] in
        try await context.server.check([video.sha1]).first ?? nil
      }) { found in asked.value = found }
      if outcome == .dropped { return .end(.sessionOver) }
      answer = asked.value
    }
    switch answer {
    case let .has(id, isTrashed): return try await isSame(video.sha1, id, isTrashed)
    case .refused: return .none
    case nil:
      try await fail(.failed, .checking)
      return .end(.failed)
    case .wanted: break
    }
    let name = UploadFields.videoName(original.photo.name), fields = UploadFields.video(original, deviceId: deviceId)
    if let end = try await hand(.pairedVideo, video, name, fields) { return .end(end) }
    try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .video, request: UUID().uuidString)
    if let why = try await context.reasonToStop(job.item, job.kind) { return .end(try await gaveUp(why, .checking)) }
    let sent = Box<Sent?>(nil)
    let outcome = try await context.sessions.run(session, work: { [self] in
      try await send(.pairedVideo, video, name, fields, step: .sendingVideo)
    }) { result in sent.value = result }
    guard outcome == .committed, let result = sent.value else { return .end(.sessionOver) }
    await context.steps("video: noted")
    switch result {
    case let .taken(id, isCreated): return isCreated ? .on(id) : try await isSame(video.sha1, id, false)
    // A photo is not left behind for its video, which is repaired later.
    case .refused(.tooLarge, _), .refused(.rejected, _): return isRepair ? .end(try await note(result, video.size)) : .none
    default: return .end(try await note(result, video.size))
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
      case .unreachable:
        // The server failed, or the connection did.
        try await fail(.failed, .checking)
        return .trouble
      default: throw error
      }
    }
    if outcome == .dropped { return .sessionOver }
    context.kept.drop(job.key)
    context.board.uploaded(job.item.row, job.sha1)
    return .uploaded(0)
  }

  // The photo

  private func send(_ photo: StagedFile, _ original: OriginalPhoto, _ videoId: RemoteId?) async throws -> UploadEnd {
    let fields = UploadFields.photo(original, deviceId: deviceId, videoId: videoId)
    if let end = try await hand(.photo, photo, original.photo.name, fields) { return end }
    try await journal.sending(account, job.key, job.item.version, sha1: job.sha1, .sending, request: UUID().uuidString)
    if let why = try await context.reasonToStop(job.item, job.kind) { return try await gaveUp(why, .checking) }
    let end = Box(UploadEnd.sessionOver)
    let outcome = try await context.sessions.run(session, work: { [self] in
      try await send(.photo, photo, original.photo.name, fields, step: .sending)
    }) { [self] sent in
      // In the session and before anybody else's turn: what came of it is on disk before anything is made of it.
      end.value = try await note(sent, photo.size)
    }
    if outcome == .dropped { return .sessionOver }
    // Whatever comes of it: the photo is there.
    if case .uploaded = end.value { await followUp() }
    return end.value
  }

  /// Nil: it is sent from here.
  private func hand(_ part: OriginalPart, _ file: StagedFile, _ name: String, _ fields: [(String, String)]) async throws
    -> UploadEnd?
  {
    guard handsOver, let handOver = context.handOver else { return nil }
    if let why = try await context.reasonToStop(job.item, job.kind) { return try await gaveUp(why, .checking) }
    let form = UploadForm(fields: fields, fileName: name)
    switch try await handOver.hand(context, job, part, file, form, onAnyNetwork: try await mayUseAnyNetwork()) {
    case .handed:
      context.kept.drop(job.key)
      return .handed
    case .notPossible: return nil
    case .noSpace:
      try await journal.withdrawn(account, job.key)
      return .noSpace
    case .unreadable: return try await gaveUp(.unreadable, .failed)
    }
  }

  private func followUp() async {
    do {
      // Albums get photos in batches; the run's end takes the rest.
      try await context.followUp(everything: false)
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
    /// The server takes nothing.
    case stuck
    case stopped(GaveUp)
  }

  private struct Moved: Error { let why: GaveUp }

  private func send(
    _ part: OriginalPart, _ file: StagedFile, _ name: String, _ fields: [(String, String)], step: RunningUpload.Step
  ) async throws -> Sent {
    let size = file.size
    let form = UploadForm(fields: fields, fileName: name)
    let body = UploadBody(length: form.length(of: size))
    let sink = Sink(body)
    let (events, post) = AsyncStream<Event>.makeStream()
    let onAnyNetwork = try await mayUseAnyNetwork()
    await context.steps("upload \(part): before")
    context.board.show(job.item, job.kind, step, total: size)
    let tasks = [
      Task { [context, job] in
        do {
          let answer = try await context.server.upload(form, body, sha1: file.sha1, onAnyNetwork: onAnyNetwork) { sent in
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
          try await read(file, form, sink)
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
      case let .unread(error): return .givenUp((error as? Moved)?.why ?? .unreadable)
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

  /// All of it, and its end only if it is what was read before, and the photo still is what it was.
  private func read(_ file: StagedFile, _ form: UploadForm, _ sink: Sink) async throws {
    try sink.body.write(form.head)
    try await onThread { try file.read { try sink.take($0) } }
    guard let now = try await context.originals.photo(job.key) else { throw Moved(why: .gone) }
    if now.photo.version != job.item.version { throw Moved(why: .changed) }
    // What lies on the disk may rot, too.
    if sink.end() != file.sha1 { throw Moved(why: .unreadable) }
    if sink.isStopped { throw Moved(why: .withdrawn) }
    try await onThread {
      try sink.body.write(form.tail)
      try sink.body.finish()
    }
  }

  /// The connection takes nothing any more. Afterwards it is the server's turn, which has its own limits.
  private func watch(_ sink: Sink, _ post: (Event) -> Void) async {
    var last: Int64 = -1, quiet = 0
    while (try? await context.clock.sleep(for: context.limits.stall)) != nil {
      let taken = sink.body.taken
      if taken == sink.body.length { return }
      quiet = taken == last ? quiet + 1 : 0
      // A slow line gets twice the time.
      if quiet > 1 { return post(.stuck) }
      last = taken
    }
  }

  // What came of it

  private func note(_ sent: Sent, _ size: Int64) async throws -> UploadEnd {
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
    case let .givenUp(why): return try await gaveUp(why, .failed)
    case let .aborted(why): return try await gaveUp(why, .checking)
    case let .refused(why, message): return try await refused(why, message)
    }
  }

  private func taken(_ id: RemoteId, _ isCreated: Bool, _ size: Int64) async throws -> UploadEnd {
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
    case .withdrawn:
      try await journal.withdrawn(account, job.key)
      context.board.tile(job.item.row, nil)
      return .withdrawn
    // The index will say so too, or that it is there after all.
    case .gone: try await fail(.gone, phase)
    case .changed: try await fail(.changed, phase) { _, changes in Backoff.wait(changes) }
    case .unreadable: try await fail(.unreadable, phase)
    case .cloud: try await fail(.cloud, phase)
    }
    // What was read of it is of no use any more, or is not what was read.
    if why != .cloud { context.kept.drop(job.key) }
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

  private func fail(_ error: UploadError, _ phase: AttemptPhase, _ first: Int64 = Backoff.first, _ text: String? = nil)
    async throws
  {
    try await fail(error, phase, text) { tries, _ in Backoff.wait(tries, from: first) }
  }

  private func fail(
    _ error: UploadError, _ phase: AttemptPhase, _ text: String? = nil,
    wait: @escaping @Sendable (_ tries: Int, _ changes: Int) -> Int64
  ) async throws {
    try await journal.failed(
      account, job.key, job.item.version, sha1: job.sha1, phase: phase, error, text, now: context.now(), wait: wait
    )
    context.board.tile(job.item.row, .failed)
  }
}

/// What is left to do once the server has `accepted` for a photo. Stacking only where the server has these very bytes: what it
/// keeps instead of them is no edit of anything.
func followups(_ item: BackupItem, _ accepted: Accepted) -> [Followup] {
  if accepted.relation == .other { return [] }
  var out: [Followup] = []
  if let previous = item.previousSha1, previous != accepted.sha1 { out.append(.stack(previous: previous)) }
  return out + [.remember(item.device), .albums(item.device)] + (item.isInBurst ? [.burst(item.device)] : [])
}

/// Takes the bytes of one file, digests them, and hands them on. From one thread at a time.
private final class Sink: Sendable {
  private struct State {
    var sha1 = Insecure.SHA1()
    var isStopped = false
  }

  let body: UploadBody
  private let state = Mutex(State())

  init(_ body: UploadBody) { self.body = body }

  var isStopped: Bool { state.withLock { $0.isStopped } }
  func stop() { state.withLock { $0.isStopped = true } }

  func take(_ data: Data) throws {
    state.withLock { $0.sha1.update(data: data) }
    try body.write(data)
  }

  func end() -> Data { state.withLock { Data($0.sha1.finalize()) } }
}
