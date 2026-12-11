import XCTest

/// A hardware keyboard's arrows work at once after the viewer or a memory opens; both take first responder a turn after
/// the frame they open in, not inside it. Here the keys arrive through the responder chain even without that call, so
/// this guards the behaviour, not the call. (Escape, as XCTest types it, reaches neither, before the change or after.)
final class OpeningKeysTests: XCTestCase {
  override func setUp() { continueAfterFailure = false }

  private func becomes(_ e: XCUIElement, _ value: String, within t: TimeInterval) -> Bool {
    let p = NSPredicate(format: "value == %@", value)
    return XCTWaiter.wait(for: [expectation(for: p, evaluatedWith: e)], timeout: t) == .completed
  }

  func testTheViewerTakesTheArrowsOnceOpen() {
    let app = XCUIApplication()
    app.launchArguments = ["-show", "3", "-reduced", "1"]
    app.launchWhole()
    XCTAssertTrue(app.buttons["Back"].waitToExist(timeout: 60), "the viewer did not open")
    let strip = app.otherElements["Photos"]
    XCTAssertEqual(strip.value as? String, "Photo 4 of 5,847")
    app.typeKey(XCUIKeyboardKey.rightArrow.rawValue, modifierFlags: [])
    XCTAssertTrue(becomes(strip, "Photo 5 of 5,847", within: 5), "right arrow")
    app.typeKey(XCUIKeyboardKey.downArrow.rawValue, modifierFlags: [])
    XCTAssertTrue(app.buttons["Back"].waitToGo(timeout: 10), "down arrow did not close it")
    XCTAssertTrue(app.tabBars.firstMatch.waitToExist(timeout: 5))
  }

  func testAMemoryTakesTheArrowsOnceOpen() {
    let app = XCUIApplication()
    app.launchArguments = ["-shell", "YES", "-memories", "1", "-reduced", "1"]
    app.launchWhole()
    let card = app.descendants(matching: .any).matching(identifier: "memory-card").firstMatch
    XCTAssertTrue(card.waitToExist(timeout: 30), "no memory in the lane")
    card.tap()
    let photo = app.descendants(matching: .any).matching(identifier: "memory-photo").firstMatch
    XCTAssertTrue(photo.waitToExist(timeout: 30), "the memory did not open")
    let count = (photo.value as? String)?.components(separatedBy: " of ").last ?? "?"
    // Two photos on in less time than its own clock takes for one.
    app.typeKey(XCUIKeyboardKey.rightArrow.rawValue, modifierFlags: [])
    app.typeKey(XCUIKeyboardKey.rightArrow.rawValue, modifierFlags: [])
    XCTAssertTrue(becomes(photo, "Photo 3 of \(count)", within: 2), "right arrow: \(photo.value ?? "")")
  }
}
