import XCTest

/// Read-only mode (12.5): the tabs but Photos, search, every action and selecting are off, whether it was on at launch or
/// turned on by holding the account's picture (owner's B10: in the bench a photo could still be selected and archived, and in
/// the app the other tabs looked as usable as ever).
final class ReadOnlyTests: XCTestCase {
  private var app = XCUIApplication()

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "account").firstMatch.waitForExistence(timeout: 15))
    sleep(1)
  }

  private func tab(_ label: String) -> XCUIElement { app.tabBars.firstMatch.buttons[label] }

  private var selecting: Bool { app.buttons["clear-selection"].firstMatch.waitForExistence(timeout: 2) }

  private func hold() { app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4)).press(forDuration: 0.9) }

  private func toggle() {
    app.descendants(matching: .any).matching(identifier: "account").firstMatch.press(forDuration: 1.2)
    sleep(1)
  }

  /// Everything but looking is off: no selection, no other tab, no search. (The other tabs are drawn dimmed; the tree does
  /// not say so, so what is checked is that touching them goes nowhere.)
  private func isLocked(_ when: String, line: UInt = #line) {
    for label in ["Spaces", "Collections", "Search"] where tab(label).exists {
      tab(label).tap()
      XCTAssertTrue(tab("Library").isSelected, "\(when): \(label) leaves the Library", line: line)
    }
    hold()
    XCTAssertFalse(selecting, "\(when): nothing can be selected", line: line)
    // Held without selecting, the touch ends as a tap and the photo opens, to be looked at.
    let back = app.buttons["Back"].firstMatch
    if back.exists {
      back.tap()
      XCTAssertTrue(back.waitForNonExistence(timeout: 5), line: line)
    }
  }

  func testOnAtLaunchEverythingButLookingIsOff() {
    launch(["-readonly", "YES"])
    isLocked("at launch")
  }

  func testTurnedOnAndOffByHoldingThePicture() {
    launch([])
    toggle()
    isLocked("turned on")
    toggle()
    hold()
    XCTAssertTrue(selecting, "turned off: photos can be selected again")
    app.buttons["clear-selection"].firstMatch.tapWhenStill()
    tab("Spaces").tap()
    XCTAssertTrue(tab("Spaces").isSelected, "turned off: the tabs are back")
  }

  /// The viewer shows a photo and offers nothing to do with it.
  func testTheViewerOffersNoActions() {
    launch([])
    toggle()
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4)).tap()
    XCTAssertTrue(app.buttons["Back"].firstMatch.waitForExistence(timeout: 10), "the viewer opened")
    sleep(1)
    for label in ["Favorite", "Trash", "Delete", "Add to…"] {
      XCTAssertFalse(app.buttons[label].firstMatch.exists, "\(label) in read-only mode")
    }
  }
}
