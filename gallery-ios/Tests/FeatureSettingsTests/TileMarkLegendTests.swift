@testable import FeatureSettings
import GalleryStrings
import Testing

/// The grid's settings say what each mark on a photo means, next to the switches that show them. The marks are those
/// `UITimeline`'s tiles draw (`Tile.badge`).
struct TileMarkLegendTests {
  private static let locales = ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"]

  @Test func everyMarkOfOwnIsExplained() {
    let marks = Set(TileMarkLegend.entries(hasSpaces: true).map(\.mark))
    #expect(marks.contains(.symbol("icloud.slash")), "not backed up")
    #expect(marks.contains(.symbol("exclamationmark.icloud.fill")), "upload failed")
    #expect(marks.contains(.symbol("heart.fill")), "favorite")
    #expect(marks.contains(.aiStar), "AI star")
    #expect(marks.contains(.dot), "in a space: the dot, which only VoiceOver said")
    #expect(marks.contains { if case .symbol("person.2.fill", _) = $0 { true } else { false } }, "in several spaces")
  }

  @Test func spacesMarksOnlyWhereThereAreSpaces() {
    let marks = TileMarkLegend.entries(hasSpaces: false).map(\.mark)
    #expect(!marks.contains(.dot) && marks.count == 4)
  }

  @Test func eachSaysItInEveryLanguage() {
    for tag in Self.locales {
      let words = StringCatalog.shared.strings(AppLocale(tag))
      #expect(!words(S.tile_marks_title).isEmpty && !words(S.remember_position_in_albums_and_spaces_description).isEmpty)
      for entry in TileMarkLegend.entries(hasSpaces: true) { #expect(!words(entry.text).isEmpty, "\(tag)") }
    }
  }
}
