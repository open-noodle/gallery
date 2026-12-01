import XCTest

/// Answers what the system asks before an app hides or deletes photos.
final class PromptTests: XCTestCase {
  @MainActor func testHiddenAndDeletedPhotosLeaveTheIndex() {
    let app = XCUIApplication()
    app.launchArguments = ["-prompts"]
    app.launch()
    let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
    let result = app.staticTexts["result"]
    let end = Date().addingTimeInterval(300)
    while Date() < end {
      for button in ["Hide", "Unhide", "Delete", "Show", "Allow"] where springboard.buttons[button].exists {
        springboard.buttons[button].tap()
      }
      if result.exists, !["waiting", "running"].contains(result.label) { break }
      RunLoop.current.run(until: Date().addingTimeInterval(0.5))
    }
    XCTAssertEqual(result.label, "passed")
  }
}
