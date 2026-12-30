import Foundation
import Testing
@testable import CoreModel

/// A search is saved with the shell and restored, and each page says what it searches.
struct SearchSessionTests {
  static let me = RemoteId(high: 7, low: 1)
  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 3, low: n) }

  static func roundTrip<T: Codable>(_ value: T) throws -> T {
    try JSONDecoder().decode(T.self, from: JSONEncoder().encode(value))
  }

  static func decode<T: Decodable>(_ type: T.Type, _ json: String) throws -> T {
    try JSONDecoder().decode(type, from: Data(json.utf8))
  }

  /// Given a search with every kind of filter, a text and its sort, when it is saved and read back, then it is the same search.
  @Test func aSearchWithEveryFilterComesBackAsItWas() throws {
    var s = SearchState()
    s.filters.toggle(SearchPerson(filterId: "person:1", name: "Anna", profile: PersonProfile(id: "1", kind: .person)))
    s.filters.toggle(SearchPerson(filterId: "2", name: "Pia", profile: PersonProfile(id: "2", kind: .spacePerson, space: "9")))
    s.filters.toggle(SearchTag(id: "t1", value: "Beach"))
    s.filters.place = SearchPlace(country: "Japan", city: "Kyoto")
    s.filters.camera = SearchCamera(make: "Sony", model: "A7 IV")
    s.filters.minRating = 3
    s.filters.mediaType = .video
    s.filters.favoritesOnly = true
    s.filters.album = .notInAlbum
    s.filters.archivedOnly = true
    s.filters.text = SearchText(ocr: "menu", fileName: "IMG", description: nil)
    s.filters.date = .custom(from: CalendarDay(year: 2024, month: 2, day: 29), to: nil)
    s.submit("sunset")
    s.setSort(.oldest)
    #expect(try Self.roundTrip(s) == s)

    var similar = SearchState()
    similar.setReference(Self.id(5))
    similar.filters.setUntagged(true)
    similar.filters.date = .quick(.thisWeek)
    #expect(try Self.roundTrip(similar) == similar)
    for date in [SearchDate.year(2020), .month(year: 2021, month: 7), .decade(1990), .custom(from: nil, to: CalendarDay(year: 2000, month: 1, day: 1))] {
      var d = SearchState()
      d.filters.date = date
      #expect(try Self.roundTrip(d) == d)
    }
  }

  /// Given what an earlier version saved, with keys missing, when it is read, then every missing key is its default.
  @Test func missingKeysAreTheirDefaults() throws {
    #expect(try Self.decode(SearchState.self, "{}") == SearchState())
    #expect(try Self.decode(SearchState.self, #"{"filters":{}}"#) == SearchState())
    let only = try Self.decode(SearchState.self, #"{"filters":{"minRating":4}}"#)
    var expected = SearchState()
    expected.filters.minRating = 4
    #expect(only == expected)
  }

  /// Given what a later version saved, with values this one does not know, when it is read, then those are their defaults
  /// and the rest is kept.
  @Test func unknownValuesAreTheirDefaults() throws {
    let s = try Self.decode(
      SearchState.self,
      #"{"sort":"random","query":{"hologram":{}},"filters":{"mediaType":"3d","favoritesOnly":true,"date":{"lunar":{}},"people":[{"filterId":"1","name":"Anna"},{"name":"no id"}]}}"#
    )
    var expected = SearchState()
    expected.filters.favoritesOnly = true
    expected.filters.toggle(SearchPerson(filterId: "1", name: "Anna"))
    #expect(s == expected)
  }

  /// A relevance sort without a text means nothing: what says so is read as newest.
  @Test func relevanceWithoutATextIsNewest() throws {
    #expect(try Self.decode(SearchState.self, #"{"sort":"relevance"}"#).sort == .newest)
  }

  @Test func everyScopeComesBackAsItWas() throws {
    let scopes: [SearchScope] = [
      .photos(), .photos(.personal), .photos(.spaces), .album(Self.id(1)), .spaceAlbum(Self.id(2)), .space(Self.id(3)),
      .person(Self.id(4)), .spacePerson(space: Self.id(3), person: Self.id(5)), .place("Lisbon"), .tag("Trips/Ski", ids: [Self.id(6), Self.id(7)]), .favorites,
      .archive(owner: Self.me), .videos, .recentlyAdded(owner: Self.me), .recentlyTaken(owner: Self.me),
    ]
    for scope in scopes { #expect(try Self.roundTrip(scope) == scope) }
  }

  /// Given a session saved by an earlier version with only its place and scope, when it is read, then it starts at the tab's
  /// first page, with nothing set and no place to come back to.
  @Test func aSessionWithMissingKeysIsReadWithDefaults() throws {
    let s = try Self.decode(SearchSession.self, #"{"place":"albums","scope":{"album":{"_0":"00000000-0000-0003-0000-000000000001"}}}"#)
    #expect(s == SearchSession(place: "albums", depth: 0, scope: .album(Self.id(1))))
    var full = SearchSession(place: "spaces", depth: 2, scope: .space(Self.id(3)))
    full.state.submit("dogs")
    full.anchor = SearchAnchor(key: RowKey(low: 42), y: 120.5)
    #expect(try Self.roundTrip(full) == full)
  }

  /// A scope this version does not know is no session: searching something else would be wrong.
  @Test func aSessionOfAnUnknownScopeIsNotRead() {
    #expect(throws: (any Error).self) { try Self.decode(SearchSession.self, #"{"place":"photos","scope":{"galaxy":{}}}"#) }
    #expect(throws: (any Error).self) { try Self.decode(SearchSession.self, #"{"place":"photos"}"#) }
  }

  // MARK: What each page searches

  @Test func eachPageSearchesItsOwnScope() {
    func page(_ route: Route?, _ view: LibraryView = .both) -> PageSearch { PageSearch(route, view: view, user: Self.me) }
    #expect(page(nil) == .scope(.photos(.both)))
    #expect(page(nil, .personal) == .scope(.photos(.personal)))
    #expect(page(.album(Self.id(1))) == .scope(.album(Self.id(1))))
    #expect(page(.tag("Trips", ids: [Self.id(6)])) == .scope(.tag("Trips", ids: [Self.id(6)])))
    #expect(page(.tags()) == .list && page(.tags(path: "Trips")) == .list)
    #expect(page(.space(Self.id(3))) == .scope(.space(Self.id(3))))
    #expect(page(.spaceAlbum(Self.id(3), album: Self.id(2))) == .scope(.spaceAlbum(Self.id(2))))
    #expect(page(.person(Self.id(4))) == .scope(.person(Self.id(4))))
    #expect(page(.spacePerson(Self.id(5), space: Self.id(3))) == .scope(.spacePerson(space: Self.id(3), person: Self.id(5))))
    #expect(page(.place("Lisbon")) == .scope(.place("Lisbon")))
    #expect(page(.photoList(.favorites)) == .scope(.favorites))
    #expect(page(.photoList(.videos)) == .scope(.videos))
    #expect(page(.photoList(.archive)) == .scope(.archive(owner: Self.me)))
    #expect(page(.photoList(.recentlyAdded)) == .scope(.recentlyAdded(owner: Self.me)))
    #expect(page(.photoList(.recentlyTaken)) == .scope(.recentlyTaken(owner: Self.me)))
    // Lists search themselves.
    for list in [
      Route.albums, .spaces, .people(), .people(space: Self.id(3)), .places, .map, .mapAt(latitude: 1, longitude: 2), .memories,
      .spaceAlbums(Self.id(3)), .spaceAlbums(Self.id(3), folder: Self.id(4)), .sharedLinks, .partners, .folder("/"), .folder("/a"),
      .deviceAlbums,
    ] {
      #expect(page(list) == .list, "\(list)")
    }
    // Nothing to search: the Library is searched instead.
    for none in [
      Route.photoList(.trash), .settings, .library, .lockedFolder, .partner(Self.id(9)), .deviceAlbum("x"), .backup, .cleanup,
      .memory(), .sharedLink(Self.id(1)), .albumActivity(Self.id(1)),
    ] {
      #expect(page(none) == .none, "\(none)")
    }
  }
}
