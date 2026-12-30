import CoreModel
import Testing
@testable import CoreAPI

/// Android has the same cases in `AlbumTagsTest`.
struct AlbumTagsTests {
  static let alps = RemoteId(high: 1, low: 1), lisbon = RemoteId(high: 1, low: 2), zermatt = RemoteId(high: 1, low: 3), other = RemoteId(high: 1, low: 4)

  static func tag(_ n: UInt64, _ value: String) -> PhotoTag { PhotoTag(id: RemoteId(high: 1, low: n), value: value) }

  @Test func aTagFindsItsOwnAlbumsAndThoseOfTheTagsBelowIt() {
    let trips = Self.tag(10, "Trips"), ski = Self.tag(11, "Trips/Ski"), year = Self.tag(12, "Trips/Ski/2024"), tripsy = Self.tag(13, "Tripsy")
    let tags = AlbumTags([ski, trips, year, tripsy], [ski.id: [Self.alps], trips.id: [Self.lisbon], year.id: [Self.zermatt], tripsy.id: [Self.other]])
    func found(_ tag: PhotoTag) -> [RemoteId] { [Self.alps, Self.lisbon, Self.zermatt, Self.other].filter { tags.finds(tag.id, $0) } }
    #expect(found(trips) == [Self.alps, Self.lisbon, Self.zermatt])
    #expect(found(ski) == [Self.alps, Self.zermatt])
    #expect(found(tripsy) == [Self.other], "a name that only begins the same is another tag")
    #expect(tags.on(Self.alps) == [ski], "only what was put on it is shown on an album")
  }

  @Test func onlyTagsThatFindAnAlbumOfTheListAreOffered() {
    let trips = Self.tag(10, "Trips"), ski = Self.tag(11, "Trips/Ski"), garden = Self.tag(12, "Garden"), old = Self.tag(13, "Old")
    let tags = AlbumTags([trips, ski, garden, old], [ski.id: [Self.alps], old.id: [Self.other]])
    #expect(tags.choices(in: [Self.alps, Self.lisbon]) == [trips, ski])
  }

  @Test func aChangeAddsTakesOffAndKnowsANewTag() {
    let trips = Self.tag(10, "Trips"), garden = Self.tag(12, "Garden"), new = Self.tag(14, "New")
    let before = AlbumTags([trips, garden], [garden.id: [Self.alps, Self.lisbon]])
    let now = before.changing(Self.alps, add: [trips, new], remove: [garden.id])
    #expect(now.on(Self.alps) == [new, trips])
    #expect(now.finds(garden.id, Self.lisbon) && !now.finds(garden.id, Self.alps))
  }
}
