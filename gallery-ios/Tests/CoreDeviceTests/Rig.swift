import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB
@testable import CoreDevice

/// A row of the index, by what it says.
struct Indexed: Equatable, Sendable {
  var row: Int64
  var id: String
  var name: String
  var state: String
  var checksum: Data?
  var paired: Data?
  var previous: Data?
  var isAvailable: Bool
  var isInCloud: Bool
  var isInherited: Bool
  var isShared: Bool
  var isFavorite: Bool
  var version: DeviceVersion
}

struct Died: Error {}

/// The process dies at one write: before it, or after it was committed and before anyone heard of it.
final class Mortal: DeviceIndexStore {
  struct State {
    var writes = 0
    var dieAt = -1
    var isCommitted = false
  }

  let store: DeviceStore
  let state = Mutex(State())
  init(_ store: DeviceStore) { self.store = store }

  private func write<T>(_ body: () async throws -> T) async throws -> T {
    let (dies, isCommitted) = state.withLock { state in
      state.writes += 1
      return (state.writes - 1 == state.dieAt, state.isCommitted)
    }
    if dies, !isCommitted { throw Died() }
    let result = try await body()
    if dies { throw Died() }
    return result
  }

  func put(_ photos: [DevicePhoto]) async throws { try await write { try await store.put(photos) } }
  func putAlbums(_ albums: [AlbumUpdate]) async throws { try await write { try await store.putAlbums(albums) } }
  func setAlbums(_ albums: [DeviceKey: Set<String>]) async throws { try await write { try await store.setAlbums(albums) } }
  func finish(_ end: ScanEnd) async throws { try await write { try await store.finish(end) } }
  func storeHashes(_ results: [(HashJob, HashResult)]) async throws { try await write { try await store.storeHashes(results) } }

  func changeToken() async throws -> Data? { try await store.changeToken() }
  func known(_ keys: Set<DeviceKey>?) async throws -> [DeviceKey: KnownPhoto] { try await store.known(keys) }
  func knownShared() async throws -> [DeviceKey: KnownPhoto] { try await store.knownShared() }
  func refreshDays() async throws { try await store.refreshDays() }
  func withoutCloudId(after key: DeviceKey?, limit: Int) async throws -> [DeviceKey] { try await store.withoutCloudId(after: key, limit: limit) }
  func setCloudIds(_ ids: [DeviceKey: String]) async throws { try await store.setCloudIds(ids) }
  func inheritChecksums() async throws -> Int { try await store.inheritChecksums() }
  func cloudIdChanges() -> AsyncThrowingStream<Void, any Error> { store.cloudIdChanges() }
  func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { store.albums(account) }
  func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws { try await store.choose(account, choices) }
  func kinds(_ albums: Set<String>) async throws -> [String: DeviceAlbumKind] { try await store.kinds(albums) }
  func hashQueue(_ account: AccountKey, _ queue: HashQueue, now: Int64, limit: Int, except: Set<Int64>) async throws -> [HashJob] {
    try await store.hashQueue(account, queue, now: now, limit: limit, except: except)
  }
  func nextRetry(_ account: AccountKey, after now: Int64) async throws -> Int64? { try await store.nextRetry(account, after: now) }
  func hashChanges() -> AsyncThrowingStream<Void, any Error> { store.hashChanges() }
  func hashCounts(_ account: AccountKey) -> AsyncThrowingStream<HashCounts, any Error> { store.hashCounts(account) }
  func retryFailed() async throws { try await store.retryFailed() }
  func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool {
    try await store.storeChecksum(key, version, sha1: sha1, paired: paired)
  }
  func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws { try await store.rememberUploaded(key, sha1: sha1) }
}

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
    var sleeping: [Int: (Instant, CheckedContinuation<Void, any Error>)] = [:]
  }

  private let state = Mutex(State())
  var now: Instant { state.withLock { $0.now } }
  var minimumResolution: Duration { .zero }
  var sleepers: Int { state.withLock { $0.sleeping.count } }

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
      state.withLock { $0.sleeping.removeValue(forKey: id) }?.1.resume(throwing: CancellationError())
    }
  }

  func advance(_ time: Duration) {
    let due = state.withLock { state in
      state.now = state.now.advanced(by: time)
      let due = state.sleeping.filter { $0.value.0 <= state.now }
      for id in due.keys { state.sleeping[id] = nil }
      return due.values.map(\.1)
    }
    for continuation in due { continuation.resume() }
  }
}

struct Silence: Error, CustomStringConvertible { let description: String }

/// Waits for what will be true, however loaded the machine is.
func eventually(_ what: String = "", sourceLocation: SourceLocation = #_sourceLocation, _ condition: () async throws -> Bool) async throws {
  let end = ContinuousClock.now + .seconds(60)
  while ContinuousClock.now < end {
    if try await condition() { return }
    try await Task.sleep(for: .milliseconds(2))
  }
  Issue.record("did not happen: \(what)", sourceLocation: sourceLocation)
  throw Silence(description: what)
}

final class Rig: @unchecked Sendable {
  let phone = Phone()
  let path: String
  let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")
  let clock = ManualClock()
  let wall = Mutex<Int64>(0)
  let conditions = LiveValue(HashConditions())
  let free = Mutex<Int64>(.max)
  let outdated = Mutex<[String]>([])
  let problems = Mutex<[String]>([])
  var page = 3
  var db: CoreDatabase!
  var store: DeviceStore!
  var mortal: Mortal!
  private var known: DeviceScanner?

  init(path: String) { self.path = path }

  func open() async throws {
    db = try await CoreDatabase.open(path: path, durability: .none)
    store = DeviceStore(db) { TimeZone(identifier: "UTC")! }
    mortal = Mortal(store)
    known = nil
  }

  /// Everything in memory is lost.
  func restart() async throws {
    await db.close()
    try await open()
  }

  var scanner: DeviceScanner {
    if let known { return known }
    let made = DeviceScanner(phone, mortal, page: page)
    known = made
    return made
  }

  func scan(full: Bool = false) async throws -> ScanResult { try await scanner.scan(full: full) }

  func scanned(full: Bool = false, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    let result = try await scan(full: full)
    #expect(result.isComplete, "\(result)", sourceLocation: sourceLocation)
  }

  func hasher(_ reader: (any PhotoReader)? = nil) -> DeviceHasher {
    DeviceHasher(
      mortal, phone, reader ?? phone, conditions: conditions, freeSpace: { [self] in free.withLock { $0 } }, clock: clock,
      now: { [self] in wall.withLock { $0 } }, onOutdated: { [self] key in outdated.withLock { $0.append(key.localIdentifier) } }
    )
  }

  func index() async throws -> [Indexed] {
    try await db.read { sql in
      try sql.query("""
        SELECT row_key, id, name, state, checksum, paired_checksum, previous_checksum, available, in_cloud, inherited, is_shared,
          is_favorite, adjusted_at, created_at, width, height, resource_name
        FROM device_asset ORDER BY created_at DESC, id DESC
        """) { row in
        Indexed(
          row: row.long(0), id: row.text(1), name: row.text(2), state: row.text(3), checksum: row.blobOrNil(4), paired: row.blobOrNil(5),
          previous: row.blobOrNil(6), isAvailable: row.bool(7), isInCloud: row.bool(8), isInherited: row.bool(9), isShared: row.bool(10),
          isFavorite: row.bool(11),
          version: DeviceVersion(
            adjustedAt: row.longOrNil(12), createdAt: row.long(13), width: row.longOrNil(14).map(Int.init),
            height: row.longOrNil(15).map(Int.init), resourceName: row.text(16)
          )
        )
      }
    }
  }

  func row(_ id: String) async throws -> Indexed? { try await index().first { $0.id == id } }
  func names() async throws -> [String] { try await index().filter(\.isAvailable).map(\.name).sorted() }
  func unavailable() async throws -> [String] { try await index().filter { !$0.isAvailable }.map(\.name).sorted() }

  /// What is in which album, by name.
  func albums() async throws -> [String: Set<String>] {
    try await db.read { sql in
      var out: [String: Set<String>] = [:]
      try sql.each("""
        SELECT a.name, d.name FROM device_album a LEFT JOIN device_album_asset m ON m.album_key = a.album_key
        LEFT JOIN device_asset d ON d.row_key = m.row_key
        """, []) { row in
        out[row.text(0), default: []].formUnion(row.textOrNil(1).map { [$0] } ?? [])
      }
      return out
    }
  }

  func failure(_ id: String) async throws -> (reason: String, attempts: Int, retryAt: Int64)? {
    try await db.read { sql in
      try sql.single("""
        SELECT reason, attempts, retry_at FROM device_hash_failure f JOIN device_asset d ON d.row_key = f.row_key WHERE d.id = ?1
        """, id) { ($0.text(0), $0.int(1), $0.long(2)) }
    }
  }

  func counts() async throws -> HashCounts {
    for try await counts in store.hashCounts(account) { return counts }
    throw Silence(description: "counts")
  }

  func server(has checksum: Data, _ cloudId: String, _ createdAt: Int64) async throws {
    try await db.write { transaction in
      let user = RemoteId(high: 1, low: 1), asset = RemoteId(high: 5, low: 5)
      try transaction.upsertAssets([
        RemoteAssetRow(
          id: asset, ownerId: user, checksum: checksum, name: "1.jpg", type: "image", visibility: "timeline", createdAt: 1, updatedAt: 1
        ),
      ], viewer: user, now: 5, zone: TimeZone(identifier: "UTC")!)
      try transaction.upsert(.remoteAssetCloudId, asset, cloudId, createdAt, nil, nil, nil)
    }
  }

  func choose(_ album: String, _ selection: AlbumSelection) async throws { try await store.choose(account, [album: selection]) }

  /// As the hasher does, without its rules.
  func hashAll() async throws {
    let jobs = try await store.hashQueue(account, .local, now: 0, limit: 10_000, except: [])
    let photos = phone.state.withLock { $0.photos }
    try await store.storeHashes(jobs.map { job in
      let photo = photos[job.key.localIdentifier]!
      return (job, .hashed(sha1: sha1(photo.content), paired: photo.video.map(sha1), isLocal: true))
    })
  }
}

/// Each rig has a dozen files open, and a process may have 256.
private actor Gate {
  static let shared = Gate()
  private var free = 8
  private var waiting: [CheckedContinuation<Void, Never>] = []

  func enter() async {
    if free > 0 {
      free -= 1
    } else {
      await withCheckedContinuation { waiting.append($0) }
    }
  }

  func leave() {
    if waiting.isEmpty { free += 1 } else { waiting.removeFirst().resume() }
  }
}

func rig(_ body: (Rig) async throws -> Void) async throws {
  await Gate.shared.enter()
  let folder = FileManager.default.temporaryDirectory.appendingPathComponent("core-device-\(UUID().uuidString)")
  do {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let rig = Rig(path: folder.appendingPathComponent("core.sqlite").path)
    try await rig.open()
    do {
      try await body(rig)
    } catch {
      await rig.db.close()
      throw error
    }
    await rig.db.close()
  } catch {
    try? FileManager.default.removeItem(at: folder)
    await Gate.shared.leave()
    throw error
  }
  try? FileManager.default.removeItem(at: folder)
  await Gate.shared.leave()
}
