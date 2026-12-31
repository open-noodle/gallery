import Testing
@testable import CoreModel

/// The lists' own search: people, places and the map's photos. How a name matches, the "@" people and their tokens are the cases of
/// `gallery-android/fixtures/search_fuzzy` (`SearchFuzzyFixtureTests`).
struct ListSearchTests {
  /// Given people, then names are matched fuzzily, unnamed people only while nothing is typed, in the page's order.
  @Test func peopleByName() {
    let people = ["Zoë", "", "Łukasz", "Anna"].enumerated().map { Person(PersonRef(RemoteId(high: 1, low: UInt64($0.offset + 1))), name: $0.element) }
    #expect(peopleMatching(people, "").count == 4)
    #expect(peopleMatching(people, "zoe").map(\.name) == ["Zoë"])
    #expect(peopleMatching(people, "lukas").map(\.name) == ["Łukasz"])
    #expect(peopleMatching(people, "ana").map(\.name) == ["Anna"], "one typo")
    #expect(peopleMatching(people, "x").isEmpty)
  }

  /// Given places, then a city is found by its own name or by its country's, in the list's order.
  @Test func placesByCityOrCountry() {
    let cover = RemoteId(high: 1, low: 1)
    let all = [
      Place(city: "Kyoto", cover: cover, country: "Japan"), Place(city: "Lisbon", cover: cover, country: "Portugal"),
      Place(city: "Porto", cover: cover, country: "Portugal"), Place(city: "Zürich", cover: cover),
    ]
    #expect(placesMatching(all, "portugal").map(\.city) == ["Lisbon", "Porto"])
    #expect(placesMatching(all, "kyto").map(\.city) == ["Kyoto"])
    #expect(placesMatching(all, "zurich").map(\.city) == ["Zürich"])
    #expect(placesMatching(all, "").count == 4)
  }

  /// Given the map's photos, then a city, a country or a near miss names the places to show, and a word that is no place names
  /// none; with nothing typed every photo stays, those without a place too.
  @Test func theMapsPhotosByCityOrCountry() {
    func marker(_ n: Int64, _ city: String?, _ country: String?) -> MapMarker {
      MapMarker(row: RowKey(low: n), asset: RemoteId(high: 1, low: UInt64(n)), latitude: 1, longitude: 1, city: city, country: country)
    }
    let all = [marker(1, "Kyoto", "Japan"), marker(2, "Lisbon", "Portugal"), marker(3, nil, "Portugal"), marker(4, "Porto", "Portugal"),
               marker(5, nil, nil)]
    func found(_ typed: String) -> [Int64] { markersIn(all, mapPlacesMatching(all, typed)).map(\.row.low) }
    #expect(mapPlacesMatching(all, "portugal") == ["Portugal"])
    #expect(found("portugal") == [2, 3, 4])
    #expect(found("lisbn") == [2])
    #expect(mapPlacesMatching(all, "dog") == [] && found("dog").isEmpty)
    #expect(mapPlacesMatching(all, " ") == nil && found("").count == 5)
  }
}
