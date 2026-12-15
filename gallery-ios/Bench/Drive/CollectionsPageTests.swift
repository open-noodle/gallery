import XCTest

/// The app's own Collections page (#1425), against a server of `gallery-android/tools/testserver.sh` with albums, spaces,
/// people, places, memories and pins: the installed GalleryPreview app, driven from outside. Skipped unless the run names the
/// server (`TEST_RUNNER_COLLECTIONS_SERVER=http://127.0.0.1:PORT`, optionally `TEST_RUNNER_COLLECTIONS_PINS`: the pins' ids
/// the row should hold, comma separated). Signs in as alice when the app is signed out.
final class CollectionsPageTests: XCTestCase {
  private let app = XCUIApplication(bundleIdentifier: "de.opennoodle.gallery.preview")

  override func setUp() {
    continueAfterFailure = false
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func signIn(_ server: String) {
    let address = app.textFields["address"]
    guard address.waitToExist(timeout: 6) else { return }
    address.tapWhenStill()
    address.typeText(server + "\n")
    let email = app.textFields["email"]
    XCTAssertTrue(email.waitToExist(timeout: 15), "the server answered")
    email.tapWhenStill()
    email.typeText("alice@test.local\n")
    app.typeText("password\n")
    let later = app.buttons["Not Now"]
    if later.waitToExist(timeout: 8) { later.tap() }
  }

  private func tab(_ label: String) {
    let button = app.tabBars.buttons[label]
    XCTAssertTrue(button.waitToExist(timeout: 20), "the \(label) tab")
    button.tap()
    settleScreen(2)
  }

  /// Given an untouched page and the bar as it comes (with Albums and Spaces), when Collections opens, then each section is
  /// there by its identifier in today's order, Albums and Spaces are not (the bar shows them), and the Pinned row holds the
  /// pins with the "+" card after them.
  func testTheUntouchedPageHasEverySectionInTodaysOrder() throws {
    let env = ProcessInfo.processInfo.environment
    guard let server = env["COLLECTIONS_SERVER"], !server.isEmpty else { throw XCTSkip("no test server") }
    app.launchWhole()
    signIn(server)
    // Their lists are read by their pages: the row shows an album's or a space's pin once they are known.
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    let sections = ["pinned", "favorites", "people", "places", "memories"].map { id("collections-\($0)") }
    for section in sections { XCTAssertTrue(section.waitToExist(timeout: 15), "\(section)") }
    let tops = sections.map(\.frame.minY)
    XCTAssertEqual(tops, tops.sorted(), "in today's order")
    // Where the quick row stood: Favorites, Videos and Recently added, three tiles side by side, the fourth place free.
    let lists = ["favorites", "videos", "recentlyAdded"].map { id("collections-\($0)") }
    for list in lists { XCTAssertTrue(list.waitToExist(timeout: 15), "\(list)") }
    XCTAssertEqual(Set(lists.map { Int($0.frame.minY.rounded()) }).count, 1, "one row")
    XCTAssertEqual(lists.map(\.frame.minX), lists.map(\.frame.minX).sorted(), "in that order")
    XCTAssertLessThan(lists[2].frame.maxX, sections[0].frame.maxX - lists[2].frame.width, "the fourth place free")
    XCTAssertFalse(id("collections-albums").exists, "Albums is in the bar")
    XCTAssertFalse(id("collections-spaces").exists, "Spaces is in the bar")
    let pins = (env["COLLECTIONS_PINS"].map { $0.split(separator: ",").map(String.init) } ?? ["pin-photoList0favorites"])
    var last = -CGFloat.infinity
    for pin in pins + ["add-pin"] {
      let card = sections[0].descendants(matching: .any).matching(identifier: pin).firstMatch
      XCTAssertTrue(card.waitToExist(timeout: 10), "\(pin) in the Pinned row")
      XCTAssertGreaterThan(card.frame.minX, last, "\(pin) in the row's order")
      last = card.frame.minX
    }
  }
}
