import CoreModel
import Foundation

/// Declaration order is menu order, the raw value what a setting stores.
public enum AlbumSortMode: String, CaseIterable, Codable, Sendable {
  case title, photoCount, lastModified, created, mostRecent, oldest

  public var defaultOrder: CoreModel.SortOrder { self == .title || self == .oldest ? .asc : .desc }
}

public struct AlbumSort: Hashable, Sendable {
  public var mode: AlbumSortMode
  public var reverse: Bool

  public init(_ mode: AlbumSortMode = .mostRecent, reverse: Bool = false) {
    self.mode = mode
    self.reverse = reverse
  }

  public var order: CoreModel.SortOrder { reverse ? mode.defaultOrder.reversed : mode.defaultOrder }

  /// The one that is chosen already turns around; another begins as it comes (`album_selector.widget.dart`).
  public func choosing(_ mode: AlbumSortMode) -> AlbumSort { AlbumSort(mode, reverse: mode == self.mode && !reverse) }
}

public enum AlbumFilter: String, CaseIterable, Sendable { case all, sharedWithMe, mine }

/// Albums whose name or description holds `query`, and that are whose `filter` says. A role that has not arrived is not the
/// viewer's own.
public func filterAlbums(_ albums: [Album], query: String, _ filter: AlbumFilter = .all) -> [Album] {
  let words = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
  return albums.filter { album in
    let isWanted = switch filter {
    case .all: true
    case .mine: album.isOwned
    case .sharedWithMe: !album.isOwned
    }
    return isWanted && (words.isEmpty || album.name.lowercased().contains(words) || album.description.lowercased().contains(words))
  }
}

/// Ties by name; an album without photos is last when ordered by those, whichever way. Pinned ones come first, each part in its
/// order (`RemoteAlbumService.sortAlbums`).
public func sortAlbums(_ albums: [Album], _ sort: AlbumSort) -> [Album] {
  let sign = sort.order == .asc ? 1 : -1
  func compare<T: Comparable>(_ a: T, _ b: T) -> Int { a < b ? -1 : a > b ? 1 : 0 }
  func byDate(_ a: Int64?, _ b: Int64?) -> Int {
    guard let a, let b else { return compare(a == nil ? 1 : 0, b == nil ? 1 : 0) }
    return sign * compare(a, b)
  }
  func name(_ a: Album, _ b: Album) -> Int { utf16Order(a.name.lowercased(), b.name.lowercased()) }
  func order(_ a: Album, _ b: Album) -> Int {
    let first = switch sort.mode {
    case .title: sign * name(a, b)
    case .photoCount: sign * compare(a.photos, b.photos)
    case .lastModified: sign * compare(a.updatedAt, b.updatedAt)
    case .created: sign * compare(a.createdAt, b.createdAt)
    case .mostRecent: byDate(a.lastAt, b.lastAt)
    case .oldest: byDate(a.firstAt, b.firstAt)
    }
    if first != 0 { return first }
    let second = name(a, b)
    return second != 0 ? second : utf16Order("\(a.id)", "\(b.id)")
  }
  let sorted = albums.sorted { order($0, $1) < 0 }
  return sorted.filter(\.isPinned) + sorted.filter { !$0.isPinned }
}

// MARK: List search

/// The list's search: by name, description or tag, by fuzzy matching, and of the owners chosen with "@" (either of them), in the
/// list's own order. An album whose owner has not been synced is nobody's.
public func searchAlbums(_ albums: [Album], _ query: ListQuery, tags: AlbumTags? = nil) -> [Album] {
  let owners = Set(query.tokens.map(\.id))
  let theirs = owners.isEmpty ? albums : albums.filter { album in album.owner.map { owners.contains("\($0.id)") } ?? false }
  return ListMatch.kept(theirs, query.words) { [$0.name, $0.description] + (tags?.on($0.id).map(\.value) ?? []) }
}

/// The owners "@" offers, each once with how many albums are theirs.
public func albumOwners(_ albums: [Album]) -> [ListPerson] {
  ListMatch.people(albums) { album in album.owner.map { [ListToken(id: "\($0.id)", name: $0.name)] } ?? [] }
}
