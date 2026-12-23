import GalleryStrings
import HomeWidgets
import UIKit

// The app icon's shortcuts (`specs/2026-12-15-native-widgets-design.md`, "iOS app shortcuts"): Search, the Space with the most new
// photos, Back up now and On this day, set again whenever the Spaces' counts, the account or the language change, and followed as
// the app's own links.

@MainActor
enum AppShortcuts {
  private static var shown: [QuickShortcut]?
  private static var language: String?

  /// Sets them, unless they are what is set already.
  static func show(_ items: [QuickShortcut], strings: Strings) {
    guard items != shown || strings.locale.tag != language else { return }
    shown = items
    language = strings.locale.tag
    let prefix = Bundle.main.bundleIdentifier ?? "gallery"
    UIApplication.shared.shortcutItems = items.map { item in
      UIApplicationShortcutItem(
        type: item.type(prefix: prefix), localizedTitle: say(item.title, strings), localizedSubtitle: item.subtitle.map { say($0, strings) },
        icon: UIApplicationShortcutIcon(systemImageName: item.symbol), userInfo: item.userInfo as [String: NSSecureCoding]
      )
    }
  }

  private static func say(_ saying: WidgetSaying, _ strings: Strings) -> String {
    if let said = saying.said { return said }
    guard let name = saying.key, let key = S.named(name) else { return saying.key ?? "" }
    return strings.text(key, saying.arguments.compactMapValues { value -> Argument? in
      switch value {
      case let .number(n): .number(n)
      case let .text(t): .text(t)
      default: nil
      }
    })
  }

  /// A shortcut the system hands back: the app's link, kept until the screen takes it (it may not be up yet).
  @discardableResult
  static func follow(_ item: UIApplicationShortcutItem) -> Bool {
    guard let link = QuickShortcut.link(type: item.type, userInfo: item.userInfo) else { return false }
    GalleryIntentLinks.open(GalleryIntentLinks.url(link.path))
    return true
  }
}

/// The main window's scene: its only work is the icon's shortcuts, on a cold launch (`connectionOptions`) and while running.
/// SwiftUI keeps drawing the window; the external display has its own scene (`ExternalSceneDelegate`).
final class MainSceneDelegate: NSObject, UIWindowSceneDelegate {
  func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
    guard let item = options.shortcutItem else { return }
    MainActor.assumeIsolated { _ = AppShortcuts.follow(item) }
  }

  func windowScene(
    _ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem, completionHandler: @escaping (Bool) -> Void
  ) {
    completionHandler(MainActor.assumeIsolated { AppShortcuts.follow(shortcutItem) })
  }
}
