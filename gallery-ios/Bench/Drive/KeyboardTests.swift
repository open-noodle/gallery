import XCTest

/// The screen tests see the keyboard a phone draws, keys and all, on every simulator a run uses: Xcode's clones for parallel
/// runs (WORKERS=4) were once seen drawing only the bar a hardware keyboard leaves. tools/grid-tests.sh turns the keyboard's
/// "minimize when a hardware keyboard is attached" off on the simulator they are cloned from; this test stands guard.
final class KeyboardTests: XCTestCase {
  func testTheSoftwareKeyboardIsDrawn() {
    continueAfterFailure = false
    let app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"]
    app.launchWhole()
    let search = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'"))
    XCTAssertTrue(search.firstMatch.waitToExist(timeout: 10))
    search.allElementsBoundByIndex.last { $0.isHittable }?.tap()
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened")
    field.tap()
    // A key of a hardware keyboard, as XCTest sends one: the system then counts a keyboard as attached.
    app.typeKey(XCUIKeyboardKey.escape.rawValue, modifierFlags: [])
    field.tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "typing opened")
    let q = app.keyboards.firstMatch.keys["q"]
    XCTAssertTrue(q.waitToExist(timeout: 5), "the keys are drawn")
    XCTAssertGreaterThan(q.frame.minY, app.frame.height / 2, "at the bottom of the screen")
    field.typeText("do")
    XCTAssertTrue(q.waitToExist(timeout: 5), "the keys stay after typing")
    // "do" is typed: the round button hides the keyboard.
    app.descendants(matching: .any).matching(identifier: "search-hide-keyboard").firstMatch.tap()
    XCTAssertTrue(q.waitToGo(timeout: 5), "the keyboard went")
    field.tap()
    XCTAssertTrue(q.waitToExist(timeout: 5), "and comes back with its keys")
  }
}
