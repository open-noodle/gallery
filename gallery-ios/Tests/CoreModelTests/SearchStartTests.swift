import Testing
@testable import CoreModel

/// What an entry point from elsewhere searches. The actions, pickers and "+ N" of typing are the cases of
/// `gallery-android/fixtures/search_typing` (`SearchTypingFixtureTests`).
struct SearchStartTests {
  /// Given a photo's Similar photos, then the Library is searched for photos like it, photos only, by relevance.
  @Test func similarPhotosSearchesPhotosLikeIt() {
    let photo = RemoteId(high: 7, low: 7)
    let start = SearchStart.similar(to: photo)
    #expect(start.state.query == .similar(photo) && start.state.filters.mediaType == .image && start.state.sort == .relevance)
  }

  /// Given a tag chip, then the Library is searched with that tag; given a person's menu, with that person, as the person
  /// page names them, a space's person as of that space.
  @Test func aTagOrAPersonIsTheFilter() {
    let tag = SearchStart.tag(PhotoTag(id: RemoteId(high: 3, low: 1), value: "Trips/Kyoto"))
    #expect(tag.state.filters.tags == [SearchTag(id: "\(RemoteId(high: 3, low: 1))", value: "Trips/Kyoto")])
    let anna = RemoteId(high: 4, low: 1), space = RemoteId(high: 2, low: 1)
    let own = SearchStart.person(Person(PersonRef(anna), name: "Anna"))
    #expect(own.from == .person(anna) && own.state.filters.people.map(\.name) == ["Anna"])
    let moved = own.state.filters.moved(from: own.from, to: .photos(), isQuery: false, spaces: SearchSpaces(timeline: ["x"]))
    #expect(moved.kept.people.map(\.filterId) == ["person:\(anna)"] && moved.dropped.people.isEmpty)
    #expect(moved.kept.people.map(\.name) == ["Anna"] && moved.kept.people.map(\.profile) == own.state.filters.people.map(\.profile), "the chip keeps its name and face")
    let spaced = SearchStart.person(Person(PersonRef(anna, space: space), name: "Anna"))
    #expect(spaced.from == .spacePerson(space: space, person: anna))
    let shown = spaced.state.filters.moved(from: spaced.from, to: .photos(), isQuery: false, spaces: SearchSpaces(timeline: ["\(space)"]))
    #expect(shown.kept.people.map(\.filterId) == ["space-person:\(anna)"])
  }
}
