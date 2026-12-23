import CoreModel
import Foundation
import Testing
@testable import FeatureShell

/// Search where you are: the Search button opens a search on the page the user is on, without going
/// anywhere, and the shell keeps it, ends it and saves it.
@MainActor
struct ShellSearchTests {
  static let me = RemoteId(high: 7, low: 1)
  static let albumId = RemoteId(high: 1, low: 2), spaceId = RemoteId(high: 1, low: 3)
  static let album = Route.album(albumId), space = Route.space(spaceId)
  static let anchor = SearchAnchor(key: RowKey(low: 11), y: 240)

  /// As App answers: a page's scope from its route, where its grid stands now.
  private func model(_ bar: ShellBar = ShellBar(registered: Set(ShellPlace.allCases)), _ saved: ShellModel.Saved = .init()) -> ShellModel {
    let m = ShellModel(bar, saved: saved)
    m.searchable = { _, route in
      switch PageSearch(route, view: .both, user: Self.me) {
      case let .scope(scope): .page(scope, anchor: Self.anchor)
      case .list: .list
      case .none: .none
      }
    }
    return m
  }

  /// Given pages opened, then each one put on top of a place is told, for typing's "Recently opened"; going
  /// back tells nothing.
  @Test func eachPageOpenedIsTold() {
    let m = model()
    var told: [Route] = []
    m.opened = { told.append($0) }
    m.select(.albums)
    m.open(Self.album)
    m.open(Self.space)
    m.paths[m.place] = [Self.album]
    #expect(told == [Self.album, Self.space])
  }

  /// Given the Photos tab, when Search is tapped, then the tab stays and the Library is searched there, from where its grid stood.
  @Test func searchOpensOnThePhotosTabWithoutGoingAnywhere() {
    let m = model()
    m.select(.search)
    #expect(m.place == .photos)
    #expect(m.search == SearchSession(place: "photos", depth: 0, scope: .photos(.both), anchor: Self.anchor))
  }

  /// Given a space open in the Spaces tab, when Search is tapped, then the space is searched where it is: the tab, its stack
  /// and the page stay.
  @Test func searchOpensOnTheOpenSpaceAndKeepsTheStack() {
    let m = model()
    m.select(.spaces)
    m.open(Self.space)
    m.select(.search)
    #expect(m.place == .spaces && m.paths[.spaces] == [Self.space])
    #expect(m.search == SearchSession(place: "spaces", depth: 1, scope: .space(Self.spaceId), anchor: Self.anchor))
  }

  /// Given a page with nothing of its own to search (the Library's first page, a list until list search exists), when Search
  /// is tapped, then the Photos tab searches the Library, and the tab left keeps its stack.
  @Test func aPageWithoutAScopeSendsSearchToTheLibraryAndKeepsItsStack() {
    let m = model()
    m.select(.library)
    m.open(.settings)
    m.select(.search)
    #expect(m.place == .photos && m.paths[.library] == [.settings])
    #expect(m.search?.scope == .photos(.both) && m.search?.place == "photos")
    m.endSearch()
    m.select(.library)
    #expect(m.place == .library && m.paths[.library] == [.settings], "the page left is found again")

    // A list searches itself since list search (`ShellListSearchTests`).
    let lists = model()
    lists.select(.spaces)
    lists.select(.search)
    #expect(lists.place == .spaces && lists.search == nil && lists.listSearch?.route == .spaces)
  }

  /// Given the bar's Search, when it opens a search of photos, then App is told, to open the keyboard with it: on a page of its own,
  /// and from a page that sends it to the Library. A tap while it is open tells nothing more.
  @Test func aSearchOpenedFromTheBarIsTold() {
    let m = model()
    var told: [SearchScope?] = []
    m.searchStarted = { [unowned m] in told.append(m.search?.scope) }
    m.select(.search)
    #expect(told == [.photos(.both)], "told once the search is there")
    m.select(.search)
    #expect(told.count == 1, "already open")
    m.endSearch()
    m.select(.spaces)
    m.open(Self.space)
    m.select(.search)
    #expect(told == [.photos(.both), .space(Self.spaceId)])
    m.endSearch()
    m.select(.library)
    m.open(.settings)
    m.select(.search)
    #expect(told.last == .photos(.both) && told.count == 3, "a page without a scope searches the Library")
    m.endSearch()
    m.select(.spaces)
    m.open(.person(Self.albumId))
    m.select(.search)
    #expect(told.last == .person(Self.albumId) && told.count == 4, "a person's page, in any tab")
  }

  /// Given a search that opens another way, then App is not told and the keyboard stays down: a list's search opens its own, a
  /// search from elsewhere, moved or restored shows its results first, and read-only mode opens none.
  @Test func otherSearchesAreNotTold() {
    var told = 0
    let lists = model()
    lists.searchStarted = { told += 1 }
    lists.select(.spaces)
    lists.select(.search)
    #expect(lists.listSearch != nil && told == 0, "a list")

    let elsewhere = model()
    elsewhere.searchStarted = { told += 1 }
    elsewhere.searchLibrary(.similar(to: Self.albumId))
    #expect(elsewhere.search != nil && told == 0, "similar photos")
    elsewhere.open(Self.space)
    #expect(elsewhere.search?.scope == .space(Self.spaceId) && told == 0, "moved into a space")

    let restored = model(ShellBar(registered: Set(ShellPlace.allCases)), elsewhere.saved)
    restored.searchStarted = { told += 1 }
    #expect(restored.search != nil && told == 0, "restored")

    var bar = ShellBar(registered: Set(ShellPlace.allCases))
    bar.readOnly = true
    let readOnly = model(bar)
    readOnly.searchStarted = { told += 1 }
    readOnly.select(.search)
    #expect(told == 0, "read-only")
  }

  /// Given read-only mode, Search is refused; and a search that is open ends when read-only comes on.
  @Test func readOnlyHasNoSearch() {
    let m = model()
    m.select(.search)
    var bar = m.bar
    bar.readOnly = true
    m.set(bar)
    #expect(m.search == nil)
    var refused = 0
    m.onRefused = { refused += 1 }
    m.select(.search)
    #expect(m.search == nil && refused == 1)
  }

  /// Given a search on an album, when the album's back is used, then the search ends and the album stays; the next back
  /// leaves it (selection, then search, then the page).
  @Test func backOnThePageWhereSearchStartedEndsTheSearchFirst() {
    let m = model()
    m.select(.spaces)
    m.open(Self.space)
    m.open(Self.album)
    m.select(.search)
    #expect(m.isSearchStart(Self.album, in: .spaces))
    #expect(!m.isSearchStart(Self.space, in: .spaces))
    m.back(in: .spaces)
    #expect(m.search == nil && m.paths[.spaces] == [Self.space, Self.album])
    #expect(!m.isSearchStart(Self.album, in: .spaces))
    m.back(in: .spaces)
    #expect(m.paths[.spaces] == [Self.space])
  }

  /// Given a search, when its page leaves the top (a system back that got through, or a page opened over it), then the
  /// search ends. Pages with a scope move it along later; until then they end it as any other page does.
  @Test func aSearchEndsWhenItsPageIsNoLongerOnTop() {
    let m = model()
    m.select(.spaces)
    m.open(Self.space)
    m.select(.search)
    m.paths[.spaces] = []
    #expect(m.search == nil)

    m.open(Self.space)
    m.select(.search)
    m.open(.settings)
    #expect(m.search == nil && m.paths[.spaces] == [Self.space, .settings])

    m.paths[.spaces] = [Self.space]
    m.select(.search)
    m.paths[.photos] = [Self.album]
    #expect(m.search != nil, "another tab's stack is not this search's")
  }

  /// Given a search, when ✕ ends it, then the user stays where they are, with the stack as it was.
  @Test func endingKeepsThePageAndItsStack() {
    let m = model()
    m.select(.spaces)
    m.open(Self.space)
    m.select(.search)
    m.endSearch()
    #expect(m.search == nil && m.place == .spaces && m.paths[.spaces] == [Self.space])
  }

  /// Given a search on a tablet, whose bar stays, when another tab is chosen, then the search ends there.
  @Test func anotherTabEndsTheSearch() {
    let m = model(ShellBar(registered: Set(ShellPlace.allCases), isWide: true))
    m.select(.search)
    m.select(.albums)
    #expect(m.search == nil && m.place == .albums)
  }

  /// Given an open search with a text, when the app is ended and opened again, then the search is open again where it was.
  /// The bar's Search is never where the user is.
  @Test func theSearchIsSavedAndRestored() throws {
    let m = model()
    m.select(.spaces)
    m.open(Self.space)
    m.select(.search)
    m.changeSearch { $0.state.submit("dogs") }
    let kept = try JSONEncoder().encode(m.saved)
    let back = model(ShellBar(registered: Set(ShellPlace.allCases)), try JSONDecoder().decode(ShellModel.Saved.self, from: kept))
    #expect(back.place == .spaces && back.paths[.spaces] == [Self.space] && back.search == m.search && back.search?.state.query == .text("dogs"))
    #expect(m.saved.place != "search")

    // Earlier versions saved none, or "search" as the place.
    let old = try JSONDecoder().decode(ShellModel.Saved.self, from: Data(#"{"place":"search","paths":{}}"#.utf8))
    let restored = model(ShellBar(registered: Set(ShellPlace.allCases)), old)
    #expect(restored.place == .photos && restored.search == nil)
    // A search that does not fit what is restored, and one in read-only mode, are not restored.
    var strange = m.saved
    strange.paths = [:]
    #expect(model(ShellBar(registered: Set(ShellPlace.allCases)), strange).search == nil)
    #expect(model(ShellBar(registered: Set(ShellPlace.allCases), readOnly: true), m.saved).search == nil)
  }
}
