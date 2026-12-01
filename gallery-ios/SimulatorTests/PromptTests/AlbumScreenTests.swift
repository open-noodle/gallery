import XCTest

/// Taps on the album page, with made-up albums.
final class AlbumScreenTests: XCTestCase {
  @MainActor func testTapsIncludeAndDoubleTapsExclude() {
    let app = XCUIApplication()
    app.launchArguments = ["-screen", "albums"]
    app.launch()
    let videos = app.descendants(matching: .any)["album-Videos"].firstMatch, recents = app.descendants(matching: .any)["album-Recents"].firstMatch
    XCTAssert(videos.waitForExistence(timeout: 60))
    let chip = app.buttons["Videos"].firstMatch
    videos.tap()
    XCTAssert(chip.waitForExistence(timeout: 20))
    XCTAssertEqual(chip.value as? String, "Selected")
    videos.doubleTap()
    wait(for: [expectation(for: NSPredicate(format: "value == 'Excluded'"), evaluatedWith: chip)], timeout: 20)
    chip.tap()
    XCTAssert(chip.waitForNonExistence(timeout: 20))
    recents.doubleTap()
    XCTAssert(app.alerts.firstMatch.waitForExistence(timeout: 20))
    XCTAssert(app.alerts.firstMatch.label.contains("cannot be excluded"), app.alerts.firstMatch.label)
    app.alerts.buttons["Done"].tap()
    XCTAssertEqual(app.buttons["Recents"].firstMatch.value as? String, "Selected")
    app.buttons["select-all"].tap()
    XCTAssert(chip.waitForExistence(timeout: 20))
    wait(for: [expectation(for: NSPredicate(format: "enabled == false"), evaluatedWith: app.buttons["select-all"])], timeout: 20)
    app.buttons["deselect-all"].tap()
    XCTAssert(chip.waitForNonExistence(timeout: 20))
    let search = app.searchFields.firstMatch
    search.tap()
    search.typeText("vid")
    XCTAssert(recents.waitForNonExistence(timeout: 20))
    XCTAssert(videos.exists)
  }
}
