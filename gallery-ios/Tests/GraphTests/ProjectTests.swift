import Foundation
import Testing

/// What the app's targets may do, as `project.yml` says it, and what the app does with what others send.
struct ProjectTests {
  private static let project = (try? String(contentsOf: GraphTests.root.appendingPathComponent("project.yml"), encoding: .utf8)) ?? ""

  /// From the target's name to the next one.
  private func target(_ name: String) -> String {
    let lines = Self.project.split(separator: "\n", omittingEmptySubsequences: false)
    guard let start = lines.firstIndex(of: "  \(name):") else { return "" }
    let rest = lines[(start + 1)...]
    let end = rest.firstIndex { !$0.hasPrefix("   ") && !$0.isEmpty } ?? rest.endIndex
    return rest[..<end].joined(separator: "\n")
  }

  /// Token, proxy headers, the certificate with its password, cookies: an app group is a keychain group too.
  @Test func noExtensionReadsTheAppsKeychain() {
    let app = target("GalleryPreview")
    #expect(app.contains("KeychainGroup: $(AppIdentifierPrefix)$(APP_ID)\n") && app.contains("keychain-access-groups: [$(AppIdentifierPrefix)$(APP_ID)]"))
    for name in ["Widgets", "Share", "BackgroundUpload"] {
      let text = target(name)
      #expect(text.contains("entitlements:") && !text.contains("keychain"), "\(name)")
    }
    #expect(!Self.project.contains("*shared"))
  }

  /// OAuth comes back through the system's sheet alone; another app may claim the app's own scheme.
  @Test func noLinkFromOutsideEndsASignIn() throws {
    #expect(!target("GalleryPreview").contains("app.immich"))
    for folder in ["App", "Sources/FeatureConnect"] {
      let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        let source = try String(contentsOf: file, encoding: .utf8)
        #expect(!source.contains("onOpenURL") || !source.contains("oauthAnswered"), "\(file.lastPathComponent)")
        #expect(!source.contains("#Preview") && !source.contains("#if DEBUG"), "\(file.lastPathComponent)")
      }
    }
  }
}
