@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import CoreSync
import Foundation
import Synchronization
import Testing

/// Time that only moves when told to.
final class ManualClock: Clock, @unchecked Sendable {
  struct Instant: InstantProtocol {
    var offset: Duration
    func advanced(by duration: Duration) -> Instant { Instant(offset: offset + duration) }
    func duration(to other: Instant) -> Duration { other.offset - offset }
    static func < (a: Instant, b: Instant) -> Bool { a.offset < b.offset }
  }

  private struct State {
    var now = Instant(offset: .zero)
    var next = 0
    var sleeping: [Int: (until: Instant, waiter: CheckedContinuation<Void, any Error>)] = [:]
  }

  private let state = Mutex(State())
  var now: Instant { state.withLock { $0.now } }
  var minimumResolution: Duration { .zero }
  /// How long those who sleep still have to.
  var sleeping: [Duration] { state.withLock { state in state.sleeping.values.map { state.now.duration(to: $0.until) } } }

  func sleep(until deadline: Instant, tolerance _: Duration?) async throws {
    let id = state.withLock { state in
      state.next += 1
      return state.next
    }
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        let ends: Result<Void, any Error>? = state.withLock { state in
          if Task.isCancelled { return .failure(CancellationError()) }
          if deadline <= state.now { return .success(()) }
          state.sleeping[id] = (deadline, continuation)
          return nil
        }
        if let ends { continuation.resume(with: ends) }
      }
    } onCancel: {
      state.withLock { $0.sleeping.removeValue(forKey: id) }?.waiter.resume(throwing: CancellationError())
    }
  }

  func advance(_ time: Duration) {
    let due = state.withLock { state in
      state.now = state.now.advanced(by: time)
      let due = state.sleeping.filter { $0.value.until <= state.now }
      for id in due.keys { state.sleeping[id] = nil }
      return due.values.map(\.waiter)
    }
    for waiter in due { waiter.resume() }
  }
}

/// What is the same when the process starts again.
final class Install: Sendable {
  let folder = Folder()
  let store = ConnectionRig.Store()
  let phone = Phone()
  /// Epoch milliseconds.
  let wall = Shared<Int64>(1_800_000_000_000)
  let network = LiveValue(DeviceNetwork())
  let free = Shared<Int64>(.max)
  let signIns = Shared(0)
  let syncs = Shared<Int64>(100)
}

/// A sync that brings what the cloud has, whole, when asked.
final class FakeSync: SyncStatusPort {
  let status = LiveValue(SyncStatus())
  let preferences = LiveValue<UserPreferences?>(nil)
  let release = LiveValue<ServerRelease?>(nil)
  let cloud: Cloud
  let db: CoreDatabase
  let sessions: SessionManager
  let install: Install
  /// No sync comes to its end.
  let isBroken = Shared(false)
  let holds = Shared(false)
  let runs = Shared(0)
  let resyncs = Shared(0)
  /// What the server does not have any more goes. False for a server that does not know what it once said.
  let forgets = Shared(true)
  /// Others whose photos the viewer sees too.
  let partners = Shared<[String]>([])

  init(_ cloud: Cloud, _ db: CoreDatabase, _ sessions: SessionManager, _ install: Install) {
    self.cloud = cloud
    self.db = db
    self.sessions = sessions
    self.install = install
    sessions.state.observe { [weak self] in self?.status.set(SyncStatus()) }
  }

  func edited() -> AsyncStream<RemoteId> { AsyncStream { $0.finish() } }
  func request() {}

  func sync() async -> Bool {
    runs.change { $0 += 1 }
    guard !isBroken.value, let session = sessions.active?.session else { return false }
    let names = cloud.state.withLock { state in Set(state.assets.values.map(\.owner)) }
    guard let user = names.union(["anna", "ben"]).first(where: { Cloud.id($0) == session.account.userId }) else { return false }
    let seen = ([user] + partners.value).flatMap { cloud.of($0) }.filter(\.isSeen)
    let rows = seen.map { asset in
      var row = RemoteAssetRow(
        id: asset.id, ownerId: Cloud.id(asset.owner), checksum: asset.sha1, name: asset.name,
        type: asset.name.hasSuffix(".MOV") ? "video" : "image", visibility: asset.visibility, createdAt: 1, updatedAt: 1
      )
      row.deletedAt = asset.isTrashed ? 1 : nil
      row.livePhotoVideoId = asset.video
      row.stackId = asset.stack
      row.libraryId = asset.library
      return row
    }
    install.syncs.change { $0 += 1 }
    let forgets = forgets.value
    let at = install.syncs.value, held = holds.value
    let there = Set(rows.map(\.id))
    let albums = cloud.albums(of: user).map { album in
      (
        NewAlbum(
          id: album.id, name: album.name, description: "", createdAt: album.createdAt, updatedAt: album.createdAt, thumbnail: nil,
          isActivityEnabled: true, order: "desc"
        ), album.assets.filter { there.contains($0) }
      )
    }
    let owner = Cloud.id(user), covers = cloud.state.withLock { $0.covers }
    do {
      try await db.write { transaction in
        try transaction.startSession(session)
        for id in try transaction.query("SELECT id FROM remote_asset", row: { $0.id(0) }) where forgets && !there.contains(id) {
          try transaction.delete(.remoteAsset, id)
        }
        try transaction.upsertAssets(rows, viewer: session.account.userId, now: 1, zone: .gmt)
        for id in try transaction.query("SELECT id FROM stack", row: { $0.id(0) }) where covers[id] == nil {
          try transaction.delete(.stack, id)
        }
        for (id, cover) in covers { try transaction.upsert(.stack, [id, 0, 0, owner, cover]) }
        let made = Set(albums.map(\.0.id))
        for id in try transaction.query("SELECT id FROM remote_album", row: { $0.id(0) }) where forgets && !made.contains(id) {
          try transaction.patchAlbumDeleted(id)
        }
        for (album, assets) in albums { try transaction.patchAlbumCreated(album, owner: owner, assets) }
        try transaction.completeSync(session, now: at, held: HeldBack(types: held ? ["AssetV9": true] : [:]))
      }
    } catch {
      return false
    }
    status.update {
      $0.completedAt = at
      $0.holdsBackup = held
    }
    return true
  }

  func resync() async -> Bool {
    resyncs.change { $0 += 1 }
    forgets.value = true
    return await sync()
  }
}

/// The app over an install, as far as backup needs it. Another one over the same install is the process starting again.
final class App: Sendable {
  let install: Install
  let cloud: Cloud
  let db: CoreDatabase
  let store: DeviceStore
  let index: DeviceIndex
  let journal: Journal
  let sessions: SessionManager
  let connection: ServerConnection
  let wire: Wire
  let networkState = FakeNetwork()
  let foreground = LiveValue(false)
  let sync: FakeSync
  let clock = ManualClock()
  let staging: Staging
  let engine: BackupEngine
  /// Device albums to server albums.
  let albums: LinkedAlbums
  /// Outlives the process.
  let system: FakeSystem?
  let logged = Events()
  /// Told of every step.
  let onStep: Shared<@Sendable (String) async -> Void>
  let steps = Events()
  var phone: Phone { install.phone }
  var kept: Kept { engine.kept }

  init(
    _ install: Install, _ cloud: Cloud, limits: UploadLimits = UploadLimits(), stagingCap: Int64 = Staging.cap,
    originals other: (@Sendable (any Originals) -> any Originals)? = nil,
    facts otherFacts: (@Sendable (any BackupFacts) -> any BackupFacts)? = nil, system: FakeSystem? = nil,
    adjust: ((inout BackupParts) -> Void)? = nil
  ) async throws {
    self.install = install
    self.cloud = cloud
    let onStep = Shared<@Sendable (String) async -> Void>({ _ in })
    self.onStep = onStep
    let steps = steps
    let step: Steps = { name in
      steps.add(name)
      await onStep.value(name)
    }
    let folder = install.folder.url
    let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path, durability: .none)
    self.db = db
    store = DeviceStore(db) { .gmt }
    journal = try await Journal.open(path: folder.appendingPathComponent("backup.sqlite").path, durable: false, steps: step)
    sessions = try await SessionManager.restore(install.store, hooks: [endBackup(journal)]) { Issue.record($0) }
    let log = FileLog(folder: folder.appendingPathComponent("log"), redactor: Redactor())
    wire = Wire(ClientIdentity(version: "5.12.0", deviceModel: "test"), log, nil, networkState, anchors: .init()) { _ in }
    connection = ServerConnection(
      sessions, wire, networkState, foreground: foreground, log: log, resolve: { _ in [IPAddress("127.0.0.1")!] },
      headers: { _ in [] }
    )
    sync = FakeSync(cloud, db, sessions, install)
    index = DeviceIndex(
      install.phone, install.phone, store, session: sessions.state, foreground: foreground,
      conditions: LiveValue(HashConditions()),
      freeSpace: { .max }
    )
    // Everything beyond a few bytes is on the disk.
    staging = Staging(
      folder.appendingPathComponent("staging"), cap: stagingCap, reserve: 1000, localReserve: 100, inMemory: 4,
      freeSpace: { [free = install.free] in free.value }
    )
    let originals = DeviceOriginals(install.phone, install.phone)
    let facts = DatabaseBackupFacts(db)
    var parts = BackupParts(
      sessions: sessions, connection: connection, facts: otherFacts?(facts) ?? facts, device: index,
      originals: other?(originals) ?? originals, sync: sync,
      journal: journal, staging: staging, network: install.network
    )
    parts.limits = limits
    self.system = system
    if let system {
      system.begin(connection)
      parts.handOver = HandOverParts(system, folder: folder.appendingPathComponent("handed"), freeSpace: { [free = install.free] in free.value })
    }
    parts.clock = clock
    parts.now = { [wall = install.wall] in wall.value }
    parts.log = { [logged] text, error in logged.add("\(text): \(error.map { "\($0)" } ?? "")") }
    parts.steps = step
    adjust?(&parts)
    engine = BackupEngine(parts)
    albums = LinkedAlbums(sessions, db, log: log, steps: step, transport: { [connection] in connection.transport($0) }) {}
  }

  func close() async {
    await engine.stop()
    await engineDown()
  }

  private func engineDown() async {
    wire.endAll()
    await journal.close()
    await db.close()
  }

  var session: Session { sessions.active?.session ?? Session(account: AccountKey(userId: .number(0), local: ""), generation: -1) }
  var account: AccountKey { session.account }

  @discardableResult
  func signIn(_ user: String = "anna", at other: ServerURL? = nil) async throws -> Session {
    install.signIns.change { $0 += 1 }
    let endpoint = other ?? cloud.server.endpoint
    let secret = SessionSecret(
      endpoint: endpoint.text, token: Cloud.token(user, install.signIns.value), user: .init(name: "", email: ""),
      origins: [endpoint.origin],
      verified: [endpoint.origin]
    )
    return try await sessions.signIn(AccountKey(userId: Cloud.id(user), local: "here"), secret)
  }

  var token: String { sessions.secret?.token ?? "" }

  /// Recents is selected, and backup is on.
  func choose(
    _ isOn: Bool = true, rules: NetworkRules = NetworkRules(), albums: [String: AlbumSelection] = [Phone.recents: .selected],
    syncAlbums: Bool = false
  ) async throws {
    try await index.choose(account, albums)
    try await engine.choose(account, BackupSettings(isOn: isOn, rules: rules, syncAlbums: syncAlbums))
  }

  /// Looks at the library and hashes what is on the device.
  func scan() async throws {
    await index.refresh()
    while true {
      let jobs = try await store.hashQueue(account, .local, now: install.wall.value, limit: 500, except: [])
      if jobs.isEmpty { return }
      let photos = Dictionary(uniqueKeysWithValues: phone.visible().map { ($0.id, $0) })
      try await store.storeHashes(jobs.map { job in
        guard let photo = photos[job.key.localIdentifier] else { return (job, .failed(.gone, retryAt: .max, giveUp: true)) }
        if photo.isInCloud { return (job, .inCloud(retryAt: install.wall.value + 80_000_000)) }
          return (
            job,
            .hashed(
              sha1: CoreBackupTests.sha1(photo.content), paired: photo.video.map { CoreBackupTests.sha1($0) }, isLocal: true)
          )
      })
    }
  }

  func sha1(_ text: String) -> String { hex(CoreBackupTests.sha1(Data(text.utf8))) }

  @discardableResult
  func run(_ budget: RunBudget = RunBudget(), _ reason: RunReason = .front) async throws -> RunResult {
    try await within(60) { [engine] in try await engine.run(reason, budget) }
  }

  func status() async throws -> BackupStatus { try await engine.backupStatus() }
  func totals() async throws -> BackupTotals { try #require(try await status().totals) }

  /// By name, of those not simply backed up.
  func standings() async throws -> [String: PhotoStanding] {
    let page = try await engine.notBackedUp(after: nil, limit: 1000)
    return Dictionary(page.photos.map { ($0.name, $0.standing) }) { first, _ in first }
  }

  func reason(_ name: String) async throws -> PhotoReason? {
    try await engine.notBackedUp(after: nil, limit: 1000).photos.first { $0.name == name }?.reason
  }

  func attempts() async throws -> [Attempt] { try await journal.attempts(account) }
  func later(_ millis: Int64) { install.wall.change { $0 += millis } }
}

struct TookTooLong: Error {}

/// Fails instead of hanging.
func within<T: Sendable>(_ seconds: Double, _ body: @escaping @Sendable () async throws -> T) async throws -> T {
  try await withThrowingTaskGroup(of: T.self) { group in
    group.addTask { try await body() }
    group.addTask {
      try await Task.sleep(for: .seconds(seconds))
      throw TookTooLong()
    }
    defer { group.cancelAll() }
    guard let first = try await group.next() else { throw TookTooLong() }
    return first
  }
}

/// A cloud, and the app signed in as anna with everything selected.
func app(
  _ photos: [String] = [], isGallery: Bool = true, limits: UploadLimits = UploadLimits(), stagingCap: Int64 = Staging.cap,
  isOn: Bool = true,
  _ body: (App, Cloud) async throws -> Void
) async throws {
  let cloud = try await Cloud(isGallery: isGallery)
  let app = try await App(Install(), cloud, limits: limits, stagingCap: stagingCap)
  do {
    try await app.signIn()
    for name in photos { app.phone.add(name) }
    try await app.scan()
    try await app.choose(isOn)
    try await body(app, cloud)
  } catch {
    await app.close()
    cloud.stop()
    throw error
  }
  // Nothing here ever deletes anything, anywhere.
  #expect(!cloud.events.contains(.deleted) && !cloud.server.requests.contains { $0.method == "DELETE" })
  await app.close()
  cloud.stop()
}

/// What `name` uploads as: its content is what `Phone.add` gives it.
func bytes(_ name: String) -> String { "bytes of \(name)" }
