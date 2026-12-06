import Testing
@testable import CoreModel

/// The quick filter bar (search spec 6.4): up to five of the user's quick filters, drawn as the page and the server allow, and
/// the Filters button's badge counting what is on elsewhere.
struct SearchQuickBarTests {
  static let server = SearchStateTests.newest
  static let loaded = SearchWidgetsTests.loaded

  func bar(
    _ stored: [SearchWidgetID] = SearchWidget.defaultQuick, _ scope: SearchScope = .photos(), server: SearchServer = Self.server,
    options: SearchOptions = Self.loaded, whole: SearchAvailability? = SearchListsTests.everything,
    _ change: (inout SearchState) -> Void = { _ in }
  ) -> SearchQuickBar {
    var state = SearchState()
    change(&state)
    return SearchQuickBar(stored, state: state, scope: scope, server: server, options: options, wholeScope: whole)
  }

  /// Given no arrangement of the user's, then People, When and Places, in that order, and no badge.
  @Test func theDefaultsAreTheThreeTheOwnerNamed() {
    let quick = bar()
    #expect(quick.filters.map(\.id) == [.people, .when, .places] && quick.elsewhere == 0)
    #expect(quick.filters.allSatisfy { $0.isEnabled && !$0.isActive })
  }

  /// Given more than five stored, then the first five drawn; one the page fixes is not drawn and does not count, so the
  /// sixth takes its place.
  @Test func atMostFiveDrawnAndAFixedOneKeepsItsSlot() {
    let stored: [SearchWidgetID] = [.favorites, .people, .tags, .when, .places, .camera, .rating]
    #expect(bar(stored).filters.map(\.id) == [.favorites, .people, .tags, .when, .places])
    #expect(bar(stored, .favorites).filters.map(\.id) == [.people, .tags, .when, .places, .camera])
  }

  /// Given a library with no tags, the Tags quick filter is hidden; given Kyoto has none, it is greyed and cannot be tapped
  /// (#910).
  @Test func emptyForTheScopeHiddenEmptyBecauseOfTheOthersGreyed() {
    let stored: [SearchWidgetID] = [.people, .tags]
    #expect(bar(stored, whole: SearchListsTests.without { $0.hasTags = false }).filters.map(\.id) == [.people])
    var options = Self.loaded
    var part = SearchOptionsPart()
    part.availability = SearchListsTests.without { $0.hasTags = false }
    options.merge(part)
    let greyed = bar(stored, options: options).filters
    #expect(greyed.map(\.id) == [.people, .tags] && greyed.map(\.isEnabled) == [true, false])
  }

  /// Given stock Immich, the lists of the server's are hidden, and so is "in an album / not in one", which stock Immich drops
  /// (fail closed, 6.15); Favorites stays.
  @Test func stockImmichHidesWhatItCannotDo() {
    let quick = bar([.people, .albums, .favorites, .mediaType], server: .stock, options: .unsupported, whole: nil)
    #expect(quick.filters.map(\.id) == [.favorites, .mediaType])
    #expect(!SearchWidgetID.albums.descriptor.requires(.stock) && SearchWidgetID.albums.descriptor.requires(Self.server))
  }

  /// The badge counts the filters on that are not in the bar: neither the query, nor what the page fixes, nor what the bar
  /// shows.
  @Test func theBadgeCountsWhatIsOnElsewhere() {
    let quick = bar { state in
      state.filters.favoritesOnly = true
      state.filters.camera = SearchCamera(make: "Sony")
      state.filters.toggle(SearchPerson(filterId: "person:a", name: "Anna"))
      state.submit("dogs")
    }
    #expect(quick.elsewhere == 2)
    #expect(quick.filters.map(\.isActive) == [true, false, false])
    #expect(bar(SearchWidget.defaultQuick, .favorites) { $0.filters.favoritesOnly = true }.elsewhere == 0)
    // In the bar, it is not counted.
    #expect(bar([.favorites, .people]) { $0.filters.favoritesOnly = true }.elsewhere == 0)
  }

  /// A toggle quick filter toggles: on, then off again.
  @Test func aToggleFlips() {
    var filters = SearchFilters()
    let favorites = SearchWidgetID.favorites.descriptor, untagged = SearchWidgetID.untagged.descriptor
    favorites.flip(&filters)
    #expect(filters.favoritesOnly)
    favorites.flip(&filters)
    #expect(!filters.favoritesOnly)
    filters.toggle(SearchTag(id: "t", value: "beach"))
    untagged.flip(&filters)
    #expect(filters.untagged && filters.tags.isEmpty)
  }
}
