import XCTest

/// The list pages as they were before list search (search spec 6.9, slice 21j: "existing list behaviour is unchanged"): when
/// nothing is searched, sorting, tapping into an item and back, and pull to refresh behave as before, with no field over them.
final class ListBehaviourTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func tap(_ label: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
    _ = found.firstMatch.waitForExistence(timeout: 10)
    guard let e = found.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("nothing called \(label)", line: line) }
    e.tap()
  }

  private func open(_ name: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name))
    _ = found.firstMatch.waitForExistence(timeout: 10)
    guard let e = found.allElementsBoundByIndex.first(where: { $0.isHittable }) else { return XCTFail("nothing called \(name)", line: line) }
    e.tap()
  }

  private func shows(_ name: String, timeout: Double = 5) -> Bool {
    app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch.waitForExistence(timeout: timeout)
  }

  /// The album cards in reading order.
  private func albums() -> [String] {
    app.descendants(matching: .any).matching(identifier: "album").allElementsBoundByIndex.filter(\.isHittable)
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.map { String($0.label.prefix { $0 != "," }) }
  }

  /// Albums: the sort menu orders them by title; an album opens and back returns; a pull down refreshes and keeps the list.
  func testAlbumsSortOpenBackAndRefresh() {
    launch(["-albums", "YES"])
    tap("Albums")
    XCTAssertTrue(shows("Dolomites", timeout: 10))
    XCTAssertFalse(id("search-field").exists, "no field while not searching")
    id("album-options").tap()
    tap("Album title")
    sleep(1)
    let sorted = albums()
    XCTAssertEqual(Array(sorted.prefix(2)), ["Dolomites", "Empty"], "by title")
    open("Lisbon")
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "the album opened")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(shows("Dolomites", timeout: 10), "back to the list")
    XCTAssertEqual(Array(albums().prefix(2)), ["Dolomites", "Empty"], "the sort kept")
    let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
    start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.8)))
    sleep(2)
    XCTAssertTrue(shows("Dolomites"), "refreshed, still there")
    XCTAssertTrue(app.tabBars.firstMatch.exists, "the tab bar stays")
  }

  /// Spaces: a space opens and back returns to the list.
  func testSpacesOpenAndBack() {
    launch([])
    tap("Spaces")
    XCTAssertTrue(shows("Empty", timeout: 10))
    open("The very long name of a space")
    XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Years'")).firstMatch.waitForExistence(timeout: 10),
      "the space opened")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(shows("Empty", timeout: 10), "back to the list")
  }

  /// People: a person opens their page.
  func testPeopleOpenAPerson() {
    launch(["-bar", "photos,people,library,search", "-peopleList", "YES"])
    tap("People")
    XCTAssertTrue(shows("Élodie", timeout: 10))
    open("Élodie")
    XCTAssertTrue(app.navigationBars["Élodie"].waitForExistence(timeout: 10), "the person's page")
  }

  /// Places: a city opens its page.
  func testPlacesOpenACity() {
    launch(["-bar", "photos,places,library,search", "-placesList", "YES"])
    tap("Places")
    XCTAssertTrue(shows("Lisbon", timeout: 10))
    open("Lisbon")
    XCTAssertTrue(app.navigationBars["Lisbon"].waitForExistence(timeout: 10), "the city's page")
  }
}
