import Foundation
import Testing
@testable import GalleryStrings

struct StringsTests {
  static let catalog = StringCatalog.shared
  static let all = catalog.locales

  private func strings(_ tag: String) -> Strings { Self.catalog.strings(AppLocale(tag)) }

  /// Strings made up here, to test what no translation happens to contain.
  private func made(_ translated: String?, english: String = "English", tag: String = "de") -> Strings {
    Strings(
      locale: AppLocale(tag), translated: [translated], english: [english],
      rules: Self.catalog.pluralRules(AppLocale(tag)), englishRules: Self.catalog.pluralRules(.english)
    )
  }

  private let only = StringKey(0)

  /// Upstream translations that are no ICU message. They show in English until they are fixed there.
  static let knownBroken: [String: Set<StringKey>] = [
    "el": [S.add_to_album_item_count], "eu": [S.assets_added_to_album_partial_count],
  ]

  @Test(arguments: all) func everyKeyOfEveryLocaleParses(_ locale: AppLocale) {
    let raw = Self.catalog.raw(locale)
    #expect(raw.count == S.count)
    let broken = raw.indices.filter { i in raw[i].map { Message($0) == nil } ?? false }.map { StringKey($0) }
    #expect(Set(broken) == Self.knownBroken[locale.tag] ?? [], "\(broken.map { raw[$0.index] ?? "" })")
    for key in broken { #expect(strings(locale.tag)(key, ["count": 2, "albumTotal": 3]) == strings("en")(key, ["count": 2, "albumTotal": 3])) }
  }

  @Test func allLocalesOfTheFlutterAppAreHereTheForkOnesComplete() {
    #expect(Self.all.count >= 57 && Set(Self.all).count == Self.all.count)
    for tag in ["de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      #expect(Self.all.contains(AppLocale(tag)))
      let raw = Self.catalog.raw(AppLocale(tag))
      #expect(raw.compactMap(\.self).count > S.count * 9 / 10, "\(tag)")
      #expect(raw[S.spaces_connected_libraries.index] != nil, "\(tag)")
    }
  }

  @Test func stringsAreBrandedAsTheFlutterAppsAre() {
    #expect(strings("en")(S.purchase_button_buy_immich) == "Support Noodle Gallery")
    #expect(strings("de")(S.purchase_button_buy_immich) == "Noodle Gallery unterstützen")
    for locale in Self.all where locale != .english {
      #expect(Self.catalog.raw(locale).compactMap(\.self).filter { $0.contains("Immich") }.isEmpty, "\(locale.tag)")
    }
  }

  /// The help under the navigation bar's pages names the page that always stays as its tab does (`ShellPlace.title`).
  @Test func theNavigationBarsHelpNamesTheTabsAsTheyAre() {
    for tag in ["en", "de", "fr", "it", "nl", "pl", "es", "pt", "pt-BR", "ru", "hu", "zh-Hans", "zh-Hant"] {
      let s = strings(tag), help = s(S.setting_nav_bar_fixed_ios)
      // The first sentence, not the first word: Hungarian starts with an article.
      let first = help.prefix { $0 != "." && $0 != "。" }
      #expect(first.contains(s(S.library)), "\(tag): \(help)")
    }
  }

  @Test func pluralsFollowTheLanguage() {
    func photos(_ tag: String, _ n: Int) -> String { strings(tag)(S.assets_count, ["count": .number(n)]) }
    #expect([1, 5].map { photos("en", $0) } == ["1 asset", "5 assets"])
    #expect([1, 5].map { photos("de", $0) } == ["1 Datei", "5 Dateien"])
    #expect(Set([1, 3, 5].map { photos("ru", $0).split(separator: " ").last }).count == 3)
    #expect(photos("ru", 21).hasSuffix(String(photos("ru", 1).split(separator: " ").last ?? "?")))
    #expect(photos("ru", 111).hasSuffix(String(photos("ru", 5).split(separator: " ").last ?? "?")))
    // A text only the Gallery overlay has. After a number the noun stays singular.
    #expect([1, 5].map { strings("hu")(S.backup_say_wifi, ["count": .number($0)]) } == ["1 fotó Wi-Fi-re vár", "5 fotó Wi-Fi-re vár"])
  }

  @Test func categories() {
    func c(_ tag: String, _ n: Int, _ ordinal: Bool = false) -> String { Self.catalog.pluralRules(AppLocale(tag)).category(n, ordinal: ordinal) }
    #expect([0, 1, 2, 3, 11, 100].map { c("ar", $0) } == ["zero", "one", "two", "few", "many", "other"])
    #expect([1, 2, 3, 4, 11, 21, 112, 1002].map { c("en", $0, true) } == ["one", "two", "few", "other", "other", "one", "other", "two"])
    #expect([0, 1, 2, 1_000_000].map { c("fr", $0) } == ["one", "one", "other", "many"])
    #expect([1, 2, 5, 22, 112, 1004].map { c("pl", $0) } == ["one", "few", "many", "few", "many", "few"])
    #expect(c("de", -1) == "one")
    #expect([8, 11, 80, 800, 801, 1800, 12_800].map { c("it", $0, true) } == ["many", "many", "many", "many", "other", "other", "other"])
    #expect(c("xx", 1) == "other")
  }

  @Test func nestedPluralsSelectsNumbersAndQuotesRender() {
    let pattern = "{who, select, me {You have {n, plural, one {one photo} other {{n, number} photos}}} other {{who} doesn''t}}"
    #expect(made(pattern)(only, ["who": "me", "n": 1]) == "You have one photo")
    #expect(made(pattern)(only, ["who": "me", "n": 12480]) == "You have 12.480 photos")
    #expect(made(pattern)(only, ["who": "Ann", "n": 2]) == "Ann doesn't")
    #expect(made("Don't '''{x}'''")(only) == "Don't '{x}'")
    #expect(made("{n, plural, =0 {none} one {# is '#'} other {#}}")(only, ["n": 0]) == "none")
    #expect(made("{n, plural, =0 {none} one {# is '#'} other {#}}")(only, ["n": 1]) == "1 is #")
    #expect(made("# {a}")(only, ["a": "x"]) == "# x")
  }

  @Test func tagsMarkPartsNestedAndInsidePluralsAndAreLeftOutOfPlainText() {
    let s = made("See <link>the <b>{n, plural, one {<i>one</i> doc} other {docs}}</b></link>.")
    let rich = s.rich(only, ["n": 1])
    #expect(rich.parts.map(\.text) == ["See ", "the ", "one", " doc", "."])
    #expect(rich.parts.map(\.tags) == [[], ["link"], ["link", "b", "i"], ["link", "b"], []])
    #expect(s(only, ["n": 2]) == "See the docs.")
    #expect(made("Not a tag: a < b, <3")(only) == "Not a tag: a < b, <3")
  }

  @Test func textInAnArgumentIsNeverReadAsATagOrAMessage() {
    let rich = made("Delete <b>{name}</b>?").rich(only, ["name": "<b>x</b>\u{E200}{y}'"])
    #expect(rich.parts.map(\.text) == ["Delete ", "<b>x</b>{y}'", "?"])
    #expect(rich.parts.map(\.tags) == [[], ["b"], []])
  }

  @Test func theHungarianArticleFitsWhatIsFilledIn() {
    func hungarian(_ pattern: String, _ values: KeyValuePairs<String, Argument>) -> String { made(pattern, tag: "hu")(only, values) }
    let photos = "Mind a(z) {n, plural, one {# fotó} other {# fotó}} mentve van"
    #expect(hungarian(photos, ["n": 5]) == "Mind az 5 fotó mentve van")
    #expect(hungarian(photos, ["n": 132]) == "Mind a 132 fotó mentve van")
    #expect(hungarian(photos, ["n": 1001]) == "Mind az 1001 fotó mentve van")
    #expect(hungarian(photos, ["n": 12480]) == "Mind a 12\u{A0}480 fotó mentve van")
    #expect(hungarian("A(z) „{album}” album", ["album": "Erdély"]) == "Az „Erdély” album")
    #expect(hungarian("A(z) „{album}” album", ["album": "Balaton"]) == "A „Balaton” album")
    #expect(hungarian("Marad a(z) {album}", ["album": "🏖"]) == "Marad a(z) 🏖")
    #expect(hungarian("Törlöd a(z) „{album}” albumot?", ["album": "a(z) valami"]) == "Törlöd az „a(z) valami” albumot?", "a name's own article")
    #expect(hungarian("Marad a(z) {name}", ["name": "\u{E300}Béla"]) == "Marad a Béla", "a name cannot bring a mark")
    #expect(made("Mind a(z) {n}")(only, ["n": 5]) == "Mind a(z) 5", "German")
    #expect(strings("hu")(S.add_to_album_bottom_sheet_added, ["album": "Őszi képek"]) == "Hozzáadva az „Őszi képek” albumhoz", "a text of Immich's")
    let hu = strings("hu")
    #expect([1, 5, 132].map { hu(S.backup_say_done, ["count": .number($0)]) } == ["A fotód mentve van", "Mind az 5 fotó mentve van", "Mind a 132 fotó mentve van"])
    #expect([5, 132].map { hu(S.backup_verify_all, ["count": .number($0)]) } == ["Mind az 5 fotó fent van a szervereden", "Mind a 132 fotó fent van a szervereden"])
  }

  @Test func theHungarianArticleLooksPastTheMarksOfTags() {
    let rich = made("Marad a(z) <b>{name}</b> és a(z) {n}.", tag: "hu").rich(only, ["name": "Anna", "n": 2])
    #expect(rich.parts.map(\.text) == ["Marad az ", "Anna", " és a 2."] && rich.parts.map(\.tags) == [[], ["b"], []])
  }

  @Test func aMissingOrBrokenTranslationIsEnglishWithEnglishRules() {
    let english = "{n, plural, one {# photo} other {# photos}}"
    #expect(made(nil, english: english)(only, ["n": 1234]) == "1,234 photos")
    #expect(made("{n, plural, one {# Foto}", english: english)(only, ["n": 1234]) == "1,234 photos")
    #expect(made(nil, english: "{")(only) == "?")
  }

  @Test(arguments: ["{", "}", "{a", "{a}}", "{a, date}", "{a, number, percent}", "{a, plural, one {x}}", "{a, plural, some {x} other {y}}", "{a, select, b {x}}", "{, plural, other {x}}", "{a, plural, =x {1} other {2}}"])
  func whatIsNoMessage(_ pattern: String) { #expect(Message(pattern) == nil) }

  @Test func aMissingArgumentStaysVisible() {
    #expect(made("Hello {name}")(only) == "Hello {name}")
    #expect(made("{n, plural, other {#}}")(only) == "{n}")
    #expect(made("{n, plural, other {#}}")(only, ["n": "two"]) == "{n}")
  }

  @Test func rightToLeft() {
    #expect(Self.all.filter(\.isRightToLeft).map(\.tag).sorted() == ["ar", "he"])
    for tag in ["fa", "ur", "ku-Arab"] { #expect(AppLocale(tag).isRightToLeft) }
    for tag in ["ku-Latn", "en", "zh-Hant"] { #expect(!AppLocale(tag).isRightToLeft) }
  }

  @Test func theUsersLanguagesFindOurs() {
    for (wanted, expected) in [
      "de-AT": "de", "pt": "pt", "pt-BR": "pt-BR", "pt-AO": "pt", "en-GB": "en-GB", "en-AU": "en", "zh": "zh-Hans",
      "zh-CN": "zh-Hans", "zh-TW": "zh-Hant", "zh-HK": "zh-Hant", "zh-Hant-HK": "zh-Hant", "zh-Hans-TW": "zh-Hans",
      "yue": "yue-Hant", "yue-Hant-HK": "yue-Hant", "sr": "sr-Cyrl", "sr-Latn-RS": "sr-Latn", "nb": "nb-NO", "no-NO": "nb-NO",
      "nn": "nb-NO", "iw": "he", "in-ID": "id", "fil-PH": "fil", "es-419": "es", "de_CH": "de", "ar-u-nu-latn": "ar",
      "xx": "en", "kab-DZ": "kab", "kxm": "kxm",
    ] { #expect(AppLocale.choose([wanted], from: Self.all).tag == expected, "\(wanted)") }
    #expect(AppLocale.choose(["xx-YY", "fr-CA", "de"], from: Self.all).tag == "fr")
    for locale in Self.all { #expect(AppLocale.choose([locale.tag], from: Self.all) == locale) }
    #expect(AppLocale.choose([], from: Self.all) == .english)
  }
}
