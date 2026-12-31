import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization
import Testing
@testable import CoreDB

let noon = "2024-01-01T12:00:00Z"

func millis(_ text: String) -> Int64 {
  let style = text.contains(".") ? Date.ISO8601FormatStyle(includingFractionalSeconds: true) : .iso8601
  return Int64((try! style.parse(text).timeIntervalSince1970 * 1000).rounded())
}

func sha1(_ text: String) -> Data { Data(Insecure.SHA1.hash(data: Data(text.utf8))) }

func day(_ text: String) -> Int32 { Int32(wallDay(millis(text + "T00:00:00Z"))) }

/// A database on disk and a vocabulary for "Given": everything has a short name, from which its id and its bytes follow. A
/// timeline reads as a list of names.
final class World: Sendable {
  private struct Names {
    var ids: [RemoteId: String] = [:]
    var photos: [String: String] = [:]
  }

  let db: CoreDatabase
  let path: String
  let viewer = "viewer"
  let session: Session
  let zone = TimeZone(identifier: "Europe/Berlin")!
  private let names = Mutex(Names())

  init(db: CoreDatabase, path: String) {
    self.db = db
    self.path = path
    session = Session(account: AccountKey(userId: Self.hash("viewer"), local: "here"), generation: 1)
    names.withLock { $0.ids[Self.hash("viewer")] = "viewer" }
  }

  private static func hash(_ name: String) -> RemoteId { RemoteId(bytes: Data(Insecure.MD5.hash(data: Data(name.utf8))))! }

  func id(_ name: String) -> RemoteId {
    let id = Self.hash(name)
    names.withLock { $0.ids[id] = name }
    return id
  }

  func name(_ id: RemoteId) -> String { names.withLock { $0.ids[id] ?? "\(id)" } }

  // Server

  func row(
    _ name: String, owner: String = "viewer", at: String = noon, local: String?? = nil, checksum: String? = nil, visibility: String = "timeline",
    deleted: Bool = false, stack: String? = nil, library: String? = nil, type: String = "image", favorite: Bool = false, edited: Bool = false,
    livePhoto: String? = nil, duration: Int64? = nil, thumbHash: Data? = nil, sized: Bool = true
  ) -> RemoteAssetRow {
    var row = RemoteAssetRow(
      id: id(name), ownerId: id(owner), checksum: sha1(checksum ?? "bytes of \(name)"), name: "\(name).jpg", type: type,
      visibility: visibility, createdAt: millis(at), updatedAt: millis(at)
    )
    row.uploadedAt = millis(at)
    row.localDateTime = (local ?? at).map(millis)
    row.deletedAt = deleted ? millis(at) : nil
    row.width = sized ? 4000 : nil
    row.height = sized ? 3000 : nil
    row.durationMs = duration
    row.isFavorite = favorite
    row.isEdited = edited
    row.livePhotoVideoId = livePhoto.map(id)
    row.stackId = stack.map(id)
    row.libraryId = library.map(id)
    row.thumbHash = thumbHash
    return row
  }

  func put(_ rows: RemoteAssetRow...) async throws {
    try await db.write { [self] in try $0.upsertAssets(rows, viewer: id(viewer), now: millis("2026-01-01T00:00:00Z"), zone: zone) }
  }

  func asset(
    _ name: String, owner: String = "viewer", at: String = noon, local: String?? = nil, checksum: String? = nil, visibility: String = "timeline",
    deleted: Bool = false, stack: String? = nil, library: String? = nil, type: String = "image", favorite: Bool = false,
    livePhoto: String? = nil, duration: Int64? = nil, thumbHash: Data? = nil
  ) async throws {
    try await put(row(
      name, owner: owner, at: at, local: local, checksum: checksum, visibility: visibility, deleted: deleted, stack: stack, library: library,
      type: type, favorite: favorite, livePhoto: livePhoto, duration: duration, thumbHash: thumbHash
    ))
  }

  func upsert(_ table: RemoteTable, _ values: (any Bindable)?...) async throws { try await db.write { try $0.upsert(table, values) } }

  func partner(_ name: String, inTimeline: Bool = true) async throws { try await upsert(.partner, id(name), id(viewer), inTimeline) }

  func space(_ name: String, color: String? = nil) async throws {
    try await upsert(.sharedSpace, id(name), name, nil, color, id(viewer), nil, nil, true, true, nil, 0, 0)
  }

  func member(_ space: String, user: String = "viewer", shown: Bool = true) async throws {
    try await upsert(.sharedSpaceMember, id(space), id(user), "viewer", 0, shown)
  }

  func inSpace(_ space: String, _ assets: String...) async throws {
    for asset in assets { try await upsert(.sharedSpaceAsset, id(space), id(asset)) }
  }

  func linkLibrary(_ space: String, _ library: String) async throws { try await upsert(.sharedSpaceLibrary, id(space), id(library), nil, 0) }

  func linkAlbum(_ space: String, _ album: String, shown: Bool = true) async throws {
    try await upsert(.sharedSpaceAlbumLink, id(space), id(album), shown, nil, nil, 0, 0)
  }

  func inAlbum(_ album: String, _ assets: String...) async throws {
    for asset in assets { try await upsert(.sharedSpaceAlbumAsset, id(album), id(asset)) }
  }

  func hide(_ space: String, _ album: String, user: String = "viewer") async throws {
    try await upsert(.sharedSpaceAlbumHidden, id(space), id(album), id(user))
  }

  func stack(_ name: String, cover: String, owner: String = "viewer") async throws {
    try await db.write { try $0.putStack(id(name), 0, 0, owner: id(owner), cover: id(cover)) }
  }

  func remoteAlbum(_ name: String, order: String = "desc", _ assets: String...) async throws {
    try await upsert(.remoteAlbum, id(name), name, "", 0, 0, nil, true, false, order)
    for asset in assets { try await upsert(.remoteAlbumAsset, id(name), id(asset)) }
  }

  func deleteAsset(_ name: String) async throws { try await db.write { [self] in try $0.delete(.remoteAsset, id(name)) } }

  @discardableResult
  func completeSync(held: HeldBack = HeldBack()) async throws -> Int {
    try await db.write { [self] in try $0.completeSync(session, now: 5, held: held) }
  }

  // Device

  func album(_ name: String, _ selection: AlbumSelection? = nil, kind: DeviceAlbumKind = .user) async throws {
    try await db.write { [self] in
      try $0.putDeviceAlbum(id: name, name: name, kind: kind)
      if let selection { try $0.chooseAlbum(session.account, name, selection) }
    }
  }

  /// Every photo that is not shared is selected for backup, and so shows in the timeline.
  func selectRecents() async throws { try await album("Recents", .selected, kind: .library) }

  func photoRow(
    _ name: String, at: String = noon, type: DeviceAssetType = .image, style: PlaybackStyle = .image, shared: Bool = false,
    extension: String = ".jpg", adjusted: String? = nil, favorite: Bool = false
  ) -> DevicePhoto {
    var row = DevicePhoto(
      key: DeviceKey(name), name: "\(name).jpg", extension: `extension`, type: type, playbackStyle: style, isShared: shared,
      version: DeviceVersion(adjustedAt: adjusted.map(millis), createdAt: millis(at), width: 4000, height: 3000, resourceName: "\(name).heic")
    )
    row.isFavorite = favorite
    return row
  }

  /// A photo of the library, in `albums` besides Recents.
  @discardableResult
  func photo(
    _ name: String, in albums: String..., at: String = noon, checksum: String?? = nil, type: DeviceAssetType = .image,
    style: PlaybackStyle = .image, shared: Bool = false, extension: String = ".jpg", paired: String? = nil, inCloud: Bool = false,
    burst: BurstPlace? = nil
  ) async throws -> Int64 {
    names.withLock { $0.photos[name] = name }
    var photo = photoRow(name, at: at, type: type, style: style, shared: shared, extension: `extension`)
    photo.burst = burst
    let asset = photo
    let bytes = checksum ?? "bytes of \(name)"
    return try await db.write { [self] transaction in
      let row = try transaction.putDeviceAsset(asset, zone: zone)
      let keys = try albums.map { try transaction.long("SELECT album_key FROM device_album WHERE id = ?1", $0) }
      try transaction.setAlbums(of: row, to: Set(keys))
      if let bytes { try transaction.setChecksum(row, asset.version, sha1: sha1(bytes), paired: paired.map(sha1)) }
      if inCloud { try transaction.setInCloud(row, true) }
      return try transaction.long("SELECT row_key FROM device_asset WHERE id = ?1", name)
    }
  }

  func setChecksum(_ name: String, _ bytes: String, paired: String? = nil) async throws {
    let version = photoRow(name).version
    _ = try await db.write { transaction in
      let row = try transaction.long("SELECT row_key FROM device_asset WHERE id = ?1", name)
      #expect(try transaction.setChecksum(row, version, sha1: sha1(bytes), paired: paired.map(sha1)))
    }
  }

  // Timelines

  func snapshot(_ timeline: some DatabaseTimeline) async throws -> IndexSnapshot {
    try await db.read { try timeline.snapshot($0, version: 1) }
  }

  func snapshot(_ view: LibraryView = .both) async throws -> IndexSnapshot {
    try await snapshot(MainTimeline(account: session.account, view: view))
  }

  func names(_ snapshot: IndexSnapshot) async throws -> [String] {
    let named = try await db.read { [self] sql in
      let photos = try sql.query("SELECT row_key, id FROM device_asset") { ($0.long(0), $0.text(1)) }
      let assets = try sql.query("SELECT row_key, id FROM remote_asset") { ($0.long(0), name($0.id(1))) }
      return Dictionary(photos + assets) { _, asset in asset }
    }
    return snapshot.keysLow.map { named[$0] ?? "?" }
  }

  func timeline(_ view: LibraryView = .both) async throws -> [String] { try await names(snapshot(view)) }

  func timeline(of account: AccountKey?) async throws -> [String] { try await names(snapshot(MainTimeline(account: account))) }

  func photos(_ timeline: some DatabaseTimeline) async throws -> [String] { try await names(snapshot(timeline)) }

  // Reading

  func long(_ sql: String, _ args: (any Bindable)?...) async throws -> Int64 { try await db.read { try $0.single(sql, args) { $0.long(0) } ?? 0 } }

  func texts(_ sql: String, _ args: (any Bindable)?...) async throws -> [String] { try await db.read { try $0.query(sql, args) { $0.text(0) } } }

  func count(_ table: RemoteTable) async throws -> Int64 { try await long("SELECT count(*) FROM \(table.table)") }

  func rowKey(_ asset: String) async throws -> Int64 { try await long("SELECT row_key FROM remote_asset WHERE id = ?1", id(asset)) }
}

/// Each world has a dozen files open, and a process on iOS may have 256.
private actor Gate {
  static let shared = Gate()
  private var free = 12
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

/// One test against a fresh file: WAL and the readers are the real ones. Commits are not flushed, because there are thousands.
func world(durability: CoreDatabase.Durability = .none, _ body: (World) async throws -> Void) async throws {
  await Gate.shared.enter()
  do {
    try await inWorld(durability, body)
  } catch {
    await Gate.shared.leave()
    throw error
  }
  await Gate.shared.leave()
}

private func inWorld(_ durability: CoreDatabase.Durability, _ body: (World) async throws -> Void) async throws {
  let folder = FileManager.default.temporaryDirectory.appendingPathComponent("core-db-\(UUID().uuidString)")
  try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
  defer { try? FileManager.default.removeItem(at: folder) }
  let path = folder.appendingPathComponent("core.sqlite").path
  let db = try await CoreDatabase.open(path: path, durability: durability)
  let world = World(db: db, path: path)
  try await db.write { try $0.startSession(world.session) }
  do {
    try await body(world)
  } catch {
    await db.close()
    throw error
  }
  await db.close()
}

/// A failure of SQLite's, as opposed to any other.
func expectRefused(_ body: () async throws -> Void, sourceLocation: SourceLocation = #_sourceLocation) async {
  await #expect(throws: DatabaseError.self, sourceLocation: sourceLocation) { try await body() }
}
