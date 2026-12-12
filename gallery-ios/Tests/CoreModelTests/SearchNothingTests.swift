import Testing
@testable import CoreModel

/// "Nothing matches" (search spec 6.3): up to two filters to drop, those that bring most back, each with its count from the
/// options already loaded; none where no widget can tell, and the screen offers Clear filters.
struct SearchNothingTests {
  private func options(months: [Int]? = nil, photos: Int? = nil, videos: Int? = nil) -> SearchOptions {
    var part = SearchOptionsPart()
    part.months = months.map { $0.enumerated().map { SearchMonth(year: 2024, month: $0.offset + 1, count: $0.element) } }
    if photos != nil || videos != nil {
      part.mediaTypes = [SearchNamedCount("IMAGE", count: photos), SearchNamedCount("VIDEO", count: videos)]
    }
    var options = SearchOptions()
    options.merge(part)
    return options
  }

  private func state(_ change: (inout SearchFilters) -> Void) -> SearchState {
    var state = SearchState()
    change(&state.filters)
    return state
  }

  /// Given 2024 and Videos and a country set, with the months and media types loaded, then "Without" offers When and Photo or
  /// video, the one bringing most back first; Places cannot tell and is not offered.
  @Test func theTwoFiltersBringingMostBackAreOffered() {
    let s = state {
      $0.date = .year(2024)
      $0.mediaType = .video
      $0.place = SearchPlace(country: "Japan")
    }
    let withouts = s.withouts(in: .photos(), options: options(months: [3, 4], photos: 20, videos: 0))
    #expect(withouts == [SearchWithout(widget: .mediaType, count: 20), SearchWithout(widget: .when, count: 7)])
  }

  /// Given a filter whose drop would still leave nothing, then it is not offered; at most two are.
  @Test func onlyThoseThatBringSomethingBackAndAtMostTwo() {
    let s = state {
      $0.date = .year(2024)
      $0.mediaType = .video
    }
    #expect(s.withouts(in: .photos(), options: options(months: [0, 0], photos: 5, videos: 0)) == [
      SearchWithout(widget: .mediaType, count: 5),
    ])
    // Of three, the two that bring most back; a tie keeps the catalogue's order.
    let three = [
      SearchWithout(widget: .when, count: 3), SearchWithout(widget: .mediaType, count: 9), SearchWithout(widget: .places, count: 3),
    ]
    #expect(SearchWithout.best(three) == [SearchWithout(widget: .mediaType, count: 9), SearchWithout(widget: .when, count: 3)])
  }

  /// Given filters whose counts are not loaded, or that no list can count without, then nothing: Clear filters it is.
  @Test func nothingLoadedOffersNoWithout() {
    let s = state {
      $0.date = .year(2024)
      $0.favoritesOnly = true
    }
    #expect(s.withouts(in: .photos(), options: SearchOptions()).isEmpty)
    #expect(state { $0.favoritesOnly = true }.withouts(in: .photos(), options: options(months: [3])).isEmpty)
  }

  /// Given a page that fixes a filter, then that filter is never offered to drop.
  @Test func whatThePageFixesIsNotOffered() {
    let s = state { $0.mediaType = .video }
    #expect(s.withouts(in: .videos, options: options(photos: 3, videos: 0)).isEmpty)
  }
}
