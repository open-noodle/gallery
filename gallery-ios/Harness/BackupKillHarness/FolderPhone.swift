import CoreAPI
import CoreModel
import Foundation
@testable import CoreDevice

/// A photo library in a folder, so that it outlives the process: `manifest.json` says what there is, each photo's bytes are a
/// file beside it. The test writes it between lives; the harness only reads it. Its history is a counter: every photo
/// remembers when it last changed, and a token is the counter.
public struct KillPhone: Codable, Sendable {
  public struct Photo: Codable, Sendable, Hashable {
    public var number: Int
    public var name: String
    public var createdAt: Int64
    public var changedAt: Int
    public var hasVideo: Bool
    public var isDeleted = false

    public var id: String { "\(number)/L0/001" }
  }

  public var history = 0
  public var next = 0
  public var photos: [Photo] = []

  public init() {}

  public static func file(_ folder: URL) -> URL { folder.appendingPathComponent("manifest.json") }
  public static func bytes(_ folder: URL, _ number: Int, video: Bool) -> URL {
    folder.appendingPathComponent("\(number).\(video ? "mov" : "photo")")
  }

  public static func load(_ folder: URL) throws -> KillPhone {
    guard FileManager.default.fileExists(atPath: file(folder).path) else { return KillPhone() }
    return try JSONDecoder().decode(KillPhone.self, from: Data(contentsOf: file(folder)))
  }

  public func save(_ folder: URL) throws {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try JSONEncoder().encode(self).write(to: Self.file(folder), options: .atomic)
  }

  /// As the camera adds one.
  @discardableResult
  public mutating func add(_ folder: URL, name: String, content: Data, video: Data? = nil) throws -> Photo {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    next += 1
    history += 1
    let photo = Photo(number: next, name: name, createdAt: 1_000_000 + Int64(next), changedAt: history, hasVideo: video != nil)
    try content.write(to: Self.bytes(folder, next, video: false))
    if let video { try video.write(to: Self.bytes(folder, next, video: true)) }
    photos.append(photo)
    return photo
  }

  public mutating func delete(_ number: Int) {
    history += 1
    for i in photos.indices where photos[i].number == number {
      photos[i].isDeleted = true
      photos[i].changedAt = history
    }
  }
}

final class FolderPhone: PhotoLibrary, PhotoReader {
  static let recents = "recents"
  /// What a reader hands over at once; small, so that a photo is many points.
  static let chunk = 16 * 1024

  private let folder: URL
  private let killer: Killer
  private let phase: Phase

  init(_ folder: URL, killer: Killer, phase: Phase) {
    self.folder = folder
    self.killer = killer
    self.phase = phase
  }

  private func manifest() throws -> KillPhone {
    do {
      return try KillPhone.load(folder)
    } catch {
      throw LibraryUnavailable("\(error)")
    }
  }

  private func visible() throws -> [KillPhone.Photo] {
    try manifest().photos.filter { !$0.isDeleted }.sorted { ($0.createdAt, $0.id) > ($1.createdAt, $1.id) }
  }

  private static func look(_ photo: KillPhone.Photo) -> PhotoLook {
    PhotoLook(modifiedAt: photo.createdAt, createdAt: photo.createdAt, width: 4, height: 3, isFavorite: false)
  }

  private static func device(_ photo: KillPhone.Photo) -> DevicePhoto {
    var out = DevicePhoto(
      key: DeviceKey(photo.id), name: photo.name, extension: Resources.extension(photo.name), type: .image,
      playbackStyle: photo.hasVideo ? .livePhoto : .image, isShared: false,
      version: DeviceVersion(adjustedAt: nil, createdAt: photo.createdAt, width: 4, height: 3, resourceName: "IMG.HEIC")
    )
    out.modifiedAt = photo.createdAt
    return out
  }

  func access() -> PhotoAccess { .full }
  func requestAccess() async -> PhotoAccess { .full }
  func pickMore() async {}
  func changes() -> AsyncStream<Void> { AsyncStream { _ in } }
  func token() async throws -> Data { Data("\(try manifest().history)".utf8) }

  func changes(since token: Data) async throws -> LibraryChanges? {
    guard let from = Int(String(decoding: token, as: UTF8.self)) else { return nil }
    var changes = LibraryChanges()
    changes.touched = Set(try manifest().photos.filter { $0.changedAt > from }.map { DeviceKey($0.id) })
    return changes
  }

  func list() async throws -> [LibraryEntry] { try visible().map { LibraryEntry(key: DeviceKey($0.id), look: Self.look($0)) } }

  func photos(_ keys: [DeviceKey]) async throws -> [DevicePhoto] {
    let all = Dictionary(uniqueKeysWithValues: try visible().map { ($0.id, $0) })
    return keys.compactMap { all[$0.localIdentifier].map(Self.device) }
  }

  func albums() async throws -> [LibraryAlbum] { [LibraryAlbum(id: Self.recents, name: "Recents", kind: .library)] }

  func entries(of album: String) async throws -> [LibraryEntry] {
    album == Self.recents ? try await list() : []
  }

  func members(of album: String) async throws -> [DeviceKey] { try await entries(of: album).map(\.key) }

  func members(of album: String, among keys: [DeviceKey]) async throws -> [DeviceKey] {
    try await members(of: album).filter(keys.contains)
  }

  func cloudIds(_ keys: [DeviceKey]) async throws -> [DeviceKey: CloudId] {
    Dictionary(uniqueKeysWithValues: keys.map { ($0, .none) })
  }

  func frames(ofBurst _: String) async throws -> [DeviceKey] { [] }

  func read(
    _ key: DeviceKey, _ part: PhotoPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws {
    guard let photo = try visible().first(where: { $0.id == key.localIdentifier }) else { throw PhotoReadError.gone }
    if part == .pairedVideo, !photo.hasVideo { throw PhotoReadError.gone }
    let bytes = try Data(contentsOf: KillPhone.bytes(folder, photo.number, video: part == .pairedVideo))
    // The hasher reads on its own while the index is up; the uploader only reads while the engine runs, which the harness starts
    // once nothing waits for its checksum.
    let name = "read \(phase.name == "upload" ? "upload" : "hash") \(part == .current ? "photo" : "video")"
    var at = 0
    while at < bytes.count {
      try Task.checkCancellation()
      killer.point(name)
      let end = min(at + Self.chunk, bytes.count)
      try take(bytes.subdata(in: at..<end))
      at = end
    }
  }
}
