import Foundation
import GalleryStrings
import Testing

/// Settings speak to people, not to developers (U6): every English text the settings pages and the locked folder's PIN show is
/// free of the code's words and of markers left for testers. Sync status and the logs are for troubleshooting, and keep theirs.
struct SettingsWordsTests {
  private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()

  /// The keys a module's sources name, as `S.name`.
  private static func keys(in module: String) throws -> Set<String> {
    let folder = root.appendingPathComponent("Sources/\(module)")
    let walk = try #require(FileManager.default.enumerator(at: folder, includingPropertiesForKeys: nil))
    var found = Set<String>()
    let troubleshooting: Set = ["SyncStatusScreen.swift", "LogsScreens.swift"]
    for case let file as URL in walk where file.pathExtension == "swift" && !troubleshooting.contains(file.lastPathComponent) {
      let text = try String(contentsOf: file, encoding: .utf8)
      for match in text.matches(of: /\bS\.`?([a-z][a-z0-9_]*)`?/) { found.insert(String(match.1)) }
    }
    return found
  }

  @Test func noDevelopersWords() throws {
    let english = StringCatalog.shared.strings(.english)
    let names = try Self.keys(in: "FeatureSettings").union(["setup_pin_code_ios", "pin_code_setup_successfully_ios"])
    #expect(names.count > 50)
    for name in names {
      let key = try #require(S.named(name), "\(name)")
      let text = english(key)
      for word in ["asset", "Asset", "[EXPERIMENTAL]", "(large!)", "Setup a", "SSL"] {
        #expect(!text.contains(word), "\(name): \(text)")
      }
    }
  }
}
