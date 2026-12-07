import XCTest

/// The Filters page (search spec 6.6, slice 21e), end to end in the bench's shell: the Filters button, the page and its
/// widgets drawn from `searchLayout` by the packer, the pickers opened from them, the session, and `BenchSearchServer`, which
/// counts and narrows as the server does. Each value picked inside a widget filters at once: "Show N photos" follows, and is
/// the total the results show once the page closes.
final class FiltersPageTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private var count: XCUIElement { id("search-count") }
  private var show: XCUIElement { id("filters-show") }

  private func tapId(_ identifier: String, line: UInt = #line) {
    let e = reach(identifier, line: line)
    e.tap()
  }

  /// An element of the page, scrolled to.
  @discardableResult private func reach(_ identifier: String, line: UInt = #line) -> XCUIElement {
    let e = id(identifier)
    XCTAssertTrue(e.waitForExistence(timeout: 10), "no \(identifier)", line: line)
    for _ in 0..<6 where !e.isHittable || e.frame.maxY > app.frame.height * 0.82 {
      drag(0.7, 0.45)
    }
    for _ in 0..<6 where !e.isHittable || e.frame.minY < app.frame.height * 0.1 {
      drag(0.3, 0.6)
    }
    XCTAssertTrue(e.isHittable, "\(identifier) can be reached", line: line)
    return e
  }

  private func drag(_ from: Double, _ to: Double) {
    let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: from))
    start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: to)))
    usleep(600_000)
  }

  private func openSearch() {
    let search = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).allElementsBoundByIndex
      .last { $0.isHittable }
    search?.tap()
    XCTAssertTrue(count.waitForExistence(timeout: 10))
    XCTAssertTrue(id("search-filters").waitForExistence(timeout: 10), "the Filters button came")
    expectation(for: NSPredicate(format: "NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 10)
  }

  private func openPage() {
    id("search-filters").tap()
    XCTAssertTrue(id("filters-page").waitForExistence(timeout: 10), "the Filters page opened")
    XCTAssertTrue(id("widget-people").waitForExistence(timeout: 10), "with its widgets")
    settle()
  }

  /// Until "Show N photos" stops saying "Searching…".
  private func settle() {
    expectation(for: NSPredicate(format: "label BEGINSWITH 'Show '"), evaluatedWith: show)
    waitForExpectations(timeout: 10)
  }

  /// The number "Show N photos" says.
  private var shown: Int { Self.number(show.label) }

  private static func number(_ text: String) -> Int {
    Int(text.filter(\.isNumber)) ?? -1
  }

  /// As the bench app writes numbers, in English, whatever the simulator's language.
  private static func written(_ n: Int) -> String { n.formatted(.number.locale(Locale(identifier: "en_US"))) }

  /// "Show N photos" changes from `was`, and says the new total.
  @discardableResult private func changed(_ was: Int, _ what: String, line: UInt = #line) -> Int {
    expectation(for: NSPredicate(format: "label BEGINSWITH 'Show ' AND NOT (label CONTAINS %@)", " \(Self.written(was)) "), evaluatedWith: show)
    waitForExpectations(timeout: 10)
    let now = shown
    XCTAssertNotEqual(now, was, "\(what) changed the total", line: line)
    return now
  }

  /// Closes the page with "Show N photos": the results' count says the same N.
  private func showResults(line: UInt = #line) {
    let n = shown
    show.tap()
    XCTAssertTrue(id("filters-page").waitForNonExistence(timeout: 10), "the page closed", line: line)
    expectation(for: NSPredicate(format: "NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 10)
    XCTAssertEqual(Self.number(count.label), n, "the results are the N photos shown: \(count.label)", line: line)
  }

  /// The picker's ✓ closes it, once its search field is let go. (A swipe would close the Filters page under it too, should it
  /// miss the sheet.)
  private func closeSheet(line: UInt = #line) {
    func button(_ label: String) -> XCUIElement? {
      app.buttons.matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex.last { $0.isHittable }
    }
    if button("Done") == nil, let cancel = button("Cancel") ?? button("Close") {
      cancel.tap()
      sleep(1)
    }
    let done = button("Done")
    XCTAssertNotNil(done, "the picker's ✓", line: line)
    done?.tap()
    sleep(1)
  }

  // MARK: Picking inside widgets

  /// Given the first-run layout, when a face in People (Small), a year's bar in When, a place in Places (Medium), a star in
  /// Rating (Row), a value of Photo or video (Strip) and the Favorites tile are tapped, then each changes "Show N photos" at
  /// once and turns its widget on; and the results then show those N photos.
  func testPickingInsideWidgetsOfEverySizeFiltersAtOnce() {
    launch()
    openSearch()
    let all = Self.number(count.label)
    openPage()
    XCTAssertEqual(shown, all, "the page opens on the photos shown")

    tapId("value-people-Anna")
    var was = changed(all, "Anna")
    XCTAssertTrue(id("value-people-Anna").isSelected, "Anna is ringed")
    tapId("value-when-2024")
    was = changed(was, "2024")
    XCTAssertTrue(id("value-when-2024").isSelected, "2024's bar is chosen")
    tapId("value-places-Japan")
    was = changed(was, "Japan")
    XCTAssertTrue(id("widget-places-open").isSelected, "Places is on")

    // Three stars of five: the middle of the stars' row.
    let stars = reach("value-rating-stars")
    stars.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
    was = changed(was, "at least 3 stars")
    XCTAssertEqual(stars.value as? String, "≥ 3 stars")

    tapId("value-mediaType-Photos")
    was = changed(was, "Photos")
    XCTAssertTrue(id("value-mediaType-Photos").isSelected)

    tapId("widget-favorites-open")
    was = changed(was, "Favorites")
    XCTAssertTrue(id("widget-favorites-open").isSelected, "the Favorites tile is on")
    showResults()
  }

  /// Given a stored layout with other sizes, then their values pick too: People's Medium, When's Large months, Places' Large
  /// cities, Tags' Medium list, Photo or video's Row segments, Favorites' Strip switch.
  func testOtherSizesPickToo() {
    launch(["-searchWidgets", "people:medium,when:large,places:large,tags:medium,mediaType:row,favorites:strip"])
    openSearch()
    let all = Self.number(count.label)
    openPage()
    // Each on its own, from every photo: together they would soon leave too few to tell one from another.
    func alone(_ what: String, _ pick: () -> Void) {
      pick()
      changed(all, what)
      id("filters-clear").tap()
      expectation(for: NSPredicate(format: "label CONTAINS %@", " \(Self.written(all)) "), evaluatedWith: show)
      waitForExpectations(timeout: 10)
    }
    alone("Ben in People's row of five") { tapId("value-people-Ben") }
    alone("a month of When's newest year") {
      let month = app.descendants(matching: .any)
        .matching(NSPredicate(format: "identifier BEGINSWITH 'value-when-2026-' AND enabled == true")).firstMatch
      XCTAssertTrue(month.waitForExistence(timeout: 5), "a month of the newest year")
      month.tap()
    }
    alone("Lisbon, a city in Places' Large") { tapId("value-places-Lisbon") }
    alone("a tag of Tags' Medium list") { tapId("value-tags-beach") }
    alone("the Photos segment") { reach("segments-mediaType").buttons["Photos"].tap() }
    alone("the Favorites switch") { tapId("switch-favorites") }
  }

  // MARK: Pickers from widgets

  /// Given the page, when a widget is tapped elsewhere than on a value, then its picker opens over the page; its list is
  /// searched with fuzzy matching ("kyto" finds kyoto-trip, "x100" the X100V), and a choice there filters the page.
  func testAWidgetOpensItsPickerAndItsListIsSearched() {
    launch()
    openSearch()
    let all = Self.number(count.label)
    openPage()
    tapId("widget-tags-open")
    let field = app.searchFields.firstMatch
    XCTAssertTrue(field.waitForExistence(timeout: 10), "Tags' picker has a search field")
    field.tap()
    field.typeText("kyto")
    XCTAssertTrue(id("option-kyoto-trip").waitForExistence(timeout: 5), "kyto finds kyoto-trip")
    XCTAssertFalse(id("option-beach").exists, "and not beach")
    id("option-kyoto-trip").tap()
    closeSheet()
    XCTAssertTrue(id("filters-page").exists, "the page stays under the picker")
    let was = changed(all, "kyoto-trip")
    XCTAssertTrue(id("widget-tags-open").isSelected, "Tags is on")

    tapId("widget-camera-open")
    let cameras = app.searchFields.firstMatch
    XCTAssertTrue(cameras.waitForExistence(timeout: 10), "Camera's picker has a search field")
    cameras.tap()
    cameras.typeText("x100")
    XCTAssertTrue(id("option-X100V").waitForExistence(timeout: 5), "x100 finds the X100V")
    XCTAssertFalse(id("option-A7 IV").exists, "and not the Sony")
    id("option-X100V").tap()
    closeSheet()
    changed(was, "X100V")
    showResults()
  }

  // MARK: Clear

  /// Given filters set on the page, when Clear is tapped, then all of them go, "Show N photos" is every photo again, and
  /// Clear goes with them.
  func testClearTakesEveryFilterAway() {
    launch()
    openSearch()
    let all = Self.number(count.label)
    openPage()
    XCTAssertFalse(id("filters-clear").exists, "nothing to clear")
    tapId("value-people-Anna")
    let was = changed(all, "Anna")
    tapId("widget-archived-open")
    changed(was, "Archived")
    id("filters-clear").tap()
    expectation(for: NSPredicate(format: "label CONTAINS %@", " \(Self.written(all)) "), evaluatedWith: show)
    waitForExpectations(timeout: 10)
    XCTAssertFalse(id("filters-clear").exists, "Clear went with the filters")
    XCTAssertFalse(id("widget-archived-open").isSelected)
  }

  // MARK: Every filter is there

  /// Given the Library, then every filter of the parity tables is a widget of the page and works from it: a toggle toggles,
  /// every other opens its picker.
  func testEveryFilterIsReachable() {
    launch()
    openSearch()
    openPage()
    for widget in ["people", "when", "places", "mediaType", "rating", "tags", "camera", "text", "albums"] {
      tapId("widget-\(widget)-open")
      XCTAssertTrue(id("picker-\(widget)").waitForExistence(timeout: 10), "\(widget) opens its picker")
      closeSheet()
      XCTAssertTrue(id("picker-\(widget)").waitForNonExistence(timeout: 5), "\(widget)'s picker closed")
    }
    for toggle in ["favorites", "archived", "untagged"] {
      tapId("widget-\(toggle)-open")
      expectation(for: NSPredicate(format: "selected == true"), evaluatedWith: id("widget-\(toggle)-open"))
      waitForExpectations(timeout: 10)
      tapId("widget-\(toggle)-open")
      expectation(for: NSPredicate(format: "selected == false"), evaluatedWith: id("widget-\(toggle)-open"))
      waitForExpectations(timeout: 10)
    }
  }

  // MARK: Nothing matches (6.3)

  /// Given videos of 1999, which nothing matches, then the empty message offers "Without 1999 · N photos", from the options
  /// already loaded, and not "Without Videos", which would bring nothing back; tapping it drops the year and shows the N.
  func testNothingMatchesOffersTheFilterToDrop() {
    launch(["-searchNothing", "YES"])
    XCTAssertTrue(id("search-nothing").waitForExistence(timeout: 15), "nothing matches")
    let without = id("search-without-when")
    XCTAssertTrue(without.waitForExistence(timeout: 10), "dropping When is offered")
    XCTAssertTrue(without.label.hasPrefix("Without 1999 · "), without.label)
    XCTAssertFalse(id("search-without-mediaType").exists, "dropping Videos would bring nothing back")
    XCTAssertFalse(id("search-clear").exists, "no Clear filters beside a filter to drop")
    let n = Self.number(String(without.label.dropFirst("Without 1999".count)))
    without.tap()
    expectation(for: NSPredicate(format: "label CONTAINS %@", Self.written(n)), evaluatedWith: count)
    waitForExpectations(timeout: 10)
    XCTAssertFalse(id("search-nothing").exists, "the videos are back")
  }
}
