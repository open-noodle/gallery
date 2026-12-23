import CoreModel
import Foundation

// Quick actions (`specs/2026-12-15-native-widgets-design.md`, "8. Quick actions") and the app's home-screen shortcuts ("iOS app
// shortcuts"). The shared cases are `fixtures/widgets/quick.json`'s.

/// A door of the Quick actions widget: what it says and where it goes.
public struct QuickTile: Hashable, Sendable {
  public var id: String
  public var title: WidgetSaying
  public var link: ShelfLink
  public var symbol: String
}

public struct QuickPlan: Hashable, Sendable {
  /// Medium's search field, above the tiles.
  public var field: QuickTile?
  public var tiles: [QuickTile] = []
}

/// One of the app icon's shortcuts.
public struct QuickShortcut: Hashable, Sendable {
  public enum Kind: String, Hashable, Sendable, CaseIterable { case search, space, backup, memories }

  public var kind: Kind
  public var title: WidgetSaying
  public var subtitle: WidgetSaying?
  public var link: ShelfLink
  public var symbol: String

  /// The system's type for it: the app's identifier and the kind.
  public func type(prefix: String) -> String { "\(prefix).\(kind.rawValue)" }

  /// What it carries, for the system to hand back.
  public var userInfo: [String: String] { ["link": link.path] }

  /// Where a shortcut the system hands back goes: the kind's own link, and for a Space the Space it named. A kind or a link this
  /// build does not know goes nowhere, never to another screen.
  public static func link(type: String, userInfo: [String: Any]?) -> ShelfLink? {
    guard let name = type.split(separator: ".").last, let kind = Kind(rawValue: String(name)) else { return nil }
    switch kind {
    case .search: return .search
    case .backup: return .backUpNow
    case .memories: return .today
    case .space:
      guard let path = userInfo?["link"] as? String, path.hasPrefix("space?id="),
            let id = RemoteId(String(path.dropFirst("space?id=".count))) else { return nil }
      return .space(id)
    }
  }
}

extension ShelfLink {
  /// Search, with the keyboard up.
  public static let search = ShelfLink(path: "search")
  /// Today's memories.
  public static let today = ShelfLink(path: "memory")
}

extension WidgetPlanner {
  /// The four doors, the same at every size; medium adds the search field above them. The widget reads no shelf: a link opens
  /// sign-in first where nobody is signed in.
  public static func quick(family: String) -> QuickPlan {
    let tiles = [
      QuickTile(id: "search", title: WidgetSaying("search"), link: .search, symbol: "magnifyingglass"),
      QuickTile(id: "spaces", title: WidgetSaying("spaces"), link: .spaces, symbol: "person.2"),
      QuickTile(id: "backup", title: WidgetSaying("widget_backup_tile"), link: .backup, symbol: "icloud.and.arrow.up"),
      QuickTile(id: "memories", title: WidgetSaying("memories"), link: .today, symbol: "sparkles"),
    ]
    let field = family == "systemMedium"
      ? QuickTile(id: "field", title: WidgetSaying("search_your_photos"), link: .search, symbol: "magnifyingglass") : nil
    return QuickPlan(field: field, tiles: tiles)
  }

  /// The shortcuts from the shelf: its listed Spaces with their facts. Waiting, no Space is named; signed out, none.
  public static func shortcuts(_ contents: ShelfContents) -> [QuickShortcut] {
    switch contents {
    case .signedOut: return shortcuts(spaces: nil)
    case .waiting: return shortcuts(spaces: [])
    case let .ready(shelf):
      return shortcuts(spaces: shelf.collections.compactMap { one in
        guard one.family == .space, case let .space(id) = WidgetSource(identity: one.identity), let facts = shelf.facts[one.identity] else {
          return nil
        }
        return (id, facts)
      })
    }
  }

  /// Search, the Space with the most new photos, Back up now, On this day; `nil` is signed out, with none.
  public static func shortcuts(spaces: [(id: RemoteId, facts: ShelfFacts)]?) -> [QuickShortcut] {
    guard let spaces else { return [] }
    var items = [QuickShortcut(kind: .search, title: WidgetSaying("search"), link: .search, symbol: "magnifyingglass")]
    if let (id, facts, count) = busiest(spaces) {
      items.append(QuickShortcut(
        kind: .space, title: WidgetSaying(said: facts.name ?? ""), subtitle: WidgetSaying("widget_quick_space_new", ["count": .number(count)]),
        link: .space(id), symbol: "person.2"
      ))
    }
    items.append(QuickShortcut(kind: .backup, title: WidgetSaying("widget_backup_now"), link: .backUpNow, symbol: "icloud.and.arrow.up"))
    items.append(QuickShortcut(kind: .memories, title: WidgetSaying("widget_on_this_day"), link: .today, symbol: "sparkles"))
    return items
  }

  /// The Space with the most new photos, one never opened included (all of it is new to them). A tie goes to the latest activity
  /// (none last), then the name ignoring case, then the id.
  static func busiest(_ spaces: [(id: RemoteId, facts: ShelfFacts)]) -> (RemoteId, ShelfFacts, Int)? {
    let counted = spaces.compactMap { id, facts -> (RemoteId, ShelfFacts, Int)? in
      guard let count = facts.newCount, count > 0 else { return nil }
      return (id, facts, count)
    }
    return counted.min { a, b in
      if a.2 != b.2 { return a.2 > b.2 }
      if a.1.lastActivityAt != b.1.lastActivityAt {
        guard let atA = a.1.lastActivityAt else { return false }
        guard let atB = b.1.lastActivityAt else { return true }
        return atA > atB
      }
      let nameA = (a.1.name ?? "").lowercased(), nameB = (b.1.name ?? "").lowercased()
      if nameA != nameB { return nameA < nameB }
      return a.0.description < b.0.description
    }
  }
}

/// A link to follow once the app's screen asks for it: an intent or a shortcut may come before the screen is up (a cold launch),
/// or while it is (told by `notification`).
@MainActor
public final class LinkInbox {
  public static let shared = LinkInbox()
  public let notification = Notification.Name("GalleryLinkInbox")
  private var waiting: URL?

  public init() {}

  /// The last one wins.
  public func open(_ url: URL) {
    waiting = url
    NotificationCenter.default.post(name: notification, object: self)
  }

  /// The link waiting, once.
  public func take() -> URL? {
    defer { waiting = nil }
    return waiting
  }
}
