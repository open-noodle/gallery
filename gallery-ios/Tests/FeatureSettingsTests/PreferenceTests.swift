@testable import FeatureSettings
import CoreAPI
import Foundation
import GalleryStrings
import Testing
import UIDesign

struct PreferenceTests {
  @Test func everyAccentHasAColorInLightAndInDarkAndAName() {
    let names = Accent.all.map(\.key)
    #expect(names == AppAccent.allCases.map(\.rawValue))
    #expect(Set(Accent.all.map(\.value)).count == 10 && Accent.named("no such") == Accent.standard)
    let strings = StringCatalog.shared.strings(.english)
    #expect(Set(AppAccent.allCases.map { strings($0.name) }).count == 10)
    #expect(Accent.named(AppSettings().accent.rawValue) == Accent.standard)
  }
}

@MainActor
struct AppLanguageTests {
  private let domain = "gallery-language-\(UUID().uuidString)"

  private func language(_ device: [String] = ["fr-FR", "de"]) throws -> AppLanguage {
    AppLanguage(try #require(UserDefaults(suiteName: domain)), domain: domain, device: { device })
  }

  private func end() { UserDefaults.standard.removePersistentDomain(forName: domain) }

  @Test func withoutAChoiceItIsTheDevices() throws {
    defer { end() }
    let l = try language()
    #expect(l.chosen == nil && l.locale.tag == "fr")
    #expect(try language(["xx"]).locale == .english)
  }

  @Test func aChoiceCountsAtOnceAndIsWhatTheSystemShowsForTheApp() throws {
    defer { end() }
    let l = try language()
    l.choose(AppLocale("ar"))
    #expect(l.locale.tag == "ar" && l.locale.isRightToLeft && l.strings(S.photos) != StringCatalog.shared.strings(.english)(S.photos))
    let kept = UserDefaults.standard.persistentDomain(forName: domain)?["AppleLanguages"] as? [String]
    #expect(kept == ["ar"])
    #expect(try language().chosen == AppLocale("ar"), "with the next start")
    l.choose(nil)
    #expect(l.locale.tag == "fr" && l.chosen == nil)
    #expect(UserDefaults.standard.persistentDomain(forName: domain)?["AppleLanguages"] == nil)
  }

  @Test func whatTheSettingsAppWroteIsTheAppsChoice() throws {
    defer { end() }
    UserDefaults(suiteName: domain)?.set(["zh-Hant-TW", "en"], forKey: "AppleLanguages")
    let l = try language()
    #expect(l.chosen == AppLocale("zh-Hant") && l.locale.tag == "zh-Hant")
  }

  @Test func aLanguageIsFoundByItsNameInEitherLanguageOrByItsTag() throws {
    let german = AppLocale("de")
    for query in ["", "deut", "GERMAN", "de"] { #expect(AppLanguage.matches(german, query, in: .english), "\(query)") }
    #expect(!AppLanguage.matches(german, "french", in: .english))
    #expect(AppLanguage.matches(german, "allemand", in: AppLocale("fr")))
    #expect(AppLanguage.name(german) == "Deutsch" && AppLanguage.name(AppLocale("fr")) == "Français")
    defer { end() }
    let l = try language()
    #expect(l.locales.count > 50 && l.locales.allSatisfy { !AppLanguage.name($0).isEmpty })
  }
}
