import XCTest

/// What stands around a selection: the tab bar gives way to the selection's bar (12.1, owner's U5), and the More menu reads
/// rotate left, rotate right, then 180° from the top (owner's U15).
final class SelectionChromeTests: XCTestCase {
  private var app = XCUIApplication()

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = args
    app.launchWhole()
    let photo = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, '")).firstMatch
    XCTAssertTrue(photo.waitToExist(timeout: 15), "the photos are there")
    settleScreen(1)
  }

  private func named(_ label: String) -> XCUIElement? {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
    _ = all.firstMatch.waitToExist(timeout: 10)
    return all.allElementsBoundByIndex.last { $0.isHittable }
  }

  private var tabBarShows: Bool { app.tabBars.firstMatch.exists && app.tabBars.firstMatch.isHittable }

  /// Long-pressed in the middle of the photos, under the title.
  private func select() {
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4)).press(forDuration: 0.9)
    XCTAssertTrue(app.buttons["clear-selection"].firstMatch.waitToExist(timeout: 5), "selecting")
  }

  private func clear() {
    app.buttons["clear-selection"].firstMatch.tapWhenStill()
    XCTAssertTrue(app.buttons["clear-selection"].firstMatch.waitToGo(timeout: 5))
  }

  /// Until the bar has gone, or come back: it slides.
  private func tabBar(shows: Bool, _ what: String, line: UInt = #line) {
    let end = Date().addingTimeInterval(5)
    while tabBarShows != shows && Date() < end { Thread.sleep(forTimeInterval: 0.2) }
    XCTAssertEqual(tabBarShows, shows, "\(what): \(app.tabBars.firstMatch.debugDescription)", line: line)
  }

  func testSelectingInTheLibraryHidesTheTabBar() {
    launch(["-shell", "YES"])
    tabBar(shows: true, "the bar before")
    select()
    tabBar(shows: false, "selecting hides the tab bar")
    clear()
    tabBar(shows: true, "and it comes back")
  }

  func testSelectingInASpaceHidesTheTabBar() {
    launch(["-shell", "YES"])
    named("Spaces")?.tap()
    let cards = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'The very long name of a space'"))
    _ = cards.firstMatch.waitToExist(timeout: 10)
    guard let card = cards.allElementsBoundByIndex.last(where: \.isHittable) else { return XCTFail("no space") }
    card.tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitToExist(timeout: 10))
    settleScreen(1)
    // Below the cover and the albums, on the photos, above the Years, Months and All row.
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.62)).press(forDuration: 0.9)
    XCTAssertTrue(app.buttons["clear-selection"].firstMatch.waitToExist(timeout: 5), "selecting")
    tabBar(shows: false, "selecting hides the tab bar")
    clear()
    tabBar(shows: true, "and it comes back")
  }

  func testTheRotationsReadLeftRightThen180() {
    launch([])
    // The bench's own Photos page, where the editor's rotations are wired: its header says how many are selected.
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4)).press(forDuration: 0.9)
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "selected").firstMatch.waitToExist(timeout: 5), "selecting")
    XCTAssertTrue(app.tapButton("selection-more", label: "More", symbol: "ellipsis"), "the bar's More")
    let tops = ["Rotate left", "Rotate right", "Rotate 180°"].map { label -> CGFloat in
      guard let item = named(label) else {
        XCTFail("no \(label)")
        return 0
      }
      return item.frame.minY
    }
    XCTAssertLessThan(tops[0], tops[1], "left above right")
    XCTAssertLessThan(tops[1], tops[2], "right above 180°")
  }
}
