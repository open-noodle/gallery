import XCTest

/// "Leave space" in a space's menu for those who do not own it, with the members page's question (it was only on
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

  private func openSpace(_ role: String) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES", "-spaceRole", role]
    app.launchWhole()
    named("Spaces")?.tap()
    guard let card else { return XCTFail("no space") }
    card.tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitToExist(timeout: 10))
  }

  private func openMenu(_ role: String) {
    openSpace(role)
    app.buttons["space-menu"].firstMatch.tapWhenStill()
  }

  func testThePeopleAreOnTheBarAndNotInTheMenu() {
    openSpace("viewer")
    let people = app.buttons["space-view-people"].firstMatch
    XCTAssertTrue(people.waitToExist(timeout: 10), "on the bar, for a viewer too")
    XCTAssertTrue(people.isHittable && people.isEnabled)
    XCTAssertEqual(people.label, "People")
    app.buttons["space-menu"].firstMatch.tapWhenStill()
    XCTAssertNotNil(named("Members"), "the menu is open")
    XCTAssertNil(named("People", timeout: 1), "one way in, not two")
  }

  /// On the cover the button and no entry; past it the entry and no button; back at the top as before.
  func testThePeopleMoveToTheMenuPastTheCover() {
    openSpace("editor")
    let people = app.buttons["space-view-people"].firstMatch
    XCTAssertTrue(people.waitToExist(timeout: 10), "on the cover")
    app.swipeUp()
    XCTAssertTrue(people.waitToGo(timeout: 5), "past the cover the room is the name's")
    XCTAssertTrue(app.buttons["add-photos"].firstMatch.isHittable, "adding photos stays")
    app.buttons["space-menu"].firstMatch.tapWhenStill()
    let entry = app.buttons["menu-people"].firstMatch
    XCTAssertTrue(entry.waitToExist(timeout: 5), "in the menu instead")
    XCTAssertEqual(entry.label, "People")
    // Chosen, the menu closes: the bench's page of people is empty.
    entry.tap()
    XCTAssertTrue(app.buttons["space-menu"].firstMatch.waitToExist(timeout: 5))
    for _ in 0..<4 where !people.exists { app.swipeDown() }
    XCTAssertTrue(people.waitToExist(timeout: 5), "back on the cover")
    app.buttons["space-menu"].firstMatch.tapWhenStill()
    XCTAssertNotNil(named("Members"), "the menu is open")
    XCTAssertFalse(app.buttons["menu-people"].exists, "on the bar alone")
  }

  /// Searched, the bar has the search's count, and the people are in the menu.
  func testThePeopleAreInTheMenuWhileSearching() {
    openSpace("viewer")
    let people = app.buttons["space-view-people"].firstMatch
    XCTAssertTrue(people.waitToExist(timeout: 10), "on the cover")
    named("Search")?.tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "search-field").firstMatch.waitToExist(timeout: 10), "searching")
    XCTAssertTrue(people.waitToGo(timeout: 5), "not on the bar")
    app.buttons["space-menu"].firstMatch.tapWhenStill()
    XCTAssertTrue(app.buttons["menu-people"].firstMatch.waitToExist(timeout: 5), "in the menu")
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
