import CoreAPI
import CoreModel
import Foundation

/// The device index's store, with a point before and after everything that writes: the index's writes ("index …") and the
/// checksums' ("hash …"). Reads go through untouched.
struct KillingStore: DeviceIndexStore {
  let store: any DeviceIndexStore
  let killer: Killer

  private func around<T>(_ name: String, _ body: () async throws -> T) async throws -> T {
    killer.point("\(name): before")
    let result = try await body()
    killer.point("\(name): after")
    return result
  }

  func changeToken() async throws -> Data? { try await store.changeToken() }
  func known(_ keys: Set<DeviceKey>?) async throws -> [DeviceKey: KnownPhoto] { try await store.known(keys) }
  func knownShared() async throws -> [DeviceKey: KnownPhoto] { try await store.knownShared() }
  func put(_ photos: [DevicePhoto]) async throws { try await around("index put") { try await store.put(photos) } }
  func putAlbums(_ albums: [AlbumUpdate]) async throws { try await around("index albums") { try await store.putAlbums(albums) } }

  func setAlbums(_ albums: [DeviceKey: Set<String>]) async throws {
    try await around("index members") { try await store.setAlbums(albums) }
  }

  func finish(_ end: ScanEnd) async throws { try await around("index finish") { try await store.finish(end) } }
  func refreshDays() async throws { try await around("index days") { try await store.refreshDays() } }

  func withoutCloudId(after key: DeviceKey?, limit: Int) async throws -> [DeviceKey] {
    try await store.withoutCloudId(after: key, limit: limit)
  }

  func setCloudIds(_ ids: [DeviceKey: String]) async throws { try await around("index cloud ids") { try await store.setCloudIds(ids) } }

  @discardableResult
  func inheritChecksums() async throws -> Int { try await around("hash inherit") { try await store.inheritChecksums() } }

  func cloudIdChanges() -> AsyncThrowingStream<Void, any Error> { store.cloudIdChanges() }
  func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { store.albums(account) }

  func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws {
    try await around("index choose") { try await store.choose(account, choices) }
  }

  func kinds(_ albums: Set<String>) async throws -> [String: DeviceAlbumKind] { try await store.kinds(albums) }

  func hashQueue(_ account: AccountKey, _ queue: HashQueue, now: Int64, limit: Int, except: Set<Int64>) async throws -> [HashJob] {
    try await store.hashQueue(account, queue, now: now, limit: limit, except: except)
  }

  func nextRetry(_ account: AccountKey, after now: Int64) async throws -> Int64? { try await store.nextRetry(account, after: now) }
  func hashChanges() -> AsyncThrowingStream<Void, any Error> { store.hashChanges() }
  func hashCounts(_ account: AccountKey) -> AsyncThrowingStream<HashCounts, any Error> { store.hashCounts(account) }

  func storeHashes(_ results: [(HashJob, HashResult)]) async throws {
    try await around("hash store") { try await store.storeHashes(results) }
  }

  func retryFailed() async throws { try await around("hash retry") { try await store.retryFailed() } }

  func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool {
    try await around("hash checksum") { try await store.storeChecksum(key, version, sha1: sha1, paired: paired) }
  }

  func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws {
    try await around("hash uploaded") { try await store.rememberUploaded(key, sha1: sha1) }
  }
}
