import CoreAPI
import CoreModel
import Foundation

/// `failure` says why the library was not read to its end. `read` are the photos that were stored, also then.
public struct ScanResult: Hashable, Sendable {
  public let access: PhotoAccess
  public let failure: String?
  public let read: Set<DeviceKey>
  public var isComplete: Bool { access.canRead && failure == nil }

  public init(access: PhotoAccess, failure: String? = nil, read: Set<DeviceKey> = []) {
    self.access = access
    self.failure = failure
    self.read = read
  }
}

/// Brings the index to what the photo library has (device index).
///
/// Under full access the library tells what changed since the token of the last scan. Everything is looked at when it cannot
/// tell, and always under limited access, where what can be seen is the user's choice and is in no history. The token is read
/// before anything else and stored with the last write, so what happens meanwhile is seen again.
///
/// A photo is removed only when all can be seen, the library does not have it, and access has not changed while it was read.
/// Whatever goes wrong on the way leaves the token where it was and removes nothing.
public actor DeviceScanner {
  private let library: any PhotoLibrary
  private let store: any DeviceIndexStore
  private let page: Int
  private let onProgress: @Sendable (_ seen: Int, _ total: Int) -> Void
  private let turn = OneAtATime()
  private var stored = Set<DeviceKey>()

  /// More changes than this are not asked about one by one.
  private static let many = 2_000

  public init(
    _ library: any PhotoLibrary, _ store: any DeviceIndexStore, page: Int = 200,
    onProgress: @escaping @Sendable (_ seen: Int, _ total: Int) -> Void = { _, _ in }
  ) {
    self.library = library
    self.store = store
    self.page = page
    self.onProgress = onProgress
  }

  /// Everything is looked at when `full` is set. Throws only when the caller is cancelled.
  public func scan(full: Bool = false) async throws -> ScanResult {
    try await turn.alone { [self] in try await scanAlone(full) }
  }

  /// Reads these photos again, whatever the library says of them. Removes nothing.
  public func look(_ keys: [DeviceKey]) async throws {
    try await turn.alone { [self] in
      guard library.access().canRead else { return }
      let photos = try await library.photos(keys)
      if !photos.isEmpty { try await store.put(photos) }
    }
  }

  private func scanAlone(_ full: Bool) async throws -> ScanResult {
    stored = []
    let access = library.access()
    do {
      guard access.canRead else {
        // Every row stays. When access returns, everything is looked at.
        if try await store.changeToken() != nil { try await store.finish(ScanEnd()) }
        return ScanResult(access: access)
      }
      try await store.refreshDays()
      // Before anything is read.
      let token = access == .full ? try await library.token() : nil
      if let token, !full, let last = try await store.changeToken(), let changes = try await library.changes(since: last) {
        try await take(changes, token: token)
      } else {
        try await lookAtEverything(access, token: token)
      }
      return ScanResult(access: access, read: stored)
    } catch {
      try Task.checkCancellation()
      return ScanResult(access: access, failure: "\(error)", read: stored)
    }
  }

  private func lookAtEverything(_ access: PhotoAccess, token: Data?) async throws {
    let known = try await store.known(nil)
    var listed = try await library.list()
    let ownCount = listed.count
    let albums = try await library.albums()
    var members: [String: [DeviceKey]] = [:]
    for album in albums where album.kind == .shared {
      let entries = try await library.entries(of: album.id)
      members[album.id] = entries.map(\.key)
      listed += entries
    }
    var visible = Set<DeviceKey>(minimumCapacity: listed.count)
    var new: [DeviceKey] = []
    for entry in listed where visible.insert(entry.key).inserted {
      if Self.isNew(entry, known[entry.key]) { new.append(entry.key) }
    }
    // Vanished since they were listed.
    visible.subtract(try await read(new, total: new.count))

    // A library that is suddenly empty is more likely one that could not be read. Nothing is lost by waiting: the first photo
    // in it settles what the others are. Until then they stay in their albums, which say what shows and what is backed up.
    let keeps = access == .full && ownCount == 0 && known.values.contains { !$0.isShared }
    if !keeps {
      for album in albums where album.kind == .user || album.kind == .smart {
        members[album.id] = try await library.members(of: album.id)
      }
    }
    try await store.putAlbums(albums.map { update($0, members[$0.id], isPartial: access != .full) })

    var end = ScanEnd()
    end.token = token
    let gone = Set(known.keys).subtracting(visible)
    if access == .full {
      end.albums = Set(albums.map(\.id))
      end.unavailable = gone.filter { keeps && known[$0]?.isShared == false }
      end.removed = gone.subtracting(end.unavailable)
      // The history will not tell again what was kept now.
      if !end.unavailable.isEmpty { end.token = nil }
    } else {
      end.unavailable = gone
    }
    try await finish(end, access)
  }

  /// Under full access.
  private func take(_ changes: LibraryChanges, token: Data) async throws {
    let albums = try await library.albums()
    var members: [String: [DeviceKey]] = [:]
    var end = ScanEnd()
    end.token = token
    end.albums = Set(albums.map(\.id))

    // The history omits what happens in iCloud shared albums.
    var shared = Set<DeviceKey>()
    var newShared: [DeviceKey] = []
    let knownShared = try await store.knownShared()
    for album in albums where album.kind == .shared {
      let entries = try await library.entries(of: album.id)
      members[album.id] = entries.map(\.key)
      for entry in entries where shared.insert(entry.key).inserted {
        if Self.isNew(entry, knownShared[entry.key]) { newShared.append(entry.key) }
      }
    }
    let own = Array(changes.touched.subtracting(shared))
    let total = own.count + newShared.count
    // Deleted or hidden, by now.
    end.removed = try await read(own, total: total)
    shared.subtract(try await read(newShared, total: total, done: own.count))
    end.removed.formUnion(Set(knownShared.keys).subtracting(shared))

    let isFew = own.count <= Self.many
    let stored = try await store.kinds(Set(albums.map(\.id)))
    for album in albums where album.kind == .user || album.kind == .smart {
      let isTold = isFew && (album.kind == .smart || !changes.albums.contains(album.id))
      if stored[album.id] == album.kind, isTold { continue }
      members[album.id] = try await library.members(of: album.id)
    }
    try await store.putAlbums(albums.map { update($0, members[$0.id], isPartial: false) })
    if !own.isEmpty, isFew {
      // What makes a photo part of a smart album is the photo, and one that comes back is in the albums it was in: neither is in
      // the history, so the changed ones are asked about.
      var inside = Dictionary(uniqueKeysWithValues: own.map { ($0, Set<String>()) })
      for album in albums where album.kind == .user || album.kind == .smart {
        for key in try await library.members(of: album.id, among: own) { inside[key]?.insert(album.id) }
      }
      try await store.setAlbums(inside)
    }
    try await finish(end, .full)
  }

  private static func isNew(_ entry: LibraryEntry, _ known: KnownPhoto?) -> Bool {
    known?.look != entry.look || known?.isAvailable != true
  }

  /// Reads them into the index, in order, and returns those that are not there.
  private func read(_ keys: [DeviceKey], total: Int, done: Int = 0) async throws -> Set<DeviceKey> {
    var missing = Set<DeviceKey>()
    for start in stride(from: 0, to: keys.count, by: page) {
      try Task.checkCancellation()
      let some = Array(keys[start..<min(start + page, keys.count)])
      let photos = try await library.photos(some)
      if !photos.isEmpty { try await store.put(photos) }
      let there = photos.map(\.key)
      stored.formUnion(there)
      missing.formUnion(Set(some).subtracting(there))
      onProgress(done + start + some.count, total)
    }
    return missing
  }

  private func update(_ album: LibraryAlbum, _ members: [DeviceKey]?, isPartial: Bool) -> AlbumUpdate {
    AlbumUpdate(
      id: album.id, name: album.name, kind: album.kind, updatedAt: album.updatedAt, members: album.kind == .library ? nil : members,
      isPartial: isPartial
    )
  }

  private func finish(_ end: ScanEnd, _ access: PhotoAccess) async throws {
    // Asked after the last read: what was read under other access proves nothing.
    guard library.access() == access else { throw LibraryUnavailable("access changed while the library was read") }
    try Task.checkCancellation()
    try await store.finish(end)
  }
}

/// In the order they came: an actor alone lets others in at every `await`.
actor OneAtATime {
  private var isTaken = false
  private var waiting: [CheckedContinuation<Void, Never>] = []

  func alone<T: Sendable>(_ body: @Sendable () async throws -> T) async throws -> T {
    if isTaken {
      await withCheckedContinuation { waiting.append($0) }
    } else {
      isTaken = true
    }
    defer {
      if waiting.isEmpty {
        isTaken = false
      } else {
        waiting.removeFirst().resume()
      }
    }
    try Task.checkCancellation()
    return try await body()
  }
}
