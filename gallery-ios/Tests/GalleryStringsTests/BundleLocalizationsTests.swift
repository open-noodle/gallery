import Foundation
import Testing
@testable import GalleryStrings

struct BundleLocalizationsTests {
  @Test func theAppKnowsTheImmichItIsBasedOn() throws {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 1...3 { root.deleteLastPathComponent() }
    let project = try String(contentsOf: root.appendingPathComponent("project.yml"), encoding: .utf8)
    let branding = try String(contentsOf: root.deletingLastPathComponent().appendingPathComponent("branding/config.json"), encoding: .utf8)
    let based = try #require(branding.firstMatch(of: /"upstream": \{[^}]*?"version": "([0-9.]+)"/)?.output.1)
    #expect(project.contains("ImmichVersion: \"\(based)\""), "\(based)")
  }

  /// Without them the system lays nothing out from right to left and offers no language for the app in Settings.
  @Test func theAppNamesTheLocalesItShipsToTheSystem() throws {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 1...3 { root.deleteLastPathComponent() }
    let project = try String(contentsOf: root.appendingPathComponent("project.yml"), encoding: .utf8)
    let list = try #require(project.firstMatch(of: /CFBundleLocalizations: \[(.*)\]/)?.output.1)
    let named = list.split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
    #expect(Set(named) == Set(StringCatalog.shared.locales.map(\.tag)) && named.count == Set(named).count)
  }

  /// A locale without a translation is asked in English, by the text of project.yml.
  @Test func permissionsAreAskedForInTheirLanguageAndOtherwiseInEnglish() throws {
    var root = URL(fileURLWithPath: #filePath)
    for _ in 1...3 { root.deleteLastPathComponent() }
    let project = try String(contentsOf: root.appendingPathComponent("project.yml"), encoding: .utf8)
    let english = StringCatalog.shared.strings(.english)
    let keys = [
      ("NSPhotoLibraryUsageDescription", S.ios_photos_permission), ("NSLocalNetworkUsageDescription", S.ios_local_network_permission),
      ("NSLocationWhenInUseUsageDescription", S.ios_location_permission),
    ]
    for (name, key) in keys { #expect(project.contains("        \(name): \(english(key))\n")) }
    for tag in ["en", "de", "fr", "it", "nl", "pl", "es", "pt", "ru", "zh-Hans", "zh-Hant"] {
      let file = root.appendingPathComponent("App/Generated/\(tag).lproj/InfoPlist.strings")
      let found = try #require(NSDictionary(contentsOf: file) as? [String: String], "\(tag)")
      let strings = StringCatalog.shared.strings(AppLocale(tag))
      for (name, key) in keys {
        #expect(found[name] == strings(key), "\(tag)")
        if tag != "en" { #expect(strings(key) != english(key), "\(tag) is not translated") }
      }
    }
  }
}
