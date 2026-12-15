import CoreModel
import Foundation
import Testing
@testable import FeatureShell

/// The widgets' links to Search and to Spaces (`specs/2026-12-15-native-widgets-design.md`, "Deep links"): both are places of the
/// bar, not pages, so a link selects them.
@MainActor
struct ShellLinkTests {
  static let me = RemoteId(high: 7, low: 1), album = RemoteId(high: 1, low: 2), space = RemoteId(high: 2, low: 1)

  private func model(_ bar: ShellBar = ShellBar(registered: Set(ShellPlace.allCases))) -> ShellModel {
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

  /// Given an album open in the Photos tab and another in the Library, when the search link comes, then the Library is
  /// searched from the Photos tab's first page with nothing set, and the Library tab keeps its album.
  @Test func searchOpensOnTheLibraryWithNothingSet() {
    let m = model()
    m.open(.album(Self.album))
    m.select(.library)
    m.open(.album(Self.album))
    m.searchFromLink()
    #expect(m.place == .photos && (m.paths[.photos] ?? []).isEmpty)
    #expect(m.search?.scope == .photos() && m.search?.place == "photos" && m.search?.depth == 0)
    #expect(m.search?.state == SearchState())
    #expect(m.paths[.library] == [.album(Self.album)])
  }

  /// Given a search open on an album, then the link's search replaces it.
  @Test func searchReplacesTheOneOpen() {
    let m = model()
    m.open(.album(Self.album))
    m.select(.search)
    m.changeSearch { $0.state.filters.favoritesOnly = true }
    m.searchFromLink()
    #expect(m.search?.scope == .photos() && m.search?.state.filters.favoritesOnly == false)
  }

  @Test func readOnlySearchesNothing() {
    var refused = 0
    let m = model(ShellBar(registered: Set(ShellPlace.allCases), readOnly: true))
    m.onRefused = { refused += 1 }
    m.searchFromLink()
    #expect(m.search == nil && refused == 1)
  }

  /// Given a Space open in the Spaces tab, when the Spaces link comes, then the list of Spaces shows.
  @Test func spacesSelectsItsTabAtItsFirstPage() {
    let m = model()
    m.select(.spaces)
    m.open(.space(Self.space))
    m.select(.photos)
    m.showSpacesFromLink()
    #expect(m.place == .spaces && (m.paths[.spaces] ?? []).isEmpty)
    m.open(.space(Self.space))
    m.showSpacesFromLink()
    #expect(m.place == .spaces && (m.paths[.spaces] ?? []).isEmpty)
  }

  /// Given a bar arranged without Spaces, then the Library opens its list of Spaces; given a server without Spaces, nothing
  /// moves.
  @Test func spacesWithoutItsTabOpensInTheLibrary() {
    let arranged = model(ShellBar(registered: Set(ShellPlace.allCases), chosen: [.photos, .albums, .library, .search]))
    arranged.showSpacesFromLink()
    #expect(arranged.place == .library && arranged.paths[.library] == [.spaces])
    let none = model(ShellBar(registered: Set(ShellPlace.allCases), hasSpaces: false))
    none.showSpacesFromLink()
    #expect(none.place == .photos && (none.paths[.library] ?? []).isEmpty)
  }

  /// Given an open search, then Spaces ends it.
  @Test func spacesEndsTheSearch() {
    let m = model()
    m.select(.search)
    m.showSpacesFromLink()
    #expect(m.search == nil && m.place == .spaces)
  }
}
