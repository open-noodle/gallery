import CoreAPI
@testable import FeatureConnect
import GalleryStrings
import Testing

/// The screen of a start that failed says what happened and what to try, in plain words, for what the user can act on (B14).
struct StartupFailureTests {
  @Test func aKeychainFailureSaysWhatToTryAndOffersNothingThatCannotHelp() {
    let words = StartupFailureWords(.keychain)
    for locale in ["en", "de", "fr", "it", "nl", "pl", "es", "pt", "ru", "zh-Hans", "zh-Hant"] {
      let text = StringCatalog.shared.strings(AppLocale(locale))(words.message)
      #expect(!text.isEmpty && !text.contains("Discord") && !text.contains("GitHub"), "\(locale)")
    }
    let english = StringCatalog.shared.strings(.english)(words.message)
    #expect(english.contains("keychain") && english.contains("Restart"))
    // Clearing the app's data wipes the keychain, which is what fails.
    #expect(!words.offersClear)
  }

  @Test func aFullDeviceSaysToFreeUpSpace() {
    let words = StartupFailureWords(.storageFull)
    #expect(StringCatalog.shared.strings(.english)(words.message).contains("space"))
  }

  @Test func anythingElseKeepsTheGeneralWordsAndClearing() {
    let words = StartupFailureWords(.other)
    #expect(words.message == S.scaffold_body_error_unrecoverable && words.offersClear)
  }
}
