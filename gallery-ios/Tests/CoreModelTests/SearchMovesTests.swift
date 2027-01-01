import Foundation
import Testing
@testable import CoreModel

/// Albums and spaces are where a search looks, never a filter: moving the search there and back
/// keeps the filters, translates the people each scope takes, and drops, then brings back, what a scope cannot take.
struct SearchMovesTests {
  static let me = RemoteId(high: 7, low: 1)
  static let trip = RemoteId(high: 1, low: 1), summer = RemoteId(high: 1, low: 2)
  static let family = RemoteId(high: 2, low: 1), work = RemoteId(high: 2, low: 2)
  static let anchor = SearchAnchor(key: RowKey(low: 11), y: 240)

  /// Anna is the viewer's own person; Pia a person of the Family space, Quinn one of Work.
  static let annaToken = SearchPerson(filterId: "person:anna", name: "Anna", profile: PersonProfile(id: "anna", kind: .person))
  static let annaBare = SearchPerson(filterId: "anna", name: "Anna", profile: PersonProfile(id: "anna", kind: .person))
  static let piaBare = SearchPerson(filterId: "pia", name: "Pia", profile: PersonProfile(id: "pia", kind: .spacePerson, space: "\(family)"))
  static let piaToken = SearchPerson(filterId: "space-person:pia", name: "Pia", profile: piaBare.profile)
  static let quinnToken = SearchPerson(
    filterId: "space-person:quinn", name: "Quinn", profile: PersonProfile(id: "quinn", kind: .spacePerson, space: "\(work)"))
  /// From an older server's list: no profile to say who it is.
  static let noProfile = SearchPerson(filterId: "ben", name: "Ben")

  /// Family is shown in the timeline; Work is not.
  static let spaces = SearchSpaces(timeline: ["\(family)"])
  static let noTimelineSpaces = SearchSpaces(timeline: [])

  static func filters(_ people: [SearchPerson], _ edit: (inout SearchFilters) -> Void = { _ in }) -> SearchFilters {
    var f = SearchFilters()
    for person in people { f.toggle(person) }
    edit(&f)
    return f
  }

  static func moved(
    _ person: SearchPerson, from: SearchScope?, to: SearchScope, isQuery: Bool = false, _ spaces: SearchSpaces = spaces
  ) -> String? {
    person.moved(from: from, to: to, isQuery: isQuery, spaces: spaces)?.filterId
  }

  // MARK: People across scopes

  /// Given the Library's people, when the search moves into the Family space, then Pia, a person of that space, goes as her
  /// bare id, and everyone else is dropped: the viewer's own Anna, Quinn of another space, and Ben, whom nothing says is in it.
  @Test func intoASpaceOnlyItsOwnPeopleStay() {
    #expect(Self.moved(Self.piaToken, from: .photos(), to: .space(Self.family)) == "pia")
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .space(Self.family)) == nil)
    #expect(Self.moved(Self.quinnToken, from: .photos(), to: .space(Self.family)) == nil)
    #expect(Self.moved(Self.noProfile, from: .photos(), to: .space(Self.family)) == nil)
    // A space person's page is in its space too.
    #expect(Self.moved(Self.piaToken, from: .photos(), to: .spacePerson(space: Self.family, person: Self.work)) == "pia")
  }

  /// Given a space's person, when the search moves into an album, then while browsing she goes as a `space-person:` token,
  /// which an album resolves; in a text search only when her space is shown in the timeline.
  @Test func outOfASpaceIntoAnAlbum() {
    #expect(Self.moved(Self.piaBare, from: .space(Self.family), to: .album(Self.trip)) == "space-person:pia")
    #expect(Self.moved(Self.piaBare, from: .space(Self.family), to: .album(Self.trip), isQuery: true) == "space-person:pia")
    let quinn = SearchPerson(filterId: "quinn", name: "Quinn", profile: Self.quinnToken.profile)
    #expect(Self.moved(quinn, from: .space(Self.work), to: .spaceAlbum(Self.trip)) == "space-person:quinn")
    #expect(Self.moved(quinn, from: .space(Self.work), to: .album(Self.trip), isQuery: true) == nil)
    // Not known yet which spaces the timeline shows: a text search would find nothing, so she is dropped.
    #expect(Self.moved(Self.piaBare, from: .space(Self.family), to: .album(Self.trip), isQuery: true, SearchSpaces()) == nil)
  }

  /// Given a space's person, when the search moves to the Library, then she stays only when her space is shown in the
  /// timeline; otherwise the server would find nothing, without an error.
  @Test func outOfASpaceIntoTheLibrary() {
    #expect(Self.moved(Self.piaBare, from: .space(Self.family), to: .photos()) == "space-person:pia")
    let quinn = SearchPerson(filterId: "quinn", name: "Quinn", profile: Self.quinnToken.profile)
    #expect(Self.moved(quinn, from: .space(Self.work), to: .photos()) == nil)
    #expect(Self.moved(Self.piaBare, from: .space(Self.family), to: .photos(), SearchSpaces()) == nil)
    // A space person without a profile is known by the space she was chosen in.
    let bare = SearchPerson(filterId: "pia", name: "Pia")
    #expect(Self.moved(bare, from: .space(Self.family), to: .photos()) == "space-person:pia")
    #expect(Self.moved(bare, from: .space(Self.family), to: .space(Self.family)) == "pia")
  }

  /// Given the viewer's own Anna, then the Library takes her token, an album and the owner's pages her bare id (as their
  /// option lists name her), and a viewer with no timeline spaces sends her bare id in the Library too.
  @Test func theViewersOwnPeopleInEachScope() {
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .album(Self.trip)) == "anna")
    #expect(Self.moved(Self.annaBare, from: .album(Self.trip), to: .photos()) == "person:anna")
    #expect(Self.moved(Self.annaBare, from: .album(Self.trip), to: .photos(), Self.noTimelineSpaces) == "anna")
    #expect(Self.moved(Self.annaBare, from: .album(Self.trip), to: .photos(), SearchSpaces()) == "person:anna")
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .archive(owner: Self.me)) == "anna")
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .person(Self.trip)) == "anna")
    #expect(Self.moved(Self.piaToken, from: .photos(), to: .recentlyTaken(owner: Self.me)) == nil)
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .place("Lisbon")) == "person:anna")
    #expect(Self.moved(Self.annaToken, from: .photos(), to: .photos()) == "person:anna")
    // Without a profile, a person outside a space is the viewer's own, and keeps what was chosen.
    #expect(Self.moved(Self.noProfile, from: .photos(), to: .album(Self.trip)) == "ben")
  }

  /// Given filters, when they move, then the people a scope can't take are dropped and the rest carry over, as does every
  /// other filter; the album filter, which an album fixes, is dropped too.
  @Test func filtersMoveAndSayWhatTheyDropped() {
    let before = Self.filters([Self.annaToken, Self.piaToken]) {
      $0.place = SearchPlace(country: "Japan", city: "Kyoto")
      $0.album = .notInAlbum
      $0.minRating = 3
    }
    let (kept, dropped) = before.moved(from: .photos(), to: .space(Self.family), isQuery: false, spaces: Self.spaces)
    #expect(kept.people.map(\.filterId) == ["pia"] && kept.place == before.place && kept.minRating == 3 && kept.album == .notInAlbum)
    #expect(dropped.people == [Self.annaToken] && dropped.album == .any)

    let (inAlbum, droppedThere) = before.moved(from: .photos(), to: .album(Self.trip), isQuery: false, spaces: Self.spaces)
    #expect(inAlbum.people.map(\.filterId) == ["anna", "space-person:pia"] && inAlbum.album == .any && inAlbum.place == before.place)
    #expect(droppedThere.people.isEmpty && droppedThere.album == .notInAlbum)
  }

  /// A tag's page is that tag; the tags chosen elsewhere wait for the way back.
  @Test func aTagsPageTakesNoOtherTagAndGivesThemBack() {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos())
    s.state.filters = Self.filters([Self.annaToken]) { $0.toggle(SearchTag(id: "t", value: "Snow")) }
    s.move(to: .tag("Trips", ids: [Self.trip]), place: "photos", depth: 1, spaces: Self.spaces)
    #expect(s.state.filters.tags.isEmpty && s.state.filters.people == [Self.annaToken])
    s.back(spaces: Self.spaces)
    #expect(s.state.filters.tags.map(\.value) == ["Snow"])
  }

  // MARK: Moving and coming back

  /// Given a search of the Library with Anna and Kyoto, when it moves into the Family space, then Anna is dropped, Kyoto
  /// stays, and the space page searches from its top; when the user adds 2024 there and goes back, then Anna comes back,
  /// 2024 comes along, and the Library's grid comes back where it stood.
  @Test func backBringsTheDroppedBackAndCarriesTheRest() {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos(), anchor: Self.anchor)
    s.state.filters = Self.filters([Self.annaToken]) { $0.place = SearchPlace(country: "Japan", city: "Kyoto") }
    let dropped = s.move(to: .space(Self.family), place: "photos", depth: 1, spaces: Self.spaces)
    #expect(dropped.people == [Self.annaToken])
    #expect(s.scope == .space(Self.family) && s.depth == 1 && s.anchor == nil && s.state.filters.people.isEmpty)
    #expect(s.state.filters.place?.city == "Kyoto")
    #expect(s.backStop?.scope == .photos())

    s.state.filters.date = .year(2024)
    let gone = s.back(spaces: Self.spaces)
    #expect(gone.isEmpty)
    #expect(s.scope == .photos() && s.depth == 0 && s.anchor == Self.anchor && s.trail.isEmpty && s.backStop == nil)
    #expect(s.state.filters.people == [Self.annaToken] && s.state.filters.date == .year(2024) && s.state.filters.place?.city == "Kyoto")
  }

  /// Given Library → album → space, when Back is taken twice, then each page gets its own search back: the album with what the
  /// space added, translated, and the Library with what the album dropped; a filter removed on the way stays removed.
  /// Given shared favorites in Photos, when the search moves to an album, which does not offer them, then they are the viewer's own
  /// there; back in Photos they are shared again, unless favorites were turned off or archived photos chosen meanwhile.
  @Test func sharedFavoritesAreOnesOwnWhereTheyAreNotOfferedAndComeBack() {
    func away(_ to: SearchScope, _ edit: (inout SearchFilters) -> Void = { _ in }) -> (there: SearchFavorites, back: SearchFavorites) {
      var s = SearchSession(place: "photos", depth: 0, scope: .photos(), anchor: nil)
      s.state.filters.favorites = .shared
      s.move(to: to, place: "photos", depth: 1, spaces: Self.spaces)
      let there = s.state.filters.favorites
      edit(&s.state.filters)
      s.back(spaces: Self.spaces)
      return (there, s.state.filters.favorites)
    }
    #expect(away(.space(Self.family)) == (.shared, .shared))
    #expect(away(.album(Self.trip)) == (.mine, .shared))
    #expect(away(.album(Self.trip)) { $0.favorites = .all } == (.mine, .all))
    #expect(away(.album(Self.trip)) { $0.archivedOnly = true } == (.mine, .mine))
    // The Favorites page is that filter itself, so there it is not a choice at all.
    #expect(away(.favorites) == (.all, .shared))
    #expect(away(.favorites) { $0.archivedOnly = true } == (.all, .mine))
    // Chosen in a space, it goes along to Photos by itself, and on the way back too.
    var s = SearchSession(place: "photos", depth: 0, scope: .album(Self.trip), anchor: nil)
    s.move(to: .space(Self.family), place: "photos", depth: 1, spaces: Self.spaces)
    s.state.filters.favorites = .shared
    s.back(spaces: Self.spaces)
    #expect(s.state.filters.favorites == .mine, "an album does not offer them")
  }

  @Test func backTwice() {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos(), anchor: Self.anchor)
    s.state.filters = Self.filters([Self.annaToken]) {
      $0.album = .inAlbum
      $0.minRating = 4
    }
    _ = s.move(to: .album(Self.trip), place: "photos", depth: 1, spaces: Self.spaces)
    #expect(s.state.filters.people == [Self.annaBare] && s.state.filters.album == .any)
    _ = s.move(to: .space(Self.family), place: "photos", depth: 2, spaces: Self.spaces)
    #expect(s.state.filters.people.isEmpty)
    s.state.filters.toggle(Self.piaBare)
    s.state.filters.minRating = nil

    #expect(s.back(spaces: Self.spaces).isEmpty)
    #expect(s.scope == .album(Self.trip) && s.depth == 1)
    #expect(s.state.filters.people.map(\.filterId) == ["space-person:pia", "anna"] && s.state.filters.minRating == nil)

    #expect(s.back(spaces: Self.spaces).isEmpty)
    #expect(s.scope == .photos() && s.depth == 0 && s.anchor == Self.anchor)
    #expect(s.state.filters.people.map(\.filterId) == ["space-person:pia", "person:anna"])
    #expect(s.state.filters.album == .inAlbum && s.state.filters.minRating == nil)
    #expect(s.back(spaces: Self.spaces).isEmpty && s.scope == .photos(), "nothing further back")
  }

  /// Given a person added in a space hidden from the timeline, when the search goes back to the Library, then she is
  /// dropped, and said to be.
  @Test func backDropsWhatTheEarlierScopeCannotTake() {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos())
    _ = s.move(to: .space(Self.work), place: "photos", depth: 1, spaces: Self.spaces)
    let quinn = SearchPerson(filterId: "quinn", name: "Quinn", profile: Self.quinnToken.profile)
    s.state.filters.toggle(quinn)
    let gone = s.back(spaces: Self.spaces)
    #expect(gone.people == [quinn] && s.state.filters.people.isEmpty)
  }

  // MARK: The Library

  /// Given Library → album → space in the Photos tab, when "Library" is picked, then the search is the Library's again, with
  /// its own place to come back to and what it dropped, and nothing to go back to.
  @Test func theLibraryInItsOwnTabIsItsOwnPageAgain() {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos(), anchor: Self.anchor)
    s.state.filters = Self.filters([Self.annaToken])
    _ = s.move(to: .album(Self.trip), place: "photos", depth: 1, spaces: Self.spaces)
    _ = s.move(to: .space(Self.family), place: "photos", depth: 2, spaces: Self.spaces)
    s.state.filters.minRating = 2
    _ = s.library(.photos(), place: "photos", anchor: nil, spaces: Self.spaces)
    #expect(s.scope == .photos() && s.place == "photos" && s.depth == 0 && s.anchor == Self.anchor && s.trail.isEmpty)
    #expect(s.state.filters.people == [Self.annaToken] && s.state.filters.minRating == 2)
  }

  /// Given a search that started on an album of the Photos tab, when "Library" is picked, then the album page is gone and the
  /// Library is searched with nothing to go back to.
  @Test func theLibraryFromAnAlbumOfThePhotosTab() {
    var s = SearchSession(place: "photos", depth: 1, scope: .album(Self.trip))
    s.state.filters = Self.filters([Self.annaBare])
    _ = s.library(.photos(), place: "photos", anchor: Self.anchor, spaces: Self.spaces)
    #expect(s.scope == .photos() && s.depth == 0 && s.anchor == Self.anchor && s.trail.isEmpty)
    #expect(s.state.filters.people == [Self.annaToken])
  }

  /// Given a search in a space of the Spaces tab, when "Library" is picked, then the search moves to the Photos tab, and the
  /// space is the way back, with Pia, whom the Library cannot take, coming back with it.
  @Test func theLibraryFromAnotherTabKeepsTheWayBack() {
    var s = SearchSession(place: "spaces", depth: 1, scope: .space(Self.work), anchor: Self.anchor)
    let quinn = SearchPerson(filterId: "quinn", name: "Quinn", profile: Self.quinnToken.profile)
    s.state.filters = Self.filters([quinn])
    let dropped = s.library(.photos(), place: "photos", anchor: nil, spaces: Self.spaces)
    #expect(dropped.people == [quinn])
    #expect(s.place == "photos" && s.depth == 0 && s.scope == .photos() && s.state.filters.people.isEmpty)
    #expect(s.trail == [SearchStop(place: "spaces", depth: 1, scope: .space(Self.work), anchor: Self.anchor, dropped: dropped)])
    _ = s.back(spaces: Self.spaces)
    #expect(s.place == "spaces" && s.depth == 1 && s.scope == .space(Self.work) && s.state.filters.people == [quinn])
  }

  // MARK: Saved

  /// Given a search that moved, when it is saved and read back, then its way back is too; a session saved before there was
  /// one has none.
  @Test func theWayBackIsSaved() throws {
    var s = SearchSession(place: "photos", depth: 0, scope: .photos(), anchor: Self.anchor)
    s.state.filters = Self.filters([Self.annaToken])
    _ = s.move(to: .space(Self.family), place: "photos", depth: 1, spaces: Self.spaces)
    let back = try JSONDecoder().decode(SearchSession.self, from: JSONEncoder().encode(s))
    #expect(back == s && back.trail.count == 1)
    let old = try JSONDecoder().decode(SearchSession.self, from: Data(#"{"place":"photos","scope":{"photos":{"_0":"both"}}}"#.utf8))
    #expect(old.trail.isEmpty)
  }
}
