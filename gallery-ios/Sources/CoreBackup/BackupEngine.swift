import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// What it takes to hand files to the system. `folder` is ours alone, and not in backups.
public struct HandOverParts: Sendable {
  let uploads: any BackgroundUploads
  let folder: URL
  let freeSpace: @Sendable () -> Int64

  public init(_ uploads: any BackgroundUploads, folder: URL, freeSpace: @escaping @Sendable () -> Int64) {
    self.uploads = uploads
    self.folder = folder
    self.freeSpace = freeSpace
  }
}

/// What the engine is made of.
public struct BackupParts: Sendable {
  let sessions: any SessionPort
  let connection: ServerConnection
  let facts: any BackupFacts
  let device: any DeviceCatalog
  let originals: any Originals
  let sync: any SyncStatusPort
  let journal: Journal
  let staging: Staging
  let network: LiveValue<DeviceNetwork>
  public var limits = UploadLimits()
  /// Nil: everything is sent by the app itself.
  public var handOver: HandOverParts?
  public var clock: any Clock<Duration> = ContinuousClock()
  /// Epoch milliseconds.
  public var now: @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
  public var log: @Sendable (String, (any Error)?) -> Void = { _, _ in }
  /// Versions (`UploadVersion.id`) the upload extension's jobs are sending: left to the system until their outcome.
  public var elsewhere: @Sendable (AccountKey) -> Set<String> = { _ in [] }
  var steps: Steps = { _ in }

  public init(
    sessions: any SessionPort, connection: ServerConnection, facts: any BackupFacts, device: any DeviceCatalog,
    originals: any Originals,
    sync: any SyncStatusPort, journal: Journal, staging: Staging, network: LiveValue<DeviceNetwork>
  ) {
    self.sessions = sessions
    self.connection = connection
    self.facts = facts
    self.device = device
    self.originals = originals
    self.sync = sync
    self.journal = journal
    self.staging = staging
    self.network = network
  }
}

/// The one uploader. `run` makes it go for as long as somebody wants it to; it never waits for anything but what it sends
/// itself, and says when it would be worth asking again.
public actor BackupEngine: Backup {
  public nonisolated let status = LiveValue<BackupStatus?>(nil)
  public nonisolated let lastRun = LiveValue<RunStop?>(nil)
  public nonisolated var running: LiveValue<[RunningUpload]> { board.running }
  public nonisolated var tiles: LiveValue<[RowKey: TileUpload]> { board.tiles }

  nonisolated let parts: BackupParts
  nonisolated let gates: Gates
  nonisolated let board: UploadBoard
  nonisolated let kept = Kept()
  private nonisolated let following = AsyncLock()
  private nonisolated let settler: Settler
  nonisolated let handOver: HandOver?
  /// What runs before the system is told that all it said was heard.
  nonisolated let onHeard = Box<(@Sendable () async -> Void)?>(nil)
  /// Who holds the uploader.
  nonisolated let heldFor = LiveValue<Set<RunReason>>([])
  private var watching: [Task<Void, Never>] = []

  private struct Holder {
    let loop: Int
    let reason: RunReason
    let budget: RunBudget
    let began: Int64
    let result: Promise<RunResult>
    var uploads = 0
  }

  private struct Loop {
    let id: Int
    let session: Session
    let task: Task<Void, Never>
  }

  private var next = 0
  private var holders: [Int: Holder] = [:]
  private var loop: Loop?
  private var last: Task<Void, Never>?

  private var recovered = Set<AccountKey>()
  private var typesOf = Set<Session>()
  private var resynced: Session?
  private var device: String?
  /// What the account has left, once that mattered; as the server said last, less what was uploaded since.
  private var left: (account: AccountKey, room: Int64?)?
  private var noRoom: [DeviceKey: Int64] = [:]
  private var noSpace = Set<DeviceKey>()

  /// Sweeps what another process staged.
  public init(_ parts: BackupParts) {
    self.parts = parts
    board = UploadBoard(now: parts.now)
    gates = Gates(parts.sessions, parts.connection.link, parts.device, parts.sync, parts.journal, parts.network)
    settler = Settler(
      facts: parts.facts, device: parts.device, sync: parts.sync, journal: parts.journal, now: parts.now, steps: parts.steps,
      log: parts.log
    )
    handOver = parts.handOver.map {
      HandOver(
        $0.uploads, $0.folder, parts.journal, freeSpace: $0.freeSpace, now: parts.now, steps: parts.steps, log: parts.log)
    }
    parts.staging.sweep()
  }

  /// Follows what decides about uploads, and keeps `status` true.
  public func start() {
    guard watching.isEmpty else { return }
    let parts = parts, gates = gates
    watching = [
      Task {
        while !Task.isCancelled {
          do {
            for try await _ in parts.facts.changes() { gates.moves.update { $0 += 1 } }
          } catch {
            if !Task.isCancelled { parts.log("what the core knows", error) }
          }
          try? await parts.clock.sleep(for: .seconds(1))
        }
      },
      Task { [weak self] in
        for await _ in gates.moves.values() {
          await self?.refreshStatus()
          // At most four times a second, whatever is being written.
          if (try? await parts.clock.sleep(for: .milliseconds(250))) == nil { return }
        }
      },
      Task { [weak self, running = board.running] in for await _ in running.values() { await self?.showRunning() } },
      Task { [weak self, handOver] in
        guard let handOver else { return }
        for await event in handOver.uploads.events() {
          guard let self else { return }
          switch event {
          case let .answer(answer): await handOver.answered(answer, self)
          case let .finished(done):
            await onHeard.value?()
            done()
          }
        }
      },
    ]
  }

  /// For a test: the process is over.
  func stop() async {
    for task in watching { task.cancel() }
    watching = []
    loop?.task.cancel()
    await loop?.task.value
  }

  nonisolated var active: Session? { if case let .active(session) = parts.sessions.state.value { session } else { nil } }

  // Running

  public func run(_ reason: RunReason, _ budget: RunBudget) async throws -> RunResult {
    guard let session = active else { return RunResult(stop: .sessionOver) }
    let id = next
    next += 1
    let loop = current(session)
    let promise = Promise<RunResult>()
    holders[id] = Holder(loop: loop.id, reason: reason, budget: budget, began: parts.now(), result: promise)
    whoRuns()
    do {
      let result = try await promise.value()
      await leave(id)
      return result
    } catch {
      await leave(id)
      throw error
    }
  }

  private func leave(_ id: Int) async {
    guard let holder = holders.removeValue(forKey: id) else { return }
    whoRuns()
    // The last one that ran it: what is on its way stops.
    guard let loop, loop.id == holder.loop, !holders.values.contains(where: { $0.loop == loop.id }) else { return }
    self.loop = nil
    loop.task.cancel()
    await loop.task.value
  }

  private func current(_ session: Session) -> Loop {
    if let loop, loop.session == session { return loop }
    next += 1
    let id = next, before = loop?.task ?? last
    if let loop { loop.task.cancel() }
    let context = context(session)
    let task = Task { [weak self] in
      await before?.value
      guard let self else { return }
      let result = await UploadRun(context, self, loop: id).run()
      await over(id, result)
    }
    let new = Loop(id: id, session: session, task: task)
    loop = new
    last = task
    return new
  }

  private func over(_ id: Int, _ result: RunResult) {
    if loop?.id == id { loop = nil }
    lastRun.set(result.stop)
    for holder in holders.values where holder.loop == id { holder.result.finish(.success(result)) }
  }

  private func whoRuns() {
    heldFor.set(Set(holders.values.map(\.reason)))
    gates.moves.update { $0 += 1 }
  }

  private func context(_ session: Session) -> UploadContext {
    UploadContext(
      session: session, server: BackupServer(connection: parts.connection, session: session), sessions: parts.sessions,
      facts: parts.facts,
      device: parts.device, originals: parts.originals, sync: parts.sync, journal: parts.journal, settler: settler,
      staging: parts.staging,
      kept: kept, gates: gates, board: board, limits: parts.limits, clock: parts.clock, now: parts.now, steps: parts.steps,
      log: parts.log,
      following: following, handOver: handOver, elsewhere: parts.elsewhere
    )
  }

  // What a run asks for

  func mayUpload(_ loop: Int) -> Bool {
    let now = parts.now()
    let mine = holders.filter { $0.value.loop == loop }
    let spent = mine.filter { isSpent($0.value, now) }
    // Whoever has had enough goes; the others go on.
    if spent.count < mine.count {
      for holder in spent.values { holder.result.finish(.success(RunResult(stop: .budget, uploaded: holder.uploads))) }
    }
    return mine.isEmpty || spent.count < mine.count
  }

  private func isSpent(_ holder: Holder, _ now: Int64) -> Bool {
    if let uploads = holder.budget.uploads, holder.uploads >= uploads { return true }
    guard let time = holder.budget.time else { return false }
    // A clock that was set back ends nothing.
    return now - holder.began >= Int64(time / .milliseconds(1))
  }

  func uploaded(_ loop: Int) { for id in holders.keys where holders[id]?.loop == loop { holders[id]?.uploads += 1 } }

  func parallel() -> Int {
    holders.values.contains { $0.reason == .front || $0.reason == .continued } ? parts.limits.inFront : parts.limits.inBackground
  }

  /// Whoever has the time sends by itself.
  func handsOver(_ loop: Int) -> Bool {
    let mine = holders.values.filter { $0.loop == loop }
    return handOver != nil && !mine.isEmpty && mine.allSatisfy { $0.reason == .handOver }
  }

  /// The system has sent a file.
  func answered(_ file: HandedFile, _ answer: ServerAnswer) async {
    let parts = parts, account = file.account, journal = parts.journal
    do {
      guard let session = active, session.account == account else { return try await journal.takeBack([file.id]) }
      let outcome = try await parts.sessions.run(session, work: { answer }) { [self] answer in
        try await note(file, answer)
      }
      if outcome == .dropped { try await journal.takeBack([file.id]) }
    } catch {
      parts.log("an answer to what the system sent", error)
    }
    gates.moves.update { $0 += 1 }
  }

  /// As `Transfer` does, for what nobody waited for. The video of a Live Photo is found by the check of its photo, which goes
  /// next; one that did not arrive is sent with it.
  private func note(_ file: HandedFile, _ answer: ServerAnswer) async throws {
    let account = file.account, key = file.device, journal = parts.journal, now = parts.now()
    let item = try await parts.facts.find(key), row = item?.row
    func fail(
      _ error: UploadError, _ phase: AttemptPhase, _ text: String? = nil,
      wait: @escaping @Sendable (_ tries: Int, _ changes: Int) -> Int64
    ) async throws {
      try await journal.failed(
        account, key, file.version, sha1: file.sha1, phase: phase, error, text, now: now, wait: wait)
      if let row { board.tile(row, .failed) }
    }
    switch answer {
    case let .taken(id, isCreated):
      if file.part == .pairedVideo { break }
      let accepted = Accepted(
        sha1: file.sha1, id: id, relation: isCreated ? .same : .unknown, isTrashed: false, acceptedAt: now,
        syncedAt: parts.sync.status.value.completedAt, absentAt: nil
      )
      let followups: [Followup] =
        (file.previous.flatMap { $0 == file.sha1 ? nil : [.stack(previous: $0)] } ?? []) + [.remember(key), .albums(key)]
        + (item?.isInBurst == true ? [.burst(key)] : [])
      try await journal.accept(account, accepted, [key], followups, handed: file.id)
      kept.drop(key)
      if let row { board.uploaded(row, file.sha1) }
      if isCreated, let room = left?.room, left?.account == account { left = (account, room - file.size) }
      return
    case .unknown:
      try await fail(.failed, .checking) { tries, _ in tries <= 1 ? 0 : Backoff.wait(tries - 1) }
    case .refused(.unauthorized, _): break
    case .refused(.quota, _): gates.isQuotaFull.set(true)
    case let .refused(why, message):
      let text = ServerText.lines(message)
      if file.part == .pairedVideo {
        try await fail(.failed, .checking, text) { tries, _ in Backoff.wait(tries) }
      } else if why == .mismatch {
        try await fail(.changed, .failed) { _, changes in Backoff.wait(changes) }
      } else {
        let error: UploadError = why == .tooLarge ? .tooLarge : .rejected
        try await fail(error, .failed, text) { tries, _ in Backoff.wait(tries, from: Backoff.rejected) }
        try await journal.manualFailed(account, key, error, text)
      }
    }
    try await journal.takeBack([file.id])
  }

  func deviceId() async throws -> String {
    if let device { return device }
    let id = try await parts.journal.deviceId()
    device = id
    return id
  }

  func prepare(_ session: Session, _ context: UploadContext) async throws {
    let account = session.account
    // What a full disk stopped before may be possible again, and this finds out.
    _ = try await parts.journal.deviceId()
    if recovered.insert(account).inserted {
      do {
        try await parts.journal.recover(account, now: parts.now())
        try await parts.journal.prune(account, before: parts.now() - 30 * Backoff.longest)
      } catch {
        recovered.remove(account)
        throw error
      }
    }
    noRoom = [:]
    noSpace = []
    // What was asked for before the app was started last.
    for request in try await parts.journal.manual(account) {
      guard let row = try await parts.facts.find(request.device)?.row, board.tiles.value[row] == nil else { continue }
      board.tile(row, request.isFailed ? .failed : .queued)
    }
    if left?.account != account {
      left = nil
      gates.isQuotaFull.set(false)
    }
    if gates.isQuotaFull.value || left?.room != nil {
      do {
        let room = try await context.server.room()
        left = (account, room)
        gates.isQuotaFull.set(room.map { $0 <= 0 } ?? false)
      } catch let error as AppError {
        parts.log("the account's room", error)
      }
    }
    await refreshTypes(session, context)
  }

  /// Until it was read once in this session, what was known before counts.
  private func refreshTypes(_ session: Session, _ context: UploadContext) async {
    if typesOf.contains(session) { return }
    do {
      let facts = parts.facts
      let outcome = try await parts.sessions.run(session, work: { try await context.server.mediaTypes() }) { types in
        try await facts.acceptTypes(session.account, types)
      }
      if outcome == .committed { typesOf.insert(session) }
    } catch {
      parts.log("file types", error)
    }
  }

  func room(of account: AccountKey) -> Int64? { left?.account == account ? left?.room : nil }

  func setRoom(_ room: Int64?, of account: AccountKey) { left = (account, room) }
  func setNoRoom(_ keys: [DeviceKey: Int64]) { noRoom = keys }
  func setNoSpace(_ keys: Set<DeviceKey>) { noSpace = keys }

  func mayResync(_ session: Session) -> Bool {
    if resynced == session { return false }
    resynced = session
    return true
  }

  // What the user chooses and asks for

  public func settings(_ account: AccountKey) async throws -> BackupSettings { try await parts.journal.settings(account) }

  public func choose(_ account: AccountKey, _ settings: BackupSettings) async throws {
    try await parts.journal.choose(account, settings, now: parts.now())
    try await handOver?.apply(account, settings)
  }

  public func upload(_ photos: [AssetRef]) async throws -> [ManualUpload] {
    guard let account = active?.account else { return [] }
    var found: [BackupItem] = []
    for key in photos.compactMap(\.device) { if let item = try await parts.facts.find(key) { found.append(item) } }
    let requests = try await parts.journal.request(account, found.map { ($0.device, $0.name, $0.type) })
    for item in found where board.tiles.value[item.row] == nil || board.tiles.value[item.row] == .failed {
      board.tile(item.row, .queued)
    }
    return requests.map(\.upload)
  }

  public func manualUploads() async throws -> [ManualUpload] {
    guard let account = active?.account else { return [] }
    return try await parts.journal.manual(account).map(\.upload)
  }

  public func cancel(_ uploads: [Int64]) async throws {
    guard let account = active?.account else { return }
    let cancelled = try await parts.journal.cancelManual(account, uploads)
    try await handOver?.takeBack(account) { $0.kind == .manual && cancelled.contains($0.device) }
    for key in cancelled {
      if let row = try await parts.facts.find(key)?.row, board.tiles.value[row] == .queued { board.tile(row, nil) }
    }
  }

  public func retryFailed() async throws {
    guard let account = active?.account else { return }
    try await parts.journal.retryFailed(account)
    for (row, state) in board.tiles.value where state == .failed { board.tile(row, nil) }
    try await parts.device.retryFailed()
  }

  /// The server's trash restore. A duplicate that was kept instead is in the journal, which is told at once; the photo's own
  /// copy comes back with the sync that follows.
  public func restore(_ assets: [RemoteId]) async throws {
    guard let session = active, !assets.isEmpty else { return }
    let server = BackupServer(connection: parts.connection, session: session)
    try await server.restore(assets)
    let restored = Set(assets)
    for entry in try await parts.journal.accepted(session.account) where entry.isTrashed && restored.contains(entry.id) {
      try await parts.journal.resolve(session.account, entry.sha1, entry.relation, isTrashed: false)
    }
    _ = await parts.sync.sync()
    await refreshStatus()
  }

  public func keepOff(_ photos: [DeviceKey]) async throws {
    guard let account = active?.account, !photos.isEmpty else { return }
    try await parts.journal.keepOff(account, photos, now: parts.now())
    gates.moves.update { $0 += 1 }
    await refreshStatus()
  }

  public func allowAgain(_ photos: [DeviceKey]) async throws {
    guard let account = active?.account, !photos.isEmpty else { return }
    try await parts.journal.allowAgain(account, photos)
    // "Upload again" of one the server deleted for good answers the offer to delete it here: it would otherwise wait for that
    // answer again. It goes as a requested upload, which nothing holds back.
    if let session = active {
      let held = try await heldForAnswer(session, parts.facts, parts.journal).intersection(photos)
      if !held.isEmpty { _ = try await upload(held.compactMap { AssetRef(row: RowKey(low: 0), device: $0) }) }
    }
    gates.moves.update { $0 += 1 }
    await refreshStatus()
  }

  public func withoutMotion(_ photos: [DeviceKey]) async throws {
    guard let account = active?.account, !photos.isEmpty else { return }
    var versions: [(key: DeviceKey, version: DeviceVersion)] = []
    for key in photos { if let item = try await parts.facts.find(key) { versions.append((key, item.version)) } }
    try await parts.journal.withoutMotion(account, versions, now: parts.now())
    gates.moves.update { $0 += 1 }
    await refreshStatus()
  }

  public func retry(_ photos: [DeviceKey]) async throws {
    guard let account = active?.account, !photos.isEmpty else { return }
    try await parts.journal.retry(account, photos)
    for key in photos {
      if let row = try await parts.facts.find(key)?.row, board.tiles.value[row] == .failed { board.tile(row, nil) }
    }
    gates.moves.update { $0 += 1 }
    await refreshStatus()
  }

  public func deletedOnServer() async throws -> [DeletedOnServer] {
    guard let session = active else { return [] }
    return try await offeredDeletedOnServer(session, parts.facts, parts.journal)
  }

  public func checksums(of assets: [RemoteId]) async throws -> Set<Data> {
    guard let session = active, !assets.isEmpty else { return [] }
    return Set(try await parts.facts.assets(session, assets).compactMap { $0?.sha1 })
  }

  public func verify(progress: @escaping @Sendable (Int) -> Void) async -> VerifyOutcome {
    guard let session = active else { return .notPossible(.signedOut) }
    return await Verifier(
      session: session, server: BackupServer(connection: parts.connection, session: session), facts: parts.facts,
      sync: parts.sync, gates: gates,
      journal: parts.journal, now: parts.now, log: parts.log
    ).verify(progress)
  }

  /// The checksum goes to the row before the server's row can come, and only then is the outcome in the journal: if the process
  /// ends in between, the outcome is still there and is absorbed again.
  public func absorb(_ outcomes: [UploadOutcome]) async throws {
    for outcome in outcomes {
      var isCurrent = false
      if outcome.isRead {
        isCurrent = try await parts.device.storeChecksum(outcome.device, outcome.version, sha1: outcome.sha1, paired: nil)
      }
      // What the server has is looked up like everything else that was not seen to arrive.
      let accepted = Accepted(
        sha1: outcome.sha1, id: outcome.remote, relation: .unknown, isTrashed: false, acceptedAt: outcome.finishedAt,
        syncedAt: parts.sync.status.value.completedAt, absentAt: nil
      )
      // One no scan has seen yet may be of a burst: that is looked up when it is done.
      let isInBurst = try await parts.facts.find(outcome.device)?.isInBurst ?? true
      try await parts.journal.accept(
        outcome.account, accepted, isCurrent ? [outcome.device] : [],
        (isCurrent ? [.remember(outcome.device)] : []) + [.albums(outcome.device)] + (isInBurst ? [.burst(outcome.device)] : [])
      )
    }
  }

  // What shows

  private func showRunning() {
    let running = board.running.value
    status.update { $0?.running = running }
  }

  func refreshStatus() async {
    do {
      let now = try await backupStatus()
      status.set(now)
    } catch {
      if !Task.isCancelled { parts.log("the status", error) }
    }
  }

  func backupStatus() async throws -> BackupStatus {
    let gate = try await gates.now()
    let photos = gate.reason(.automatic, .image), videos = gate.reason(.automatic, .video)
    let reason = videos == nil ? nil : photos
    var totals: BackupTotals?
    var newestLeft: Int64?
    var newestLeftWaits = false
    var hasSelection = false
    if let session = active {
      totals = try await Self.totals(session, parts.facts, parts.journal, parts.now())
      if let totals, totals.waiting > totals.failing.values.reduce(0, +) {
        // Videos may wait for Wi-Fi while photos go. Where nothing goes, the first to go again is the newest of all.
        let waits = reason == nil ? [DeviceAssetType.image, .video].filter { gate.reason(.automatic, $0) != nil } : []
        // On a full server there is no room for any of them, and that is said once for all.
        let isFull = reason == .quotaFull
        // A run sends all it has asked the server about before it looks at what is new since: a photo newer than all it has begun
        // with is not where it is yet.
        if let begun = board.newestBegun {
          newestLeft = try await self.newestLeft(session, without: Set(waits), isFull: isFull, from: BackupCursor(createdAt: begun, row: .max))
        }
        if newestLeft == nil { newestLeft = try await self.newestLeft(session, without: Set(waits), isFull: isFull, from: nil) }
        // Only what waits is left.
        if newestLeft == nil, !waits.isEmpty {
          newestLeft = try await self.newestLeft(session, without: [], isFull: isFull, from: nil)
          newestLeftWaits = newestLeft != nil
        }
      }
      hasSelection = try await parts.facts.hasSelection(session.account)
    }
    let synced = parts.sync.status.value, running = board.running.value, onlyPicked = gate.access == .limited
    return BackupStatus(
      sentence: backupSentence(
        reason: reason, photos: photos, videos: videos, totals: totals, isUploading: !running.isEmpty, onlyPicked: onlyPicked,
        hasSelection: hasSelection
      ),
      reason: reason, photos: photos, videos: videos, totals: totals, onlyPicked: onlyPicked, running: running,
      checkedAt: synced.completedAt,
      held: synced.held, newestLeft: newestLeft, newestLeftWaits: newestLeftWaits
    )
  }

  /// See `BackupStatus.newestLeft`. What is left out is what `UploadRun.take` leaves out, except for what the system or the
  /// upload extension has: that is not on the server yet.
  private func newestLeft(
    _ session: Session, without types: Set<DeviceAssetType>, isFull: Bool, from start: BackupCursor?
  ) async throws -> Int64? {
    let account = session.account, journal = parts.journal, now = parts.now()
    let keptOff = Set(try await journal.keptOff(account)), held = try await heldForAnswer(session, parts.facts, journal)
    let withoutMotion = try await journal.withoutMotion(account)
    var after = start
    // Nearly always the first page has one.
    var limit = parts.limits.top
    repeat {
      guard case let .page(items, next) = try await parts.facts.left(session, after: after, limit: limit) else { return nil }
      let accepted = try await journal.accepted(account, items.map { $0.sha1 ?? Data() })
      let attempts = try await journal.attempts(account, items.map(\.device))
      for (i, item) in items.enumerated() {
        if types.contains(item.type) || !isFull && noRoom[item.device] != nil || noSpace.contains(item.device) { continue }
        if item.task == .upload {
          if accepted[i] != nil || keptOff.contains(item.device) || held.contains(item.device) { continue }
        } else if withoutMotion[item.device] == item.version {
          continue
        }
        if let attempt = attempts[i], let error = attempt.error, attempt.version == item.version || error == .changed {
          // One whose video cannot be read waits for the user also once it is due.
          if error == .noMotion ? attempt.failedAt > 0 : !attempt.isDue(now) { continue }
        }
        return item.version.createdAt
      }
      after = next
      limit = 500
    } while after != nil
    return nil
  }

  private static func totals(_ session: Session, _ facts: any BackupFacts, _ journal: Journal, _ now: Int64) async throws
    -> BackupTotals?
  {
    let accepted = try await journal.accepted(session.account)
    let known = Set(accepted.map(\.sha1))
    let keptOff = try await journal.keptOff(session.account), isKeptOff = Set(keptOff)
    let offered = try await offeredDeletedOnServer(session, facts, journal)
    let held = Set(offered.filter { !$0.isInTrash }.map(\.device))
    let tried = try await journal.attempts(session.account).filter {
      !($0.sha1.map(known.contains) ?? false) && !isKeptOff.contains($0.device) && !held.contains($0.device)
    }
    let attempts = tried.filter { $0.error != nil && $0.error != .noMotion && !$0.isDue(now) }
    // Their video could not be read: they wait for the user also once they are due again, until somebody asks for a try now.
    let noMotion = tried.filter { $0.error == .noMotion && $0.failedAt > 0 }
    let handed = try await journal.handed(session.account)
    guard
      let (counts, bySha1, byKey) = try await facts.counts(
        session, sha1s: accepted.map(\.sha1), keys: attempts.map(\.device) + handed.map(\.device))
    else { return nil }
    var totals = BackupTotals()
    totals.total = counts.total
    totals.backedUp = counts.backedUp
    totals.inherited = counts.inherited
    totals.inServerTrash = counts.inServerTrash
    // Their video is sent and attached by itself, as any upload.
    totals.lacksVideo = counts.needsVideo
    // Never below zero (immich-26215): both come from one moment of the core.
    totals.waiting = counts.waiting + counts.needsVideo
    totals.inCloud = counts.inCloud
    totals.hashing = counts.hashing
    totals.unreadable = counts.unreadable
    totals.notSupported = counts.unsupported
    for (accepted, waiting) in zip(accepted, bySha1) {
      totals.waiting -= waiting.all
      totals.inCloud -= waiting.inCloud
      switch accepted.fact {
      case .accepted: totals.confirming += waiting.all
      case .keptDuplicate: totals.keptAsDuplicate += waiting.all
      case .trashedDuplicate: totals.inServerTrash += waiting.all
      case .none: break
      }
    }
    let sent = Set(handed.map(\.device))
    for (attempt, waits) in zip(attempts, byKey) where waits && !sent.contains(attempt.device) {
      if let error = attempt.error { totals.failing[error, default: 0] += 1 }
    }
    totals.handed = byKey.dropFirst(attempts.count).count { $0 }
    // What the user keeps off the server leaves the trash and what waits.
    let bySha1Fact = Dictionary(accepted.map { ($0.sha1, $0.fact) }) { first, _ in first }
    for photo in try await facts.selected(session, keys: keptOff).compactMap(\.self) {
      let facts = PhotoFacts(
        copy: photo.copy, lacksVideo: photo.lacksVideo, journal: photo.item.sha1.flatMap { bySha1Fact[$0] } ?? .none,
        isSupported: photo.isSupported, hash: photo.hash, isKeptOff: true
      )
      guard facts.standing == .keptOff else { continue }
      totals.keptOff += 1
      if photo.copy == .trashed || facts.journal == .trashedDuplicate {
        totals.inServerTrash = max(0, totals.inServerTrash - 1)
        continue
      }
      totals.waiting = max(0, totals.waiting - 1)
      if photo.item.inCloud {
        totals.inCloud = max(0, totals.inCloud - 1)
      } else if photo.hash == .pending {
        totals.hashing = max(0, totals.hashing - 1)
      }
    }
    // What waits for the user's answer about the server's deletion is not uploaded meanwhile: it leaves what waits too.
    for photo in try await facts.selected(session, keys: Array(held)).compactMap(\.self) {
      let facts = PhotoFacts(
        copy: photo.copy, lacksVideo: photo.lacksVideo, journal: photo.item.sha1.flatMap { bySha1Fact[$0] } ?? .none,
        isSupported: photo.isSupported, hash: photo.hash
      )
      guard facts.standing == .waiting else { continue }
      totals.heldForAnswer += 1
      totals.waiting = max(0, totals.waiting - 1)
      if photo.item.inCloud { totals.inCloud = max(0, totals.inCloud - 1) }
    }
    // What waits for the user's choice about a video that cannot be read leaves what waits for uploads.
    for (attempt, photo) in zip(noMotion, try await facts.selected(session, keys: noMotion.map(\.device))) {
      guard let photo, photo.item.version == attempt.version else { continue }
      let facts = PhotoFacts(
        copy: photo.copy, lacksVideo: photo.lacksVideo, journal: photo.item.sha1.flatMap { bySha1Fact[$0] } ?? .none,
        isSupported: photo.isSupported, hash: photo.hash, motion: .unreadable
      )
      guard facts.standing == .noMotion else { continue }
      totals.noMotion += 1
      totals.waiting = max(0, totals.waiting - 1)
      if photo.lacksVideo {
        totals.lacksVideo = max(0, totals.lacksVideo - 1)
      } else if photo.item.inCloud {
        totals.inCloud = max(0, totals.inCloud - 1)
      }
    }
    // The server has the photo and the user chose that it is enough.
    let left = try await journal.withoutMotion(session.account), keys = Array(left.keys)
    for (key, photo) in zip(keys, try await facts.selected(session, keys: keys)) {
      guard let photo, photo.lacksVideo, photo.item.version == left[key] else { continue }
      totals.backedUp += 1
      totals.waiting = max(0, totals.waiting - 1)
      totals.lacksVideo = max(0, totals.lacksVideo - 1)
    }
    totals.deletedOnServer = offered.count
    return totals
  }

  public func notBackedUp(after: BackupCursor?, limit: Int) async throws -> StandingPage {
    guard let session = active else { return StandingPage(photos: [], next: nil) }
    let photos = try await parts.facts.selected(session, after: after, limit: limit)
    let accepted = try await parts.journal.accepted(session.account, photos.map { $0.item.sha1 ?? Data() })
    let attempts = try await parts.journal.attempts(session.account, photos.map(\.item.device))
    let keptOff = Set(try await parts.journal.keptOff(session.account))
    let withoutMotion = try await parts.journal.withoutMotion(session.account)
    let held = try await heldForAnswer(session, parts.facts, parts.journal)
    let trashed = photos.filter { $0.copy == .trashed }
    let copies = trashed.isEmpty ? [] : try await parts.facts.copies(session, trashed.map { $0.item.sha1 ?? Data() })
    let trashedIds = Dictionary(zip(trashed.map(\.item.device), copies.map(\.id))) { first, _ in first }
    let now = parts.now()
    var out: [StandingPhoto] = []
    for (i, photo) in photos.enumerated() {
      let item = photo.item
      let unread = attempts[i].map { $0.version == item.version && $0.error == .noMotion && $0.failedAt > 0 } ?? false
      let facts = PhotoFacts(
        copy: photo.copy, lacksVideo: photo.lacksVideo, journal: accepted[i]?.fact ?? .none, isSupported: photo.isSupported,
        hash: photo.hash, isKeptOff: keptOff.contains(item.device),
        motion: withoutMotion[item.device] == item.version ? .left : unread ? .unreadable : .none
      )
      if facts.standing == .backedUp { continue }
      // Shown on the card of what the server deleted, and in no group.
      if facts.standing == .waiting, held.contains(item.device) { continue }
      let attempt = attempts[i].flatMap { $0.version == item.version && !$0.isDue(now) ? $0 : nil }
      var inTrash: TrashedAsset?
      if facts.standing == .inServerTrash {
        if photo.copy == .trashed {
          inTrash = (trashedIds[item.device] ?? nil).map { .own($0) }
        } else if let accepted = accepted[i] {
          inTrash = .keptInstead(accepted.id)
        }
      }
      out.append(StandingPhoto(
          device: item.device, row: item.row, name: item.name, createdAt: item.version.createdAt, sha1: item.sha1,
          standing: facts.standing,
        reason: facts.standing == .waiting
          ? photoReason(photo, attempt, hasNoRoom: noRoom[item.device] != nil, hasNoSpace: noSpace.contains(item.device)) : nil,
        trashed: inTrash,
        photoIsOnServer: facts.standing == .noMotion && photo.copy != .none
      ))
    }
    let albums = try await parts.facts.albums(session.account, of: out.map(\.device))
    for i in out.indices { out[i].albums = albums[i] }
    let last = photos.count == limit ? photos.last?.item : nil
    return StandingPage(photos: out, next: last.map { BackupCursor(createdAt: $0.version.createdAt, row: $0.row.low) })
  }

  /// What there is to do, as far as it can be told without asking anybody. Equal as long as nothing about it changed.
  func outlook(_ session: Session) async throws -> [String] {
    var out: [String] = []
    for part in BackupPart.allCases {
      guard case let .page(items, _) = try await parts.facts.work(session, part, after: nil, limit: parts.limits.top) else {
        return ["checking"]
      }
      out += items.map { "\($0.row.low) \($0.sha1?.hex ?? "-")" }
    }
    if let counts = try await parts.facts.counts(session, sha1s: [], keys: []) { out.append("\(counts.counts)") }
    return out + (try await parts.journal.manual(session.account).filter { !$0.isFailed }.map { "manual \($0.id)" })
  }
}
