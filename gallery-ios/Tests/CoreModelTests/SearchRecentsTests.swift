import Foundation
import Testing
@testable import CoreModel

/// Recent searches (search spec 6.7): ten, one list for every page, kept per account; and the albums and spaces opened last.
struct SearchRecentsTests {
  static func text(_ query: String) -> SearchState {
    var state = SearchState()
    state.submit(query)
    return state
  }

  static func person(_ name: String) -> SearchState {
    var state = SearchState()
    state.filters.toggle(SearchPerson(filterId: "person:\(name)", name: name))
    return state
  }

  /// Given an empty search, then nothing is recorded; a filter alone or a text alone is.
  @Test func onlyASearchWithSomethingIsRecorded() {
    var recents = SearchRecents()
    recents.record(SearchState())
    #expect(recents.searches.isEmpty)
    recents.record(Self.person("Anna"))
    recents.record(Self.text("dogs"))
    #expect(recents.searches.map(\.query) == [.text("dogs"), .none])
  }

  /// Given the same filters and query again, then it is one recent, moved to the top; never more than ten.
  @Test func tenNewestFirstWithoutTwins() {
    var recents = SearchRecents()
    for n in 0..<12 { recents.record(Self.text("q\(n)")) }
    #expect(recents.searches.count == 10 && recents.searches.first?.query == .text("q11") && recents.searches.last?.query == .text("q2"))
    recents.record(Self.text("q5"))
    #expect(recents.searches.count == 10 && recents.searches.first?.query == .text("q5"))
    #expect(recents.searches.filter { $0.query == .text("q5") }.count == 1)
    // The sort is not part of a recent.
    var sorted = Self.text("q5")
    sorted.setSort(.oldest)
    recents.record(sorted)
    #expect(recents.searches.count == 10)
  }

  /// A similar-photo search is kept without its photo: what it brought (photos only) goes with it.
  @Test func aSimilarPhotoIsNotKept() {
    var recents = SearchRecents(), state = SearchState()
    state.setReference(RemoteId(high: 1, low: 1))
    recents.record(state)
    #expect(recents.searches.isEmpty)
    state.filters.favoritesOnly = true
    recents.record(state)
    #expect(recents.searches.first?.query == SearchQuery.none && recents.searches.first?.filters.mediaType == .all)
    #expect(recents.searches.first?.filters.favoritesOnly == true)
  }

  /// A search is recorded when it ends or moves to another scope; not while it changes on its page, nor when it starts.
  @Test func recordedWhenItEndsOrMoves() {
    var recents = SearchRecents()
    var library = SearchSession(place: "photos", depth: 0, scope: .photos())
    library.state = Self.text("dogs")
    recents.follow(from: nil, to: library)
    #expect(recents.searches.isEmpty)
    var changed = library
    changed.state = Self.text("cats")
    recents.follow(from: library, to: changed)
    #expect(recents.searches.isEmpty)
    var album = changed
    album.scope = .album(RemoteId(high: 1, low: 1))
    recents.follow(from: changed, to: album)
    #expect(recents.searches.map(\.query) == [.text("cats")])
    recents.follow(from: album, to: nil)
    #expect(recents.searches.map(\.query) == [.text("cats")], "the same search again is one recent")
  }

  /// Clear empties the list.
  @Test func clear() {
    var recents = SearchRecents()
    recents.record(Self.text("dogs"))
    recents.clear()
    #expect(recents.searches.isEmpty)
  }

  /// The albums and spaces opened last, newest first, each once; other pages are not kept.
  @Test func openedNewestFirst() {
    var recents = SearchRecents()
    let a = SearchScope.album(RemoteId(high: 1, low: 1)), b = SearchScope.space(RemoteId(high: 1, low: 2))
    recents.opened(a)
    recents.opened(b)
    recents.opened(a)
    recents.opened(.favorites)
    #expect(recents.openedScopes == [a, b])
    for n in 0..<20 { recents.opened(.album(RemoteId(high: 9, low: UInt64(n)))) }
    #expect(recents.openedScopes.count == SearchRecents.mostOpened)
  }

  /// Kept as text and read back by this version or a later one: missing keys are defaults, a recent this version cannot
  /// read is left out, never the whole list.
  @Test func keptAndReadBack() throws {
    var recents = SearchRecents()
    recents.record(Self.person("Anna"))
    recents.record(Self.text("dogs"))
    recents.opened(.album(RemoteId(high: 1, low: 1)))
    let text = try #require(recents.text)
    #expect(SearchRecents.read(text) == recents)
    #expect(SearchRecents.read(nil) == SearchRecents() && SearchRecents.read("not json") == SearchRecents())
    let later = #"{"searches":[{"query":{"text":{"_0":"dogs"}},"newField":1},{"query":{"rocket":{}}},{"filters":{"favoritesOnly":true}}]}"#
    let read = SearchRecents.read(later)
    // One with nothing this version can read is no search at all.
    #expect(read.searches.count == 2)
    #expect(read.searches[0].query == .text("dogs") && read.searches[1].filters.favoritesOnly)
    #expect(read.openedScopes.isEmpty)
  }
}
