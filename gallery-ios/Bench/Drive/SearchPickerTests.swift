import XCTest

/// The quick filter bar and its pickers (search spec 6.4, 6.5, slice 21d), end to end in the bench's shell: the field, the bar,
/// the pickers, the session, the options and results of `BenchSearchServer`, which counts and narrows as the server does, and
/// the grid. Each choice changes the results and the count at once, while the picker stays up.
final class SearchPickerTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private var count: XCUIElement { id("search-count") }

  private func tapId(_ identifier: String, line: UInt = #line) {
    let e = id(identifier)
    XCTAssertTrue(e.waitForExistence(timeout: 10), "no \(identifier)", line: line)
    e.tap()
  }

  private func openSearch() {
    let search = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).allElementsBoundByIndex
      .last { $0.isHittable }
    search?.tap()
    XCTAssertTrue(count.waitForExistence(timeout: 10))
    XCTAssertTrue(id("quick-people").waitForExistence(timeout: 10), "the quick filters came")
    settle()
  }

  /// Until the count stops saying "Searching…".
  private func settle(line: UInt = #line) {
    expectation(for: NSPredicate(format: "NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 10)
  }

  /// The count changes from `was`, and the grid's first photos with it.
  private func changed(from was: String, grid: [String], _ what: String, line: UInt = #line) -> String {
    expectation(for: NSPredicate(format: "label != %@ AND NOT (label BEGINSWITH 'Searching')", was), evaluatedWith: count)
    waitForExpectations(timeout: 10)
    sleep(1)
    XCTAssertNotEqual(top(), grid, "\(what): the grid shows other photos", line: line)
    return count.label
  }

  /// The photos at the top of the grid, above any sheet.
  private func top() -> [String] {
    let tiles = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '"))
    let h = app.frame.height
    return tiles.allElementsBoundByIndex.filter { $0.frame.midY > h * 0.12 && $0.frame.midY < h * 0.42 }
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.prefix(10).map(\.label)
  }

  /// A swipe down on the sheet's top closes it.
  private func closeSheet() {
    let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.49))
    from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.99)))
    sleep(1)
  }

  // MARK: Each picker filters live

  /// Given the Library, when Anna then Ben are chosen in People, a year in When and a country in Places, then after each the
  /// count and the photos change while the picker is up; the People icon reads both names, and Clear takes them back.
  func testEachQuickPickerFiltersLiveWithCounts() {
    launch()
    openSearch()
    var was = count.label
    XCTAssertTrue(was.hasSuffix("photos"), was)

    tapId("quick-people")
    let anna = id("person-Anna")
    XCTAssertTrue(anna.waitForExistence(timeout: 10), "Anna is offered")
    XCTAssertTrue(anna.label.contains("1,949"), "with her count: \(anna.label)")
    var grid = top()
    anna.tap()
    was = changed(from: was, grid: grid, "Anna")
    grid = top()
    tapId("person-Ben")
    was = changed(from: was, grid: grid, "Anna and Ben")
    XCTAssertTrue(id("person-Ben").isSelected && id("person-Anna").isSelected, "both are ringed as chosen")
    XCTAssertTrue(id("person-Anna").label.contains("488"), "Anna's count is with Ben now: \(id("person-Anna").label)")
    closeSheet()
    XCTAssertEqual(id("quick-people").value as? String, "Anna and Ben")

    tapId("quick-when")
    grid = top()
    tapId("year-2024")
    was = changed(from: was, grid: grid, "2024")
    closeSheet()
    XCTAssertTrue(id("quick-when").isSelected, "When is on")

    tapId("quick-places")
    grid = top()
    tapId("place-Japan")
    was = changed(from: was, grid: grid, "Japan")
    grid = top()
    tapId("picker-clear")
    was = changed(from: was, grid: grid, "Places cleared")
    closeSheet()
    XCTAssertFalse(id("quick-places").isSelected, "Places is off again")
  }

  /// Given Zoe, who is never in a photo with Ben, when Ben is chosen in People, then Zoe stays in the picker, greyed and not
  /// tappable, instead of vanishing (#910), and the others stay too; taking Ben back makes her tappable again.
  func testPeopleAChoiceLeavesNothingStayGreyed() {
    launch(["-lonePerson", "YES"])
    openSearch()
    let was = count.label
    tapId("quick-people")
    let zoe = id("person-Zoe")
    XCTAssertTrue(zoe.waitForExistence(timeout: 10), "Zoe is offered")
    XCTAssertTrue(zoe.isEnabled)
    let grid = top()
    tapId("person-Ben")
    let withBen = changed(from: was, grid: grid, "Ben")
    sleep(1)
    XCTAssertTrue(zoe.exists, "Zoe stays")
    XCTAssertFalse(zoe.isEnabled, "greyed: she has no photo with Ben")
    XCTAssertTrue(id("person-Anna").exists && id("person-Anna").isEnabled, "Anna, with photos with Ben, stays as she was")
    tapId("person-Ben")
    // The whole library again: the count it had before.
    expectation(for: NSPredicate(format: "label == %@", was), evaluatedWith: count)
    waitForExpectations(timeout: 10)
    XCTAssertNotEqual(withBen, was)
    XCTAssertTrue(zoe.waitForExistence(timeout: 5) && zoe.isEnabled, "Zoe can be chosen again")
  }

  /// Given Favorites among the quick filters, a tap turns it on and the count changes; another turns it off again.
  func testAToggleQuickFilterToggles() {
    launch(["-searchQuick", "people,favorites,when"])
    openSearch()
    let all = count.label, grid = top()
    tapId("quick-favorites")
    _ = changed(from: all, grid: grid, "Favorites")
    XCTAssertTrue(id("quick-favorites").isSelected)
    XCTAssertFalse(app.sheets.firstMatch.exists, "a toggle opens no picker")
    tapId("quick-favorites")
    expectation(for: NSPredicate(format: "label == %@", all), evaluatedWith: count)
    waitForExpectations(timeout: 10)
  }

  /// Filters on outside the bar badge the Filters button.
  func testTheFiltersButtonCountsWhatIsNotInTheBar() {
    launch()
    openSearch()
    XCTAssertEqual(id("search-filters").value as? String ?? "", "")
    tapId("search-filters")
    tapId("widget-favorites-open")
    tapId("filters-show")
    expectation(for: NSPredicate(format: "value == 'Active: 1'"), evaluatedWith: id("search-filters"))
    waitForExpectations(timeout: 10)
  }

  // MARK: Relevance order (6.3)

  /// Given Months, when a text is searched, then the results are ranked: the grid is in All, the scrubber says "N of M",
  /// Years and Months are greyed in the count's menu; sorting by Newest brings dates and Months back.
  func testRelevanceShowsPositionNotDates() {
    launch()
    openSearch()
    count.tap()
    app.buttons["Months"].tap()
    expectation(for: NSPredicate(format: "label ENDSWITH 'Months'"), evaluatedWith: count)
    waitForExpectations(timeout: 5)
    let field = id("search-field")
    field.tap()
    field.typeText("dogs\n")
    expectation(for: NSPredicate(format: "NOT (label CONTAINS 'Months') AND NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 10)

    app.swipeUp()
    sleep(1)
    let scrubber = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Timeline'")).firstMatch
    XCTAssertTrue(scrubber.waitForExistence(timeout: 5), "the scrubber is there")
    let position = scrubber.value as? String ?? ""
    XCTAssertNotNil(position.range(of: #"^[0-9,]+ of [0-9,]+$"#, options: .regularExpression), "the scrubber says where: \(position)")

    count.tap()
    XCTAssertFalse(app.buttons["Years"].isEnabled, "Years is greyed")
    XCTAssertFalse(app.buttons["Months"].isEnabled, "Months is greyed")
    XCTAssertTrue(
      app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Sorted by relevance'")).firstMatch.exists,
      "the menu says why")
    app.buttons["Newest first"].tap()
    expectation(for: NSPredicate(format: "label ENDSWITH 'Months'"), evaluatedWith: count)
    waitForExpectations(timeout: 10)
    let dated = scrubber.value as? String ?? ""
    XCTAssertNil(dated.range(of: " of ", options: .literal), "dates again: \(dated)")
  }
}
