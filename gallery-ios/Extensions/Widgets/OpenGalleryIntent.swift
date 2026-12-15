import AppIntents
import Foundation

// Compiled into the app and the widget extension; the system runs it in the app, which follows the app's own link, so
// the Backup widget's and the control's "Back up now" bring the app forward on the backup sheet with a run started (`specs/2026-12-15-native-widgets-design.md`,
// "System surfaces").

/// What a widget's or a control's button opens.
enum GalleryTarget: String, AppEnum {
  case backup

  static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "widget_open_screen_ios") }
  static var caseDisplayRepresentations: [GalleryTarget: DisplayRepresentation] { [.backup: "backup"] }

  /// The app's own link for it, as `DeepLinkParser` reads it.
  var link: String {
    switch self {
    case .backup: "backup?now=1"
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

/// Where the app takes an intent's link: kept until its scene asks, since an intent may run before the scene is up.
@MainActor
enum GalleryIntentLinks {
  static let notification = Notification.Name("GalleryIntentLink")
  private static var waiting: URL?

  static func open(_ url: URL) {
    waiting = url
    NotificationCenter.default.post(name: notification, object: nil)
  }

  /// The link waiting, once.
  static func take() -> URL? {
    defer { waiting = nil }
    return waiting
  }
}

extension GalleryTarget {
  /// The scheme is the widget extension's `DeepLinkScheme`, or the first the app registers.
  var url: URL {
    let info = Bundle.main.infoDictionary ?? [:]
    let types = info["CFBundleURLTypes"] as? [[String: Any]]
    let registered = types?.first?["CFBundleURLSchemes"] as? [String]
    let scheme = (info["DeepLinkScheme"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? registered?.first ?? "noodle-gallery-preview"
    return URL(string: "\(scheme)://\(link)") ?? URL(string: "noodle-gallery-preview://backup")!
  }
}
