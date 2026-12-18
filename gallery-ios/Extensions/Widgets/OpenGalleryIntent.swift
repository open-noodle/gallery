import AppIntents
import CoreModel
import Foundation
import HomeWidgets

// Compiled into the app and the widget extension; the system runs it in the app, which follows the app's own link, so
// the Backup widget's and the control's "Back up now" bring the app forward on the backup sheet with a run started (`specs/2026-12-15-native-widgets-design.md`,
// "System surfaces").

/// What a widget's or a control's button opens.
enum GalleryTarget: String, AppEnum {
  case backup
  /// Search with the keyboard up, the Spaces tab, today's memories (Quick actions' controls).
  case search, spaces, memories

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_open_screen_ios") }
  static var caseDisplayRepresentations: [GalleryTarget: DisplayRepresentation] {
    [.backup: "backup", .search: "search", .spaces: "spaces", .memories: "widget_on_this_day"]
  }

  /// The app's own link for it, as `DeepLinkParser` reads it.
  var link: String {
    switch self {
    case .backup: ShelfLink.backUpNow.path
    case .search: ShelfLink.search.path
    case .spaces: ShelfLink.spaces.path
    case .memories: ShelfLink.today.path
    }
  }
}

struct OpenGalleryIntent: OpenIntent {
  static var title: LocalizedStringResource { "widget_backup_now" }
  static var isDiscoverable: Bool { false }
  /// A widget's button runs it in the background otherwise: the app has to come forward with its sheet.
  static var supportedModes: IntentModes { .foreground(.immediate) }

  @Parameter(title: "widget_open_screen_ios")
  var target: GalleryTarget

  init() { target = .backup }

  init(_ target: GalleryTarget) { self.target = target }

  /// Run in the app, which it brings forward: the app follows the link as it follows any of its own. Elsewhere the link is
  /// opened.
  @MainActor
  func perform() async throws -> some IntentResult & OpensIntent {
    GalleryIntentLinks.open(target.url)
    return .result(opensIntent: OpenURLIntent(target.url))
  }
}

/// Where the app takes an intent's or a shortcut's link: kept until its scene asks, since one may come before the scene is up.
@MainActor
enum GalleryIntentLinks {
  static var notification: Notification.Name { LinkInbox.shared.notification }

  static func open(_ url: URL) { LinkInbox.shared.open(url) }

  /// The link waiting, once.
  static func take() -> URL? { LinkInbox.shared.take() }

  /// The scheme is the widget extension's `DeepLinkScheme`, or the first the app registers.
  nonisolated static var scheme: String {
    let info = Bundle.main.infoDictionary ?? [:]
    let types = info["CFBundleURLTypes"] as? [[String: Any]]
    let registered = types?.first?["CFBundleURLSchemes"] as? [String]
    return (info["DeepLinkScheme"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? registered?.first ?? "noodle-gallery-preview"
  }

  nonisolated static func url(_ link: String) -> URL {
    URL(string: "\(scheme)://\(link)") ?? URL(string: "noodle-gallery-preview://\(ShelfLink.spaces.path)")!
  }
}

// MARK: Open a Space (Control Center)

/// A Space the viewer is in, as the app listed it on the shelf, or all of them (the Spaces tab).
struct SpaceTarget: AppEntity {
  static let all = WidgetSource.spaces.identity

  /// `spaces`, or a Space's identity.
  let id: String
  let name: String

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_space") }
  static var defaultQuery: SpaceTargetQuery { SpaceTargetQuery() }
  var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }

  /// A Space's page; anything else is the Spaces tab, never another Space.
  var link: String {
    if case let .space(id) = WidgetSource(identity: id) { return ShelfLink.space(id).path }
    return ShelfLink.spaces.path
  }
}

struct SpaceTargetQuery: EntityStringQuery {
  func entities(for identifiers: [String]) async throws -> [SpaceTarget] {
    let known = Self.spaces()
    // One that is gone stays chosen; its link says so where the app opens it.
    return identifiers.map { id in known.first { $0.id == id } ?? SpaceTarget(id: id, name: id == SpaceTarget.all ? "" : "–") }
  }

  func suggestedEntities() async throws -> [SpaceTarget] { Self.spaces() }

  func entities(matching string: String) async throws -> [SpaceTarget] {
    let words = string.trimmingCharacters(in: .whitespaces)
    return words.isEmpty ? Self.spaces() : Self.spaces().filter { $0.name.localizedStandardContains(words) }
  }

  /// The Spaces on the shelf, which the app writes in the app group: the app and the extension read the same.
  static func spaces() -> [SpaceTarget] {
    let folder = ShelfFolder.appGroup(Bundle.main.object(forInfoDictionaryKey: "AppGroup") as? String)
    return (folder?.shelf()?.collections ?? []).filter { $0.family == .space }.map { SpaceTarget(id: $0.identity, name: $0.name) }
  }
}

/// Opens a Space, or the Spaces tab: run in the app, as `OpenGalleryIntent` is.
struct OpenSpaceIntent: OpenIntent {
  static var title: LocalizedStringResource { "widget_control_space_ios" }
  static var isDiscoverable: Bool { false }
  static var supportedModes: IntentModes { .foreground(.immediate) }

  @Parameter(title: "widget_space")
  var target: SpaceTarget

  init() { target = SpaceTarget(id: SpaceTarget.all, name: "") }

  init(_ target: SpaceTarget) { self.target = target }

  @MainActor
  func perform() async throws -> some IntentResult & OpensIntent {
    let url = GalleryIntentLinks.url(target.link)
    GalleryIntentLinks.open(url)
    return .result(opensIntent: OpenURLIntent(url))
  }
}

extension GalleryTarget {
  var url: URL { GalleryIntentLinks.url(link) }
}
