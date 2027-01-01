import XCTest

/// Search where you are, in the bench's shell over the bundled library with its stand-in
/// server (`BenchSearchServer`): Search opens on the page the user is on, without going anywhere; the results scroll; ✕ gives
/// the page back, its stack and where it stood; back on that page ends the search first; a search survives the app ending.
final class SearchTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func element(_ predicate: NSPredicate, timeout: Double = 10) -> XCUIElement? {
    let found = app.descendants(matching: .any).matching(predicate)
    _ = found.firstMatch.waitToExist(timeout: timeout)
    return found.allElementsBoundByIndex.last { $0.isHittable }
  }

  private func tap(_ label: String, line: UInt = #line) {
    guard let e = element(NSPredicate(format: "label == %@", label)) else { return XCTFail("nothing called \(label)", line: line) }
    e.tap()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private var field: XCUIElement { id("search-field") }
  private var count: XCUIElement { id("search-count") }

  /// The photos at the top of the screen, in reading order: where the grid stands.
  private func top() -> [String] {
    let tiles = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '"))
    let screen = app.frame
    return tiles.allElementsBoundByIndex.filter { $0.frame.minY > screen.height * 0.2 && $0.frame.maxY < screen.height * 0.6 }
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.prefix(6).map(\.label)
  }

  private func openSearch(line: UInt = #line) {
    XCTAssertTrue(app.tapSearchInBar(), "nothing called Search", line: line)
    XCTAssertTrue(field.waitToExist(timeout: 10), "the field came", line: line)
    XCTAssertTrue(count.waitToExist(timeout: 10), "the count came", line: line)
    // Search opens with the keyboard; Return with nothing typed puts it away, so that swipes land on the photos.
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "the keyboard came with it", line: line)
    field.typeText("\n")
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "the keyboard went", line: line)
  }

  private func closeSearch(line: UInt = #line) {
    id("search-close").tap()
    XCTAssertTrue(field.waitToGo(timeout: 10), "the field went", line: line)
  }

  /// The results scroll down and back up, and the search is still there.
  private func scrollResults(_ page: String, line: UInt = #line) {
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    XCTAssertTrue(field.exists && count.exists, "\(page): still searching, scrolled down", line: line)
    app.swipeDown()
    app.swipeDown()
    settleScreen(1)
    XCTAssertTrue(field.exists && count.exists, "\(page): still searching, scrolled back up", line: line)
  }

  /// Given a scope page scrolled down, when search opens with nothing asked, the photos scroll and ✕ closes it, then the same
  /// page is there with the same photos at the top as when it closed, and it still scrolls. An empty search shows the page's own
  /// photos, so they scrolled themselves; ✕ moves nothing. After results, the page's place comes back
  /// (`ModelTests.testThePageComesBackWhereResultsCoveredIt`).
  private func openScrollClose(_ page: String, onPage: () -> Bool, line: UInt = #line) {
    app.swipeUp()
    settleScreen(1)
    let before = top()
    XCTAssertFalse(before.isEmpty, "\(page): photos on screen", line: line)
    openSearch(line: line)
    XCTAssertTrue(onPage(), "\(page): search opened where the user was", line: line)
    scrollResults(page, line: line)
    let closing = top()
    closeSearch(line: line)
    settleScreen(1)
    XCTAssertTrue(onPage(), "\(page): still there after ✕", line: line)
    XCTAssertEqual(top(), closing, "\(page): where it stood when search closed", line: line)
    app.swipeUp()
    settleScreen(1)
    XCTAssertNotEqual(top(), before, "\(page): scrolls after the search", line: line)
    app.swipeDown()
    settleScreen(1)
    XCTAssertTrue(onPage(), "\(page): a swipe back down scrolls, and does not close the page", line: line)
  }

  private func has(_ label: String, timeout: Double = 3) -> Bool {
    app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch.waitToExist(timeout: timeout)
  }

  // MARK: Each scope page

  func testTheLibrary() {
    launch()
    openScrollClose("Library") { count.exists || has("Library") }
  }

  func testAnAlbumKeepsItsStack() {
    launch()
    tap("Albums")
    tap("Dolomites")
    XCTAssertTrue(id("album-header").waitToExist(timeout: 10))
    openScrollClose("album") { app.navigationBars.firstMatch.exists }
    // Back leaves the album for the list it came from: the stack was kept.
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(has("Dolomites", timeout: 10), "back to the list of albums")
  }

  func testASpace() {
    launch()
    tap("Spaces")
    guard let card = element(NSPredicate(format: "label CONTAINS 'The very long name of a space'")) else { return XCTFail("no space") }
    card.tap()
    XCTAssertTrue(has("Years", timeout: 5))
    openScrollClose("space") { app.navigationBars.firstMatch.exists }
  }

  func testAPersonSearchesTheirPhotos() {
    launch(["-bar", "photos,people,library,search"])
    tap("People")
    tap("Anna")
    settleScreen(1)
    openSearch()
    XCTAssertEqual(field.placeholderValue, "Search Anna's photos")
    scrollResults("person")
    closeSearch()
    XCTAssertTrue(app.navigationBars["Anna"].waitToExist(timeout: 5), "the person's page is still there")
  }

  func testFavorites() {
    launch(["-bar", "photos,favorites,library,search"])
    tap("Favorites")
    settleScreen(1)
    openSearch()
    XCTAssertEqual(field.placeholderValue, "Search favorites")
    scrollResults("favorites")
    closeSearch()
    XCTAssertTrue(app.navigationBars["Favorites"].waitToExist(timeout: 5))
  }

  // MARK: The rest of the session

  /// On the page a search started on, back ends the search and the page stays; the next back leaves it.
  func testBackEndsTheSearchFirst() {
    launch()
    tap("Albums")
    tap("Dolomites")
    XCTAssertTrue(id("album-header").waitToExist(timeout: 10))
    openSearch()
    id("BackButton").tap()
    XCTAssertTrue(field.waitToGo(timeout: 5), "the search ended")
    XCTAssertTrue(id("album-header").exists, "the album stayed")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(has("Dolomites", timeout: 10), "the next back leaves the album")
  }

  /// The count's menu shows Months and back to All; the count names Months meanwhile, and the results scroll in Months.
  func testTheCountMenuSwitchesToMonthsAndBack() {
    launch()
    openSearch()
    XCTAssertTrue(count.label.hasSuffix("photos"), count.label)
    count.tap()
    tap("Months")
    let months = NSPredicate(format: "label ENDSWITH 'Months'")
    waitUntil(months, count, timeout: 5)
    scrollResults("Library in Months")
    count.tap()
    tap("All")
    waitUntil(NSPredicate(format: "NOT (label CONTAINS 'Months')"), count, timeout: 5)
  }

  /// Return runs photos that look like the text; a text that finds nothing says so and offers to clear; clearing brings them
  /// back.
  func testATextAndNothingMatches() {
    launch()
    openSearch()
    let all = count.label
    field.tap()
    field.typeText("nothing\n")
    XCTAssertTrue(id("search-nothing").waitToExist(timeout: 10), "nothing matches")
    id("search-clear").tap()
    waitUntil(NSPredicate(format: "label == %@", all), count, timeout: 10)
    field.tap()
    field.typeText("dogs\n")
    waitUntil(NSPredicate(format: "label != %@ AND NOT (label BEGINSWITH 'Searching')", all), count, timeout: 10)
    scrollResults("smart search")
  }

  /// A server that cannot be reached: the failure is said, with Retry, and the count gives no number of the photos still
  /// under it, which are not the answer.
  func testAFailureOffersRetry() {
    launch()
    openSearch()
    field.tap()
    field.typeText("fail\n")
    XCTAssertTrue(id("search-retry").waitToExist(timeout: 10), "retry offered")
    XCTAssertEqual(count.label, "Failed", "no count of photos that are not the answer")
  }

  /// Given a search with a text in Months, when the app ends in the background and opens again, then the search is open again
  /// with its text, and ✕ closes it.
  func testASearchSurvivesTheAppEnding() {
    launch()
    openSearch()
    field.tap()
    field.typeText("dogs\n")
    sleep(2)
    let found = count.label
    XCUIDevice.shared.press(.home)
    sleep(2)
    app.terminate()
    launch(["-restore", "YES"])
    XCTAssertTrue(field.waitToExist(timeout: 15), "the search is open again")
    // The text is the query's token now, read as its words, and the field's own text is empty.
    XCTAssertEqual(field.value as? String, "“dogs”")
    waitUntil(NSPredicate(format: "label == %@", found), count, timeout: 10)
    scrollResults("restored")
    closeSearch()
    XCTAssertTrue(has("Library", timeout: 5))
  }

  /// Read-only mode has no search.
  func testReadOnlyHasNoSearch() {
    launch(["-readOnly", "YES"])
    settleScreen(2)
    if let search = element(NSPredicate(format: "label == 'Search'"), timeout: 3) { search.tap() }
    sleep(1)
    XCTAssertFalse(field.exists)
  }
}
