import CoreModel
import CoreREST

/// Up or down: folders by name and photos by date, together, as Flutter's one toggle does (`folder.page.dart`).
public enum FolderOrder: String, Hashable, Sendable {
  case ascending, descending

  public var flipped: FolderOrder { self == .ascending ? .descending : .ascending }
}

/// A folder under another: its name as the server wrote it, its path, and how many folders are under it.
public struct FolderEntry: Hashable, Sendable, Identifiable {
  public let name: String
  public let path: String
  public let folders: Int

  /// Two spellings of one letter are two folders on the disk, which Swift's equality would take for one.
  public var id: [UInt16] { Array(path.utf16) }
}

/// Folders built from the server's list of the folders that hold photos (`FolderService.getFolderStructure`). A folder is
/// `/` and its names joined by `/`; the top is `/`. Names are kept exactly as the server sent them, whatever they hold, and
/// told apart by their UTF-16 units as Dart does: Swift's equality would make "é" written two ways one folder.
public struct FolderTree: Hashable, Sendable {
  public static let top = "/"
  /// A folder's path, as units, to the names of the folders directly under it, each once.
  private let children: [[UInt16]: [String]]

  public init(paths: [String]) {
    var children: [[UInt16]: [String]] = [:]
    var seen: Set<[UInt16]> = []
    for path in paths {
      var parent = Self.top
      for name in Self.names(path) {
        let child = Self.path(parent, name)
        if seen.insert(Array(child.utf16)).inserted { children[Array(parent.utf16), default: []].append(name) }
        parent = child
      }
    }
    self.children = children
  }

  public static let empty = FolderTree(paths: [])

  /// Whether there is such a folder. The top always is.
  public func has(_ path: String) -> Bool {
    guard let parent = Self.parent(path), let name = Self.names(path).last else { return true }
    return children[Array(parent.utf16)]?.contains { $0.utf16.elementsEqual(name.utf16) } == true
  }

  /// The folders directly under `path`, by name in `order`, compared as Dart compares (UTF-16 units).
  public func folders(in path: String, _ order: FolderOrder) -> [FolderEntry] {
    let names = (children[Array(path.utf16)] ?? []).sorted { a, b in
      let c = utf16Order(a, b)
      return order == .ascending ? c < 0 : c > 0
    }
    return names.map { name in
      let child = Self.path(path, name)
      return FolderEntry(name: name, path: child, folders: children[Array(child.utf16)]?.count ?? 0)
    }
  }

  /// A path's names. Empty ones (a leading, doubled or trailing slash) are no folder, as in Flutter. Split by scalar, as Dart
  /// splits by unit: a slash followed by an accent is one character to Swift, and still a slash on the disk.
  public static func names(_ path: String) -> [String] {
    path.unicodeScalars.split(separator: "/", omittingEmptySubsequences: true).map { String(String.UnicodeScalarView($0)) }
  }

  static func path(_ parent: String, _ name: String) -> String { parent == top ? "/" + name : parent + "/" + name }

  /// Nil for the top.
  public static func parent(_ path: String) -> String? {
    let names = names(path)
    if names.isEmpty { return nil }
    return names.dropLast().reduce(top) { Self.path($0, $1) }
  }

  /// What the server is asked for: the path without its first slash, or "/" for the top, as Flutter asks.
  public static func query(_ path: String) -> String {
    let names = names(path)
    return names.isEmpty ? top : names.joined(separator: "/")
  }

  /// The way from the top to `path`, both included: each step's name (nil for the top) and path.
  public static func crumbs(_ path: String) -> [FolderCrumb] {
    var out = [FolderCrumb(name: nil, path: top)]
    for name in names(path) { out.append(FolderCrumb(name: name, path: Self.path(out[out.count - 1].path, name))) }
    return out
  }
}

public struct FolderCrumb: Hashable, Sendable {
  /// Nil for the top, which the page names.
  public let name: String?
  public let path: String
}

/// Breadcrumbs that fit: the top and the folder itself always, the ones between folded in the middle, the nearer ancestors kept
/// longer than the farther ones.
public enum CrumbFold {
  public enum Step: Hashable, Sendable {
    case crumb(FolderCrumb)
    /// The crumbs folded here, in order, for a menu.
    case folded([FolderCrumb])
  }

  /// `room` is how many places there are, the fold taking one; a fold needs at least 3.
  public static func fold(_ crumbs: [FolderCrumb], room: Int) -> [Step] {
    guard crumbs.count > room else { return crumbs.map { .crumb($0) } }
    let shown = max(room, 3) - 1
    let head = max(1, shown / 2), tail = shown - head
    let start = crumbs.prefix(head).map { Step.crumb($0) }, end = crumbs.suffix(tail).map { Step.crumb($0) }
    return start + [.folded(Array(crumbs[head..<(crumbs.count - tail)]))] + end
  }
}

/// A folder's photos in `order` by date, as Flutter sorts them (`FolderService.getFolderAssets`); the same date by name, then
/// id, so that the order never depends on the server's.
public func sortedPhotos(_ photos: [FolderPhoto], _ order: FolderOrder) -> [FolderPhoto] {
  photos.sorted { a, b in
    if a.createdAt != b.createdAt { return order == .ascending ? a.createdAt < b.createdAt : a.createdAt > b.createdAt }
    let c = utf16Order(a.name, b.name)
    if c != 0 { return order == .ascending ? c < 0 : c > 0 }
    let x = a.id.description, y = b.id.description
    return order == .ascending ? x < y : x > y
  }
}
