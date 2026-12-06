import CoreModel
import Foundation
import Testing
@testable import FeatureShell

/// Albums and spaces as where a search looks (search spec 6.2's navigation table, 6.8, slice 21h): a page with a scope opened
/// over the search's page moves the search there with its filters; Back and "Library" bring it back; ✕ ends it where the
/// user is, with every page search pushed still in the stack.
@MainActor
struct ShellSearchMoveTests {
  static let me = RemoteId(high: 7, low: 1)
  static let tripId = RemoteId(high: 1, low: 2), familyId = RemoteId(high: 1, low: 3)
  static let trip = Route.album(tripId), family = Route.space(familyId)
  static let anchor = SearchAnchor(key: RowKey(low: 11), y: 240)
  static let anna = SearchPerson(filterId: "person:anna", name: "Anna", profile: PersonProfile(id: "anna", kind: .person))
  static let pia = SearchPerson(filterId: "pia", name: "Pia", profile: PersonProfile(id: "pia", kind: .spacePerson, space: "\(familyId)"))
  static let kyoto = SearchPlace(country: "Japan", city: "Kyoto")

  /// What App answers, and what the shell said was dropped on each move.
  final class Told {
    var dropped: [(names: [String], into: SearchScope)] = []
  }

  private func model(_ saved: ShellModel.Saved = .init(), told: Told = Told()) -> ShellModel {
    let m = ShellModel(ShellBar(registered: Set(ShellPlace.allCases)), saved: saved)
    m.searchable = { _, route in
      switch PageSearch(route, view: .both, user: Self.me) {
      case let .scope(scope): .page(scope, anchor: Self.anchor)
      case .list: .list
      case .none: .none
      }
    }
    // The timeline shows the Work space, not Family.
    m.searchSpaces = { SearchSpaces(timeline: ["work"]) }
    m.searchMoved = { dropped, into in if !dropped.people.isEmpty { told.dropped.append((dropped.people.map(\.name), into)) } }
    return m
  }

  /// A search of the Library with Anna and Kyoto.
  private func searchingTheLibrary(_ m: ShellModel) {
    m.select(.search)
    m.changeSearch {
      $0.state.filters.toggle(Self.anna)
      $0.state.filters.place = Self.kyoto
    }
  }

  /// Given a search of the Library with Anna and Kyoto, when an album is opened over it (a row, the top hit, `/`), then the
  /// search moves into it: Anna by the album's words, Kyoto kept, the grid from its top; nothing is said dropped.
  @Test func openingAnAlbumMovesTheSearchThere() {
    let told = Told()
    let m = model(told: told)
    searchingTheLibrary(m)
    m.open(Self.trip)
    let s = m.search
    #expect(s?.scope == .album(Self.tripId) && s?.place == "photos" && s?.depth == 1 && s?.anchor == nil)
    #expect(s?.state.filters.people.map(\.filterId) == ["anna"] && s?.state.filters.place == Self.kyoto)
    #expect(s?.backStop?.scope == .photos())
    #expect(told.dropped.isEmpty)
    #expect(!m.isSearchStart(Self.trip, in: .photos), "the system's back, not search's own")
  }

  /// Given the search in an album, when a space is opened over it, then Anna, the viewer's own, is dropped and said to be:
  /// "Anna isn't in this space".
  @Test func movingIntoASpaceSaysWhoWasDropped() {
    let told = Told()
    let m = model(told: told)
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    #expect(m.search?.scope == .space(Self.familyId) && m.search?.depth == 2)
    #expect(m.search?.state.filters.people.isEmpty == true && m.search?.state.filters.place == Self.kyoto)
    #expect(told.dropped.count == 1 && told.dropped.first?.names == ["Anna"] && told.dropped.first?.into == .space(Self.familyId))
  }

  /// Given Library → album → space, when Back is taken twice (the system's back, a swipe), then the album and then the Library
  /// get the search back with Anna and with what was added in the space; Pia, whose space the timeline does not show, is
  /// dropped on the way to the Library, and said to be. The next back on the Library ends nothing: there is no page under it.
  @Test func backTwiceKeepsTheFilters() {
    let told = Told()
    let m = model(told: told)
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    m.changeSearch {
      $0.state.filters.toggle(Self.pia)
      $0.state.filters.minRating = 3
    }
    m.paths[.photos] = [Self.trip]
    #expect(m.search?.scope == .album(Self.tripId) && m.search?.depth == 1)
    #expect(m.search?.state.filters.people.map(\.filterId) == ["space-person:pia", "anna"] && m.search?.state.filters.minRating == 3)
    m.back(in: .photos)
    #expect(m.paths[.photos] == [] && m.search?.scope == .photos() && m.search?.depth == 0 && m.search?.anchor == Self.anchor)
    #expect(m.search?.state.filters.people == [Self.anna] && m.search?.state.filters.place == Self.kyoto)
    #expect(m.search?.state.filters.minRating == 3)
    #expect(told.dropped.last?.names == ["Pia"] && told.dropped.last?.into == .photos())
  }

  /// Given a search moved over two pages, when both are popped at once, then the search walks back through both.
  @Test func poppingTwoPagesAtOnceWalksBackThroughBoth() {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    m.paths[.photos] = []
    #expect(m.search?.scope == .photos() && m.search?.state.filters.people == [Self.anna])
  }

  /// Given the search on the page it started on, Back there still ends it first and the page stays (4.8).
  @Test func backOnTheStartPageStillEndsTheSearch() {
    let m = model()
    m.select(.spaces)
    m.open(Self.trip)
    m.select(.search)
    m.open(Self.family)
    m.back(in: .spaces)
    #expect(m.search?.scope == .album(Self.tripId) && m.isSearchStart(Self.trip, in: .spaces))
    m.back(in: .spaces)
    #expect(m.search == nil && m.paths[.spaces] == [Self.trip])
  }

  /// Given the search moved into a space, when ✕ ends it, then the user stays there, every page search pushed stays in the
  /// stack, and Back walks through them with no search.
  @Test func closingFromAPushedPageKeepsTheStack() {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    m.endSearch()
    #expect(m.search == nil && m.paths[.photos] == [Self.trip, Self.family])
    m.back(in: .photos)
    #expect(m.search == nil && m.paths[.photos] == [Self.trip])
  }

  /// Given a page without a scope opened while searching (a member list, settings), then the search ends as before.
  @Test func aPageWithoutAScopeStillEndsIt() {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(.settings)
    #expect(m.search == nil && m.paths[.photos] == [Self.trip, .settings])
  }

  // MARK: "Library" and "Back to …"

  /// Given Library → album → space in the Photos tab, when "Library" is picked, then the tab pops to its root and the search
  /// is the Library's again, with Anna, what was added since, and where its grid stood.
  @Test func theLibraryInThePhotosTabPopsToItsRoot() {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    m.changeSearch { $0.state.filters.minRating = 2 }
    m.searchInLibrary()
    #expect(m.place == .photos && m.paths[.photos] == [])
    #expect(m.search?.scope == .photos() && m.search?.depth == 0 && m.search?.anchor == Self.anchor && m.search?.trail == [])
    #expect(m.search?.state.filters.people == [Self.anna] && m.search?.state.filters.minRating == 2)
  }

  /// Given a search in a space of the Spaces tab, when "Library" is picked, then the Photos tab shows the Library with the
  /// search, the Spaces tab keeps its stack, and "Back to …" switches back there with the search and its filters.
  @Test func theLibraryFromAnotherTabKeepsThatTabAndComesBack() {
    let told = Told()
    let m = model(told: told)
    m.select(.spaces)
    m.open(Self.family)
    m.select(.search)
    m.changeSearch {
      $0.state.filters.toggle(Self.pia)
      $0.state.filters.place = Self.kyoto
    }
    m.searchInLibrary()
    #expect(m.place == .photos && m.paths[.spaces] == [Self.family])
    #expect(m.search?.place == "photos" && m.search?.depth == 0 && m.search?.scope == .photos())
    #expect(m.search?.state.filters.people.isEmpty == true && m.search?.state.filters.place == Self.kyoto)
    #expect(told.dropped.last?.names == ["Pia"] && told.dropped.last?.into == .photos())
    #expect(m.search?.trail.last?.scope == .space(Self.familyId))

    m.changeSearch { $0.state.filters.minRating = 4 }
    m.searchBack()
    #expect(m.place == .spaces && m.paths[.spaces] == [Self.family])
    #expect(m.search?.place == "spaces" && m.search?.depth == 1 && m.search?.scope == .space(Self.familyId))
    #expect(m.search?.state.filters.people == [Self.pia] && m.search?.state.filters.minRating == 4)
    #expect(m.isSearchStart(Self.family, in: .spaces), "the page it started on again")
  }

  /// Given an album of the Photos tab that the search moved into, "Back to …" is its Back.
  @Test func backToInTheSameTabIsBack() {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    m.open(Self.family)
    m.searchBack()
    #expect(m.paths[.photos] == [Self.trip] && m.search?.scope == .album(Self.tripId))
  }

  /// Given a search that moved, when the app is ended and opened again on its page, then it is restored with its way back.
  @Test func theWayBackIsRestored() throws {
    let m = model()
    searchingTheLibrary(m)
    m.open(Self.trip)
    let kept = try JSONDecoder().decode(ShellModel.Saved.self, from: JSONEncoder().encode(m.saved))
    let back = model(kept)
    #expect(back.search == m.search && back.search?.backStop?.scope == .photos())
    back.paths[.photos] = []
    #expect(back.search?.scope == .photos() && back.search?.state.filters.people == [Self.anna])
  }
}
