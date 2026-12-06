import XCTest

/// Scrolling down and back up always scrolls, on every page with a timeline (owner's request 2026-12-05). A space's page once
/// closed on the way back up: something laid over the photos took the swipe, and a page opened with a zoom closes on a swipe
/// down. Each test scrolls down, swipes back down, and asks whether the page is still there.
///
/// One class per part of the app, each on the helpers here: tests run in parallel a class at a time, so one long class would
/// be the slowest worker's whole run.
class ScrollCase: XCTestCase {
  fileprivate var app: XCUIApplication!

  override func setUp() {
    continueAfterFailure = false
  }

  fileprivate func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launch()
  }

  fileprivate func element(_ predicate: NSPredicate) -> XCUIElement? {
    let found = app.descendants(matching: .any).matching(predicate)
    _ = found.firstMatch.waitForExistence(timeout: 10)
    return found.allElementsBoundByIndex.last { $0.isHittable }
  }

  fileprivate func tap(_ label: String) {
    guard let e = element(NSPredicate(format: "label == %@", label)) else { return XCTFail("nothing called \(label)") }
    e.tap()
  }

  /// The Years, Months and All choice stands only over a timeline: not over the list of spaces or albums it came from.
  fileprivate var searching: Bool {
    app.descendants(matching: .any).matching(identifier: "search-count").firstMatch.waitForExistence(timeout: 3)
  }

  fileprivate var isOnTimeline: Bool {
    app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Years'")).firstMatch.waitForExistence(timeout: 3)
  }

  fileprivate func openSpace() {
    launch([])
    tap("Spaces")
    guard let card = element(NSPredicate(format: "label CONTAINS 'The very long name of a space'")) else {
      return XCTFail("no space to open")
    }
    card.tap()
    XCTAssertTrue(isOnTimeline, "the space opened")
  }

  fileprivate func openAlbum() {
    launch(["-albums", "YES"])
    tap("Albums")
    tap("Dolomites")
    XCTAssertTrue(isOnTimeline, "the album opened")
  }

  fileprivate func downAndBack(_ mode: String?, _ page: String) {
    if let mode {
      tap(mode)
      sleep(1)
    }
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    XCTAssertTrue(isOnTimeline, "\(page) \(mode ?? "All"): still open, scrolled down")
    app.swipeDown()
    sleep(1)
    XCTAssertTrue(isOnTimeline, "\(page) \(mode ?? "All"): a swipe back down scrolls, and does not close the page")
  }
}

/// A space's and an album's pages, in each grouping.
final class ScrollTests: ScrollCase {
  func testASpaceScrollsBackUp() {
    openSpace()
    downAndBack(nil, "space")
  }

  func testASpaceScrollsBackUpInMonths() {
    openSpace()
    downAndBack("Months", "space")
  }

  func testASpaceScrollsBackUpInYears() {
    openSpace()
    downAndBack("Years", "space")
  }

  func testAnAlbumScrollsBackUp() {
    openAlbum()
    downAndBack(nil, "album")
  }

  func testAnAlbumScrollsBackUpInMonths() {
    openAlbum()
    downAndBack("Months", "album")
  }

  func testAnAlbumScrollsBackUpInYears() {
    openAlbum()
    downAndBack("Years", "album")
  }
}

/// Searching (search spec 21b): the results scroll, in All and in Months, and the page scrolls after the search.
final class ScrollSearchTests: ScrollCase {
  fileprivate func searchDownAndBack(_ page: String) {
    tap("Search")
    resultsDownAndBack(page)
  }

  fileprivate func resultsDownAndBack(_ page: String) {
    XCTAssertTrue(searching, "\(page): searching")
    for mode in ["All", "Months"] {
      if mode != "All" {
        app.descendants(matching: .any).matching(identifier: "search-count").firstMatch.tap()
        tap(mode)
        sleep(1)
      }
      app.swipeUp()
      app.swipeUp()
      sleep(1)
      XCTAssertTrue(searching, "\(page) \(mode): still searching, scrolled down")
      app.swipeDown()
      sleep(1)
      XCTAssertTrue(searching, "\(page) \(mode): a swipe back down scrolls the results, and closes nothing")
    }
    app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tap()
    sleep(1)
    downAndBack(nil, "\(page) after a search")
  }

  func testASpaceScrollsWhileSearchingAndAfter() {
    openSpace()
    searchDownAndBack("space")
  }

  func testAnAlbumScrollsWhileSearchingAndAfter() {
    openAlbum()
    searchDownAndBack("album")
  }

  func testTheLibraryScrollsWhileSearchingAndAfter() {
    launch([])
    searchDownAndBack("Library")
  }

  /// A space the search moved into from the Library (search spec 6.8, 21h) is pushed without a zoom: its results and then its
  /// own photos scroll down and back up, and a swipe down closes nothing.
  func testASpaceTheSearchMovedToScrollsWhileSearchingAndAfter() {
    launch([])
    tap("Search")
    XCTAssertTrue(searching, "Library: searching")
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    field.tap()
    field.typeText("/climb")
    guard let club = element(NSPredicate(format: "identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH 'Climbing club'")) else {
      return XCTFail("no space under /")
    }
    club.tap()
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitForExistence(timeout: 10))
    resultsDownAndBack("space the search moved to")
  }
}

/// A picker at half height (search spec 6.5, 21d): the results above it still scroll both ways, and the sheet stays.
final class ScrollPickerTests: ScrollCase {
  /// The photos in the band of the screen above the sheet, in reading order.
  fileprivate func above() -> [String] {
    let tiles = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '"))
    let h = app.frame.height
    return tiles.allElementsBoundByIndex.filter { $0.frame.midY > h * 0.15 && $0.frame.midY < h * 0.42 && $0.isHittable }
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.map(\.label)
  }

  fileprivate func drag(_ from: Double, _ to: Double) {
    let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: from))
    start.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: to)))
    sleep(1)
  }

  fileprivate func sheetDownAndBack(_ page: String) {
    tap("Search")
    XCTAssertTrue(searching, "\(page): searching")
    app.descendants(matching: .any).matching(identifier: "quick-when").firstMatch.tap()
    let sheet = app.descendants(matching: .any).matching(identifier: "when-ranges").firstMatch
    XCTAssertTrue(sheet.waitForExistence(timeout: 5), "\(page): the When picker is up")
    sleep(1)
    // A space's cover stands over the top of its photos: a first drag brings them above the sheet.
    drag(0.40, 0.12)
    let before = above()
    XCTAssertFalse(before.isEmpty, "\(page): photos above the sheet")
    drag(0.40, 0.12)
    drag(0.40, 0.12)
    let down = above()
    XCTAssertNotEqual(down, before, "\(page): the results scrolled down under a half-height sheet")
    XCTAssertTrue(sheet.exists && searching, "\(page): the sheet and the search stayed, scrolled down")
    // Not all the way back: at its top, a page opened with a zoom closes on a pull down, as the system's do.
    drag(0.14, 0.42)
    drag(0.14, 0.42)
    XCTAssertNotEqual(above(), down, "\(page): the results scrolled back up under the sheet")
    XCTAssertTrue(sheet.exists && searching, "\(page): the sheet and the search stayed, scrolled back up")
  }

  func testTheLibraryScrollsUnderAPicker() {
    launch([])
    sheetDownAndBack("Library")
  }

  func testAnAlbumScrollsUnderAPicker() {
    openAlbum()
    sheetDownAndBack("album")
  }

  func testASpaceScrollsUnderAPicker() {
    openSpace()
    sheetDownAndBack("space")
  }
}

/// The typing panel (search spec 6.7, 21g): its list scrolls down and back up with the keyboard up, and stays.
final class ScrollTypingTests: ScrollCase {
  func testTheTypingPanelScrollsDownAndBack() {
    launch([])
    tap("Search")
    XCTAssertTrue(searching)
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    field.tap()
    let at = app.descendants(matching: .any).matching(identifier: "search-prefix-@").firstMatch
    XCTAssertTrue(at.waitForExistence(timeout: 5))
    at.tap()
    let panel = app.descendants(matching: .any).matching(identifier: "search-typing").firstMatch
    XCTAssertTrue(panel.waitForExistence(timeout: 5), "the panel lists everyone")
    // The panel stands over the keyboard: until the keyboard is up, everyone fits on it. With four simulators busy at once the
    // keyboard came up after the first look.
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 10), "the keyboard is up")
    // A simulator with the Mac's keyboard connected draws no keyboard, and the panel then has the whole screen.
    let keys = app.keys.firstMatch
    XCTAssertTrue(keys.waitForExistence(timeout: 10) && keys.isHittable, "the software keyboard is drawn: make the simulator with tools/test-sim.sh")
    panel.waitUntilStill()
    func row(_ name: String) -> XCUIElement {
      app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-people:' AND label BEGINSWITH %@", name))
        .firstMatch
    }
    func shown(_ name: String) -> Bool {
      let e = row(name)
      return e.exists && e.isHittable && panel.frame.contains(CGPoint(x: e.frame.midX, y: e.frame.midY))
    }
    XCTAssertTrue(shown("Anna") && !shown("Mia"), "the first people shown, the last below")
    panel.swipeUp()
    sleep(1)
    XCTAssertTrue(shown("Mia") && !shown("Anna"), "scrolled down to the last")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "the keyboard and the panel stayed")
    panel.swipeDown()
    sleep(1)
    XCTAssertTrue(shown("Anna"), "scrolled back up")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "a swipe down closes nothing")
  }
}

/// Acting from the field (search spec 6.7.1, 6.10, 21i).
final class ScrollActingTests: ScrollCase {
  /// Two photos selected, taken into search by the bar's search button.
  fileprivate func searchWithTwoSelected(_ args: [String]) {
    launch(args)
    sleep(3)
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.35)).press(forDuration: 0.8)
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35)).tap()
    let search = app.descendants(matching: .any).matching(identifier: "selection-search").firstMatch
    XCTAssertTrue(search.waitForExistence(timeout: 5), "the selection bar's search button")
    search.tapWhenStill()
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "typing opened")
  }

  /// With photos selected while searching, the results scroll down and back up under the selection's bar and the field, which
  /// stay; ✕ keeps the selection, and the page scrolls after.
  func testTheResultsScrollWithASelection() {
    searchWithTwoSelected([])
    app.descendants(matching: .any).matching(identifier: "search-hide-keyboard").firstMatch.tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5))
    let selected = app.descendants(matching: .any).matching(NSPredicate(format: "label == '2 selected'")).firstMatch
    let bar = app.descendants(matching: .any).matching(identifier: "selection-share").firstMatch
    XCTAssertTrue(bar.waitForExistence(timeout: 5), "the selection's bar above the field")
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    // With photos selected the selection's header stands where the count was: the field says the search is open.
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    XCTAssertTrue(selected.exists, "scrolled down, the selection stayed")
    XCTAssertTrue(bar.exists && field.exists, "scrolled down, the bar and the search stayed")
    app.swipeDown()
    app.swipeDown()
    sleep(1)
    XCTAssertTrue(selected.exists && bar.exists && field.exists, "scrolled back up, nothing closed")
    app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tap()
    XCTAssertTrue(selected.waitForExistence(timeout: 5), "closing the search kept the selection")
  }

  /// The album picker's list of 400 albums scrolls down and back up with the keyboard up, and stays.
  func testTheAlbumPickerScrollsDownAndBack() {
    searchWithTwoSelected(["-albumsState", "many"])
    app.descendants(matching: .any).matching(identifier: "typing-action-addToAlbum").firstMatch.tap()
    let panel = app.descendants(matching: .any).matching(identifier: "search-typing").firstMatch
    let back = app.descendants(matching: .any).matching(identifier: "search-panel-back").firstMatch
    XCTAssertTrue(back.waitForExistence(timeout: 5), "the picker")
    func shown(_ name: String) -> Bool {
      let e = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH %@", name))
        .firstMatch
      return e.exists && e.isHittable && panel.frame.contains(CGPoint(x: e.frame.midX, y: e.frame.midY))
    }
    XCTAssertTrue(back.isHittable, "its head shows")
    panel.swipeUp()
    panel.swipeUp()
    sleep(1)
    XCTAssertFalse(back.isHittable && panel.frame.contains(CGPoint(x: back.frame.midX, y: back.frame.midY)), "scrolled down")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "the keyboard and the picker stayed")
    panel.swipeDown()
    panel.swipeDown()
    panel.swipeDown()
    sleep(1)
    XCTAssertTrue(back.isHittable && panel.frame.contains(CGPoint(x: back.frame.midX, y: back.frame.midY)), "scrolled back up")
    XCTAssertTrue(shown("Dolomites") || shown("Album"), "albums listed")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "a swipe down closes nothing")
  }
}

/// The Filters page (search spec 6.6, 21e): its widgets scroll down and back up, and the page stays open.
final class ScrollFiltersTests: ScrollCase {
  func testTheFiltersPageScrollsDownAndBack() {
    // Three Large widgets make the page taller than the screen.
    launch(["-searchWidgets", "people:large,when:large,places:large,tags:medium,rating:row,favorites:tile"])
    tap("Search")
    XCTAssertTrue(searching, "searching")
    app.descendants(matching: .any).matching(identifier: "search-filters").firstMatch.tap()
    let page = app.descendants(matching: .any).matching(identifier: "filters-page").firstMatch
    let people = app.descendants(matching: .any).matching(identifier: "widget-people").firstMatch
    XCTAssertTrue(people.waitForExistence(timeout: 10), "the Filters page opened")
    sleep(1)
    let top = people.frame.minY
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    XCTAssertTrue(page.exists, "the page stayed, scrolled down")
    XCTAssertLessThan(people.frame.minY, top - 200, "the widgets scrolled down")
    let favorites = app.descendants(matching: .any).matching(identifier: "widget-favorites").firstMatch
    XCTAssertTrue(favorites.isHittable, "the last widget came into view")
    // Not past the top: there, a page opened with a zoom closes on a pull down, as the system's do.
    app.swipeDown()
    sleep(1)
    XCTAssertTrue(page.exists, "a swipe back down scrolls the page, and does not close it")
    XCTAssertGreaterThan(people.frame.minY, top - 200, "the widgets scrolled back up")
  }

  /// In edit mode (21f) too: a swipe scrolls (a widget lifts only after a hold), and a pull down at the top neither closes
  /// the page nor leaves edit mode.
  func testTheFiltersPageScrollsInEditMode() {
    launch(["-searchWidgets", "people:large,when:large,places:large,tags:medium,rating:row,favorites:tile"])
    tap("Search")
    XCTAssertTrue(searching, "searching")
    app.descendants(matching: .any).matching(identifier: "search-filters").firstMatch.tap()
    let page = app.descendants(matching: .any).matching(identifier: "filters-page").firstMatch
    let people = app.descendants(matching: .any).matching(identifier: "widget-people").firstMatch
    XCTAssertTrue(people.waitForExistence(timeout: 10), "the Filters page opened")
    app.descendants(matching: .any).matching(identifier: "filters-edit").firstMatch.tap()
    let hide = app.descendants(matching: .any).matching(identifier: "hide-people").firstMatch
    XCTAssertTrue(hide.waitForExistence(timeout: 5), "edit mode")
    sleep(1)
    let top = people.frame.minY
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    XCTAssertLessThan(people.frame.minY, top - 200, "the widgets scrolled down")
    let reset = app.descendants(matching: .any).matching(identifier: "filters-reset").firstMatch
    XCTAssertTrue(reset.isHittable, "Reset Layout at the end came into view")
    app.swipeDown()
    app.swipeDown()
    app.swipeDown()
    sleep(1)
    XCTAssertTrue(page.exists, "a pull down in edit mode does not close the page")
    XCTAssertTrue(hide.exists, "nor leave edit mode")
    XCTAssertGreaterThan(people.frame.minY, top - 20, "the widgets scrolled back to the top")
  }
}

/// Lists (search spec 6.9, 21j): each list scrolls down and back up while searching, and after ✕.
final class ScrollListTests: ScrollCase {
  /// A list whose first item is `first`: it scrolls down (a long one's first item leaves the top) and back up while searching
  /// and after ✕, and the search stays open throughout.
  fileprivate func listDownAndBack(_ page: String, first: String, typed: String = "", long: Bool = true) {
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    // The items: by their identifier (a card) or their name.
    let items = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == %@ OR label BEGINSWITH %@", first, first))
    XCTAssertTrue(items.firstMatch.waitForExistence(timeout: 10), "\(page): its items")
    tap("Search")
    XCTAssertTrue(field.waitForExistence(timeout: 10), "\(page): searching")
    // Return puts the keyboard away: the list is what a swipe moves.
    field.typeText(typed + "\n")
    sleep(1)
    for when in ["searching", "after ✕"] {
      // The item at the top now, followed by its own name.
      guard let shown = items.allElementsBoundByIndex.filter(\.isHittable).min(by: { $0.frame.minY < $1.frame.minY }) else {
        return XCTFail("\(page) \(when): nothing shown")
      }
      let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", shown.label)).firstMatch
      let top = item.frame.minY
      app.swipeUp()
      app.swipeUp()
      sleep(1)
      if long { XCTAssertTrue(!item.isHittable || item.frame.minY < top - 100, "\(page) \(when): scrolled down") }
      if when == "searching" { XCTAssertTrue(field.exists, "\(page): still searching, scrolled down") }
      app.swipeDown()
      app.swipeDown()
      app.swipeDown()
      sleep(1)
      XCTAssertTrue(item.isHittable, "\(page) \(when): back up")
      if when == "searching" {
        XCTAssertTrue(field.exists, "\(page): still searching, back up")
        app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tapWhenStill()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5), "\(page): ✕ ended it")
        sleep(1)
      }
    }
  }

  func testTheAlbumsListScrollsWhileSearchingAndAfter() {
    launch(["-albums", "YES", "-albumsState", "many"])
    tap("Albums")
    listDownAndBack("Albums", first: "album", typed: "album 1")
  }

  func testTheSpacesListScrollsWhileSearchingAndAfter() {
    launch(["-spacesState", "many"])
    tap("Spaces")
    listDownAndBack("Spaces", first: "space", typed: "space 1")
  }

  func testThePeopleListScrollsWhileSearchingAndAfter() {
    launch(["-bar", "photos,people,library,search", "-peopleList", "YES"])
    tap("People")
    listDownAndBack("People", first: "Ann", long: false)
  }

  func testThePlacesListScrollsWhileSearchingAndAfter() {
    launch(["-bar", "photos,places,library,search", "-placesList", "YES"])
    tap("Places")
    listDownAndBack("Places", first: "Apia", long: false)
  }
}
