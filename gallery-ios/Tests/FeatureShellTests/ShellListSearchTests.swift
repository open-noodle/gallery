import CoreModel
import Foundation
import Testing
@testable import FeatureShell

/// List search: on the Albums, Spaces, People and Places lists, Search searches the list where it is. It is not
/// a session: the shell only knows which list is searched, shows its field while that list is on top, and ends it.
@MainActor
struct ShellListSearchTests {
  static let me = RemoteId(high: 7, low: 1)
  static let album = Route.album(RemoteId(high: 1, low: 2))

  /// A tablet's bar, which has both Albums and Spaces.
  private func model(_ bar: ShellBar = ShellBar(registered: Set(ShellPlace.allCases), isWide: true)) -> ShellModel {
    let m = ShellModel(bar)
    m.searchable = { _, route in
      switch PageSearch(route, view: .both, user: Self.me) {
      case let .scope(scope): .page(scope, anchor: nil)
      case .list: .list
      case .none: .none
      }
    }
    return m
  }

  /// Given the Spaces tab, when Search is tapped, then the list of spaces is searched where it is: no session, no other tab,
  /// and its field shows.
  @Test func searchOnAListSearchesTheList() {
    let m = model()
    var told: [(ListSearchOpen?, ListSearchOpen?)] = []
    m.listSearchChanged = { told.append(($0, $1)) }
    m.select(.spaces)
    m.select(.search)
    let open = ListSearchOpen(place: "spaces", depth: 0, route: .spaces)
    #expect(m.place == .spaces && m.search == nil && m.listSearch == open && m.isListSearchShown)
    #expect(told.count == 1 && told[0].0 == nil && told[0].1 == open)
    m.select(.search)
    #expect(m.listSearch == open && told.count == 1, "tapped again it is the same search")
    m.endListSearch()
    #expect(m.listSearch == nil && !m.isListSearchShown)
    #expect(told.count == 2 && told[1].0 == open && told[1].1 == nil)
  }

  /// Given each list page, opened where the app opens it, then Search searches that list.
  @Test(arguments: [(ShellPlace.albums, nil), (.spaces, nil), (.library, Route.people()), (.library, .places), (.library, .map), (.library, .memories),
    (.library, .sharedLinks), (.library, .partners), (.library, .folder("/")), (.library, .deviceAlbums),
    (.library, .spaceAlbums(RemoteId(high: 1, low: 3)))] as [(ShellPlace, Route?)])
  func everyListPageSearchesItself(place: ShellPlace, page: Route?) {
    let m = model()
    m.select(place)
    if let page { m.open(page) }
    m.select(.search)
    let route = page ?? (place == .albums ? .albums : .spaces)
    #expect(m.listSearch == ListSearchOpen(place: place.rawValue, depth: page == nil ? 0 : 1, route: route))
    #expect(m.search == nil && m.place == place)
  }

  /// Given a list being searched, when an item is opened from it, then the item shows as usual (no field over it); back on
  /// the list, its search is there again, as it was.
  @Test func anItemOpenedCoversTheSearchAndBackBringsItBack() {
    let m = model()
    m.select(.albums)
    m.select(.search)
    m.open(Self.album)
    #expect(m.listSearch != nil && !m.isListSearchShown)
    m.back(in: .albums)
    #expect(m.isListSearchShown && m.listSearch?.route == .albums)
  }

  /// Given a list search covered by an item, when Search is tapped on the item, then the item is searched as a session, and
  /// the list's search waits under it.
  @Test func searchOnTheItemIsTheItemsOwn() {
    let m = model()
    m.select(.albums)
    m.select(.search)
    m.open(Self.album)
    m.select(.search)
    #expect(m.search?.scope == .album(RemoteId(high: 1, low: 2)) && m.listSearch?.route == .albums)
    m.back(in: .albums)
    m.back(in: .albums)
    #expect(m.search == nil && m.isListSearchShown)
  }

  /// Given the People page searched, when its back is used, then the search ends and the page stays; the next back leaves it
  /// (selection, then search, then the page).
  @Test func backOnTheListEndsItsSearchFirst() {
    let m = model()
    m.select(.library)
    m.open(.people())
    m.select(.search)
    #expect(m.isSearchStart(.people(), in: .library))
    m.back(in: .library)
    #expect(m.listSearch == nil && m.paths[.library] == [.people()])
    #expect(!m.isSearchStart(.people(), in: .library))
    m.back(in: .library)
    #expect(m.paths[.library] == [])
  }

  /// Given a list searched, then leaving its page by any other way, another tab, or read-only mode coming on ends its search.
  @Test func leavingEndsIt() {
    let m = model()
    m.select(.library)
    m.open(.places)
    m.select(.search)
    m.paths[.library] = []
    #expect(m.listSearch == nil, "the page left")

    m.select(.albums)
    m.select(.search)
    m.select(.spaces)
    #expect(m.listSearch == nil, "another tab")

    m.select(.search)
    var bar = m.bar
    bar.readOnly = true
    m.set(bar)
    #expect(m.listSearch == nil, "read-only")
    m.select(.search)
    #expect(m.listSearch == nil)
  }
}
