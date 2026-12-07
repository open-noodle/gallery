import XCTest

/// "Leave space" in a space's menu for those who do not own it, with the members page's question (owner's U1: it was only on
/// the viewer's own row of the members).
final class SpaceMenuTests: XCTestCase {
  private var app = XCUIApplication()
  private let space = "The very long name of a space"

  override func setUp() { continueAfterFailure = false }

  private func named(_ label: String, timeout: TimeInterval = 10) -> XCUIElement? {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
    _ = all.firstMatch.waitToExist(timeout: timeout)
    return all.allElementsBoundByIndex.last { $0.isHittable }
  }

  private var card: XCUIElement? {
    // A card, not the toast that says the space was left, which names it too.
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'space' AND label CONTAINS %@", space))
    _ = all.firstMatch.waitToExist(timeout: 10)
    return all.allElementsBoundByIndex.last { $0.isHittable }
  }

  private func openMenu(_ role: String) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES", "-spaceRole", role]
    app.launchWhole()
    named("Spaces")?.tap()
    guard let card else { return XCTFail("no space") }
    card.tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitToExist(timeout: 10))
    app.buttons["space-menu"].firstMatch.tapWhenStill()
  }

  func testAMemberLeavesFromTheMenuAfterTheQuestion() {
    openMenu("editor")
    guard let leave = named("Leave space") else { return XCTFail("no Leave space in the menu") }
    leave.tap()
    let alert = app.alerts.firstMatch
    XCTAssertTrue(alert.waitToExist(timeout: 5), "asked first")
    XCTAssertTrue(alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", space)).firstMatch.exists, "the question names it")
    alert.buttons["Cancel"].tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.exists, "Cancel stays")
    app.buttons["space-menu"].firstMatch.tapWhenStill()
    named("Leave space")?.tap()
    XCTAssertTrue(alert.waitToExist(timeout: 5))
    alert.buttons["Leave"].tap()
    XCTAssertTrue(
      app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitToGo(timeout: 10), "the page closed")
    XCTAssertNil(card, "the space is gone from the list")
  }

  func testTheOwnerHasNoLeave() {
    openMenu("owner")
    XCTAssertNotNil(named("Delete Space"), "the menu is open")
    XCTAssertNil(named("Leave space", timeout: 1))
  }
}
