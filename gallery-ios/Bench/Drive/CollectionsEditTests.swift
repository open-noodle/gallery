import XCTest

/// The Collections page's edit mode (#1425), against a server of `gallery-android/tools/testserver.sh` (alice's photos): the
/// installed GalleryPreview app, driven from outside. The run starts from today's page (no `libraryLayout`) with the pins the
/// app keeps, Favorites first, handed in at launch; what edit mode changes is written over them, so the relaunch reads what
/// the app saved. Skipped unless the run names the server (`TEST_RUNNER_COLLECTIONS_SERVER`); `TEST_RUNNER_COLLECTIONS_SHOTS`,
/// a folder of the Mac's, keeps a screenshot of each step.
///
/// What this test writes stays: the simulator's saved settings are put back after a run (the slice's notes).
final class CollectionsEditTests: XCTestCase {
  private let app = XCUIApplication(bundleIdentifier: "de.opennoodle.gallery.preview")
  private static let favorites = #"{"photoList":{"_0":"favorites"}}"#

  override func setUp() {
    continueAfterFailure = false
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func server() throws -> String {
    guard let server = ProcessInfo.processInfo.environment["COLLECTIONS_SERVER"], !server.isEmpty else {
      throw XCTSkip("no test server")
    }
    return server
  }

  /// The app's settings as it keeps them, read from its preferences in this simulator's folders.
  private static func kept() -> [String: Any]? {
    let apps = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent()
    let folders = (try? FileManager.default.contentsOfDirectory(at: apps, includingPropertiesForKeys: nil)) ?? []
    for folder in folders {
      let file = folder.appendingPathComponent("Library/Preferences/de.opennoodle.gallery.preview.plist")
      if let data = try? Data(contentsOf: file),
        let plist = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any],
        let settings = plist["settings"] as? String
      {
        return try? JSONSerialization.jsonObject(with: Data(settings.utf8)) as? [String: Any]
      }
    }
    return nil
  }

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

  private func shot(_ name: String) {
    guard let folder = ProcessInfo.processInfo.environment["COLLECTIONS_SHOTS"] else { return }
    try? FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
    settleScreen(1.5)
    try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/\(name).png"))
  }

  /// Scrolls until the element stands in the screen's middle part.
  @discardableResult private func reach(_ identifier: String, line: UInt = #line) -> XCUIElement {
    let e = id(identifier)
    XCTAssertTrue(e.waitToExist(timeout: 15), "no \(identifier)", line: line)
    for _ in 0..<8 where !e.isHittable || e.frame.maxY > app.frame.height * 0.8 { drag(0.7, 0.45) }
    for _ in 0..<8 where !e.isHittable || e.frame.minY < app.frame.height * 0.15 { drag(0.3, 0.6) }
    XCTAssertTrue(e.isHittable, "\(identifier) can be reached", line: line)
    return e
  }

  private func drag(_ from: CGFloat, _ to: CGFloat) {
    let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: from))
    start.press(forDuration: 0.02, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: to)))
    settleScreen(0.6)
  }

  private func toTop() {
    for _ in 0..<4 { app.swipeDown(velocity: .fast) }
    settleScreen(1)
  }

  /// Given today's page with Favorites first in the Pinned row, when Edit is tapped, Favorites carried out of the row onto
  /// the page, made small with its handle, Places hidden and Done tapped, then Favorites is a small widget of its own and no
  /// longer in the row, and Places is gone; after a relaunch that hands nothing in, the page is the same. When Reset Layout
  /// is confirmed, then today's page is back: Places shown, Favorites in the row again and no widget of its own.
  func testAnArrangementIsKeptAcrossALaunchAndResetBringsTodaysPageBack() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    let pins = settings["libraryPins"] as? [String] ?? []
    XCTAssertEqual(pins.first, Self.favorites, "the simulator keeps Favorites first among its pins")
    settings["libraryLayout"] = nil
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")

    let row = "pin-photoList0favorites", widget = "pin:" + Self.favorites
    XCTAssertTrue(id(row).waitToExist(timeout: 15), "Favorites in the Pinned row")
    XCTAssertTrue(id("collections-places").exists, "Places on today's page")
    shot("edit-0-today")

    // Edit; Favorites out of the row, onto the page below Quick lists.
    let edit = id("collections-edit")
    XCTAssertTrue(edit.waitToExist(timeout: 10), "Edit beside the account's picture")
    edit.tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    XCTAssertTrue(id("hide-places").waitToExist(timeout: 5), "the widgets' −")
    shot("edit-1-mode")
    let pin = id(row), people = reach("hide-people")
    let from = pin.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
    let to = people.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).withOffset(CGVector(dx: 60, dy: 30))
    from.press(forDuration: 0.6, thenDragTo: to, withVelocity: 300, thenHoldForDuration: 0.8)
    settleScreen(1.5)
    let handle = reach("resize-" + widget)
    XCTAssertFalse(id(row).exists, "no longer in the row")
    XCTAssertEqual(handle.value as? String, "Tile, 1 by 1", "a pin lands on the page as a tile")
    shot("edit-2-placed")

    // Small: the handle's taps step through the sizes.
    for _ in 0..<3 where handle.value as? String != "Small, 2 by 2" {
      handle.tap()
      settleScreen(1)
    }
    XCTAssertEqual(handle.value as? String, "Small, 2 by 2")
    let size = handle.value as? String
    shot("edit-3-small")

    reach("hide-places").tap()
    settleScreen(1)
    XCTAssertFalse(id("hide-places").exists, "Places hidden")
    shot("edit-4-hidden")
    id("collections-done").tap()
    XCTAssertTrue(id("collections-edit").waitToExist(timeout: 5), "edit mode left")

    // A launch that hands nothing in reads what the app saved.
    app.terminate()
    app.launchArguments = []
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    XCTAssertTrue(id("collections-" + widget).waitToExist(timeout: 15), "Favorites is a widget of its own after the launch")
    XCTAssertFalse(id(row).exists, "and not in the row")
    XCTAssertFalse(id("collections-places").exists, "Places stays hidden")
    id("collections-edit").tap()
    XCTAssertEqual(reach("resize-" + widget).value as? String, size, "its size, as left")
    shot("edit-5-relaunched")

    // Reset.
    let reset = reach("collections-reset")
    reset.tap()
    let confirm = app.buttons["Reset Layout"].firstMatch
    XCTAssertTrue(confirm.waitToExist(timeout: 5), "Reset asks first")
    shot("edit-6-reset-ask")
    confirm.tap()
    settleScreen(1)
    id("collections-done").tap()
    XCTAssertTrue(id("collections-edit").waitToExist(timeout: 5), "edit mode left")
    toTop()
    XCTAssertTrue(id(row).waitToExist(timeout: 10), "Favorites is back in the row")
    XCTAssertFalse(id("collections-" + widget).exists, "and no widget of its own")
    XCTAssertTrue(reach("collections-places").exists, "Places is back")
    shot("edit-7-reset")
  }

  /// Given today's page with the default bar, which has the Albums and Spaces tabs, then neither shelf is on the page, and in
  /// edit mode Hidden offers both. When Albums is added, then it is drawn, and after a relaunch that hands nothing in it is
  /// still there. When Reset Layout is confirmed, then the bar has it again: off the page, and offered in Hidden.
  func testAlbumsAndSpacesTheBarHoldsCanBeAddedInEditMode() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    settings["libraryLayout"] = nil
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    XCTAssertTrue(app.tabBars.buttons["Albums"].exists && app.tabBars.buttons["Spaces"].exists, "the default bar has both tabs")
    XCTAssertTrue(id("collections-people").waitToExist(timeout: 15), "today's page")
    XCTAssertFalse(id("collections-albums").exists, "Albums is the bar's")
    XCTAssertFalse(id("collections-spaces").exists, "Spaces is the bar's")

    id("collections-edit").tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    let add = reach("restore-albums")
    XCTAssertTrue(id("restore-spaces").exists, "Hidden offers Spaces")
    shot("bar-1-offered")
    add.tap()
    settleScreen(1.5)
    XCTAssertFalse(id("restore-albums").exists, "no longer offered")
    XCTAssertTrue(id("restore-spaces").exists, "Spaces still is")
    toTop()
    XCTAssertTrue(id("collections-albums").waitToExist(timeout: 10), "Albums is on the page")
    shot("bar-2-added")
    id("collections-done").tap()
    XCTAssertTrue(id("collections-edit").waitToExist(timeout: 5), "edit mode left")

    app.terminate()
    app.launchArguments = []
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    XCTAssertTrue(id("collections-albums").waitToExist(timeout: 15), "Albums is still there after the launch")
    XCTAssertFalse(id("collections-spaces").exists, "Spaces is still the bar's")
    shot("bar-3-relaunched")

    id("collections-edit").tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    // The page is taller by Albums: down to its end first.
    for _ in 0..<4 { app.swipeUp(velocity: .fast) }
    reach("collections-reset").tap()
    let confirm = app.buttons["Reset Layout"].firstMatch
    XCTAssertTrue(confirm.waitToExist(timeout: 5), "Reset asks first")
    confirm.tap()
    settleScreen(1)
    XCTAssertTrue(reach("restore-albums").exists, "offered again")
    id("collections-done").tap()
    XCTAssertTrue(id("collections-edit").waitToExist(timeout: 5), "edit mode left")
    toTop()
    XCTAssertFalse(id("collections-albums").exists, "the bar's again")
  }

  /// Given today's page in edit mode, then no band's handle or − is drawn over what the band shows: a pin's label in the
  /// Pinned row, which runs to the screen's edge, a person's name, a shelf's title. Each badge is drawn 22 points wide in the
  /// middle of its 44-point touch area.
  func testNoBandBadgeCoversWhatTheBandShows() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    settings["libraryLayout"] = nil
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    let edit = id("collections-edit")
    XCTAssertTrue(edit.waitToExist(timeout: 15), "Edit beside the account's picture")
    edit.tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    var checked = 0
    for band in ["pinned", "people", "places", "memories"] where id("widget-" + band).exists {
      // Its handle where it has more than one size, else its −.
      reach(id("resize-" + band).exists ? "resize-" + band : "hide-" + band)
      settleScreen(1)
      // One look at the screen: the badges jiggle with their widgets.
      guard let seen = try? app.snapshot(), let widget = Self.find("widget-" + band, in: seen) else {
        return XCTFail("\(band): no widget")
      }
      let shown = Self.leaves(of: widget).filter { !$0.frame.isEmpty && !$0.label.isEmpty }
      XCTAssertFalse(shown.isEmpty, "\(band) shows something")
      XCTAssertNotNil(Self.find("hide-" + band, in: seen), "\(band)'s −")
      for badge in ["resize-" + band, "hide-" + band] {
        guard let touch = Self.find(badge, in: seen)?.frame else { continue }
        // Drawn in the middle of the 44-point square at the corner of what it takes: a handle takes more, further in.
        let drawn = CGRect(x: touch.maxX - 33, y: touch.maxY - 33, width: 22, height: 22).insetBy(dx: 1, dy: 1)
        for item in shown where item.frame.intersects(drawn) {
          XCTFail("\(badge) \(drawn) is drawn over \(item.label) \(item.frame)")
        }
      }
      checked += 1
    }
    XCTAssertGreaterThanOrEqual(checked, 4, "the bands of today's page")
  }

  /// Given edit mode with the page scrolled down, when a finger lands anywhere on the 44-point square around the header's +
  /// (above, below, to the left of its 32-point glass), then "Pin something" opens and the page stays where it was. The
  /// header stands over the system's bar, and a tap on that bar scrolls the page to its top: a near miss of the + did that.
  func testThePlusTakesATapOnItsWholeTouchSquareAndNeverScrollsToTheTop() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    settings["libraryLayout"] = nil
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    let edit = id("collections-edit")
    XCTAssertTrue(edit.waitToExist(timeout: 15), "Edit beside the account's picture")
    edit.tap()
    let add = id("collections-add")
    XCTAssertTrue(add.waitToExist(timeout: 5), "the + in edit mode")
    let centre = CGPoint(x: add.frame.midX, y: add.frame.midY)
    let origin = app.coordinate(withNormalizedOffset: .zero)
    // Within 22 points of the middle: a 44-point square, short of the status bar and of Done to the right.
    for (dx, dy) in [(0.0, -19.0), (0.0, 19.0), (-19.0, 0.0), (-17.0, -17.0)] {
      drag(0.7, 0.3)
      drag(0.7, 0.3)
      let marker = id("hide-memories")
      XCTAssertTrue(marker.exists, "Memories' −")
      let before = marker.frame.minY
      XCTAssertLessThan(before, app.frame.height * 0.6, "the page is scrolled down")
      origin.withOffset(CGVector(dx: centre.x + dx, dy: centre.y + dy)).tap()
      let sheet = app.navigationBars["Pin something"]
      XCTAssertTrue(sheet.waitToExist(timeout: 4), "a tap \(dx), \(dy) from the +'s middle opens Pin something")
      XCTAssertEqual(marker.frame.minY, before, accuracy: 1, "and the page did not move")
      app.buttons["Cancel"].firstMatch.tap()
      settleScreen(1)
      XCTAssertFalse(sheet.exists, "the sheet closed")
    }
  }

  /// Given People at large in edit mode, its handle in the screen's middle, when the handle is dragged down four rows (on the
  /// phone into the bottom edge, where the page scrolls on) and held, then People is extra large; dragged back up as far
  /// from lower down, large again. Reset then leaves today's page for the next test.
  func testAHandleDragTakesPeopleToExtraLargeAndBack() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    settings["libraryLayout"] =
      #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"albums","size":"medium"},"#
      + #"{"id":"spaces","size":"medium"},{"id":"favorites","size":"tile"},{"id":"videos","size":"tile"},"#
      + #"{"id":"recentlyAdded","size":"tile"},{"id":"people","size":"large"},"#
      + #"{"id":"places","size":"medium"},{"id":"memories","size":"medium"}]}"#
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    let edit = id("collections-edit")
    XCTAssertTrue(edit.waitToExist(timeout: 15), "Edit beside the account's picture")
    edit.tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    let handle = reach("resize-people")
    place(handle, at: 0.55)
    XCTAssertEqual(handle.value as? String, "Large, 4 by 4")
    resize(handle, rows: 4)
    XCTAssertEqual(handle.value as? String, "Extra Large, 4 by 10", "dragged down four rows")
    shot("edit-xlarge-dragged")
    reach("resize-people")
    place(handle, at: 0.75)
    resize(handle, rows: -4)
    XCTAssertEqual(handle.value as? String, "Large, 4 by 4", "and back up")

    // Today's page again, for the next test.
    reach("collections-reset").tap()
    let confirm = app.buttons["Reset Layout"].firstMatch
    XCTAssertTrue(confirm.waitToExist(timeout: 5), "Reset asks first")
    confirm.tap()
    settleScreen(1)
    id("collections-done").tap()
  }

  /// Given People at large in edit mode, when its handle is tapped 30 points up and to the left of its middle (outside the
  /// 44-point square it once had, inside the 60 it has now), then the size steps; 60 points in, on People itself, it does
  /// not. Reset then leaves today's page for the next test.
  func testTheHandleTakesATapFurtherIntoItsWidget() throws {
    let server = try server()
    var settings = Self.kept() ?? ["whatsNewSeen": "99.0.0"]
    settings["libraryLayout"] =
      #"{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"albums","size":"medium"},"#
      + #"{"id":"spaces","size":"medium"},{"id":"favorites","size":"tile"},{"id":"videos","size":"tile"},"#
      + #"{"id":"recentlyAdded","size":"tile"},{"id":"people","size":"large"},"#
      + #"{"id":"places","size":"medium"},{"id":"memories","size":"medium"}]}"#
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    let edit = id("collections-edit")
    XCTAssertTrue(edit.waitToExist(timeout: 15), "Edit beside the account's picture")
    edit.tap()
    XCTAssertTrue(id("collections-done").waitToExist(timeout: 5), "in edit mode")
    let handle = reach("resize-people")
    place(handle, at: 0.5)
    XCTAssertEqual(handle.value as? String, "Large, 4 by 4")
    // The drawn handle is the middle of the 44-point square at the corner of what the handle takes.
    func at(_ dx: CGFloat, _ dy: CGFloat) -> XCUICoordinate {
      app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: handle.frame.maxX - 22 + dx, dy: handle.frame.maxY - 22 + dy))
    }
    at(-60, -60).tap()
    settleScreen(1)
    XCTAssertEqual(handle.value as? String, "Large, 4 by 4", "a tap on People itself is not the handle's")
    at(-30, -30).tap()
    settleScreen(1)
    XCTAssertEqual(handle.value as? String, "Extra Large, 4 by 10", "30 points in, the handle's")
    shot("edit-handle-reach")

    reach("collections-reset").tap()
    let confirm = app.buttons["Reset Layout"].firstMatch
    XCTAssertTrue(confirm.waitToExist(timeout: 5), "Reset asks first")
    confirm.tap()
    settleScreen(1)
    id("collections-done").tap()
  }

  /// Scrolls until the element's middle is about `fraction` of the way down the screen, or as near as the page scrolls.
  private func place(_ element: XCUIElement, at fraction: CGFloat) {
    for _ in 0..<8 {
      let off = min(max(element.frame.midY / app.frame.height - fraction, -0.3), 0.3)
      guard abs(off) > 0.04 else { break }
      // Slowly, and held at the end: no fling past the place.
      let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5 + off / 2))
      from.press(
        forDuration: 0.02, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5 - off / 2)),
        withVelocity: .slow, thenHoldForDuration: 0.3)
      settleScreen(0.6)
    }
  }

  /// A handle's drag of `rows` rows of the phone's grid, held a moment at its end.
  private func resize(_ handle: XCUIElement, rows: CGFloat) {
    let at = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
    at.press(forDuration: 0.3, thenDragTo: at.withOffset(CGVector(dx: 0, dy: rows * 66)), withVelocity: 260, thenHoldForDuration: 0.6)
    settleScreen(1.5)
  }

  private static func find(_ identifier: String, in snapshot: XCUIElementSnapshot) -> XCUIElementSnapshot? {
    if snapshot.identifier == identifier { return snapshot }
    for child in snapshot.children { if let found = find(identifier, in: child) { return found } }
    return nil
  }

  /// What a widget shows: the elements inside it with nothing inside them.
  private static func leaves(of snapshot: XCUIElementSnapshot) -> [XCUIElementSnapshot] {
    snapshot.children.isEmpty ? [snapshot] : snapshot.children.flatMap { leaves(of: $0) }
  }

  /// The pins are as they were, and the stored layout is today's page (or none). The app's last write reaches its preferences
  /// file through the system's preferences daemon after the app has gone, so the file is read until it says so, for up to ten
  /// seconds, and the last reading is the one checked.
  override func tearDown() {
    app.terminate()
    var now = Self.kept()
    let until = Date().addingTimeInterval(10)
    while let read = now, !Self.isTodaysPage(read), Date() < until {
      Thread.sleep(forTimeInterval: 0.2)
      now = Self.kept() ?? read
    }
    if let now {
      XCTAssertEqual((now["libraryPins"] as? [String])?.first, Self.favorites, "the pins kept their order")
      if let stored = Self.layout(now) {
        XCTAssertEqual((stored["hidden"] as? [String]) ?? [], [], "nothing hidden after Reset")
        let ids = ((stored["widgets"] as? [[String: Any]]) ?? []).compactMap { $0["id"] as? String }
        XCTAssertFalse(ids.contains { $0.hasPrefix("pin:") }, "no pin on the page after Reset")
        XCTAssertEqual(Self.resized(stored), [], "every section at its default size after Reset")
      }
    }
    super.tearDown()
  }

  private static func layout(_ settings: [String: Any]) -> [String: Any]? {
    guard let text = settings["libraryLayout"] as? String else { return nil }
    return try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? [String: Any]
  }

  /// What `tearDown` checks: Favorites first among the pins, nothing hidden, no pin on the page, every section at its
  /// default size.
  private static func isTodaysPage(_ settings: [String: Any]) -> Bool {
    guard (settings["libraryPins"] as? [String])?.first == favorites else { return false }
    guard let stored = layout(settings) else { return true }
    let ids = ((stored["widgets"] as? [[String: Any]]) ?? []).compactMap { $0["id"] as? String }
    return ((stored["hidden"] as? [String]) ?? []).isEmpty && !ids.contains { $0.hasPrefix("pin:") } && resized(stored).isEmpty
  }

  /// The sections stored at another size than the untouched page's, as "id size".
  private static func resized(_ stored: [String: Any]) -> [String] {
    let today = ["pinned": "row", "favorites": "tile", "videos": "tile", "recentlyAdded": "tile"]
    return ((stored["widgets"] as? [[String: Any]]) ?? []).compactMap { widget in
      guard let id = widget["id"] as? String, let size = widget["size"] as? String, !id.hasPrefix("pin:") else { return nil }
      return size == (today[id] ?? "medium") ? nil : "\(id) \(size)"
    }
  }
}
