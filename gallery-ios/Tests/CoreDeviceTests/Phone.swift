import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization
@testable import CoreDevice

/// A photo library with the habits that were measured on a simulator (SimulatorTests, WhatPhotoKitReports): a favorite moves the
/// modification date and nothing else; an edit moves the adjustment time, to the microsecond, and changes the current file, and
/// so does a revert; hidden and deleted photos are not listed and are in the history; smart albums and
/// iCloud shared albums are in no history; the history can be forgotten.
final class Phone: PhotoLibrary, PhotoReader {
  struct Photo: Sendable, Equatable {
    var id: String
    var content: String
    var name: String
    var isVideo = false
    var video: String?
    var createdAt: Int64
    var modifiedAt: Int64
    var adjustedAt: Int64?
    var resource = "IMG.HEIC"
    var isFavorite = false
    var isHidden = false
    var isDeleted = false
    var isShared = false
    var isPicked = false
    var isInCloud = false
    var cloudId: CloudId = .none
    var burst: BurstPlace?
  }

  struct Album: Sendable, Equatable {
    var id: String
    var name: String
    var kind: DeviceAlbumKind
    var members: [String] = []
  }

  struct State: Sendable {
    var photos: [String: Photo] = [:]
    var albums: [String: Album] = [:]
    var access = PhotoAccess.full
    /// What changed, in order. `forgotten` of them are not told any more.
    var history: [(photos: Set<String>, albums: Set<String>)] = []
    var forgotten = 0
    var now: Int64 = 1_000_000
    var next = 0
    var reads = 0
    var fault: (@Sendable (Int) throws -> Void)?
    /// The library answers with nothing, as one that is starting.
    var isEmpty = false
    var asked: [String] = []
    var listeners: [Int: AsyncStream<Void>.Continuation] = [:]
    var opened: [String] = []
    var onOpen: (@Sendable (String, PhotoPart, Bool) async throws -> Void)?
    var onLastByte: (@Sendable (String) -> Void)?
  }

  let state = Mutex(State())

  static let recents = "recents"
  static let favorites = "favorites"
  static let videos = "videos"

  init() {
    state.withLock { state in
      state.albums[Self.recents] = Album(id: Self.recents, name: "Recents", kind: .library)
      state.albums[Self.favorites] = Album(id: Self.favorites, name: "Favorites", kind: .smart)
      state.albums[Self.videos] = Album(id: Self.videos, name: "Videos", kind: .smart)
    }
  }

  // What happens to it

  @discardableResult
  func change<T: Sendable>(_ body: @Sendable (inout State) -> T) -> T {
    let (result, listeners) = state.withLock { (body(&$0), Array($0.listeners.values)) }
    for listener in listeners { listener.yield() }
    return result
  }

  private func touch(_ id: String, _ body: @escaping @Sendable (inout Photo, Int64) -> Void) {
    change { state in
      state.now += 1
      guard var photo = state.photos[id] else { return }
      body(&photo, state.now)
      state.photos[id] = photo
      if !photo.isShared { state.history.append(([id], [])) }
    }
  }

  @discardableResult
  func add(_ name: String, content: String? = nil, video: String? = nil, isVideo: Bool = false, shared: Bool = false) -> String {
    change { state in
      state.now += 1
      state.next += 1
      let id = "\(state.next)/L0/001"
      var photo = Photo(id: id, content: content ?? "bytes of \(name)", name: name, createdAt: state.now, modifiedAt: state.now)
      photo.video = video
      photo.isVideo = isVideo
      photo.isShared = shared
      photo.isPicked = true
      state.photos[id] = photo
      if !shared { state.history.append(([id], [])) }
      return id
    }
  }

  /// A burst as the camera makes it. Every frame, the cover first, in the order they were taken.
  func burst(_ names: String...) -> [String] {
    let ids = names.map { add($0) }
    change { state in
      state.next += 1
      for (i, id) in ids.enumerated() { state.photos[id]?.burst = BurstPlace(id: "burst \(state.next)", role: i == 0 ? .cover : .rest) }
    }
    return ids
  }

  /// More frames of the burst `cover` stands for, in the library as they always were.
  func frames(of cover: String, _ names: String...) -> [String] {
    let ids = names.map { add($0) }
    change { state in
      let id = state.photos[cover]?.burst?.id ?? "burst of \(cover)"
      state.photos[cover]?.burst = BurstPlace(id: id, role: .cover)
      for frame in ids { state.photos[frame]?.burst = BurstPlace(id: id, role: .rest) }
      state.history.append(([cover], []))
    }
    return ids
  }

  /// The user chooses another photo for the burst. The history tells of every frame.
  func cover(_ id: String) {
    change { state in
      guard let burst = state.photos[id]?.burst?.id else { return }
      let frames = state.photos.values.filter { $0.burst?.id == burst }.map(\.id)
      for frame in frames { state.photos[frame]?.burst = BurstPlace(id: burst, role: frame == id ? .cover : .rest) }
      state.history.append((Set(frames), []))
    }
  }

  func edit(_ id: String, _ content: String) {
    touch(id) {
      $0.content = content
      $0.adjustedAt = $1
      $0.modifiedAt = $1
      $0.resource = "FullSizeRender.jpg"
    }
  }

  func revert(_ id: String, to content: String) {
    touch(id) {
      $0.content = content
      $0.adjustedAt = $1
      $0.modifiedAt = $1
      $0.resource = "IMG.HEIC"
    }
  }

  func favorite(_ id: String, _ isFavorite: Bool = true) {
    touch(id) {
      $0.isFavorite = isFavorite
      $0.modifiedAt = $1
    }
  }

  func hide(_ id: String, _ isHidden: Bool = true) { touch(id) { photo, _ in photo.isHidden = isHidden } }

  /// To the recently deleted, where it can come back from with the same identifier.
  func delete(_ id: String, _ isDeleted: Bool = true) { touch(id) { photo, _ in photo.isDeleted = isDeleted } }

  func purge(_ id: String) {
    change { state in
      state.photos[id] = nil
      state.history.append(([id], []))
      for key in state.albums.keys { state.albums[key]?.members.removeAll { $0 == id } }
    }
  }

  func pick(_ id: String, _ isPicked: Bool = true) { change { $0.photos[id]?.isPicked = isPicked } }
  func offload(_ id: String, _ isInCloud: Bool = true) { change { $0.photos[id]?.isInCloud = isInCloud } }
  func cloudId(_ id: String, _ cloudId: CloudId) { change { $0.photos[id]?.cloudId = cloudId } }
  func access(_ access: PhotoAccess) { change { $0.access = access } }

  /// No token from before now is of any use.
  func forgetHistory() {
    change { state in
      state.history.append(([], []))
      state.forgotten = state.history.count
    }
  }

  func album(_ name: String, _ members: [String] = [], shared: Bool = false) -> String {
    change { state in
      state.next += 1
      let id = "album \(state.next)"
      state.albums[id] = Album(id: id, name: name, kind: shared ? .shared : .user, members: members)
      if !shared { state.history.append(([], [id])) }
      return id
    }
  }

  func members(_ album: String, _ body: @escaping @Sendable (inout [String]) -> Void) {
    change { state in
      guard var changed = state.albums[album] else { return }
      body(&changed.members)
      state.albums[album] = changed
      if changed.kind == .user { state.history.append(([], [album])) }
    }
  }

  func rename(_ album: String, _ name: String) {
    change { state in
      state.albums[album]?.name = name
      state.history.append(([], [album]))
    }
  }

  func deleteAlbum(_ album: String) {
    change { state in
      state.albums[album] = nil
      state.history.append(([], [album]))
    }
  }

  // What there is

  /// What the app may know of, by the rules above.
  func visible() -> [Photo] { state.withLock { Self.visible($0) } }

  private static func visible(_ state: State) -> [Photo] {
    if state.isEmpty || !state.access.canRead { return [] }
    return state.photos.values.filter { photo in
      if photo.isHidden || photo.isDeleted || state.access == .limited && !photo.isPicked { return false }
      return !photo.isShared || state.albums.values.contains { $0.kind == .shared && $0.members.contains(photo.id) }
    }.sorted { ($0.createdAt, $0.id) > ($1.createdAt, $1.id) }
  }

  private static func inside(_ album: String, _ state: State) -> [Photo] {
    guard let album = state.albums[album] else { return [] }
    let all = visible(state)
    let covers = Dictionary(all.compactMap { photo in photo.burst.flatMap { $0.role == .cover ? ($0.id, photo) : nil } }) { a, _ in a }
    return all.filter { photo in
      let photo = photo.burst.flatMap { $0.role == .rest ? covers[$0.id] : nil } ?? photo
      return switch album.id {
      case recents: !photo.isShared
      case favorites: photo.isFavorite && !photo.isShared
      case videos: photo.isVideo && !photo.isShared
      default: album.members.contains(photo.id)
      }
    }
  }

  func albums(of id: String) -> Set<String> {
    state.withLock { state in
      Set(state.albums.keys.filter { $0 != Self.recents && Self.inside($0, state).contains { $0.id == id } })
    }
  }

  static func version(_ photo: Photo) -> DeviceVersion {
    DeviceVersion(adjustedAt: photo.adjustedAt, createdAt: photo.createdAt, width: 4, height: 3, resourceName: photo.resource)
  }

  private static func look(_ photo: Photo) -> PhotoLook {
    PhotoLook(modifiedAt: photo.modifiedAt, createdAt: photo.createdAt, width: 4, height: 3, isFavorite: photo.isFavorite, burst: photo.burst)
  }

  static func device(_ photo: Photo) -> DevicePhoto {
    var out = DevicePhoto(
      key: DeviceKey(photo.id), name: photo.name, extension: Resources.extension(photo.name), type: photo.isVideo ? .video : .image,
      playbackStyle: photo.isVideo ? .video : photo.video == nil ? .image : .livePhoto, isShared: photo.isShared, version: version(photo)
    )
    out.modifiedAt = photo.modifiedAt
    out.isFavorite = photo.isFavorite
    if photo.resource != "IMG.HEIC" { out.otherParts = .original }
    out.burst = photo.burst
    return out
  }

  // Reading it

  /// Every read goes through here, and may fail or be overtaken by something.
  private func read<T>(_ name: String, _ body: (State) -> T) throws -> T {
    let (number, fault) = state.withLock { state in
      state.reads += 1
      state.asked.append(name)
      return (state.reads - 1, state.fault)
    }
    try fault?(number)
    return state.withLock { body($0) }
  }

  var reads: Int { state.withLock { $0.reads } }
  func onRead(_ fault: (@Sendable (Int) throws -> Void)?) { state.withLock { $0.fault = fault } }
  func asked() -> [String] {
    state.withLock { state in
      defer { state.asked = [] }
      return state.asked
    }
  }

  func access() -> PhotoAccess { state.withLock { $0.access } }

  func requestAccess() async -> PhotoAccess {
    change { state in
      if state.access == .notAsked { state.access = .full }
      return state.access
    }
  }

  func pickMore() async { change { state in for id in state.photos.keys { state.photos[id]?.isPicked = true } } }

  func changes() -> AsyncStream<Void> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { continuation in
      let id = state.withLock { state in
        state.next += 1
        state.listeners[state.next] = continuation
        return state.next
      }
      continuation.onTermination = { [weak self] _ in _ = self?.state.withLock { $0.listeners.removeValue(forKey: id) } }
    }
  }

  func token() throws -> Data { try read("token") { Data("\($0.history.count)".utf8) } }

  func changes(since token: Data) throws -> LibraryChanges? {
    try read("changes") { state in
      guard let from = Int(String(decoding: token, as: UTF8.self)), from >= state.forgotten else { return nil }
      var changes = LibraryChanges()
      for change in state.history.dropFirst(from) {
        changes.touched.formUnion(change.photos.map { DeviceKey($0) })
        changes.albums.formUnion(change.albums)
      }
      return changes
    }
  }

  func list() throws -> [LibraryEntry] {
    try read("list") { state in
      Self.visible(state).filter { !$0.isShared }.map { LibraryEntry(key: DeviceKey($0.id), look: Self.look($0)) }
    }
  }

  func photos(_ keys: [DeviceKey]) throws -> [DevicePhoto] {
    try read("photos \(keys.count)") { state in
      let visible = Dictionary(uniqueKeysWithValues: Self.visible(state).map { ($0.id, $0) })
      return keys.compactMap { visible[$0.localIdentifier].map(Self.device) }
    }
  }

  func albums() throws -> [LibraryAlbum] {
    try read("albums") { state in
      state.access.canRead ? state.albums.values.sorted { $0.id < $1.id }.map { LibraryAlbum(id: $0.id, name: $0.name, kind: $0.kind) } : []
    }
  }

  func entries(of album: String) throws -> [LibraryEntry] {
    try read("entries \(album)") { state in
      Self.inside(album, state).map { LibraryEntry(key: DeviceKey($0.id), look: Self.look($0)) }
    }
  }

  func members(of album: String) throws -> [DeviceKey] {
    try read("members \(album)") { state in Self.inside(album, state).map { DeviceKey($0.id) } }
  }

  func members(of album: String, among keys: [DeviceKey]) throws -> [DeviceKey] {
    try read("among \(album)") { state in Self.inside(album, state).map { DeviceKey($0.id) }.filter(keys.contains) }
  }

  func cloudIds(_ keys: [DeviceKey]) throws -> [DeviceKey: CloudId] {
    try read("cloud ids \(keys.count)") { state in
      Dictionary(uniqueKeysWithValues: keys.map { ($0, state.photos[$0.localIdentifier]?.cloudId ?? .none) })
    }
  }

  func frames(ofBurst id: String) throws -> [DeviceKey] {
    try read("burst") { state in Self.visible(state).filter { $0.burst?.id == id }.map { DeviceKey($0.id) } }
  }

  // Reading its files

  /// Instead of, or before, the bytes.
  func onOpen(_ body: (@Sendable (String, PhotoPart, Bool) async throws -> Void)?) { state.withLock { $0.onOpen = body } }
  func onLastByte(_ body: (@Sendable (String) -> Void)?) { state.withLock { $0.onLastByte = body } }
  var opened: [String] { state.withLock { $0.opened } }

  func read(
    _ key: DeviceKey, _ part: PhotoPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws {
    let id = key.localIdentifier
    let (photo, onOpen, onLastByte) = state.withLock { state in
      state.opened.append(id + (part == .current ? "" : " video") + (network ? " network" : ""))
      return (Self.visible(state).first { $0.id == id }, state.onOpen, state.onLastByte)
    }
    if !access().canRead { throw PhotoReadError.noAccess }
    guard let photo else { throw PhotoReadError.gone }
    try await onOpen?(id, part, network)
    if photo.isInCloud {
      if !network { throw PhotoReadError.inCloud }
      for step in 1...4 { progress(Double(step) / 4) }
    }
    guard let content = part == .current ? photo.content : photo.video else { throw PhotoReadError.gone }
    for byte in content.utf8 {
      try Task.checkCancellation()
      try take(Data([byte]))
    }
    onLastByte?(id)
  }
}

func sha1(_ text: String) -> Data { Data(Insecure.SHA1.hash(data: Data(text.utf8))) }
