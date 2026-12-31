import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver

/// Uploads until nothing is left that can go now. The plan is derived anew each time: what the core says is not on the
/// server, less what the journal knows more about, the newest first, with what the user asked for before all of it. Everything is
/// asked about on the server before it is handed out.
actor UploadRun {
  private enum Event: Sendable {
    case ended(UploadJob, UploadEnd)
    case prepared(Wanted, Preparing.End)
    case wake
  }

  /// What has to be read before it can be sent.
  private struct Wanted: Sendable {
    let item: BackupItem
    let kind: UploadKind
    let network: Bool
  }

  private enum Next {
    case upload(UploadJob)
    case nothing
    case blocked(BackupReason)
    case sessionOver
  }

  private let context: UploadContext
  private let owner: BackupEngine
  private let loop: Int
  private let events: AsyncStream<Event>
  private let post: AsyncStream<Event>.Continuation

  private var ready: [UploadJob] = []
  private var busy: [DeviceKey: Data] = [:]
  private var wanted: [Wanted] = []
  private var preparing: [DeviceKey: UploadKind] = [:]
  private var sending: [DeviceKey: Task<Void, Never>] = [:]
  private var reading: [DeviceKey: Task<Preparing.End, Never>] = [:]
  /// Too large beside others.
  private var needsAlone = Set<DeviceKey>()
  private var noRoom: [DeviceKey: Int64] = [:]
  private var noSpace = Set<DeviceKey>()
  /// How often nothing came of it in this run, which is nobody's failure. One that goes on so has to rest, or the run never ends.
  private var fruitless: [DeviceKey: Int] = [:]
  private var cloudPausedUntil: Int64?

  private var cursors: [BackupPart: BackupCursor] = [:]
  private var ended = Set<BackupPart>()
  private var passBegan: Int64 = -1
  private var again = false
  private var yielded = false
  private var retryAt: Int64?

  private var stop: RunStop?
  private var uploads = 0
  private var failures = 0
  private var inARow = 0
  private var outdated = 0
  private var hasRepaired = false
  private var handed = 0

  init(_ context: UploadContext, _ owner: BackupEngine, loop: Int) {
    self.context = context
    self.owner = owner
    self.loop = loop
    (events, post) = AsyncStream<Event>.makeStream()
  }

  private var account: AccountKey { context.account }
  private var gates: Gates { context.gates }

  func run() async -> RunResult {
    do {
      gates.hasServerTrouble.set(false)
      try await owner.prepare(context.session, context)
      gates.isJournalWritable.set(true)
      if let reason = try await begin() {
        stopping(reason)
      } else {
        try await work()
      }
    } catch let error as JournalError {
      context.log("stopped", error)
      gates.isJournalWritable.set(false)
      stopping(.blocked(.deviceFull))
    } catch is CancellationError {
      stopping(.sessionOver)
    } catch {
      context.log("stopped", error)
      stopping(stop(for: error))
    }
    await end()
    let unconfirmed = ((try? await context.journal.accepted(account)) ?? []).contains { $0.relation != .other }
    let look = unconfirmed ? context.now() + context.limits.confirm : nil
    return RunResult(stop: stop ?? .done, uploaded: uploads, failed: failures, retryAt: [retryAt, look].compactMap(\.self).min(), handed: handed)
  }

  /// Returns when nothing of it goes on.
  private func end() async {
    let sending = sending, reading = reading
    for task in sending.values { task.cancel() }
    for task in reading.values { task.cancel() }
    for task in sending.values { await task.value }
    for (key, task) in reading {
      // Fetched in the last moment: for the next run.
      if case let .staged(photo) = await task.value { context.kept.put(key, photo) }
      try? await context.journal.withdrawn(account, key)
    }
    post.finish()
    context.board.clear()
  }

  /// Before anything is planned.
  private func begin() async throws -> RunStop? {
    // What did not answer may answer now: a run is often begun because of that.
    if try await reason(.manual) == .serverUnreachable { await probe() }
    if let reason = try await reason(.manual) { return .blocked(reason) }
    if context.sync.status.value.completedAt == nil, await context.sync.sync() {
      // It says so a moment later.
      let status = context.sync.status, clock = context.clock
      await withTaskGroup(of: Void.self) { group in
        group.addTask { _ = await status.first { $0.completedAt != nil || $0.holdsBackup } }
        group.addTask { try? await clock.sleep(for: .seconds(5)) }
        await group.next()
        group.cancelAll()
      }
    }
    try await tidy()
    if let handOver = context.handOver {
      try await handOver.reconcile(account)
      if await !owner.handsOver(loop) { try await handOver.takeBackIdle(account) }
    }
    return nil
  }

  private func reason(_ kind: UploadKind) async throws -> BackupReason? { try await gates.now().reason(kind) }

  private func tidy() async throws {
    try await adopt()
    if try await context.settler.settle(context.session, context.server), await owner.mayResync(context.session) {
      context.log("the server has what a whole sync did not bring", nil)
      _ = await context.sync.resync()
    }
    try await context.followUp()
    if context.sync.status.value.completedAt != nil {
      // The server has them by now, or nobody wants them.
      var over: [DeviceKey] = []
      for attempt in try await context.journal.attempts(account) where try await !isNeeded(attempt.device) {
        // A sync that ended since brought it: the next time it is adopted.
        if try await isThere(attempt) == nil { over.append(attempt.device) }
      }
      if !over.isEmpty { try await context.journal.forget(account, over) }
    }
    for key in context.kept.keys where !preparing.keys.contains(key) {
      let version = try await context.facts.find(key)?.version
      if try await !isNeeded(key) { context.kept.drop(key) } else if let version { _ = context.kept.get(key, version) }
    }
  }

  /// What sync says arrived of what nobody saw arriving, because the process ended. What is to be done after an upload is to be
  /// done all the same.
  private func adopt() async throws {
    guard context.sync.status.value.completedAt != nil else { return }
    for attempt in try await context.journal.attempts(account) {
      guard let (item, sha1, id, copy) = try await isThere(attempt) else { continue }
      // Its video is still missing.
      if try await context.facts.isWork(context.session, attempt.device) { continue }
      let accepted = Accepted(
        sha1: sha1, id: id, relation: .same, isTrashed: copy.copy == .trashed, acceptedAt: context.now(),
        syncedAt: context.sync.status.value.completedAt, absentAt: nil
      )
      try await context.journal.accept(account, accepted, [attempt.device], followups(item, accepted))
    }
  }

  /// What sync says the server has of what was being sent, if the photo still is that.
  private func isThere(_ attempt: Attempt) async throws -> (item: BackupItem, sha1: Data, id: RemoteId, copy: SyncedCopy)? {
    guard let sha1 = attempt.sha1, let copy = try await context.facts.copies(context.session, [sha1]).first, let id = copy.id,
          let item = try await context.facts.find(attempt.device), item.sha1 == sha1 else { return nil }
    return (item, sha1, id, copy)
  }

  private func isNeeded(_ key: DeviceKey) async throws -> Bool {
    if try await context.facts.isWork(context.session, key) { return true }
    return try await context.journal.isRequested(account, key)
  }

  private func stopping(_ with: RunStop) { if stop == nil { stop = with } }

  // The loop

  private func work() async throws {
    let waking = Task { [weak self, gates = context.gates] in
      for await _ in gates.moves.values() { await self?.wakeUp() }
    }
    defer { waking.cancel() }
    var events = events.makeAsyncIterator()
    while true {
      try Task.checkCancellation()
      var next: Next = .nothing
      while stop == nil, try await hasPlace {
        guard await owner.mayUpload(loop) else {
          stopping(.budget)
          break
        }
        if try await holdsEnough() {
          stopping(.budget)
          break
        }
        next = try await nextJob()
        guard case let .upload(job) = next else { break }
        await begin(job)
      }
      switch next {
      // What the user asked for is not in the way of that.
      case let .blocked(reason):
        if busy.isEmpty, preparing.isEmpty, !wanted.contains(where: { $0.kind == .manual }) { stopping(.blocked(reason)) }
      case .sessionOver: stopping(.sessionOver)
      case .upload, .nothing: break
      }
      if stop == nil { try await prepareMore() }
      if busy.isEmpty, preparing.isEmpty || stop != nil {
        if case let .blocked(reason) = next { stopping(.blocked(reason)) }
        break
      }
      guard let event = await events.next() else { throw CancellationError() }
      try await handle(event)
    }
    if stop == nil || isBlocked { try await afterwards() }
    // The quota is what all that is left is waiting for.
    if stop == nil, !noRoom.isEmpty {
      gates.isQuotaFull.set(true)
      stopping(.blocked(.quotaFull))
    }
  }

  /// The system has as much as it is given at once.
  private func holdsEnough() async throws -> Bool {
    guard await owner.handsOver(loop) else { return false }
    let files = try await context.journal.handed(account)
    return files.count + busy.count >= context.limits.handedFiles
      || files.reduce(0, { $0 + $1.size }) >= context.limits.handedBytes
  }

  private var isBlocked: Bool { if case .blocked = stop { true } else { false } }
  private var hasPlace: Bool { get async throws { await owner.parallel() > busy.count } }

  private var isWoken = false
  private func wakeUp() {
    if isWoken { return }
    isWoken = true
    post.yield(.wake)
  }

  private func handle(_ event: Event) async throws {
    switch event {
    case .wake: isWoken = false
    case let .ended(job, end): try await over(job, end)
    case let .prepared(job, end): try await prepared(job, end)
    }
  }

  private func begin(_ job: UploadJob) async {
    busy[job.key] = job.busyBytes
    context.board.show(job.item, job.kind, .preparing)
    let deviceId: String
    do {
      deviceId = try await owner.deviceId()
    } catch {
      return post(job, .journalBroken)
    }
    let room = await owner.room(of: account), handsOver = await owner.handsOver(loop)
    let transfer = Transfer(context: context, job: job, deviceId: deviceId, room: room, handsOver: handsOver)
    sending[job.key] = Task { [post] in
      let end = await transfer.run()
      post.yield(.ended(job, end))
    }
  }

  private func post(_ job: UploadJob, _ end: UploadEnd) { post.yield(.ended(job, end)) }

  private func over(_ job: UploadJob, _ end: UploadEnd) async throws {
    switch end {
    case .outdated, .withdrawn, .noServer, .needsReading: fruitless[job.key, default: 0] += 1
    default: break
    }
    busy[job.key] = nil
    sending[job.key] = nil
    context.board.over(job.key)
    switch end {
    case let .uploaded(bytes):
      uploads += 1
      if job.item.task != .upload { hasRepaired = true }
      inARow = 0
      outdated = 0
      if let left = await owner.room(of: account) { await owner.setRoom(left - bytes, of: account) }
      await owner.uploaded(loop)
    case .handed:
      handed += 1
      inARow = 0
      context.board.tile(job.item.row, .queued)
    case .failed:
      failures += 1
      inARow = 0
    case .outdated:
      failures += 1
      again = true
      outdated += 1
      // The index is behind the library. Once: if it does not help, it is something else.
      if outdated == 1 || outdated == 5 { await context.device.refresh() }
    case .trouble:
      failures += 1
      inARow += 1
      if inARow >= context.limits.trouble {
        gates.hasServerTrouble.set(true)
        stopping(.blocked(.serverTrouble))
      } else if try await isStillThere() {
        again = true
      }
    case .withdrawn:
      context.board.tile(job.item.row, nil)
      again = true
    case .quota:
      failures += 1
      do {
        let left = try await context.server.room()
        await owner.setRoom(left, of: account)
      } catch is AppError {
        await owner.setRoom(nil, of: account)
      }
      // The server counts what cannot be seen from here: it says there is none.
      gates.isQuotaFull.set(true)
      stopping(.blocked(.quotaFull))
    case let .noRoom(size):
      noRoom[job.key] = size
      context.board.tile(job.item.row, nil)
      await owner.setNoRoom(noRoom)
    case let .needsReading(isInCloud):
      if !isInCloud { needsAlone.insert(job.key) }
      want(Wanted(item: job.item, kind: job.kind, network: isInCloud))
    case .noSpace: try await hasNoSpace(job.key)
    case .noServer:
      if try await isStillThere() {
        inARow += 1
        again = true
        if inARow >= context.limits.trouble { stopping(.blocked(.serverUnreachable)) }
      }
    case .networkCosts: stopping(.blocked(.noWiFi))
    case .noAccess: stopping(.blocked(.noPhotoAccess))
    case .unauthorized, .sessionOver: stopping(.sessionOver)
    case .journalBroken:
      gates.isJournalWritable.set(false)
      stopping(.blocked(.deviceFull))
    }
  }

  /// One connection that broke is no reason to stop if the server answers on another.
  private func isStillThere() async throws -> Bool {
    if try await reason(.manual) == .serverUnreachable { await probe() }
    guard let reason = try await reason(.manual) else { return true }
    stopping(.blocked(reason))
    return false
  }

  private func probe() async { _ = await context.server.connection.check() }

  /// What was uploaded is looked for in a sync, so that it need not be asked about.
  private func afterwards() async throws {
    guard try await reason(.manual) == nil else { return }
    do {
      let unconfirmed = try await context.journal.accepted(account).contains { $0.relation != .other }
      if hasRepaired || unconfirmed {
        if await context.sync.sync() { try await tidy() }
      } else {
        try await context.followUp()
      }
    } catch let error as AppError {
      context.log("after the uploads", error)
    }
    // What sync says shows by itself.
    context.board.settle(waiting: Set(try await context.journal.accepted(account).map(\.sha1)))
  }

  private func stop(for error: any Error) -> RunStop {
    guard let error = error as? AppError else { return .done }
    switch error {
    case .unauthorized: return .sessionOver
    case .offline: return .blocked(.offline)
    case .localNetworkNotAllowed: return .blocked(.localNetworkNotAllowed)
    case .unverifiedNetwork: return .blocked(.networkNotApproved)
    case .unreachable: return .blocked(.serverUnreachable)
    default:
      gates.hasServerTrouble.set(true)
      return .blocked(.serverTrouble)
    }
  }

  // The plan

  /// When the server cannot be asked what it wants, what is on its way goes on all the same.
  private func nextJob() async throws -> Next {
    do {
      return try await plan()
    } catch let error as AppError {
      context.log("the check", error)
      if case let .blocked(reason) = stop(for: error) { return .blocked(reason) }
      return .sessionOver
    }
  }

  private func plan() async throws -> Next {
    while true {
      if let next = try await manual() { return next }
      while !ready.isEmpty {
        let job = ready.removeFirst()
        if isBusy(job.key, job.busyBytes) {
          again = true
          continue
        }
        if try await isStillWanted(job) {
          // One answer is good for one send: another photo with the same bytes that waits here is asked about again once this one
          // has ended.
          let waiting = ready.count
          ready.removeAll { $0.sha1 == job.sha1 }
          if ready.count < waiting { again = true }
          return .upload(job)
        }
      }
      let facts = try await gates.now()
      if let photos = facts.reason(.automatic, .image), facts.reason(.automatic, .video) != nil { return .blocked(photos) }
      var batch: [BackupItem] = []
      switch try await context.facts.work(context.session, .hashed, after: nil, limit: context.limits.top) {
      case .checking: return .blocked(.checking)
      case let .page(items, _): _ = try await take(items, &batch, facts)
      }
      if cursors.isEmpty, ended.isEmpty { passBegan = gates.moves.value }
      while batch.count < context.limits.check, !ended.contains(.hashed) {
        guard try await page(.hashed, &batch, facts) else { return .blocked(.checking) }
      }
      while wanted.count < context.limits.fetchedAhead, !ended.contains(.inCloud) {
        var none: [BackupItem] = []
        guard try await page(.inCloud, &none, facts) else { return .blocked(.checking) }
      }
      if batch.isEmpty {
        // Not again and again while there is nothing to do: whoever runs this hears of changes.
        if busy.isEmpty, preparing.isEmpty, again || yielded && passBegan != gates.moves.value {
          restart()
          continue
        }
        return .nothing
      }
      yielded = true
      if let next = try await ask(batch.map { job($0, .automatic) }) { return next }
    }
  }

  private func restart() {
    cursors = [:]
    ended = []
    yielded = false
    again = false
    retryAt = nil
  }

  private func retry(at: Int64) { retryAt = min(retryAt ?? at, at) }

  /// False while the core is checking.
  private func page(_ part: BackupPart, _ batch: inout [BackupItem], _ facts: GateFacts) async throws -> Bool {
    switch try await context.facts.work(context.session, part, after: cursors[part], limit: context.limits.page) {
    case .checking: return false
    case let .page(items, next):
      let taken = try await take(items, &batch, facts)
      // Those that did not fit are the first of the next page.
      if let on = taken ?? next { cursors[part] = on } else { ended.insert(part) }
      return true
    }
  }

  private func isBusy(_ key: DeviceKey, _ bytes: Data?) -> Bool {
    busy[key] != nil || preparing[key] != nil || bytes.map { busy.values.contains($0) } ?? false
  }

  /// Adds what can go now to `batch`, or to what has to be fetched. Returns where to go on when not all of `items` fit.
  private func take(_ items: [BackupItem], _ batch: inout [BackupItem], _ facts: GateFacts) async throws -> BackupCursor? {
    if items.isEmpty { return nil }
    let accepted = try await context.journal.accepted(account, items.map { $0.sha1 ?? Data() })
    let attempts = try await context.journal.attempts(account, items.map(\.device))
    let keptOff = Set(try await context.journal.keptOff(account))
    // Deleted on the server on purpose: not uploaded again before the user answers the offer to delete it here too.
    let held = try await heldForAnswer(context.session, context.facts, context.journal)
    let withoutMotion = try await context.journal.withoutMotion(account)
    let now = context.now(), handed = try await context.journal.handed(account), handsOver = await owner.handsOver(loop)
    let sent = Dictionary(handed.map { ($0.device, $0) }) { first, _ in first }, sentBytes = Set(handed.map(\.sha1))
    let withTheSystem = context.elsewhere(account)
    for (i, item) in items.enumerated() {
      let isRepair = item.task != .upload
      if !isRepair, let answer = accepted[i] {
        // Answered for through another file with its bytes. Where the server keeps another photo instead no sync ever brings them,
        // so nothing else ends what was left of a try for this one (a send a death cut short): it ends as an answer would.
        if attempts[i] != nil, answer.relation == .other {
          try await context.journal.accept(account, answer, [item.device], followups(item, answer))
          context.kept.drop(item.device)
        }
        continue
      }
      // The user chose that it is never uploaded again.
      if !isRepair, keptOff.contains(item.device) { continue }
      if !isRepair, held.contains(item.device) { continue }
      // The user chose that its photo is enough: its video is not looked for any more.
      if isRepair, withoutMotion[item.device] == item.version { continue }
      // The upload extension's job has it; its outcome, or a day, brings it back.
      if !isRepair, !withTheSystem.isEmpty, withTheSystem.contains(UploadVersion.id(item.device, item.version)) { continue }
      if let file = sent[item.device] {
        // It was edited since the system has it.
        guard file.version != item.version else { continue }
        try await context.handOver?.takeBack(account) { $0.id == file.id }
      } else if let sha1 = item.sha1, sentBytes.contains(sha1) {
        continue
      }
      // Both take longer than there is.
      if handsOver, isRepair || item.inCloud && context.kept.get(item.device, item.version) == nil { continue }
      if isBusy(item.device, nil) || ready.contains(where: { $0.key == item.device })
        || wanted.contains(where: { $0.item.device == item.device })
        || batch.contains(where: { $0.device == item.device }) { continue }
      if let attempt = attempts[i], attempt.version == item.version || attempt.error == .changed, !attempt.isDue(now) {
        // A photo that keeps changing has to be left alone as those that fail do, at whatever version it is.
        retry(at: attempt.nextAt)
        continue
      }
      if facts.reason(.automatic, item.type) != nil || isResting(item.device) { continue }
      guard let sha1 = item.sha1 else {
        if mayFetch(item) { want(Wanted(item: item, kind: .automatic, network: true)) }
        continue
      }
      if !isRepair,
        busy.values.contains(sha1) || ready.contains(where: { $0.sha1 == sha1 }) || batch.contains(where: { $0.sha1 == sha1 })
      {
        // The same bytes once: the others are asked about when the server has them.
        again = true
        continue
      }
      if item.inCloud, context.kept.get(item.device, item.version) == nil, !mayFetch(item) { continue }
      if batch.count == context.limits.check {
        let last = items[i - 1]
        return BackupCursor(createdAt: last.version.createdAt, row: last.row.low)
      }
      batch.append(item)
    }
    return nil
  }

  private func isResting(_ key: DeviceKey) -> Bool {
    if noRoom[key] != nil { return true }
    guard noSpace.contains(key) || fruitless[key, default: 0] >= 5 else { return false }
    retry(at: context.now() + context.limits.cloudPause)
    return true
  }

  private func mayFetch(_ item: BackupItem) -> Bool {
    guard let until = cloudPausedUntil, context.now() < until else { return true }
    retry(at: until)
    return false
  }

  private func want(_ new: Wanted) {
    if wanted.contains(where: { $0.item.device == new.item.device }) || preparing[new.item.device] != nil { return }
    if new.kind == .manual {
      wanted.insert(new, at: wanted.firstIndex { $0.kind == .automatic } ?? wanted.count)
    } else {
      wanted.append(new)
    }
  }

  private func job(_ item: BackupItem, _ kind: UploadKind) -> UploadJob {
    var staged = context.kept.get(item.device, item.version)
    // Kept for something else.
    if staged?[item.task == .upload ? .photo : .pairedVideo] == nil { staged = nil }
    return UploadJob(item: item, kind: kind, sha1: item.sha1 ?? Data(), videoAnswer: nil, staged: staged)
  }

  private func isStillWanted(_ job: UploadJob) async throws -> Bool {
    if try await gates.now().reason(job.kind, job.item.type) != nil { return false }
    if job.kind == .manual { return try await context.journal.isRequested(account, job.key) }
    return try await context.facts.isWork(context.session, job.key)
  }

  // Asking the server

  private struct Answers: Sendable {
    let bySha1: [Data: CheckAnswer?]
    let known: [Data: Accepted]
  }

  /// Nil when the answers are in the journal, and those the server wants in `ready`, before what is there.
  private func ask(_ jobs: [UploadJob]) async throws -> Next? {
    let context = context
    let box = Box<[UploadJob]>([])
    let outcome = try await context.sessions.run(context.session, work: { () -> Answers in
      await context.steps("check: before")
      let sha1s = jobs.flatMap { job in [job.sha1] + (job.item.isLivePhoto ? [job.pairedSha1].compactMap(\.self) : []) }
      let answers = try await context.server.check(sha1s)
      await context.steps("check: after")
      let bySha1 = Dictionary(zip(sha1s, answers)) { first, _ in first }
      var found: [(sha1: Data, id: RemoteId, isTrashed: Bool)] = []
      for job in jobs where job.item.task == .upload {
        if case let .has(id, isTrashed)?? = bySha1[job.sha1] { found.append((job.sha1, id, isTrashed)) }
      }
      let known = try await context.settler.resolve(context.session, context.server, found)
      return Answers(bySha1: bySha1, known: Dictionary(known.map { ($0.sha1, $0) }) { first, _ in first })
    }) { answers in
      var upload: [UploadJob] = []
      for var job in jobs {
        if let paired = job.pairedSha1 { job.videoAnswer = answers.bySha1[paired] ?? nil }
        // What is missing is the video, whatever is said of the photo.
        if job.item.task != .upload {
          upload.append(job)
          continue
        }
        switch answers.bySha1[job.sha1] ?? nil {
        case .wanted: upload.append(job)
        case .has:
          guard let accepted = answers.known[job.sha1] else { continue }
          try await context.journal.accept(context.account, accepted, [job.key], followups(job.item, accepted))
          context.kept.drop(job.key)
        case let .refused(message): try await Self.failed(context, job, .rejected, ServerText.lines(message))
        case nil: try await Self.failed(context, job, .failed, nil)
        }
      }
      box.value = upload
    }
    if outcome == .dropped { return .sessionOver }
    var sendable: [UploadJob] = []
    for job in box.value {
      if job.staged == nil, job.item.inCloud, !isOnServer(job.videoAnswer, job.item) {
        want(Wanted(item: job.item, kind: job.kind, network: true))
      } else {
        sendable.append(job)
      }
    }
    ready.insert(contentsOf: sendable, at: 0)
    return nil
  }

  /// A repair whose video is there needs none of its bytes.
  private func isOnServer(_ answer: CheckAnswer?, _ item: BackupItem) -> Bool {
    guard item.task != .upload, case .has = answer else { return false }
    return true
  }

  private static func failed(_ context: UploadContext, _ job: UploadJob, _ error: UploadError, _ text: String?) async throws {
    try await context.journal.failed(
      context.account, job.key, job.item.version, sha1: job.sha1, phase: .checking, error, text, now: context.now()
    ) { tries, _ in error == .rejected ? Backoff.wait(tries, from: Backoff.rejected) : Backoff.wait(tries) }
    if error == .rejected { try await context.journal.manualFailed(context.account, job.key, error, text) }
  }

  // What the user asked for

  /// Brings to the front of `ready` what the user asked for since.
  private func manual() async throws -> Next? {
    let now = context.now(), facts = try await gates.now(), handsOver = await owner.handsOver(loop)
    let handed = Set(try await context.journal.handed(account).map(\.device))
    var jobs: [UploadJob] = []
    for request in try await context.journal.manual(account) where !request.isFailed && jobs.count < context.limits.check {
      let key = request.device
      if isBusy(key, nil) || ready.contains(where: { $0.key == key && $0.kind == .manual })
        || wanted.contains(where: { $0.item.device == key && $0.kind == .manual }) { continue }
      if facts.reason(.manual, request.type) != nil || isResting(key) { continue }
      if handed.contains(key) {
        if handsOver { continue }
        // The user waits for it.
        try await context.handOver?.takeBack(account) { $0.device == key }
      }
      if let attempt = try await context.journal.attempts(account, [key]).first ?? nil, !attempt.isDue(now) {
        retry(at: attempt.nextAt)
        continue
      }
      guard let item = try await context.facts.find(key) else {
        try await context.journal.manualFailed(account, key, .gone, nil)
        continue
      }
      guard let sha1 = item.sha1 else {
        if handsOver { continue }
        if !item.inCloud || mayFetch(item) { want(Wanted(item: item, kind: .manual, network: item.inCloud)) }
        continue
      }
      if let known = try await known(sha1) {
        try await context.journal.accept(account, known, [key], followups(item, known))
        continue
      }
      if busy.values.contains(sha1) || jobs.contains(where: { $0.sha1 == sha1 }) {
        again = true
        continue
      }
      ready.removeAll { $0.key == key }
      wanted.removeAll { $0.item.device == key }
      jobs.append(job(item, .manual))
    }
    return jobs.isEmpty ? nil : try await ask(jobs)
  }

  /// What the journal or sync says the server has of these bytes.
  private func known(_ sha1: Data) async throws -> Accepted? {
    if let accepted = try await context.journal.accepted(account, [sha1]).first ?? nil { return accepted }
    guard let copy = try await context.facts.copies(context.session, [sha1]).first, let id = copy.id else { return nil }
    return Accepted(
      sha1: sha1, id: id, relation: .same, isTrashed: copy.copy == .trashed, acceptedAt: context.now(),
      syncedAt: context.sync.status.value.completedAt, absentAt: nil
    )
  }

  // Reading what has to be read first

  /// One at a time, and one more for the user's own.
  private func prepareMore() async throws {
    // What was kept for later is in the way of the only thing there is to do now.
    if busy.isEmpty, preparing.isEmpty, ready.isEmpty, !wanted.isEmpty, !wanted.contains(where: mayPrepare) {
      for key in context.kept.keys { context.kept.drop(key) }
    }
    for kind in UploadKind.allCases.reversed() where !preparing.values.contains(kind) {
      guard let i = wanted.firstIndex(where: { $0.kind == kind && mayPrepare($0) }) else { continue }
      let job = wanted.remove(at: i)
      if try await gates.now().reason(kind, job.item.type) != nil { continue }
      preparing[job.item.device] = kind
      try await context.journal.sending(account, job.item.device, job.item.version, sha1: job.item.sha1, .reading, request: "")
      context.board.show(job.item, kind, job.network ? .fetching(0) : .preparing)
      let work = Preparing(
        context: context, item: job.item, kind: kind, parts: Preparing.parts(of: job.item), network: job.network)
      reading[job.item.device] = Task { [post] in
        let end = await work.run()
        post.yield(.prepared(job, end))
        return end
      }
    }
  }

  private func mayPrepare(_ job: Wanted) -> Bool {
    if needsAlone.contains(job.item.device), !context.staging.isEmpty { return false }
    if job.kind == .automatic,
      ready.filter({ $0.staged != nil }).count + busy.keys.filter({ context.kept.keys.contains($0) }).count
      >= context.limits.fetchedAhead { return false }
    return true
  }

  private func prepared(_ job: Wanted, _ end: Preparing.End) async throws {
    let key = job.item.device
    preparing[key] = nil
    reading[key] = nil
    context.board.over(key)
    // It is no failure, or one that is written down below.
    try await context.journal.withdrawn(account, key)
    switch end {
    case let .staged(photo):
      context.kept.put(key, photo)
      noSpace.remove(key)
      try await found(job, photo)
    // Offloaded since the index saw it.
    case .inCloud: want(Wanted(item: job.item, kind: job.kind, network: true))
    // Alone it may be larger. What waits in front of it is sent first.
    case .full:
      needsAlone.insert(key)
      wanted.append(job)
    case .noSpace: try await hasNoSpace(key)
    case .noNetwork:
      cloudPausedUntil = context.now() + context.limits.cloudPause
      retry(at: context.now() + context.limits.cloudPause)
      context.board.tile(job.item.row, nil)
    case .noAccess: stopping(.blocked(.noPhotoAccess))
    case .withdrawn:
      fruitless[key, default: 0] += 1
      context.board.tile(job.item.row, nil)
      again = true
    case let .failed(error): try await failed(job, error)
    case let .broken(error):
      context.log("a photo", error)
      try await failed(job, .unreadable)
    }
  }

  private func hasNoSpace(_ key: DeviceKey) async throws {
    noSpace.insert(key)
    await owner.setNoSpace(noSpace)
    retry(at: context.now() + context.limits.cloudPause)
  }

  private func failed(_ job: Wanted, _ error: UploadError) async throws {
    failures += 1
    context.board.tile(job.item.row, .failed)
    try await context.journal.failed(
      account, job.item.device, job.item.version, sha1: job.item.sha1, phase: .failed, error, nil, now: context.now()
    ) { tries, changes in Backoff.wait(error == .changed ? changes : tries) }
    if error != .changed, error != .cloud { try await context.journal.manualFailed(account, job.item.device, error, nil) }
    if error == .changed || error == .gone { await context.device.refresh() }
  }

  /// Its bytes are known now, and here. The row must have them before a server photo can look for it.
  private func found(_ job: Wanted, _ photo: StagedPhoto) async throws {
    let key = job.item.device
    if let sha1 = photo[.photo]?.sha1 {
      guard try await context.device.storeChecksum(key, job.item.version, sha1: sha1, paired: photo[.pairedVideo]?.sha1) else {
        context.kept.drop(key)
        return try await failed(job, .changed)
      }
    }
    guard let item = try await context.facts.find(key), item.version == job.item.version, let sha1 = item.sha1,
          photo[.photo].map({ $0.sha1 == sha1 }) ?? true
    else {
      context.kept.drop(key)
      again = true
      return
    }
    // What it is wanted for stays: a repair is one whatever `find` says.
    let wanted = item.with(job.item.task)
    if wanted.task == .upload, let known = try await context.journal.accepted(account, [sha1]).first ?? nil {
      try await context.journal.accept(account, known, [key], followups(wanted, known))
      context.kept.drop(key)
      again = true
      return
    }
    do {
      if try await ask([UploadJob(item: wanted, kind: job.kind, sha1: sha1, videoAnswer: nil, staged: photo)]) != nil {
        stopping(.sessionOver)
      }
    } catch let error as AppError {
      // What is on its way goes on all the same. The plan has it now, asks again, and says what is in the way.
      context.log("the check", error)
      again = true
    }
  }
}

extension BackupItem {
  func with(_ task: BackupTask) -> BackupItem {
    BackupItem(
      row: row, device: device, task: task, name: name, sha1: sha1, pairedSha1: pairedSha1, previousSha1: previousSha1,
      version: version,
      isLivePhoto: isLivePhoto, inCloud: inCloud, type: type, isInherited: isInherited, isInBurst: isInBurst
    )
  }
}
