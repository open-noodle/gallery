import CoreModel
import Foundation

/// What a widget is about, by its identity: one string, the same in the shelf, the wishes, the widget state, the widgets'
/// settings and the shared fixtures (`specs/2026-12-15-native-widgets-design.md`, "The model: source × view"). An identity
/// this build does not know reads as `unknown`, which a widget shows as not found, never as another source.
public enum WidgetSource: Hashable, Sendable {
  /// Whose birthdays: everyone's the People page shows, the favorites', or one Space's.
  public enum Birthdays: Hashable, Sendable {
    case favorites
    case space(RemoteId)
  }

  case all, favorites, memories
  case album(RemoteId)
  case space(RemoteId)
  /// Every Space the viewer is in.
  case spaces
  case person(RemoteId)
  case spacePerson(space: RemoteId, person: RemoteId)
  case birthdays(Birthdays?)
  /// This phone's backup.
  case backup
  case cleanup
  case feed
  /// Reserved (Batch 4).
  case place(String)
  case unknown(String)

  public init(identity: String) {
    self = Self.parse(identity) ?? .unknown(identity)
  }

  /// A widget's stored setting: `all`, `favorites`, the bare id of an album (as the first widgets stored it), or an identity.
  public init(entity id: String) {
    if let album = RemoteId(id), album.description == id.lowercased() {
      self = .album(album)
    } else {
      self.init(identity: id)
    }
  }

  public var identity: String {
    switch self {
    case .all: "all"
    case .favorites: "favorites"
    case .memories: "memories"
    case let .album(id): "album:\(id)"
    case let .space(id): "space:\(id)"
    case .spaces: "spaces"
    case let .person(id): "person:\(id)"
    case let .spacePerson(space, person): "space-person:\(space):\(person)"
    case .birthdays(nil): "birthdays"
    case .birthdays(.favorites): "birthdays:favorites"
    case let .birthdays(.space(id)): "birthdays:space:\(id)"
    case .backup: "backup"
    case .cleanup: "cleanup"
    case .feed: "feed"
    case let .place(name): "place:\(name)"
    case let .unknown(text): text
    }
  }

  /// Its photos' set on the shelf; nil for a source that has none.
  public var shelfKey: ShelfKey? {
    switch self {
    case .all: .all
    case .favorites: .favorites
    case .memories: .memories
    case let .album(id): .album(id)
    case let .space(id): .space(id)
    case let .person(id): .person(id)
    case let .spacePerson(space, person): .spacePerson(space: space, person: person)
    case .spaces, .birthdays, .backup, .cleanup, .feed, .place, .unknown: nil
    }
  }

  /// The family a widget can be set to it in, for a collection.
  public var family: ShelfCollection.Family? {
    switch self {
    case .album: .album
    case .space: .space
    case .person, .spacePerson: .person
    default: nil
    }
  }

  private static func parse(_ text: String) -> WidgetSource? {
    switch text {
    case "all": return .all
    case "favorites": return .favorites
    case "memories": return .memories
    case "spaces": return .spaces
    case "birthdays": return .birthdays(nil)
    case "birthdays:favorites": return .birthdays(.favorites)
    case "backup": return .backup
    case "cleanup": return .cleanup
    case "feed": return .feed
    default: break
    }
    guard let colon = text.firstIndex(of: ":") else { return nil }
    let prefix = text[..<colon], rest = String(text[text.index(after: colon)...])
    func id(_ text: String) -> RemoteId? { RemoteId(text) }
    switch prefix {
    case "album": return id(rest).map { .album($0) }
    case "space": return id(rest).map { .space($0) }
    case "person": return id(rest).map { .person($0) }
    case "space-person":
      let parts = rest.split(separator: ":", omittingEmptySubsequences: false)
      guard parts.count == 2, let space = id(String(parts[0])), let person = id(String(parts[1])) else { return nil }
      return .spacePerson(space: space, person: person)
    case "birthdays":
      guard rest.hasPrefix("space:") else { return nil }
      return id(String(rest.dropFirst(6))).map { .birthdays(.space($0)) }
    case "place": return rest.isEmpty ? nil : .place(rest)
    default: return nil
    }
  }
}

/// A photo frame's place in its photos: the order's seed, when its timeline began and how far it was moved. Kept per kind,
/// source and size, since WidgetKit gives a widget no id of its own: two widgets alike share it.
public struct WidgetState: Hashable, Sendable, Codable {
  public var seed: UInt64
  /// Epoch milliseconds.
  public var start: Int64
  /// Photos moved forward (next) or back (previous).
  public var offset: Int

  public init(seed: UInt64, start: Int64, offset: Int = 0) {
    self.seed = seed
    self.start = start
    self.offset = offset
  }

  /// Below 2^53, so that any JSON reader keeps it exactly.
  public static func newSeed() -> UInt64 { UInt64.random(in: 0..<(1 << 53)) }
}

public struct WidgetStateKey: Hashable, Sendable {
  public var kind: String
  public var identity: String
  /// The system's name of the size (`systemSmall`, ...).
  public var family: String

  public init(kind: String, identity: String, family: String) {
    self.kind = kind
    self.identity = identity
    self.family = family
  }

  public var text: String { "\(kind)|\(identity)|\(family)" }
}
