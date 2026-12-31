import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Clears what belongs to an account when its session ends. Device rows, hashes and choices stay.
public func clearSyncedData(_ db: CoreDatabase, _ cache: any ServerCache) -> SessionEndHook {
  SessionEndHook { account, reason in
    if reason.clears.contains(.remoteTables) { try await db.write { try $0.wipeRemote() } }
    if reason.clears.contains(.caches) { try await cache.clear(account) }
  }
}

/// When a sync starts, and how soon again.
public struct SyncTimings: Sendable {
  /// After an event: until none has come for this long, at most for `eventsLongest`.
  public var eventsQuiet = Duration.seconds(1)
  public var eventsLongest = Duration.seconds(5)
  public var uploadsQuiet = Duration.seconds(5)
  public var uploadsLongest = Duration.seconds(10)
  public var firstRetry = Duration.seconds(30)
  public var longestRetry = Duration.seconds(600)
  public var firstReconnect = Duration.seconds(1)
  public var longestReconnect = Duration.seconds(30)

  public init() {}
}

/// When to sync, and what else keeps the database like the server while the app is in front: one sync at a time, started by
/// coming to the front, by the server coming back, by its events, or asked for.
public final class SyncCoordinator: SyncStatusPort {
  private struct Syncing {
    let id: Int
    let session: Session
    let task: Task<Bool, Never>
  }

  private struct State {
    var next = 0
    var current: Syncing?
    /// Something changed while `current` was running.
    var again = false
    var tasks: [Task<Void, Never>] = []
  }

  /// What decides whether to sync and to listen.
  private struct Conditions: Equatable {
    let session: Session?
    let isInFront: Bool
    let isReachable: Bool
  }

  public let status = LiveValue(SyncStatus())
  public let preferences = LiveValue<UserPreferences?>(nil)
  public let release = LiveValue<ServerRelease?>(nil)
  private let edits = Broadcast<RemoteId>()

  private let sessions: any SessionPort
  private let connection: ServerConnection
  private let db: CoreDatabase
  private let cache: any ServerCache
  private let foreground: LiveValue<Bool>
  private let zone: LiveValue<TimeZone>
  private let log: any AppLog
  private let timings: SyncTimings
  /// The server's config or features may have changed.
  private let onServerChanged: @Sendable () async -> Void
  /// Runs before every sync: what the extensions uploaded goes into the backup journal first.
  private let beforeSync: @Sendable (Session) async -> Void
  private let engine: SyncEngine
  private let events: ServerEvents
  private let state = Mutex(State())
  /// Whose `status`, `preferences` and `release` are. Never taken inside `state`.
  private let described = Mutex<Session?>(nil)
  private let requests = Mutex<Batcher<Void>?>(nil)

  public init(
    _ sessions: any SessionPort, _ connection: ServerConnection, _ db: CoreDatabase, _ cache: any ServerCache,
    foreground: LiveValue<Bool>, zone: LiveValue<TimeZone>, log: any AppLog, timings: SyncTimings = SyncTimings(),
    now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
    onServerChanged: @escaping @Sendable () async -> Void = {}, beforeSync: @escaping @Sendable (Session) async -> Void = { _ in }
  ) {
    self.beforeSync = beforeSync
    self.sessions = sessions
    self.connection = connection
    self.db = db
    self.cache = cache
    self.foreground = foreground
    self.zone = zone
    self.log = log
    self.timings = timings
    self.onServerChanged = onServerChanged
    engine = SyncEngine(db, now: now, zone: { zone.value }, onProgress: { [status] _, lines in status.update { $0.received += lines } }) {
      log.write($0, "sync", $1, nil)
    }
    events = ServerEvents(connection)
    requests.withLock {
      $0 = Batcher(quiet: timings.eventsQuiet, longest: timings.eventsLongest) { [weak self] _ in self?.syncOnceMore() }
    }
    let (changes, changed) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let (logins, loggedIn) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    sessions.state.observe {
      changed.yield()
      loggedIn.yield()
    }
    foreground.observe { changed.yield() }
    connection.link.observe { changed.yield() }
    changed.yield()
    loggedIn.yield()
    let tasks = [
      Task { [self] in await follow(changes) },
      Task { [self] in await describe(logins) },
      Task { [self] in await followZone() },
    ]
    state.withLock { $0.tasks = tasks }
  }

  /// For a test: the process is over.
  func stop() async {
    let tasks = state.withLock { $0.tasks }
    tasks.forEach { $0.cancel() }
    for task in tasks { await task.value }
    await requests.withLock { $0 }?.stop()
    await stopRunning()
  }

  private var active: Session? { if case let .active(session) = sessions.state.value { session } else { nil } }

  // MARK: The port

  public func edited() -> AsyncStream<RemoteId> { edits.values() }

  public func sync() async -> Bool { await start()?.valueUnlessCancelled ?? false }

  public func request() { requests.withLock { $0 }?.add(()) }

  public func resync() async -> Bool {
    guard let session = active else { return false }
    await stopRunning()
    do {
      guard try await sessions.run(session, work: { [engine] in try await engine.forget(session) }, commit: { _ in }) == .committed else {
        return false
      }
    } catch {
      log.error("sync", "nothing could be forgotten", error)
      return false
    }
    return await sync()
  }

  // MARK: One sync at a time

  /// The running sync, or a new one. Nil while nobody is signed in.
  private func start() -> Task<Bool, Never>? {
    state.withLock { state in
      // In the lock, or the session that came meanwhile could be replaced by the one before.
      guard let session = active else { return nil }
      if let current = state.current, current.session == session { return current.task }
      state.next += 1
      let id = state.next
      let task = Task { [self] in await runUntilQuiet(session, id) }
      state.current = Syncing(id: id, session: session, task: task)
      state.again = false
      return task
    }
  }

  private func syncOnceMore() {
    let session = active
    let isRunning = state.withLock { state in
      guard let current = state.current, current.session == session else { return false }
      state.again = true
      return true
    }
    if !isRunning { _ = start() }
  }

  /// Returns when it has ended.
  private func stopRunning() async {
    let task = state.withLock { state in
      defer { state.current = nil }
      state.again = false
      return state.current?.task
    }
    task?.cancel()
    _ = await task?.value
  }

  private func runUntilQuiet(_ session: Session, _ id: Int) async -> Bool {
    while true {
      let isComplete = await run(session, id)
      let isOver = state.withLock { state in
        guard state.current?.id == id else { return true }
        let more = state.again && isComplete
        state.again = false
        if !more { state.current = nil }
        return !more
      }
      if isOver { return isComplete }
    }
  }

  private func run(_ session: Session, _ id: Int) async -> Bool {
    guard begin(session) else { return false }
    let started = ContinuousClock.now
    let result = Box<SyncResult?>(nil)
    var error: AppError?
    do {
      try await sessions.run(session, work: { [self] in try await sync(session) }, commit: { result.value = $0 })
      let text = result.value.map { "\($0)" } ?? "dropped"
      log.info("sync", "\(text) after \(ContinuousClock.now - started), \(status.value.received) lines")
      if result.value == .incomplete { error = .unreachable }
    } catch is CancellationError {
      // Nothing failed. Said all the same: a sync that stops and starts again is otherwise known only by its last run.
      log.info("sync", "stopped after \(ContinuousClock.now - started), \(status.value.received) lines")
    } catch let cause {
      error = Self.error(cause)
      log.warning("sync", "not finished", cause)
    }
    update(session) {
      // One that was cancelled says nothing about the one that came after it.
      if let current = state.withLock({ $0.current }), current.id != id { return }
      $0.isRunning = false
      $0.error = error
    }
    if case .complete = result.value { return true }
    return false
  }

  private func sync(_ session: Session) async throws -> SyncResult {
    await beforeSync(session)
    let server = SyncServer(connection, session) { [log] in log.write($0, "sync", $1, nil) }
    let version = try await server.version()
    guard let facts = SyncServerFacts.of(version: version, features: try await features(session, server, version)) else {
      throw AppError.unreachable
    }
    return try await engine.sync(session, server, facts)
  }

  /// What was declared last, when it cannot be read now, or when the same version says nothing of it any more: without it a
  /// reset would drop what the server still has.
  private func features(_ session: Session, _ server: SyncServer, _ version: JSONObject) async throws -> JSONObject? {
    let names = ["major", "minor", "patch", "prerelease"]
    let running = names.map { version.int($0).map(String.init) ?? "" }.joined(separator: ".")
    var said: JSONObject?
    do {
      said = try await server.features()
    } catch let error as AppError {
      try Task.checkCancellation()
      log.warning("sync", "no features", error)
    }
    let declared = said?.list(Self.types)?.compactMap { $0 as? String } ?? []
    if declared.isEmpty {
      let kept = try await cache.read(session.account, Self.features).flatMap { JSONObject(parsing: $0) }
      if said == nil || (kept?.text("version") == running && kept?.list(Self.types) != nil) { return kept }
    }
    let text = try JSONEncoder().encode(Declared(
      version: running, syncRequestTypes: declared.isEmpty ? nil : declared, peopleStatistics: said?["peopleStatistics"].map { _ in true }))
    try await cache.write(session.account, Self.features, String(decoding: text, as: UTF8.self))
    return said
  }

  private struct Declared: Codable {
    let version: String
    let syncRequestTypes: [String]?
    /// Said or not, which tells a Gallery that declares nothing from Immich (`ServerKind`).
    let peopleStatistics: Bool?
  }

  private static let features = "sync.features"
  private static let types = "syncRequestTypes"

  private static func error(_ error: any Error) -> AppError {
    switch error {
    case let error as AppError: error
    case let error as ServerUnavailable: error.error
    case is BrokenStream: .unreachable
    default: .bug(error)
    }
  }

  // MARK: Status

  /// Nothing of one session's shows in the next; whoever notices first that there is another begins its status.
  private func statusBelongs(to session: Session?) {
    described.withLock { described in
      guard session == active, described != session else { return }
      described = session
      status.set(SyncStatus())
      preferences.set(nil)
      release.set(nil)
    }
  }

  private func begin(_ session: Session) -> Bool {
    statusBelongs(to: session)
    return update(session) {
      $0.isRunning = true
      $0.received = 0
      $0.error = nil
    }
  }

  /// False once the session is over.
  @discardableResult
  private func update(_ session: Session, _ change: (inout SyncStatus) -> Void) -> Bool {
    described.withLock { described in
      guard described == session, active == session else { return false }
      status.update(change)
      return true
    }
  }

  /// What the database says about the session's data.
  private func describe(_ logins: AsyncStream<Void>) async {
    var seen: Session??
    var watching: [Task<Void, Never>] = []
    for await _ in logins {
      let session = active
      if seen == .some(session) { continue }
      seen = .some(session)
      watching.forEach { $0.cancel() }
      for task in watching { await task.value }
      statusBelongs(to: session)
      watching = session.map { session in
        [Task { [self] in await watchCompletion(session) }, Task { [self] in await watchPreferences(session) }]
      } ?? []
    }
    watching.forEach { $0.cancel() }
    for task in watching { await task.value }
  }

  private func watchCompletion(_ session: Session) async {
    do {
      let statements = [completedAtStatement, heldStatement]
      for try await (at, held) in db.observe(statements, { (try $0.completedAt(session), try $0.heldTypes()) }) {
        update(session) {
          $0.completedAt = at
          $0.held = Set(held.keys)
          $0.holdsBackup = held.values.contains(true)
        }
      }
    } catch is CancellationError {
    } catch {
      log.error("sync", "the status cannot be read", error)
    }
  }

  private func watchPreferences(_ session: Session) async {
    do {
      let user = session.account.userId
      for try await text in db.observe([preferencesStatement], { try $0.preferences(of: user) }) {
        described.withLock { if $0 == session { preferences.set(text.map(readPreferences)) } }
      }
    } catch is CancellationError {
    } catch {
      log.error("sync", "preferences cannot be read", error)
    }
  }

  private func followZone() async {
    for await zone in zone.values() {
      do {
        try await db.write { try $0.refreshDays(zone: zone) }
      } catch is CancellationError {
      } catch {
        log.error("sync", "days cannot be moved to another zone", error)
      }
    }
  }

  // MARK: By itself

  private var conditions: Conditions {
    let link = connection.link.value
    return Conditions(
      session: active, isInFront: foreground.value, isReachable: link.map { $0.state == .reachable && $0.isAvailable } ?? false
    )
  }

  private func follow(_ changes: AsyncStream<Void>) async {
    var seen: Conditions?
    var inFront = false
    var working: [Task<Void, Never>] = []
    for await _ in changes {
      let now = conditions
      if now == seen { continue }
      seen = now
      working.forEach { $0.cancel() }
      for task in working { await task.value }
      working = []
      // What was under way when the app was frozen may hang on a connection that no longer exists.
      if now.isInFront, !inFront { await stopRunning() }
      inFront = now.isInFront
      if let session = now.session, now.isInFront, now.isReachable {
        working = [Task { [self] in await keepTrying() }, Task { [self] in await listen(session) }]
      }
    }
    working.forEach { $0.cancel() }
    for task in working { await task.value }
  }

  private func keepTrying() async {
    var pause = timings.firstRetry
    while !Task.isCancelled {
      if await sync() {
        pause = timings.firstRetry
        // Of the syncs that events ask for: after one that fails nothing else asks.
        _ = await status.first { !$0.isRunning && $0.error != nil }
      }
      try? await Task.sleep(for: pause)
      pause = min(pause * 2, timings.longestRetry)
    }
  }

  // MARK: The server's events

  private func listen(_ session: Session) async {
    var pause = timings.firstReconnect
    while !Task.isCancelled {
      let uploads = Batcher<Heard>(
        quiet: timings.uploadsQuiet, longest: timings.uploadsLongest, onDropped: { [weak self] in self?.request() }
      ) { [self] batch in
        // The first came first: a sync since then may have stored newer facts of any of them.
        _ = await store(session, read(uploads: batch.map(\.event)), read: batch.map(\.read).min() ?? eventsRead)
      }
      let began = ContinuousClock.now
      await events.listen(session) { [self] event in await handle(session, event, uploads) }
      await uploads.stop()
      // One that opens and ends at once is no connection.
      if ContinuousClock.now - began >= timings.longestReconnect { pause = timings.firstReconnect }
      try? await Task.sleep(for: pause)
      pause = min(pause * 2, timings.longestReconnect)
    }
  }

  /// An event and `eventsRead` as it came.
  private struct Heard: Sendable {
    let event: ServerEvent
    let read: Int
  }

  private func handle(_ session: Session, _ event: ServerEvent, _ uploads: Batcher<Heard>) async {
    let read = eventsRead
    switch event.name {
    // Whatever happened while nobody listened.
    case ServerEvents.connected:
      request()
      serverChanged()
    case Self.uploadReadyV1, Self.uploadReadyV2: uploads.add(Heard(event: event, read: read))
    case Self.editReadyV1, Self.editReadyV2: await edit(session, event, read: read)
    case "on_config_update": serverChanged()
    case "on_new_release":
      guard let news = event.data.flatMap(readRelease) else { return }
      described.withLock { if $0 == session { release.set(news) } }
    case ServerEvents.unread: request()
    case let name where Self.changes.contains(name): request()
    default: break
    }
  }

  /// Not in the way of the next event.
  private func serverChanged() { Task { [onServerChanged] in await onServerChanged() } }

  /// A new upload is here before the next sync, which would bring it too.
  private func read(uploads batch: [ServerEvent]) -> [Change] {
    var assets: [Change] = []
    var exifs: [Change] = []
    for event in batch {
      let type = event.name == Self.uploadReadyV1 ? SyncEntity.AssetV1 : .AssetV2
      let read = read(event) { data -> (Change, Change)? in
        guard let asset = data.object("asset"), let exif = data.object("exif") else { return nil }
        return (try type.read(Payload(asset)), try SyncEntity.AssetExifV1.read(Payload(exif)))
      }
      guard let (asset, exif) = read else { continue }
      assets.append(asset)
      exifs.append(exif)
    }
    return assets + exifs
  }

  private func edit(_ session: Session, _ event: ServerEvent, read taken: Int) async {
    let type = event.name == Self.editReadyV1 ? SyncEntity.AssetV1 : .AssetV2
    let found = read(event) { data -> (RemoteId, [Change])? in
      guard let asset = data.object("asset"), case let .asset(row) = try type.read(Payload(asset)) else { return nil }
      return (row.id, [.asset(row), try CoreSync.edits(row.id, Payload(data).objects("edit"))])
    }
    // Its files are ready also when a sync brings its rows instead.
    if let (id, changes) = found, await store(session, changes, read: taken) { edits.send(id) }
  }

  /// Nil, and a sync soon, for an event that cannot be read.
  private func read<T>(_ event: ServerEvent, _ block: (JSONObject) throws -> T?) -> T? {
    if let value = try? event.data.flatMap(block) { return value }
    log.warning("sync", "unreadable event \(event.name)")
    request()
    return nil
  }

  /// To be taken as an event comes: what a sync stores from then on is newer than the event.
  var eventsRead: Int { engine.eventsRead }

  /// Rows of events taken at `read` (`eventsRead`). Nothing of a session that is over, and nothing of events that came before a
  /// sync began or ended: that sync may have stored their trash or deletion, so another sync brings them instead. False when
  /// nothing could be done.
  func store(_ session: Session, _ changes: [Change], read: Int) async -> Bool {
    if changes.isEmpty { return true }
    do {
      return try await sessions.run(session, work: { [engine] in
        try await engine.storeEvents(session, changes, read: read)
      }, commit: { [weak self] isStored in
        if !isStored { self?.request() }
      }) == .committed
    } catch is CancellationError {
      return false
    } catch {
      log.error("sync", "an event could not be stored", error)
      request()
      return false
    }
  }

  private static let uploadReadyV1 = "AssetUploadReadyV1"
  private static let uploadReadyV2 = "AssetUploadReadyV2"
  private static let editReadyV1 = "AssetEditReadyV1"
  private static let editReadyV2 = "AssetEditReadyV2"

  /// What another device or a background job of the server changed. The end of the session shows in the sync's answer.
  private static let changes: Set<String> = [
    "on_album_update", "on_asset_stack_update", "on_asset_delete", "on_asset_trash", "on_asset_restore", "on_asset_hidden",
    "on_asset_update", "on_user_delete", "on_session_delete",
  ]
}
