import XCTest

/// The Filters page's edit mode, end to end in the bench's shell: the page drawn from
/// `searchLayout`, the editor's changes saved through the session as the app's settings would keep them (`-searchKeep`), and
/// the quick filter bar that follows them.
final class FiltersEditTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func button(_ label: String) -> XCUIElement? {
    app.buttons.matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex.last { $0.isHittable }
  }

  /// An element of the page, scrolled to.
  @discardableResult private func reach(_ identifier: String, line: UInt = #line) -> XCUIElement {
    let e = id(identifier)
    XCTAssertTrue(e.waitToExist(timeout: 10), "no \(identifier)", line: line)
    for _ in 0..<6 where !e.isHittable || e.frame.maxY > app.frame.height * 0.85 { drag(0.7, 0.45) }
    for _ in 0..<6 where !e.isHittable || e.frame.minY < top { drag(0.3, 0.6) }
    XCTAssertTrue(e.isHittable, "\(identifier) can be reached", line: line)
    return e
  }

  /// Where the page's content starts to be clear of its title bar: an eighth of the screen, or less where the bar ends
  /// higher. The iPad's first row stands above an eighth, at the top of the page; a drag down there would close the page.
  private var top: CGFloat { min(app.frame.height * 0.12, app.staticTexts["Filters"].firstMatch.frame.maxY + 8) }

  /// A scroll of the page, from just inside its content's left edge: the middle of the screen is the right edge of a widget
  /// two columns wide, where its resize handle takes the touch, and a drag that starts there resizes the widget instead.
  /// A handle is always at a widget's right edge, so none is at the content's left edge.
  private func drag(_ from: Double, _ to: Double) {
    let x = (id("filters-reset").exists ? id("filters-reset").frame.minX : app.frame.width * 0.05) + 4
    let origin = app.coordinate(withNormalizedOffset: .zero)
    let start = origin.withOffset(CGVector(dx: x, dy: app.frame.height * from))
    start.press(forDuration: 0.02, thenDragTo: origin.withOffset(CGVector(dx: x, dy: app.frame.height * to)))
    settleScreen(0.6)
  }

  private func openSearch() {
    let search = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).allElementsBoundByIndex
      .last { $0.isHittable }
    search?.tap()
    XCTAssertTrue(id("search-filters").waitToExist(timeout: 10), "the Filters button came")
  }

  private func openPage() {
    id("search-filters").tap()
    XCTAssertTrue(id("filters-page").waitToExist(timeout: 10), "the Filters page opened")
    XCTAssertTrue(id("widget-people").waitToExist(timeout: 10), "with its widgets")
    settleScreen(1)
  }

  private func edit() {
    id("filters-edit").tap()
    XCTAssertTrue(id("hide-people").waitToExist(timeout: 5), "edit mode shows the − badges")
    XCTAssertFalse(id("filters-show").exists, "Show N photos is hidden in edit mode")
    XCTAssertFalse(id("filters-edit").exists, "Edit became ✓")
  }

  private func done() {
    let done = button("Done")
    XCTAssertNotNil(done, "the ✓")
    done?.tap()
    XCTAssertTrue(id("filters-edit").waitToExist(timeout: 5), "edit mode left")
  }

  private func closePage() {
    id("filters-show").tap()
    XCTAssertTrue(id("filters-page").waitToGo(timeout: 10), "the page closed")
  }

  /// Presses `from` for longer than the hold, then carries it to `to` slowly and lets go there.
  private func carry(_ from: XCUICoordinate, to: XCUICoordinate) {
    from.press(forDuration: 0.5, thenDragTo: to, withVelocity: 300, thenHoldForDuration: 0.6)
    settleScreen(1)
  }

  // MARK: Badges clear of the names

  /// Given edit mode, at the standard and the largest text size, then no widget's − is drawn over its name: the badge (22 pt,
  /// in the middle of its 44 pt touch area) ends before the name's button begins, across or down.
  func testTheMinusNeverCoversAName() {
    for args in [[String](), ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]] {
      launch(args)
      openSearch()
      openPage()
      edit()
      for widget in ["people", "places", "mediaType", "tags", "camera"] {
        reach("widget-\(widget)-open")
        settleScreen(1)
        // Both frames from one look at the screen: the widgets jiggle, and two queries a moment apart catch the name and
        // the − at opposite ends of a swing.
        guard let seen = try? app.snapshot(), let name = Self.frame(of: "widget-\(widget)-open", in: seen),
          let minus = Self.frame(of: "hide-\(widget)", in: seen)
        else { return XCTFail("\(args) \(widget): its name and its −") }
        let drawn = CGRect(x: minus.midX - 11, y: minus.midY - 11, width: 22, height: 22).insetBy(dx: 1, dy: 1)
        XCTAssertFalse(drawn.intersects(name), "\(args) \(widget): − \(drawn) over its name \(name)")
      }
      app.terminate()
    }
  }

  /// The frame of the element called `identifier` in one snapshot of the screen.
  private static func frame(of identifier: String, in snapshot: XCUIElementSnapshot) -> CGRect? {
    if snapshot.identifier == identifier { return snapshot.frame }
    for child in snapshot.children { if let found = frame(of: identifier, in: child) { return found } }
    return nil
  }

  // MARK: Moving

  /// Given edit mode, when People is held and carried below Places, then it lands there: the widgets that were after it
  /// moved up into its place, and the layout's order is what the page draws after leaving edit mode.
  func testAWidgetHeldAndCarriedLandsWhereTheGapWas() {
    launch()
    openSearch()
    openPage()
    edit()
    let people = id("widget-people"), places = id("widget-places"), when = id("widget-when")
    let wasPeople = people.frame, wasPlaces = places.frame
    carry(people.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)),
          to: places.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 1.6)))
    XCTAssertGreaterThan(people.frame.minY, wasPlaces.maxY - 1, "People landed below Places")
    XCTAssertEqual(when.frame.minX, wasPeople.minX, accuracy: 2, "When moved up into People's place")
    done()
    XCTAssertGreaterThan(people.frame.minY, places.frame.maxY - 1, "and stays there out of edit mode")
  }

  /// Given edit mode, when a widget is held only briefly and the finger moves at once, then the page scrolls and nothing
  /// is lifted.
  func testAQuickSwipeOnAWidgetScrolls() {
    // A page taller than the screen. The iPad puts these side by side on one screen; at the largest text size it has four
    // columns, and each Large takes a row of its own.
    let large = UIDevice.current.userInterfaceIdiom == .pad
      ? ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"] : []
    launch(["-searchWidgets", "people:large,when:large,places:large,tags:medium,rating:row,favorites:tile"] + large)
    openSearch()
    openPage()
    edit()
    let people = id("widget-people"), top = people.frame.minY
    app.swipeUp()
    settleScreen(1)
    XCTAssertLessThan(people.frame.minY, top - 150, "the page scrolled")
    XCTAssertTrue(id("hide-people").exists, "still in edit mode")
  }

  // MARK: Resizing

  /// Given When at Small, when its handle is dragged right to the grid's edge, then it becomes Medium (four columns) and a
  /// size label says so while the finger is down; dragged back left, Small again. A tap on the handle steps to the next size.
  func testAHandleDraggedOutAndBack() {
    launch()
    openSearch()
    openPage()
    edit()
    let when = id("widget-when"), handle = id("resize-when")
    let small = when.frame.width
    XCTAssertEqual(handle.value as? String, "Small, 2 by 2")
    // To the grid's edge: on a phone When ends there, and 16 points take the finger past it; on the iPad it is further.
    let start = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
    let out = max(16, app.frame.width - 24 - handle.frame.midX)
    start.press(forDuration: 0.3, thenDragTo: start.withOffset(CGVector(dx: out, dy: 2)), withVelocity: 260, thenHoldForDuration: 0.6)
    settleScreen(1)
    XCTAssertGreaterThan(when.frame.width, small * 1.8, "Medium spans the grid")
    XCTAssertEqual(handle.value as? String, "Medium, 4 by 2")
    let back = handle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
    // Back by what it grew: two columns.
    back.press(forDuration: 0.05, thenDragTo: back.withOffset(CGVector(dx: small - when.frame.width, dy: 0)), withVelocity: 300,
               thenHoldForDuration: 0.4)
    settleScreen(1)
    XCTAssertEqual(when.frame.width, small, accuracy: 2, "Small again")
    handle.tap()
    settleScreen(1)
    XCTAssertEqual(handle.value as? String, "Medium, 4 by 2", "a tap steps to the next size")
  }

  // MARK: Hiding, restoring, Reset

  /// Given edit mode, when Camera's − is tapped, then it leaves the page for Hidden; its + brings it back, at the end, at
  /// its default size.
  func testHideAndRestore() {
    launch()
    openSearch()
    openPage()
    edit()
    reach("hide-camera").tap()
    XCTAssertTrue(id("widget-camera").waitToGo(timeout: 5), "Camera left the page")
    reach("restore-camera").tap()
    XCTAssertTrue(id("widget-camera").waitToExist(timeout: 5), "Camera came back")
    XCTAssertFalse(id("restore-camera").exists, "and left Hidden")
    XCTAssertGreaterThan(id("widget-camera").frame.minY, id("widget-untagged").frame.minY - 1, "at the end")
  }

  /// Given widgets hidden and resized and a quick filter removed, when Reset Layout… is confirmed, then the first-run layout
  /// and quick filters come back.
  func testResetLayout() {
    launch()
    openSearch()
    openPage()
    edit()
    reach("hide-tags").tap()
    reach("quick-remove-when").tap()
    reach("resize-people").tap()
    reach("filters-reset").tap()
    XCTAssertTrue(app.buttons["Reset Layout"].firstMatch.waitToExist(timeout: 5), "Reset asks first")
    settleScreen(1)
    button("Reset Layout")?.tap()
    settleScreen(1)
    XCTAssertTrue(reach("widget-tags").exists, "Tags is back")
    XCTAssertTrue(id("quick-edit-when").exists, "When is a quick filter again")
    XCTAssertEqual(reach("resize-people").value as? String, "Small, 2 by 2", "People at its default size")
  }

  // MARK: Quick filters

  /// Given edit mode, when a quick filter is removed and others added until the bar is full, then + goes and the note says
  /// why; the bar under the page shows the new set.
  func testTheQuickFiltersAreArranged() {
    launch()
    openSearch()
    openPage()
    edit()
    reach("quick-remove-places").tap()
    id("quick-add").tap()
    for added in ["favorites", "tags", "camera"] { reach("quick-add-\(added)").tap() }
    XCTAssertTrue(id("filters-quick-full").waitToExist(timeout: 5), "the five-limit note")
    XCTAssertFalse(id("quick-add").exists, "+ is gone while the bar is full")
    done()
    closePage()
    for shown in ["people", "when", "favorites", "tags", "camera"] {
      XCTAssertTrue(id("quick-\(shown)").waitToExist(timeout: 5), "\(shown) in the bar")
    }
    XCTAssertFalse(id("quick-places").exists, "Places left the bar")
  }

  /// Given the search's quick filter bar, when an icon is held, then the Filters page opens in edit mode.
  func testHoldingAQuickFilterEditsTheFilters() {
    launch()
    openSearch()
    let people = id("quick-people")
    XCTAssertTrue(people.waitToExist(timeout: 10))
    people.press(forDuration: 1.0)
    XCTAssertTrue(id("filters-page").waitToExist(timeout: 10), "the Filters page opened")
    XCTAssertTrue(id("hide-people").waitToExist(timeout: 5), "in edit mode")
  }

  // MARK: The context menu, leaving edit mode

  /// Given the page outside edit mode, when a widget is long-pressed, then its menu hides it, or enters edit mode.
  func testAWidgetsMenu() {
    launch()
    openSearch()
    openPage()
    reach("widget-favorites").press(forDuration: 1.2)
    let hide = app.buttons["Hide"]
    XCTAssertTrue(hide.waitToExist(timeout: 5), "the menu")
    XCTAssertTrue(app.buttons["Edit Filters"].exists && app.buttons["Add to search bar"].exists)
    hide.tap()
    XCTAssertTrue(id("widget-favorites").waitToGo(timeout: 5), "Favorites is hidden")
    reach("widget-people").press(forDuration: 1.2)
    app.buttons["Edit Filters"].tap()
    XCTAssertTrue(id("hide-people").waitToExist(timeout: 5), "edit mode")
    XCTAssertTrue(reach("restore-favorites").exists, "Favorites is in Hidden")
  }

  /// Given edit mode, when empty space is tapped, then edit mode ends; a tap on a widget does nothing.
  func testATapOnEmptySpaceLeavesEditMode() {
    launch()
    openSearch()
    openPage()
    edit()
    id("widget-favorites").tap()
    settleScreen(1)
    XCTAssertTrue(id("hide-people").exists, "a tap on a widget changes nothing")
    let untagged = reach("widget-untagged")
    // Beside the last row's two tiles: nothing there.
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: untagged.frame.midY / app.frame.height)).tap()
    XCTAssertTrue(id("filters-edit").waitToExist(timeout: 5), "edit mode left")
  }

  // MARK: Kept

  /// Given a layout arranged in edit mode, when the app is launched again, then the page is drawn as it was left.
  func testTheLayoutIsKeptAcrossLaunches() {
    let keep = ["-searchKeep", UUID().uuidString]
    launch(keep)
    openSearch()
    openPage()
    edit()
    reach("hide-albums").tap()
    reach("resize-when").tap()
    done()
    app.terminate()
    launch(keep)
    openSearch()
    openPage()
    XCTAssertFalse(id("widget-albums").exists, "Albums stayed hidden")
    edit()
    XCTAssertEqual(reach("resize-when").value as? String, "Medium, 4 by 2", "When stayed Medium")
    XCTAssertTrue(reach("restore-albums").exists)
  }
}
