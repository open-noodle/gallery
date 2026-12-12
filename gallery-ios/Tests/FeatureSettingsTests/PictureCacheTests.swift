@testable import FeatureSettings
import CoreAPI
import Foundation
import GalleryImages
import GalleryStrings
import Synchronization
import Testing

/// The limits of the caches of pictures and what is said of them (13.12).
struct PictureCacheTests {
  private final class Text: SettingsStore {
    let text = Mutex<String?>(nil)
    init(_ text: String? = nil) { self.text.withLock { $0 = text } }
    func read() -> String? { text.withLock { $0 } }
    func write(_ text: String) { self.text.withLock { $0 = text } }
  }

  @Test func aGigabyteEachToStartWith() {
    let settings = AppSettingsPort(Text())
    #expect(settings.value.thumbnailLimit == .one && settings.value.previewLimit == .one && CacheLimit.one.bytes == 1_000_000_000)
  }

  @Test func aChoiceIsKeptForTheNextStart() {
    let store = Text()
    AppSettingsPort(store).change {
      $0.thumbnailLimit = .ten
      $0.previewLimit = .half
    }
    let next = AppSettingsPort(store)
    #expect(next.value.thumbnailLimit == .ten && next.value.previewLimit == .half)
  }

  @Test(arguments: [#"{"thumbnailLimit":123,"previewLimit":"two","theme":"dark"}"#, #"{"thumbnailLimit":-1}"#, "not json"])
  func aValueThatCannotBeReadIsTheDefaultAndTakesNothingElseWithIt(_ kept: String) {
    let settings = AppSettingsPort(Text(kept))
    #expect(settings.value.thumbnailLimit == .one && settings.value.previewLimit == .one)
    if kept.contains("dark") { #expect(settings.value.theme == .dark) }
  }

  @Test func sizesAreWrittenAsTheLanguageWritesThem() {
    func text(_ bytes: Int, _ tag: String) -> String {
      PictureSize.text(bytes, Locale(identifier: tag)).replacing("\u{00A0}", with: " ").replacing("\u{202F}", with: " ")
    }
    #expect(text(1_000_000_000, "en") == "1 GB")
    #expect(text(500_000_000, "en") == "500 MB")
    #expect(text(1_500_000_000, "de") == "1,5 GB")
    #expect(text(2_000_000_000, "fr").hasSuffix("Go"))
  }

  private let english = StringCatalog.shared.strings(.english)

  @Test func everyStateIsSaidInOneTrueLine() {
    func line(_ state: LibraryLoading.State, here: Int = 42_100, none: Int = 0) -> String {
      LibraryLoading(here: here, total: 70_245, none: none, state: state).line(english)
    }
    let count = "42,100 of 70,245 thumbnails on this device"
    #expect(line(.counting) == count + " · Counting…")
    #expect(line(.loading) == count + " · Loading the rest in the background")
    #expect(line(.done, here: 70_245) == "70,245 of 70,245 thumbnails on this device · All are here")
    #expect(line(.incomplete) == count + " · Some could not be loaded and are tried again")
    #expect(line(.resting(.away)) == count + " · Waiting until the app is open")
    #expect(line(.resting(.network)) == count + " · Waiting for Wi-Fi")
    #expect(line(.resting(.lowPower)) == count + " · Waiting until Low Power Mode is off")
    #expect(line(.resting(.server)) == count + " · Waiting for the server")
    #expect(line(.resting(.full)) == count + " · The limit is reached: the oldest photos are not kept")
    #expect(line(.done, here: 70_244, none: 1) == "70,244 of 70,245 thumbnails on this device · 1 photo has no thumbnail on the server · All are here")
    #expect(LibraryLoading(here: 1, total: 1, state: .loading).count(english) == "1 of 1 thumbnail on this device")
    #expect(LibraryLoading(here: 0, total: 3, none: 3, state: .done).line(english).contains("3 photos have no thumbnail"))
  }

  @Test func theAccountSheetSaysSomethingOnlyWhileSomethingIsUnderWayOrWaits() {
    for state in [LibraryLoading.State.loading, .incomplete] + LibraryLoading.Rest.allCases.map({ .resting($0) }) {
      #expect(LibraryLoading(here: 1, total: 2, state: state).isWorthSaying)
    }
    #expect(!LibraryLoading(here: 2, total: 2, state: .done).isWorthSaying)
    #expect(!LibraryLoading(here: 0, total: 2, state: .counting).isWorthSaying)
    #expect(!LibraryLoading(here: 0, total: 0, state: .loading).isWorthSaying)
  }

  @Test func everyLocaleHasEveryLineAndItsPlurals() {
    let keys = [
      S.picture_cache_title, S.picture_cache_here, S.picture_cache_none, S.picture_cache_rest_full, S.picture_cache_footer,
      S.picture_cache_more_than_free,
    ]
    for tag in ["de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      let tr = StringCatalog.shared.strings(AppLocale(tag))
      for key in keys { #expect(tr(key) != english(key), "\(tag) \(key)") }
      for n in [1, 2, 5, 22, 1_000] {
        let text = LibraryLoading(here: n, total: n, none: n, state: .done).line(tr)
        #expect(!text.contains("{") && !text.contains("#"), "\(tag) \(n): \(text)")
      }
    }
    #expect(LibraryLoading(here: 5, total: 5, state: .done).count(StringCatalog.shared.strings(AppLocale("pl"))).contains("5 z 5 miniatur"))
  }
}
