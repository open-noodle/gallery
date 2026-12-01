import Foundation

// Filtering and ordering of the Spaces grid and a space's linked albums. Same rules as the Flutter app's
// `collection_sort.dart`, which `fixtures/collection_sort` records.

public enum SortOrder: String, Sendable {
  case asc, desc
  public var reversed: SortOrder { self == .asc ? .desc : .asc }
}

/// Declaration order is menu order. `storeIndex` and the raw value are what a setting stores, so neither changes once
/// shipped; `label` is a translation key.
public enum SpaceAlbumSortMode: String, CaseIterable, Sendable {
  case name, photoCount, recentlyUpdated, dateCreated, mostRecentPhoto, oldestPhoto, recentlyLinked

  public var storeIndex: Int {
    switch self {
    case .name: 0
    case .photoCount: 1
    case .recentlyLinked: 2
    case .recentlyUpdated: 3
    case .dateCreated: 4
    case .mostRecentPhoto: 5
    case .oldestPhoto: 6
    }
  }

  public var label: String {
    switch self {
    case .name: "sort_title"
    case .photoCount: "sort_items"
    case .recentlyUpdated: "sort_modified"
    case .dateCreated: "sort_created"
    case .mostRecentPhoto: "sort_recent"
    case .oldestPhoto: "sort_oldest"
    case .recentlyLinked: "sort_recently_linked"
    }
  }

  public var defaultOrder: SortOrder { self == .name ? .asc : .desc }
  public func order(reverse: Bool) -> SortOrder { reverse ? defaultOrder.reversed : defaultOrder }
}

public enum SpaceSortMode: String, CaseIterable, Sendable {
  case name, recentActivity, dateCreated, members, photos

  public var storeIndex: Int {
    switch self {
    case .name: 0
    case .recentActivity: 1
    case .dateCreated: 2
    case .members: 3
    case .photos: 4
    }
  }

  public var label: String {
    switch self {
    case .name: "name"
    case .recentActivity: "sort_recent_activity"
    case .dateCreated: "sort_date_created"
    case .members: "sort_members"
    case .photos: "sort_photos"
    }
  }

  public var defaultOrder: SortOrder { self == .name ? .asc : .desc }
  public func order(reverse: Bool) -> SortOrder { reverse ? defaultOrder.reversed : defaultOrder }
}

public struct SpaceAlbumItem: Sendable {
  public let id: String
  public let name: String
  public let description: String?
  public let assetCount: Int
  public let linkedAt: Date
  public let updatedAt: Date
  public let createdAt: Date
  public let startDate: Date?
  public let endDate: Date?

  public init(
    id: String, name: String, description: String?, assetCount: Int, linkedAt: Date, updatedAt: Date, createdAt: Date,
    startDate: Date?, endDate: Date?
  ) {
    self.id = id
    self.name = name
    self.description = description
    self.assetCount = assetCount
    self.linkedAt = linkedAt
    self.updatedAt = updatedAt
    self.createdAt = createdAt
    self.startDate = startDate
    self.endDate = endDate
  }
}

/// A server field that is absent and one that is null both arrive as nil. `updatedAt` is nil when the server sent none.
public struct SpaceItem: Sendable {
  public let id: String
  public let name: String
  public let createdAt: Date
  public let updatedAt: Date?
  public let lastActivityAt: Date?
  public let memberCount: Int?
  public let assetCount: Int?

  public init(
    id: String, name: String, createdAt: Date, updatedAt: Date?, lastActivityAt: Date?, memberCount: Int?, assetCount: Int?
  ) {
    self.id = id
    self.name = name
    self.createdAt = createdAt
    self.updatedAt = updatedAt
    self.lastActivityAt = lastActivityAt
    self.memberCount = memberCount
    self.assetCount = assetCount
  }

  var activity: Date { lastActivityAt ?? updatedAt ?? createdAt }
}

/// Swift compares strings by canonical equivalence, where "é" written in two ways is equal. Dart compares UTF-16 units,
/// and the order must be the same in every app.
func utf16Order(_ a: String, _ b: String) -> Int {
  for (x, y) in zip(a.utf16, b.utf16) where x != y { return x < y ? -1 : 1 }
  return a.utf16.count - b.utf16.count
}

private func byName(_ a: String, _ b: String) -> Int { utf16Order(a.lowercased(), b.lowercased()) }

private func compare<T: Comparable>(_ a: T, _ b: T) -> Int { a < b ? -1 : a > b ? 1 : 0 }

private func compareKnown(_ a: Date?, _ b: Date?) -> Int {
  guard let a, let b else { return 0 }
  return compare(a, b)
}

/// Dart's `String.trim`: Unicode White_Space plus the byte order mark.
private func dartTrim(_ text: String) -> String {
  func isSpace(_ c: Unicode.Scalar) -> Bool { c.properties.isWhitespace || c.value == 0xFEFF }
  var s = text.unicodeScalars[...]
  while let c = s.first, isSpace(c) { s.removeFirst() }
  while let c = s.last, isSpace(c) { s.removeLast() }
  return String(s)
}

/// Case-insensitive, trimmed, literal substring of UTF-16 units; no diacritic folding. An absent field never matches.
private func matches(_ fields: [String?], _ query: String) -> Bool {
  let q = Array(dartTrim(query).lowercased().utf16)
  if q.isEmpty { return true }
  return fields.contains { field in
    guard let text = field.map({ Array($0.lowercased().utf16) }), text.count >= q.count else { return false }
    return (0...(text.count - q.count)).contains { text[$0..<($0 + q.count)].elementsEqual(q) }
  }
}

/// Albums with no photo dates sort last in both directions. Nil defers to the caller: both missing is a tie, both present
/// is a real comparison. Each photo-date mode checks its own field.
private func unknownDateLast(_ a: Date?, _ b: Date?) -> Int? {
  switch (a, b) {
  case (nil, .some): 1
  case (.some, nil): -1
  default: nil
  }
}

public func filterAndSort(
  _ items: [SpaceAlbumItem], query: String, mode: SpaceAlbumSortMode, reverse: Bool
) -> [SpaceAlbumItem] {
  let sign = mode.order(reverse: reverse) == .asc ? 1 : -1
  func order(_ a: SpaceAlbumItem, _ b: SpaceAlbumItem) -> Int {
    let unknown: Int? = switch mode {
    case .mostRecentPhoto: unknownDateLast(a.endDate, b.endDate)
    case .oldestPhoto: unknownDateLast(a.startDate, b.startDate)
    default: nil
    }
    if let unknown { return unknown }
    let c = switch mode {
    case .name: byName(a.name, b.name)
    case .photoCount: compare(a.assetCount, b.assetCount)
    case .recentlyLinked: compare(a.linkedAt, b.linkedAt)
    case .recentlyUpdated: compare(a.updatedAt, b.updatedAt)
    case .dateCreated: compare(a.createdAt, b.createdAt)
    case .mostRecentPhoto: compareKnown(a.endDate, b.endDate)
    case .oldestPhoto: compareKnown(a.startDate, b.startDate)
    }
    if c != 0 { return sign * c }
    let n = byName(a.name, b.name)
    return n != 0 ? n : utf16Order(a.id, b.id)
  }
  return items.filter { matches([$0.name, $0.description], query) }.sorted { order($0, $1) < 0 }
}

public func filterAndSort(_ items: [SpaceItem], query: String, mode: SpaceSortMode, reverse: Bool) -> [SpaceItem] {
  let sign = mode.order(reverse: reverse) == .asc ? 1 : -1
  func order(_ a: SpaceItem, _ b: SpaceItem) -> Int {
    let c = switch mode {
    case .name: byName(a.name, b.name)
    case .recentActivity: compare(a.activity, b.activity)
    case .dateCreated: compare(a.createdAt, b.createdAt)
    case .members: compare(a.memberCount ?? 0, b.memberCount ?? 0)
    case .photos: compare(a.assetCount ?? 0, b.assetCount ?? 0)
    }
    if c != 0 { return sign * c }
    let n = byName(a.name, b.name)
    return n != 0 ? n : utf16Order(a.id, b.id)
  }
  return items.filter { matches([$0.name], query) }.sorted { order($0, $1) < 0 }
}
