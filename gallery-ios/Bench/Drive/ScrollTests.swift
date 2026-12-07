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
    app.launchWhole()
  }

  fileprivate func element(_ predicate: NSPredicate) -> XCUIElement? {
    let found = app.descendants(matching: .any).matching(predicate)
    _ = found.firstMatch.waitToExist(timeout: 10)
    return found.allElementsBoundByIndex.last { $0.isHittable }
  }

  fileprivate func tap(_ label: String) {
    guard let e = element(NSPredicate(format: "label == %@", label)) else { return XCTFail("nothing called \(label)") }
    e.tap()
  }

  /// The Years, Months and All choice stands only over a timeline: not over the list of spaces or albums it came from.
  fileprivate var searching: Bool {
    app.descendants(matching: .any).matching(identifier: "search-count").firstMatch.waitToExist(timeout: 3)
  }

  fileprivate var isOnTimeline: Bool {
    app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Years'")).firstMatch.waitToExist(timeout: 3)
  }

  fileprivate func openSpace(_ args: [String] = []) {
    launch(args)
    tap("Spaces")
    guard let card = element(NSPredicate(format: "label CONTAINS 'The very long name of a space'")) else {
      return XCTFail("no space to open")
    }
    card.tap()
    XCTAssertTrue(isOnTimeline, "the space opened")
  }

  fileprivate func openAlbum(_ args: [String] = []) {
    launch(["-albums", "YES"] + args)
    tap("Albums")
    tap("Dolomites")
    XCTAssertTrue(isOnTimeline, "the album opened")
  }

  fileprivate func downAndBack(_ mode: String?, _ page: String) {
    if let mode {
      tap(mode)
      settleScreen(1)
    }
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    XCTAssertTrue(isOnTimeline, "\(page) \(mode ?? "All"): still open, scrolled down")
    app.swipeDown()
    settleScreen(1)
    XCTAssertTrue(isOnTimeline, "\(page) \(mode ?? "All"): a swipe back down scrolls, and does not close the page")
  }
}

/// A space's and an album's pages, in each grouping.
final class ScrollTests: ScrollCase {
  /// The first photos under the cover (and a space's albums), in reading order; with no header, the first under the bar.
  private func firstPhotos(under header: String?) -> [String] {
    var below = 120.0
    if let header {
      let top = app.descendants(matching: .any).matching(identifier: header).firstMatch
      XCTAssertTrue(top.waitToExist(timeout: 10), "\(header) shows")
      settleScreen(1)
      below = top.frame.maxY
    }
    let tiles = app.descendants(matching: .any).matching(
      NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, ' OR label BEGINSWITH 'Live Photo, '"))
    return tiles.allElementsBoundByIndex.prefix(80).filter { $0.isHittable && $0.frame.minY > below }
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.prefix(4).map(\.label)
  }

  /// Opened again after scrolling down and going back, a page opens at its top: its photos start under its cover again
  /// (owner, 2026-12-06: the cover and the albums stood over photos from further down until the page was scrolled).
  private func opensAtItsTopAgain(_ header: String, card: NSPredicate) {
    let first = firstPhotos(under: header)
    XCTAssertFalse(first.isEmpty, "photos under the cover")
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    app.navigationBars.buttons.firstMatch.tap()
    guard let again = element(card) else { return XCTFail("the card to open again") }
    again.tap()
    XCTAssertEqual(firstPhotos(under: header), first, "the same first photos under the cover")
  }

  /// With "Remember position in albums and spaces" on, a page opened again stands where it was left, and its cover (and a
  /// space's albums) went up with the photos: none of it stands over them (owner, 2026-12-06).
  private func keepsItsPlace(_ header: String, card: NSPredicate) {
    let top = app.descendants(matching: .any).matching(identifier: header).firstMatch
    XCTAssertTrue(top.waitToExist(timeout: 10), "\(header) shows")
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    let left = firstPhotos(under: nil)
    app.navigationBars.buttons.firstMatch.tap()
    guard let again = element(card) else { return XCTFail("the card to open again") }
    again.tap()
    XCTAssertTrue(isOnTimeline, "opened again")
    settleScreen(1)
    XCTAssertEqual(firstPhotos(under: nil), left, "where it was left")
    XCTAssertLessThan(top.frame.maxY, 1, "the cover went up with the photos, not over them")
  }

  func testASpaceKeepsItsPlaceWhenAsked() {
    openSpace(["-rememberPlaces", "YES"])
    keepsItsPlace("space-header", card: NSPredicate(format: "label CONTAINS 'The very long name of a space'"))
  }

  func testAnAlbumKeepsItsPlaceWhenAsked() {
    openAlbum(["-rememberPlaces", "YES"])
    keepsItsPlace("album-header", card: NSPredicate(format: "label BEGINSWITH 'Dolomites'"))
  }

  func testASpaceOpensAtItsTopAgain() {
    openSpace()
    opensAtItsTopAgain("space-header", card: NSPredicate(format: "label CONTAINS 'The very long name of a space'"))
  }

  func testAnAlbumOpensAtItsTopAgain() {
    openAlbum()
    opensAtItsTopAgain("album-header", card: NSPredicate(format: "label BEGINSWITH 'Dolomites'"))
  }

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
        settleScreen(1)
      }
      app.swipeUp()
      app.swipeUp()
      settleScreen(1)
      XCTAssertTrue(searching, "\(page) \(mode): still searching, scrolled down")
      app.swipeDown()
      settleScreen(1)
      XCTAssertTrue(searching, "\(page) \(mode): a swipe back down scrolls the results, and closes nothing")
    }
    app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tap()
    settleScreen(1)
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
    XCTAssertTrue(app.descendants(matching: .any).matching(identifier: "space-header").firstMatch.waitToExist(timeout: 10))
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
    settleScreen(1)
  }

  fileprivate func sheetDownAndBack(_ page: String) {
    tap("Search")
    XCTAssertTrue(searching, "\(page): searching")
    app.descendants(matching: .any).matching(identifier: "quick-when").firstMatch.tap()
    let sheet = app.descendants(matching: .any).matching(identifier: "when-ranges").firstMatch
    XCTAssertTrue(sheet.waitToExist(timeout: 5), "\(page): the When picker is up")
    settleScreen(1)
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
    // More people than any screen holds: the list overflows the panel whether or not the simulator draws a keyboard (one
    // with the Mac's keyboard connected, as Xcode's parallel clones are, draws none and the panel then has the whole screen).
    launch(["-morePeople", "YES"])
    tap("Search")
    XCTAssertTrue(searching)
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    field.tap()
    let at = app.descendants(matching: .any).matching(identifier: "search-prefix-@").firstMatch
    XCTAssertTrue(at.waitToExist(timeout: 5))
    at.tap()
    let panel = app.descendants(matching: .any).matching(identifier: "search-typing").firstMatch
    XCTAssertTrue(panel.waitToExist(timeout: 5), "the panel lists everyone")
    // Typing is on: the keyboard is up, drawn or not. With four simulators busy at once it came up after the first look.
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 10), "the keyboard is up")
    panel.waitUntilStill()
    func row(_ name: String) -> XCUIElement {
      app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-people:' AND label BEGINSWITH %@", name))
        .firstMatch
    }
    func shown(_ name: String) -> Bool {
      let e = row(name)
      return e.exists && e.isHittable && panel.frame.contains(CGPoint(x: e.frame.midX, y: e.frame.midY))
    }
    XCTAssertTrue(shown("Anna") && !shown("Sam"), "the first people shown, the last below")
    panel.swipeUp()
    settleScreen(1)
    XCTAssertTrue(shown("Sam") && !shown("Anna"), "scrolled down to the last")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "the keyboard and the panel stayed")
    panel.swipeDown()
    settleScreen(1)
    XCTAssertTrue(shown("Anna"), "scrolled back up")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "a swipe down closes nothing")
  }
}

/// Acting from the field (search spec 6.7.1, 6.10, 21i).
final class ScrollActingTests: ScrollCase {
  /// Two photos selected, taken into search by the bar's search button.
  fileprivate func searchWithTwoSelected(_ args: [String]) {
    launch(args)
    settleScreen(3)
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.35)).press(forDuration: 0.8)
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35)).tap()
    // The button, not the bar, which answered to the identifier while it came in.
    let search = app.buttons.matching(identifier: "selection-search").firstMatch
    XCTAssertTrue(search.waitToExist(timeout: 5), "the selection bar's search button")
    search.tapWhenStill()
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "typing opened")
  }

  /// With photos selected while searching, the results scroll down and back up under the selection's bar and the field, which
  /// stay; ✕ keeps the selection, and the page scrolls after.
  func testTheResultsScrollWithASelection() {
    searchWithTwoSelected([])
    app.descendants(matching: .any).matching(identifier: "search-hide-keyboard").firstMatch.tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5))
    let selected = app.descendants(matching: .any).matching(NSPredicate(format: "label == '2 selected'")).firstMatch
    let bar = app.descendants(matching: .any).matching(identifier: "selection-share").firstMatch
    XCTAssertTrue(bar.waitToExist(timeout: 5), "the selection's bar above the field")
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    // With photos selected the selection's header stands where the count was: the field says the search is open.
    let field = app.descendants(matching: .any).matching(identifier: "search-field").firstMatch
    XCTAssertTrue(selected.exists, "scrolled down, the selection stayed")
    XCTAssertTrue(bar.exists && field.exists, "scrolled down, the bar and the search stayed")
    app.swipeDown()
    app.swipeDown()
    settleScreen(1)
    XCTAssertTrue(selected.exists && bar.exists && field.exists, "scrolled back up, nothing closed")
    app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tap()
    XCTAssertTrue(selected.waitToExist(timeout: 5), "closing the search kept the selection")
  }

  /// The album picker's list of 400 albums scrolls down and back up with the keyboard up, and stays.
  func testTheAlbumPickerScrollsDownAndBack() {
    searchWithTwoSelected(["-albumsState", "many"])
    app.descendants(matching: .any).matching(identifier: "typing-action-addToAlbum").firstMatch.tap()
    let panel = app.descendants(matching: .any).matching(identifier: "search-typing").firstMatch
    let back = app.descendants(matching: .any).matching(identifier: "search-panel-back").firstMatch
    XCTAssertTrue(back.waitToExist(timeout: 5), "the picker")
    func shown(_ name: String) -> Bool {
      let e = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH %@", name))
        .firstMatch
      return e.exists && e.isHittable && panel.frame.contains(CGPoint(x: e.frame.midX, y: e.frame.midY))
    }
    XCTAssertTrue(back.isHittable, "its head shows")
    panel.swipeUp()
    panel.swipeUp()
    settleScreen(1)
    XCTAssertFalse(back.isHittable && panel.frame.contains(CGPoint(x: back.frame.midX, y: back.frame.midY)), "scrolled down")
    XCTAssertTrue(app.keyboards.firstMatch.exists && panel.exists, "the keyboard and the picker stayed")
    panel.swipeDown()
    panel.swipeDown()
    panel.swipeDown()
    settleScreen(1)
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
    XCTAssertTrue(people.waitToExist(timeout: 10), "the Filters page opened")
    settleScreen(1)
    let top = people.frame.minY
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    XCTAssertTrue(page.exists, "the page stayed, scrolled down")
    XCTAssertLessThan(people.frame.minY, top - 200, "the widgets scrolled down")
    let favorites = app.descendants(matching: .any).matching(identifier: "widget-favorites").firstMatch
    XCTAssertTrue(favorites.isHittable, "the last widget came into view")
    // Not past the top: there, a page opened with a zoom closes on a pull down, as the system's do.
    app.swipeDown()
    settleScreen(1)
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
    XCTAssertTrue(people.waitToExist(timeout: 10), "the Filters page opened")
    app.descendants(matching: .any).matching(identifier: "filters-edit").firstMatch.tap()
    let hide = app.descendants(matching: .any).matching(identifier: "hide-people").firstMatch
    XCTAssertTrue(hide.waitToExist(timeout: 5), "edit mode")
    settleScreen(1)
    let top = people.frame.minY
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    XCTAssertLessThan(people.frame.minY, top - 200, "the widgets scrolled down")
    let reset = app.descendants(matching: .any).matching(identifier: "filters-reset").firstMatch
    XCTAssertTrue(reset.isHittable, "Reset Layout at the end came into view")
    app.swipeDown()
    app.swipeDown()
    app.swipeDown()
    settleScreen(1)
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
    XCTAssertTrue(items.firstMatch.waitToExist(timeout: 10), "\(page): its items")
    tap("Search")
    XCTAssertTrue(field.waitToExist(timeout: 10), "\(page): searching")
    // Return puts the keyboard away: the list is what a swipe moves.
    field.typeText(typed + "\n")
    settleScreen(1)
    for when in ["searching", "after ✕"] {
      // The item at the top now, followed by its own name.
      guard let shown = items.allElementsBoundByIndex.filter(\.isHittable).min(by: { $0.frame.minY < $1.frame.minY }) else {
        return XCTFail("\(page) \(when): nothing shown")
      }
      let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", shown.label)).firstMatch
      let top = item.frame.minY
      app.swipeUp()
      app.swipeUp()
      settleScreen(1)
      if long { XCTAssertTrue(!item.isHittable || item.frame.minY < top - 100, "\(page) \(when): scrolled down") }
      if when == "searching" { XCTAssertTrue(field.exists, "\(page): still searching, scrolled down") }
      app.swipeDown()
      app.swipeDown()
      app.swipeDown()
      settleScreen(1)
      XCTAssertTrue(item.isHittable, "\(page) \(when): back up")
      if when == "searching" {
        XCTAssertTrue(field.exists, "\(page): still searching, back up")
        app.descendants(matching: .any).matching(identifier: "search-close").firstMatch.tapWhenStill()
        XCTAssertTrue(field.waitToGo(timeout: 5), "\(page): ✕ ended it")
        settleScreen(1)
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

/// The words on a page's cover never stand under the navigation bar's buttons: a space scrolled part-way showed "‹ mily" under
/// its back button, and at accessibility text sizes an album's title stood behind the buttons at rest. The page still scrolls
/// down and back.
final class CoverWordsTests: ScrollCase {
  private static let largest = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]

  private func clearOfTheBar(_ header: String, _ page: String, line: UInt = #line) {
    let words = app.descendants(matching: .any).matching(identifier: header).firstMatch
    XCTAssertTrue(words.waitToExist(timeout: 10), "\(page): its words", line: line)
    settleScreen(1)
    let bar = app.navigationBars.firstMatch.frame
    XCTAssertGreaterThanOrEqual(words.frame.minY, bar.maxY, "\(page): the words \(words.frame) stand below the bar \(bar)", line: line)
  }

  /// Down and back up by the photos low on the screen: at this size a space's album shelf fills the middle of the screen (a
  /// swipe that starts on it is `ShelfScrollTests`').
  private func scrollsOnThePhotos(_ page: String, line: UInt = #line) {
    let low = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.82))
    let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
    low.press(forDuration: 0.05, thenDragTo: high)
    low.press(forDuration: 0.05, thenDragTo: high)
    settleScreen(1)
    XCTAssertTrue(isOnTimeline, "\(page): still open, scrolled down", line: line)
    high.press(forDuration: 0.05, thenDragTo: low)
    settleScreen(1)
    XCTAssertTrue(isOnTimeline, "\(page): a drag back down scrolls, and does not close the page", line: line)
  }

  func testAnAlbumsWordsStandBelowTheBarAtTheLargestText() {
    openAlbum(Self.largest)
    clearOfTheBar("album-header", "album")
    scrollsOnThePhotos("album")
  }

  func testASpacesWordsStandBelowTheBarAtTheLargestText() {
    openSpace(Self.largest)
    clearOfTheBar("space-header", "space")
    scrollsOnThePhotos("space")
  }
}

/// Zoomed out, the month on the photos at the top stays under the bar, where the scrubber starts, once a page's cover and
/// albums have scrolled away (owner's B19: on a space it stuck below where the cover and albums had been, mid-screen). A
/// space's albums shelf ends right above its photos (B18: a gap of more than a line of text stood between them).
final class SpaceTopTests: ScrollCase {
  /// The Library opens zoomed out to where months stand on the photos (`-density 4`), and the next timeline opened opens so.
  private static let monthsOnPhotos = ["-density", "4"]

  /// Scrolled down by the photos well past the cover and albums: how far under the bar the topmost month that shows stays.
  /// Those pushed up past it stand behind the bar, faded out.
  private func underTheBar(_ page: String, line: UInt = #line) -> CGFloat? {
    settleScreen(1)
    // Above the Years, Months and All row, which a drag that starts on it does not scroll.
    let low = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
    let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.25))
    for _ in 0..<3 { low.press(forDuration: 0.05, thenDragTo: high) }
    settleScreen(3)
    // The page's own bar, the one with its back button: not another page's left in the stack.
    let bars = app.navigationBars.containing(.button, identifier: "BackButton")
    let bar = (bars.firstMatch.exists ? bars.firstMatch : app.navigationBars.firstMatch).frame.maxY
    let chips = app.descendants(matching: .any).matching(NSPredicate(format: "label MATCHES '^[A-Z][a-z]+ [0-9]{4}$'"))
      .allElementsBoundByIndex.map(\.frame.minY).filter { $0 >= bar && $0 < app.frame.height }
    XCTAssertFalse(chips.isEmpty, "\(page): months on the photos", line: line)
    return chips.min().map { $0 - bar }
  }

  /// Right under the bar, as in the Library (8 points), or a chip's height and its gap lower while the next month's pushes it
  /// up behind the bar. A page once kept it 74 points under the bar, where the Library's own title would end below a
  /// navigation bar, and the test let that pass by 96 points of slack until a scroll ended with the next month there instead.
  private static let most: CGFloat = 44

  func testASpacesMonthStaysUnderTheBar() {
    launch(Self.monthsOnPhotos)
    settleScreen(2)
    tap("Spaces")
    guard let card = element(NSPredicate(format: "label CONTAINS 'The very long name of a space'")) else { return XCTFail("no space") }
    card.tap()
    XCTAssertTrue(isOnTimeline, "the space opened")
    guard let gap = underTheBar("space") else { return }
    XCTAssertLessThanOrEqual(gap, Self.most, "the space's month stays under the bar, not where the cover and albums were")
    let high = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
    high.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.65)))
    settleScreen(1)
    XCTAssertTrue(isOnTimeline, "a drag back down scrolls, and does not close the page")
  }

  func testAnAlbumsMonthStaysUnderTheBar() {
    launch(["-albums", "YES"] + Self.monthsOnPhotos)
    settleScreen(2)
    tap("Albums")
    tap("Dolomites")
    XCTAssertTrue(isOnTimeline, "the album opened")
    guard let gap = underTheBar("album") else { return }
    XCTAssertLessThanOrEqual(gap, Self.most, "the album's month stays under the bar, not where the cover was")
  }

  /// From the lowest thing the shelf draws (an album's count, or the Link tile) to the first photo under it.
  private func shelfGap(_ page: String, line: UInt = #line) -> CGFloat? {
    let shelf = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'space-album' OR label CONTAINS[c] 'link'"))
      .allElementsBoundByIndex.filter { $0.isHittable }
    guard let bottom = shelf.map(\.frame.maxY).max() else { XCTFail("\(page): no shelf", line: line); return nil }
    let photos = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '"))
      .allElementsBoundByIndex.prefix(40).map(\.frame.minY).filter { $0 > bottom - 1 }
    guard let first = photos.min() else { XCTFail("\(page): no photo under the shelf", line: line); return nil }
    return first - bottom
  }

  func testTheShelfEndsRightAboveThePhotos() {
    for args in [[String](), ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]] {
      openSpace(args)
      settleScreen(1)
      guard let gap = shelfGap("space \(args)") else { return }
      XCTAssertLessThanOrEqual(gap, 16, "space \(args): the photos start right under the shelf")
      XCTAssertGreaterThanOrEqual(gap, 0, "space \(args): nothing under the shelf")
      app.terminate()
    }
  }
}

/// A swipe up or down that starts on a space's albums shelf scrolls the page, at every text size; the shelf itself only
/// scrolls sideways (owner's B20: it took the swipe and the page stood still).
final class ShelfScrollTests: ScrollCase {
  private var tile: XCUIElement { app.descendants(matching: .any).matching(identifier: "space-album").element(boundBy: 0) }

  /// From the first album's cover, slowly, held at the end: the page goes as far as the finger, and no farther.
  private func drag(_ dx: CGFloat, _ dy: CGFloat) {
    let from = tile.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.3))
    from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: dx, dy: dy)), withVelocity: .slow, thenHoldForDuration: 0.3)
    settleScreen(1)
  }

  /// Family: the space whose shelf has albums.
  private func openFamily(_ args: [String]) {
    launch(args)
    tap("Spaces")
    // Further down the list than the first screen.
    let cards = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'space' AND label BEGINSWITH 'Family'"))
    XCTAssertTrue(cards.firstMatch.waitToExist(timeout: 10), "no space to open")
    for _ in 0..<4 where !cards.firstMatch.isHittable { app.swipeUp() }
    settleScreen(1)
    cards.firstMatch.tap()
    XCTAssertTrue(isOnTimeline, "the space opened")
  }

  private func scrollsByTheShelf(_ args: [String], _ size: String, line: UInt = #line) {
    openFamily(args)
    XCTAssertTrue(tile.waitToExist(timeout: 10), "\(size): an album on the shelf", line: line)
    settleScreen(1)
    let start = tile.frame
    drag(0, -200)
    let up = tile.frame
    XCTAssertLessThan(up.minY, start.minY - 100, "\(size): a swipe up on the shelf scrolls the page up", line: line)
    XCTAssertEqual(up.minX, start.minX, accuracy: 2, "\(size): and does not move the shelf sideways", line: line)
    XCTAssertTrue(tile.isHittable, "\(size): the shelf is still on screen", line: line)
    drag(0, 200)
    let down = tile.frame
    XCTAssertGreaterThan(down.minY, up.minY + 100, "\(size): a swipe down on the shelf scrolls the page back down", line: line)
    XCTAssertTrue(isOnTimeline, "\(size): and does not close the page", line: line)
    // Sideways it is the shelf's own: from the right of the screen, on the covers' row, so that the finger stays on screen.
    let row = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0)).withOffset(CGVector(dx: app.frame.width * 0.8, dy: down.midY))
    row.press(forDuration: 0.05, thenDragTo: row.withOffset(CGVector(dx: -150, dy: 0)), withVelocity: .slow, thenHoldForDuration: 0.3)
    settleScreen(1)
    XCTAssertLessThan(tile.frame.minX, down.minX - 50, "\(size): a swipe sideways scrolls the shelf", line: line)
    XCTAssertEqual(tile.frame.minY, down.minY, accuracy: 2, "\(size): and not the page", line: line)
    app.terminate()
  }

  func testTheShelfScrollsThePageAtTheDefaultSize() { scrollsByTheShelf([], "default") }

  func testTheShelfScrollsThePageAtTheSmallestSize() {
    scrollsByTheShelf(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryXS"], "smallest")
  }

  func testTheShelfScrollsThePageAtTheLargestSize() {
    scrollsByTheShelf(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"], "largest")
  }
}
