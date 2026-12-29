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

  /// Config/Signing.xcconfig for one `GALLERY_IDENTITY`: each `NAME = $(NAME_$(GALLERY_IDENTITY))` resolved.
  private func identity(_ name: String) throws -> [String: String] {
    let text = try String(contentsOf: GraphTests.root.appendingPathComponent("Config/Signing.xcconfig"), encoding: .utf8)
    var raw: [String: String] = [:]
    for line in text.split(separator: "\n") where !line.hasPrefix("//") && !line.hasPrefix("#") {
      let parts = line.split(separator: "=", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespaces) }
      if parts.count == 2 { raw[parts[0]] = parts[1] }
    }
    raw["GALLERY_IDENTITY"] = name
    return raw.mapValues { value in
      value.replacing(/\$\((\w+)_\$\(GALLERY_IDENTITY\)\)/) { raw["\($0.output.1)_\(name)"] ?? "?" }
    }
  }

  /// The preview installs beside the Flutter app and answers only its own scheme, so it takes no link meant for that app; the
  /// real app is the Flutter app's next build and answers the schemes it registered.
  @Test func eachIdentityIsItsOwnApp() throws {
    let preview = try identity("preview"), gallery = try identity("gallery")
    #expect(preview["APP_ID"] == "de.opennoodle.gallery.preview" && preview["GROUP_ID"] == "group.de.opennoodle.gallery.preview")
    #expect(Set([preview["URL_SCHEME"], preview["URL_SCHEME_UPSTREAM"]]) == ["noodle-gallery-preview"])
    #expect(gallery["APP_ID"] == "de.opennoodle.gallery" && gallery["GROUP_ID"] == "group.de.opennoodle.gallery.share")
    #expect(Set([gallery["URL_SCHEME"], gallery["URL_SCHEME_UPSTREAM"]]) == ["noodle-gallery", "immich"])
    #expect(gallery["DISPLAY_NAME"] == "Noodle Gallery")
    // Above the last Flutter build, or the upload is refused.
    #expect(Int(gallery["CURRENT_PROJECT_VERSION"] ?? "") ?? 0 > 319)
    let app = target("GalleryPreview")
    #expect(app.contains("CFBundleURLSchemes: [$(URL_SCHEME), $(URL_SCHEME_UPSTREAM)]"))
    #expect(target("Widgets").contains("DeepLinkScheme: $(URL_SCHEME)"))
    for name in ["GalleryPreview", "Widgets", "Share", "BackgroundUpload"] {
      #expect(target(name).contains("CFBundleDisplayName: $(DISPLAY_NAME)"), "\(name)")
    }
  }

  /// The newest release's, from its tag: a number written here is soon an old one, and the app then warns of a server that is fine.
  @Test func noVersionIsWrittenByHand() throws {
    for name in ["preview", "gallery"] { #expect(try identity(name)["MARKETING_VERSION"] == nil, "\(name)") }
    #expect(Self.project.contains("$(../branding/scripts/latest-version.sh)"))
    for name in ["GalleryPreview", "Widgets", "Share", "BackgroundUpload"] {
      #expect(target(name).contains("CFBundleShortVersionString: $(MARKETING_VERSION)"), "\(name)")
    }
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
