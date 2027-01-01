import Testing
@testable import CoreModel

/// The Tags page's tree, and what a search of it finds.
struct TagListTests {
  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }
  static let list = TagList([
    TagEntry("trips/Ski", ids: [id(3)], count: 2), TagEntry("Work", ids: [id(1)], count: 9), TagEntry("trips", ids: [id(2)], count: 5),
    TagEntry("trips/Åre", ids: [id(4)], count: 3), TagEntry("Trips abroad", ids: [id(5)], count: 0),
  ])

  @Test func eachLevelIsItsOwnTagsByName() {
    #expect(Self.list.level().map(\.value) == ["trips", "Trips abroad", "Work"])
    #expect(Self.list.level("trips").map(\.name) == ["Åre", "Ski"] && Self.list.level("Work").isEmpty)
    #expect(Self.list["trips/Ski"]?.parent == "trips" && Self.list["trips"]?.parent == nil)
  }

  @Test func aSearchFindsEveryLevelUnderThePageByTheWholePath() {
    #expect(Self.list.matching("ski").map(\.value) == ["trips/Ski"])
    #expect(Set(Self.list.matching("trips").map(\.value)) == ["trips", "trips/Ski", "trips/Åre", "Trips abroad"])
    #expect(Set(Self.list.matching("trips", under: "trips").map(\.value)) == ["trips/Ski", "trips/Åre"])
    #expect(Self.list.matching("work", under: "trips").isEmpty)
    #expect(Self.list.matching(" ", under: "trips") == Self.list.level("trips"))
  }

  /// An older server lists somebody else's `Pets/Dogs` without its `Pets`.
  @Test func aLevelNobodyListedStandsForTheTagsUnderIt() {
    let list = TagList([TagEntry("Pets/Dogs/Rex", ids: [Self.id(1)]), TagEntry("Pets/Cats", ids: [Self.id(2)])])
    #expect(list.level().map(\.value) == ["Pets"] && Set(list["Pets"]?.ids ?? []) == [Self.id(1), Self.id(2)])
    #expect(list["Pets/Dogs"]?.ids == [Self.id(1)] && list["Pets"]?.count == nil)
  }

  @Test func collectionsShowsTheFirstLevelWithTheMostPhotosFirst() {
    #expect(Self.list.top(2).map(\.value) == ["Work", "trips"])
    #expect(TagList([TagEntry("b", ids: []), TagEntry("a", ids: [])]).top(9).map(\.value) == ["a", "b"], "by name without counts")
  }
}
