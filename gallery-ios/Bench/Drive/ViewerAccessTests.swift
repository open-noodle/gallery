import XCTest

/// The open viewer as VoiceOver, Voice Control and Switch Control are given it: every control and sheet found by its
/// name and used by it, and nothing of the list underneath among them (its tiles share the photo's name, its tab bar has
/// another More and another Photos).
final class ViewerAccessTests: XCTestCase {
  private var app = XCUIApplication()

  override func setUp() { continueAfterFailure = false }

  private func open(_ more: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-show", "3", "-reduced", "1"] + more
    app.launchWhole()
    XCTAssertTrue(app.buttons["Back"].waitForExistence(timeout: 60), "the viewer did not open")
  }

  private func named(_ label: String) -> XCUIElementQuery {
    app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
  }

  /// One element of that name, which can be touched.
  private func only(_ label: String, line: UInt = #line) -> XCUIElement {
    let all = named(label)
    XCTAssertEqual(all.count, 1, "\(label): \(all.debugDescription)", line: line)
    let e = all.firstMatch
    XCTAssertTrue(e.isHittable, "\(label) cannot be touched", line: line)
    return e
  }

  private var behind: Int {
    app.tabBars.count + app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '")).count
  }

  func testEveryControlIsThereByNameAndNothingOfTheListBehind() {
    open()
    XCTAssertEqual(behind, 0, "the list under the viewer is in the tree")
    for label in ["Back", "More", "Share", "Details", "Add to…"] { _ = only(label) }
    let photo = app.images.matching(NSPredicate(format: "label BEGINSWITH 'Photo, '")).firstMatch
    XCTAssertTrue(photo.exists)
    let strip = app.otherElements["Photos"]
    XCTAssertTrue(strip.exists)
    XCTAssertEqual(strip.value as? String, "Photo 4 of 5,847")
  }

  func testTheMenuAndTheDetailsAreUsedByTheirNames() {
    open()
    only("More").tap()
    // The menu's own Details, above the bar's.
    let item = named("Details").allElementsBoundByIndex.first { $0.isHittable && $0.frame.minY < 400 }
    XCTAssertNotNil(item, named("Details").debugDescription)
    item?.tap()
    XCTAssertTrue(app.buttons["Back"].waitForNonExistence(timeout: 5), "the details did not open")
    XCTAssertEqual(behind, 0)
  }

  func testTheShareSheetIsThereByItsParts() {
    open()
    only("Share").tap()
    XCTAssertTrue(app.otherElements["ActivityListView"].waitForExistence(timeout: 15), "no share sheet")
    XCTAssertTrue(app.cells["Copy"].exists)
  }

  func testBackClosesAndTheListComesBack() {
    open()
    only("Back").tap()
    XCTAssertTrue(app.buttons["Back"].waitForNonExistence(timeout: 10))
    XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 5))
    XCTAssertGreaterThan(behind, 0)
  }
}
