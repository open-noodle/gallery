import CoreModel
import Foundation

/// What the server says of a photo on the shelf.
public enum ShelfVerdict: Hashable, Sendable {
  case shows
  /// Locked, hidden, trashed or deleted, or no longer the viewer's to see.
  case gone
  /// The server could not be asked: unreachable is not gone.
  case unknown
}

/// The server, asked by the app about the photos on the shelf, since the widget cannot ask it.
public protocol ShelfServer: Sendable {
  func verdict(_ photo: RemoteId) async -> ShelfVerdict
}

extension ShelfKeeper {
  /// Asks the server about every photo on the shelf, `most` at a time, and takes off those it no longer shows: locked, hidden
  /// or trashed on another device since the database last heard (`specs/2026-12-15-native-widgets-design.md`, "What may be
  /// shown"). A photo the server did not answer for stays. True: it changed.
  @discardableResult
  public func check(_ server: some ShelfServer, most: Int = 6) async throws -> Bool {
    let epoch = self.epochNow
    guard let shelf = folder.shelf() else { return false }
    var seen = Set<RemoteId>()
    let ids = ((shelf.sets.values.flatMap(\.photos) + shelf.facts.values.flatMap(\.photos)).map(\.id) + (shelf.cleanup?.photos ?? []))
      .filter { seen.insert($0).inserted }
    let gone = await withTaskGroup(of: (RemoteId, ShelfVerdict).self) { group in
      var gone = Set<RemoteId>(), next = ids.makeIterator()
      for _ in 0..<max(1, most) {
        guard let id = next.next() else { break }
        group.addTask { (id, await server.verdict(id)) }
      }
      while let (id, verdict) = await group.next() {
        if verdict == .gone { gone.insert(id) }
        if !Task.isCancelled, let id = next.next() { group.addTask { (id, await server.verdict(id)) } }
      }
      return gone
    }
    try Task.checkCancellation()
    guard epoch == self.epochNow else { throw Failure.cleared }
    guard !gone.isEmpty else { return false }
    // Read again: what was written while the server was asked is kept.
    guard var now = folder.shelf() else { return false }
    let before = now
    for (name, set) in now.sets { now.sets[name]?.photos = set.photos.filter { !gone.contains($0.id) } }
    for (name, facts) in now.facts {
      if let cover = facts.cover, gone.contains(cover.id) { now.facts[name]?.cover = nil }
      if let recent = facts.recent { now.facts[name]?.recent = recent.filter { !gone.contains($0.id) } }
    }
    now.cleanup = now.cleanup?.without(gone)
    guard now != before else { return false }
    try folder.write(now)
    folder.prune(keeping: now.files)
    return true
  }
}

/// The widget kinds of the extension, by what they read of the shelf: a write reloads only those whose content it changed.
public enum WidgetKinds {
  /// The photo frame: all photos, favorites or a collection.
  public static let random = "random"
  /// Today's memories, and all photos when there are none.
  public static let memories = "memories"
  /// What is new in a Space: the Spaces' facts.
  public static let pulse = "pulse"
  /// This phone's backup.
  public static let backup = "backup"
  /// An album's or a Space's newest, in a grid.
  public static let mosaic = "mosaic"
  /// Somebody: their face, photos and birthday.
  public static let person = "person"
  /// Whose birthday is today or tomorrow, else who is next.
  public static let birthdays = "birthdays"
  /// What the Cleanup overview counted: what could be freed, and where.
  public static let cleanup = "cleanup"
  /// Four doors into the app; it reads no shelf.
  public static let quick = "quick"
  /// Those that show photos.
  public static let photos: Set<String> = [random, memories]
  public static let all: Set<String> = [random, memories, pulse, backup, mosaic, person, birthdays, cleanup]

  public static func changed(_ before: Shelf?, _ after: Shelf?) -> Set<String> {
    guard let before, let after, before.account == after.account else { return before == nil && after == nil ? [] : all }
    var kinds = Set<String>()
    let names = Set(before.sets.keys).union(after.sets.keys)
    for name in names where before.sets[name] != after.sets[name] {
      switch ShelfKey(name: name) {
      case .memories: kinds.insert(memories)
      // Memories falls back to all photos.
      case .all: kinds.formUnion(photos)
      default: kinds.insert(random)
      }
    }
    if before.collections != after.collections || before.facts != after.facts { kinds.formUnion([random, pulse, mosaic, person]) }
    // A Space's name, or a Space left, is in what it says; an album is not.
    let spaces = { (shelf: Shelf) in shelf.collections.filter { $0.family == .space } }
    if spaces(before) != spaces(after) || before.birthdays != after.birthdays { kinds.insert(birthdays) }
    // Cleanup's figures, or the time they were fetched where the ones drawn had turned stale: within a day the widget turns stale
    // on its own timeline, so a new fetch of the same figures costs no reload.
    if before.cleanup.map(Self.figures) != after.cleanup.map(Self.figures)
      || (after.cleanup?.fetchedAt ?? 0) - (before.cleanup?.fetchedAt ?? 0) > WidgetPlanner.cleanupFresh {
      kinds.insert(cleanup)
    }
    // Its counts move with every upload, which the view reads from the upload extension's file: only a new state redraws it.
    if before.backup?.state != after.backup?.state || before.backup?.reason != after.backup?.reason || (before.backup == nil) != (after.backup == nil) {
      kinds.insert(backup)
    }
    return kinds
  }

  private static func figures(_ cleanup: ShelfCleanup) -> ShelfCleanup {
    var figures = cleanup
    figures.fetchedAt = 0
    return figures
  }
}

extension ShelfLink {
  /// Where a tap on `photo` of the set `key` goes: a memory's opens the memory, a collection's opens the photo within it (so that
  /// one outside the main timeline, archived or someone else's, opens too), the others' the photo.
  public static func of(_ photo: RemoteId, memory: RemoteId?, in key: ShelfKey) -> ShelfLink {
    if let memory { return .memory(memory) }
    guard key.source.family != nil else { return .photo(photo) }
    return ShelfLink(path: "asset?id=\(photo)&in=\(key.source.identity)")
  }
}
