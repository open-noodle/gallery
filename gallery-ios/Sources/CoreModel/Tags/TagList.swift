// The Tags page's list: every tag of the viewer and of the spaces on their timeline, as a tree by their paths (`Trips/Ski`).

/// One tag path. Two people may each have a tag of the same path, which is one entry with both ids, the viewer's own first.
public struct TagEntry: Hashable, Sendable, Identifiable {
  /// The whole path, `Parent/Child`.
  public let value: String
  public let ids: [RemoteId]
  /// Its photos with those of the tags under it; nil where the server does not say.
  public let count: Int?
  public let cover: RemoteId?

  public init(_ value: String, ids: [RemoteId], count: Int? = nil, cover: RemoteId? = nil) {
    self.value = value
    self.ids = ids
    self.count = count
    self.cover = cover
  }

  public var id: String { value }
  /// Its last part.
  public var name: String { TagList.split(value).name }
  /// The path above it; nil at the top.
  public var parent: String? { TagList.split(value).parent }
}

/// The tags by level, each level by name.
public struct TagList: Hashable, Sendable {
  public let all: [TagEntry]
  private let levels: [String: [TagEntry]]
  private let entries: [String: TagEntry]

  public init(_ tags: [TagEntry]) {
    var entries: [String: TagEntry] = [:]
    for tag in tags where !tag.value.isEmpty { entries[tag.value] = tag }
    // A level nobody listed, as an older server leaves out of somebody else's tags: it stands for the tags under it.
    let listed = Set(entries.keys)
    for tag in tags {
      var above = tag.parent
      while let path = above, !listed.contains(path) {
        let ids = entries[path]?.ids ?? []
        entries[path] = TagEntry(path, ids: ids + tag.ids.filter { !ids.contains($0) })
        above = Self.split(path).parent
      }
    }
    self.entries = entries
    all = sortedByFoldedName(entries.values.sorted { $0.value < $1.value }) { $0.value }
    levels = Dictionary(grouping: all) { $0.parent ?? "" }.mapValues { sortedByFoldedName($0) { $0.name } }
  }

  public var isEmpty: Bool { all.isEmpty }
  public subscript(_ path: String) -> TagEntry? { entries[path] }

  /// The tags right under `path`; the first level without one.
  public func level(_ path: String? = nil) -> [TagEntry] { levels[path ?? ""] ?? [] }

  /// What the page of `path` lists for what is typed: its level, or every tag under it that matches by its whole path.
  public func matching(_ typed: String, under path: String? = nil) -> [TagEntry] {
    guard !Fuzzy.words(typed).isEmpty else { return level(path) }
    return ListMatch.kept(path.map { p in all.filter { $0.value.hasPrefix(p + "/") } } ?? all, typed) { [$0.value] }
  }

  /// Collections' few: those with the most photos first, by name where the server does not count.
  public func top(_ most: Int) -> [TagEntry] {
    let level = level()
    return Array(level.enumerated().sorted { ($1.element.count ?? 0, $0.offset) < ($0.element.count ?? 0, $1.offset) }.map(\.element).prefix(most))
  }

  static func split(_ path: String) -> (parent: String?, name: String) {
    guard let slash = path.lastIndex(of: "/"), slash != path.startIndex else { return (nil, path) }
    return (String(path[..<slash]), String(path[path.index(after: slash)...]))
  }
}
