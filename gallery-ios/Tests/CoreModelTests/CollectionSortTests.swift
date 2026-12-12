import Foundation
import Testing
@testable import CoreModel

/// What the shared fixtures do not catch: each of these was a deliberate breakage that they let through.
struct CollectionSortTests {
  private func album(_ id: String, _ name: String = "a", start: Double? = nil, end: Double? = nil) -> SpaceAlbumItem {
    let t = Date(timeIntervalSince1970: 0)
    return SpaceAlbumItem(
      id: id, name: name, description: nil, assetCount: 0, linkedAt: t, updatedAt: t, createdAt: t,
      startDate: start.map { Date(timeIntervalSince1970: $0) }, endDate: end.map { Date(timeIntervalSince1970: $0) }
    )
  }

  private func ids(_ items: [SpaceAlbumItem], _ mode: SpaceAlbumSortMode, reverse: Bool = false, query: String = "") -> [String] {
    filterAndSort(items, query: query, mode: mode, reverse: reverse).map(\.id)
  }

  @Test(arguments: [false, true]) func albumsWithoutTheDateInQuestionAreLastBothWays(reverse: Bool) {
    // Each has only the date the other mode reads.
    let onlyEnd = album("end", end: 5), onlyStart = album("start", start: 5)
    for items in [[onlyEnd, onlyStart], [onlyStart, onlyEnd]] {
      #expect(ids(items, .mostRecentPhoto, reverse: reverse) == ["end", "start"])
      #expect(ids(items, .oldestPhoto, reverse: reverse) == ["start", "end"])
    }
  }

  @Test func namesSortWithoutCase() {
    #expect(ids([album("1", "b"), album("2", "A"), album("3", "C"), album("4", "a")], .name) == ["2", "4", "1", "3"])
  }

  @Test func aQueryIsTrimmedLikeDartTrimsIt() {
    for space in ["\u{FEFF}", "\u{85}", "\u{A0}", "\u{3000}", " \t\n"] {
      #expect(ids([album("1", "Alps"), album("2", "Italy")], .name, query: space + "ital" + space) == ["2"])
    }
  }

  @Test func textIsComparedByUnitsNotByMeaning() {
    // Swift calls these two equal; Dart, Kotlin and the server do not.
    let composed = "\u{E9}", combining = "e\u{301}"
    #expect(composed == combining)
    #expect(utf16Order(composed, combining) > 0)
    #expect(ids([album("1", composed), album("2", combining)], .name, query: composed) == ["1"])
  }
}
