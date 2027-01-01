import CoreAPI
import CoreModel
@testable import FeatureSearch
@testable import GalleryBench
import SwiftUI
import UITimeline
import XCTest

/// Opening search changes nothing on the page until something is asked: an empty search finds the page's
/// own photos, so they stay, undimmed and not drawn again, and the server is not asked for them.
@MainActor final class SearchGridTests: XCTestCase {
  private func until(_ seconds: Double = 10, _ done: () -> Bool) async {
    let end = Date().addingTimeInterval(seconds)
    while !done(), Date() < end { try? await Task.sleep(for: .milliseconds(50)) }
  }

  func testAnEmptySearchKeepsThePagesPhotos() async throws {
    let t = Timeline(Options())
    let server = BenchSearchServer(t.index.snapshot, albums: BenchAlbums(t).library, spaces: BenchSpaces(t).library)
    let search = SearchSessionModel(SearchFeature(SearchPorts(results: server, options: server, local: server, rows: ServerRows())))
    let grid = t.model, own = grid.index
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())

    search.follow(session, grid: grid)
    try? await Task.sleep(for: .seconds(1))
    XCTAssertFalse(grid.isCovered, "the page's own photos")
    XCTAssertTrue(grid.index === own, "the very list the page showed")
    XCTAssertFalse(grid.isDimmed)
    XCTAssertNil(search.results, "nothing asked")
    XCTAssertEqual(search.total, own.size)

    // A filter asks for results, which cover the page.
    session.state.filters.favoritesOnly = true
    search.follow(session, grid: grid)
    await until { grid.isCovered }
    XCTAssertTrue(grid.isCovered, "results for favorites")

    // Taken off again: the page's own photos come back, and nothing more is asked.
    session.state.filters.favoritesOnly = false
    search.follow(session, grid: grid)
    XCTAssertFalse(grid.isCovered)
    XCTAssertTrue(grid.index === own)
    XCTAssertFalse(grid.isDimmed)
    XCTAssertNil(search.results)

    // The oldest first is another order than the page's: that one is asked for.
    session.state.setSort(.oldest)
    search.follow(session, grid: grid)
    await until { grid.isCovered }
    XCTAssertTrue(grid.isCovered, "results oldest first")
  }

  /// Given the keyboard up with something typed and a filter set, when a finger scrolls the photos or opens one, then the keyboard
  /// goes and both stay; a scroll the app makes, as to the top for a new answer, leaves the keyboard. After the search a drag is nobody's.
  func testAFingerOnThePhotosPutsTheKeyboardAway() async throws {
    let t = Timeline(Options())
    let server = BenchSearchServer(t.index.snapshot, albums: BenchAlbums(t).library, spaces: BenchSpaces(t).library)
    let search = SearchSessionModel(SearchFeature(SearchPorts(results: server, options: server, local: server, rows: ServerRows())))
    let grid = t.model
    let window = UIWindow(frame: CGRect(x: 0, y: 0, width: 390, height: 800))
    window.rootViewController = UIHostingController(rootView: TimelineLayers(grid, head: 60, foot: 60, rtl: false))
    window.isHidden = false
    defer { window.isHidden = true }
    await until { grid.view != nil }
    let view = try XCTUnwrap(grid.view)

    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    session.state.filters.favoritesOnly = true
    search.follow(session, grid: grid)
    search.isTyping = true
    search.typing.text = "kyo"
    view.scroll.setContentOffset(CGPoint(x: 0, y: 300), animated: false)
    view.toTop()
    await until(1) { !search.isTyping }
    XCTAssertTrue(search.isTyping, "the app's own scroll leaves the keyboard")

    view.scrollViewWillBeginDragging(view.scroll)
    XCTAssertFalse(search.isTyping, "a finger puts it away")
    XCTAssertEqual(search.typing.text, "kyo", "what is typed stays")
    XCTAssertEqual(search.session?.state.filters.favoritesOnly, true, "and the filter")

    // So does opening a photo, a moment before it covers the page: a keyboard still up there would be back with the page.
    search.isTyping = true
    search.typing.text = "kyo"
    var opened = 0
    let opens = expectation(description: "the photo opens")
    grid.onOpen = { _, _ in
      opened += 1
      opens.fulfill()
    }
    view.onOpen(view.index.key(0), .zero)
    XCTAssertFalse(search.isTyping, "a photo opened puts it away")
    XCTAssertEqual(search.typing.text, "kyo")
    XCTAssertEqual(opened, 0, "the keyboard goes first")
    await fulfillment(of: [opens], timeout: 2)
    // Without the keyboard, at once.
    grid.onOpen = { _, _ in opened += 1 }
    view.onOpen(view.index.key(0), .zero)
    XCTAssertEqual(opened, 2)

    // The round button is as before: the text goes with the keyboard.
    search.isTyping = true
    search.isTyping = false
    XCTAssertEqual(search.typing.text, "")

    search.isTyping = true
    search.follow(nil, grid: grid)
    XCTAssertFalse(search.isTyping)
    grid.onDrag()
  }

  /// Given the keyboard up, when a filter's picker is opened and closed, then the keyboard is up again; hidden before, or the search
  /// ended or moved meanwhile, it stays away. A picker opened from another's place counts as one.
  func testTheKeyboardComesBackWhenAFilterCloses() {
    let t = Timeline(Options())
    let server = BenchSearchServer(t.index.snapshot, albums: BenchAlbums(t).library, spaces: BenchSpaces(t).library)
    let search = SearchSessionModel(SearchFeature(SearchPorts(results: server, options: server, local: server, rows: ServerRows())))
    var session = SearchSession(place: "photos", depth: 0, scope: .photos())
    search.follow(session, grid: t.model)

    search.isTyping = true
    search.filtersOpened()
    XCTAssertFalse(search.isTyping, "it makes way")
    session.state.filters.favoritesOnly = true
    search.follow(session, grid: t.model)
    search.filtersOpened()
    search.filtersClosed()
    XCTAssertTrue(search.isTyping, "and comes back, a filter picked")

    search.isTyping = false
    search.filtersOpened()
    search.filtersClosed()
    XCTAssertFalse(search.isTyping, "hidden before, hidden after")

    // Brought back and hidden by hand while a picker is open.
    search.isTyping = true
    search.filtersOpened()
    search.isTyping = true
    search.isTyping = false
    search.filtersClosed()
    XCTAssertFalse(search.isTyping)

    search.isTyping = true
    search.filtersOpened()
    session.depth = 1
    search.follow(session, grid: t.model)
    search.filtersClosed()
    XCTAssertFalse(search.isTyping, "the search moved to another page")

    search.isTyping = true
    search.filtersOpened()
    search.follow(nil, grid: t.model)
    search.filtersClosed()
    XCTAssertFalse(search.isTyping, "the search ended")
  }
}
