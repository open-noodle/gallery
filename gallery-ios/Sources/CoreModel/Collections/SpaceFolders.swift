import Foundation

// A space's album folders (19), from `space_album_folders.dart`. Sync orders nothing, so a parent that is missing, itself or
// part of a ring is an ordinary state: nothing here fails or loops on one.

public struct SpaceFolder: Hashable, Sendable {
  public let id: String
  public let name: String
  public let parent: String?
  public init(id: String, name: String, parent: String?) {
    self.id = id
    self.name = name
    self.parent = parent
  }
}

public struct FolderAlbum: Hashable, Sendable {
  public let id: String
  public let name: String
  public let description: String?
  public let folder: String?
  /// It has a photo this space shows.
  public let hasCover: Bool
  /// Its newest photo's day, else its own last change.
  public let recency: Date
  public init(id: String, name: String, description: String?, folder: String?, hasCover: Bool, recency: Date) {
    self.id = id
    self.name = name
    self.description = description
    self.folder = folder
    self.hasCover = hasCover
    self.recency = recency
  }
}

public struct SpaceFolders: Sendable {
  public static let previewCount = 4

  public struct Summary: Hashable, Sendable {
    /// Below it at any depth.
    public let albumCount: Int
    /// The most recent of those with a cover.
    public let previews: [FolderAlbum]
  }

  public let folders: [SpaceFolder]
  public let albums: [FolderAlbum]
  private let byId: [String: SpaceFolder]
  private let children: [String: [String]]
  private let roots: Set<String>

  public init(_ folders: [SpaceFolder], _ albums: [FolderAlbum]) {
    self.folders = folders
    self.albums = albums
    let byId = Dictionary(folders.map { ($0.id, $0) }) { $1 }
    self.byId = byId
    var children: [String: [String]] = [:]
    for folder in folders {
      if let parent = folder.parent, parent != folder.id { children[parent, default: []].append(folder.id) }
    }
    self.children = children
    // A member of a ring is a root, so that what hangs below it still nests normally.
    roots = Set(folders.filter { folder in
      guard let parent = folder.parent, byId[parent] != nil else { return true }
      return Self.chain(byId, from: parent).contains { $0.id == folder.id }
    }.map(\.id))
  }

  /// Upwards from a folder, itself first, each once.
  private static func chain(_ byId: [String: SpaceFolder], from id: String) -> [SpaceFolder] {
    var seen: Set<String> = [], out: [SpaceFolder] = []
    var current = byId[id]
    while let folder = current, seen.insert(folder.id).inserted {
      out.append(folder)
      current = folder.parent.flatMap { byId[$0] }
    }
    return out
  }

  /// From the top down to the folder.
  public func path(_ id: String?) -> [SpaceFolder] { id.map { Self.chain(byId, from: $0).reversed() } ?? [] }

  /// What a level shows. An album whose folder has not come yet is at the top, not gone.
  public func contents(of id: String?) -> (folders: [SpaceFolder], albums: [FolderAlbum]) {
    if let id, byId[id] == nil { return ([], []) }
    let shown = folders.filter { id == nil ? roots.contains($0.id) : $0.parent == id && $0.id != id }
    return (shown, albums.filter { $0.folder.flatMap { byId[$0] == nil ? nil : $0 } == id })
  }

  private func below(_ id: String) -> Set<String> {
    var seen: Set<String> = [], open = [id]
    while let next = open.popLast() {
      if seen.insert(next).inserted { open += children[next] ?? [] }
    }
    return seen
  }

  /// One pass for all tiles of a level.
  public func summaries() -> [String: Summary] {
    let inFolder = Dictionary(grouping: albums.filter { $0.folder != nil }) { $0.folder ?? "" }
    return Dictionary(folders.map { folder in
      let mine = below(folder.id).flatMap { inFolder[$0] ?? [] }
      let previews = mine.filter(\.hasCover).sorted {
        $0.recency == $1.recency ? utf16Order($0.id, $1.id) < 0 : $0.recency > $1.recency
      }
      return (folder.id, Summary(albumCount: mine.count, previews: Array(previews.prefix(Self.previewCount))))
    }) { $1 }
  }

  public func isDescendant(_ id: String, of ancestor: String) -> Bool {
    id != ancestor && byId[ancestor] != nil && Self.chain(byId, from: id).dropFirst().contains { $0.id == ancestor }
  }

  /// Albums by name or description, each with where it is. A blank query searches nothing.
  public func search(_ typed: String) -> [(album: FolderAlbum, path: [String])] {
    let query = Array(dartTrim(typed).lowercased().utf16)
    guard !query.isEmpty else { return [] }
    return albums.filter { album in
      [album.name, album.description ?? ""].contains { Array($0.lowercased().utf16).containsRun(query) }
    }.map { ($0, path($0.folder).map(\.name)) }
  }
}
