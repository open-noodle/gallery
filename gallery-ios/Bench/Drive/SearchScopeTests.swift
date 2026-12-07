import XCTest

/// Albums and spaces as where a search looks (search spec 6.8, slice 21h), in the bench's shell over the bundled library with
/// its stand-in server: picking an album or a space moves the search onto its page with the filters; Back brings it back,
/// page by page, with what was dropped on the way; "Library" jumps to the Photos tab and the tab left keeps its stack. Every
/// page scrolls down and back up while searching.
final class SearchScopeTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func labelled(_ predicate: String, _ args: CVarArg...) -> XCUIElement {
    app.descendants(matching: .any).matching(NSPredicate(format: predicate, argumentArray: args)).firstMatch
  }

  private var field: XCUIElement { id("search-field") }
  private var count: XCUIElement { id("search-count") }
  private var scope: XCUIElement { id("search-scope") }

  private func openSearch(line: UInt = #line) {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'"))
    XCTAssertTrue(all.firstMatch.waitForExistence(timeout: 10), line: line)
    guard let search = all.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("no Search", line: line) }
    search.tap()
    XCTAssertTrue(field.waitForExistence(timeout: 10), "the field came", line: line)
    settle(line: line)
  }

  /// The count once the answer for what is set is in: the page draws search's count.
  @discardableResult private func settle(line: UInt = #line) -> String {
    expectation(for: NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 15)
    return count.label
  }

  private func changes(from before: String) -> String {
    expectation(for: NSPredicate(format: "label != %@ AND NOT (label BEGINSWITH 'Searching')", before), evaluatedWith: count)
    waitForExpectations(timeout: 15)
    return count.label
  }

  private func startTyping(line: UInt = #line) {
    field.tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "the keyboard is up", line: line)
  }

  /// A row of the typing panel by its title.
  private func row(_ source: String, _ title: String) -> XCUIElement {
    labelled("identifier BEGINSWITH %@ AND label BEGINSWITH %@", "typing-\(source)", title)
  }

  /// Kyoto by Return, then Anna from `@`: the Library's search.
  private func kyotoAndAnna() -> String {
    let all = count.label
    startTyping()
    field.typeText("kyoto\n")
    let inKyoto = changes(from: all)
    startTyping()
    id("search-prefix-@").tap()
    let anna = row("people:", "Anna")
    XCTAssertTrue(anna.waitForExistence(timeout: 5), "Anna is listed")
    anna.tap()
    let both = changes(from: inKyoto)
    id("search-hide-keyboard").tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5))
    return both
  }

  /// The search moved here: the field with its scope control, the keyboard down, the filters kept, the count drawn.
  private func searching(in name: String?, people: Bool, line: UInt = #line) {
    XCTAssertTrue(field.waitForExistence(timeout: 10), "still searching", line: line)
    XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "the keyboard is down", line: line)
    if let name {
      XCTAssertTrue(scope.waitForExistence(timeout: 5), "the scope control", line: line)
      XCTAssertEqual(scope.label, name, line: line)
    } else {
      XCTAssertFalse(scope.exists, "no scope control in the Library", line: line)
    }
    XCTAssertTrue(id("quick-places").waitForExistence(timeout: 10) && id("quick-places").isSelected, "Kyoto kept", line: line)
    XCTAssertEqual(id("quick-people").exists && id("quick-people").isSelected, people, "people", line: line)
    settle(line: line)
  }

  /// Scrolling down and back up scrolls the results, and closes nothing.
  private func scrolls(_ page: String, line: UInt = #line) {
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    XCTAssertTrue(count.exists && field.exists, "\(page): still searching, scrolled down", line: line)
    app.swipeDown()
    app.swipeDown()
    sleep(1)
    XCTAssertTrue(count.exists && field.exists, "\(page): a swipe back down scrolls, and closes nothing", line: line)
  }

  /// The page's own back button.
  private func back(line: UInt = #line) {
    let button = app.navigationBars.buttons.firstMatch
    XCTAssertTrue(button.waitForExistence(timeout: 5), "a back button", line: line)
    button.tap()
  }

  /// Given a search of the Library with Kyoto and Anna, when an album is picked from `/`, then its page opens with the search
  /// and both filters, its own count, its name in the scope control; when a space is picked from the scope control's `/`,
  /// then Anna, the viewer's own, is dropped and said to be. Back brings the album back with Anna, and Back again the Library
  /// with the count it had. Each page scrolls down and back up.
  func testLibraryAlbumSpaceBackBackKeepsTheFilters() {
    launch()
    openSearch()
    let start = kyotoAndAnna()
    scrolls("Library")

    startTyping()
    field.typeText("/dolo")
    let dolomites = row("scope-", "Dolomites")
    XCTAssertTrue(dolomites.waitForExistence(timeout: 10), "the album under /")
    XCTAssertFalse(id("typing-scope-library").exists, "no Library row: the search is in it")
    dolomites.tap()
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "the album opened")
    searching(in: "Dolomites", people: true)
    scrolls("album")

    scope.tap()
    XCTAssertTrue(id("search-typing").waitForExistence(timeout: 5), "the scope control opens typing with /")
    XCTAssertTrue(id("typing-scope-library").exists && !id("typing-scope-back").exists, "the Library is also the way back")
    field.typeText("climb")
    let club = row("scope-", "Climbing club")
    XCTAssertTrue(club.waitForExistence(timeout: 10), "the space under /")
    club.tap()
    // Said briefly, as the page comes.
    let toast = labelled("identifier == 'toast' AND label == %@", "Anna isn't in this space")
    XCTAssertTrue(toast.waitForExistence(timeout: 5), "the notice")
    XCTAssertTrue(id("space-header").waitForExistence(timeout: 10), "the space opened")
    searching(in: "Climbing club", people: false)
    scrolls("space")

    // Its `/` names the way back.
    scope.tap()
    XCTAssertTrue(labelled("identifier == 'typing-scope-back' AND label == 'Back to Dolomites'").waitForExistence(timeout: 5))
    id("search-hide-keyboard").tap()

    back()
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "back on the album")
    searching(in: "Dolomites", people: true)
    scrolls("album, back")

    back()
    XCTAssertTrue(scope.waitForNonExistence(timeout: 10), "back in the Library")
    searching(in: nil, people: true)
    XCTAssertEqual(settle(), start, "the Library's own search again")
    scrolls("Library, back")
    // The next ✕ ends it, the tab bar returns.
    id("search-close").tap()
    XCTAssertTrue(field.waitForNonExistence(timeout: 5))
  }

  /// Given the Empty space, whose page says it has no photos, when search opens there, then search's "nothing matches" stands
  /// alone: the page's own message gives way while searching, and comes back when the search ends.
  func testAnEmptyPageGivesWayToNothingMatches() {
    launch()
    let spaces = labelled("label == 'Spaces'")
    XCTAssertTrue(spaces.waitForExistence(timeout: 10))
    spaces.tap()
    let empty = labelled("label BEGINSWITH 'Empty'")
    XCTAssertTrue(empty.waitForExistence(timeout: 10))
    empty.tap()
    XCTAssertTrue(id("space-empty").waitForExistence(timeout: 10), "the page's own message")
    openSearch()
    XCTAssertTrue(id("search-nothing").waitForExistence(timeout: 10), "search says nothing matches")
    XCTAssertTrue(id("space-empty").waitForNonExistence(timeout: 5), "the page's message gave way")
    id("search-close").tapWhenStill()
    XCTAssertTrue(field.waitForNonExistence(timeout: 5))
    XCTAssertTrue(id("space-empty").waitForExistence(timeout: 5), "the page's message is back")
  }

  /// Given a search on an album page, when a filter is set, then the scope control gives its name's room to the field's
  /// tokens: its symbol and chevron stay, and VoiceOver still reads the name. With no filter left, the name comes back.
  func testTheScopeControlMakesRoomForTokens() {
    launch()
    openSearch()
    startTyping()
    field.typeText("/dolo")
    let dolomites = row("scope-", "Dolomites")
    XCTAssertTrue(dolomites.waitForExistence(timeout: 10), "the album under /")
    dolomites.tap()
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "the album opened")
    XCTAssertTrue(scope.waitForExistence(timeout: 5))
    let named = scope.frame.width
    startTyping()
    field.typeText("kyoto\n")
    XCTAssertTrue(id("quick-places").waitForExistence(timeout: 10))
    expectation(for: NSPredicate(format: "isSelected == true"), evaluatedWith: id("quick-places"))
    waitForExpectations(timeout: 10)
    sleep(1)
    XCTAssertLessThan(scope.frame.width, named - 40, "the name gave its room to Kyoto")
    XCTAssertEqual(scope.label, "Dolomites", "VoiceOver still reads it")
    startTyping()
    field.typeText(XCUIKeyboardKey.delete.rawValue)
    id("search-hide-keyboard").tap()
    expectation(for: NSPredicate(format: "isSelected == false"), evaluatedWith: id("quick-places"))
    waitForExpectations(timeout: 10)
    sleep(1)
    XCTAssertEqual(scope.frame.width, named, accuracy: 1, "the name is back")
  }

  /// Given a search in a space of the Spaces tab, when "Library" is picked, then the Photos tab searches the Library with the
  /// filters; "Back to …" returns to the space with them, which scrolls, and ✕ there stays on the space.
  func testTheLibraryFromAnotherTabAndBack() {
    launch()
    let spaces = labelled("label == 'Spaces'")
    XCTAssertTrue(spaces.waitForExistence(timeout: 10))
    spaces.tap()
    let family = labelled("label BEGINSWITH 'Family'")
    XCTAssertTrue(family.waitForExistence(timeout: 10))
    family.tap()
    XCTAssertTrue(id("space-header").waitForExistence(timeout: 10))
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("kyoto\n")
    let inKyoto = changes(from: all)
    scope.tap()
    let library = id("typing-scope-library")
    XCTAssertTrue(library.waitForExistence(timeout: 5))
    library.tap()
    XCTAssertTrue(scope.waitForNonExistence(timeout: 10), "in the Library")
    XCTAssertTrue(id("quick-places").isSelected, "Kyoto kept")
    settle()
    scrolls("Library from Spaces")

    startTyping()
    field.typeText("/")
    let back = labelled("identifier == 'typing-scope-back' AND label == 'Back to Family'")
    XCTAssertTrue(back.waitForExistence(timeout: 5), "the way back")
    XCTAssertFalse(id("typing-scope-library").exists, "already in the Library")
    back.tap()
    XCTAssertTrue(id("space-header").waitForExistence(timeout: 10), "the space again")
    XCTAssertTrue(scope.waitForExistence(timeout: 5) && scope.label == "Family")
    XCTAssertTrue(id("quick-places").isSelected)
    XCTAssertEqual(settle(), inKyoto)

    scrolls("space, back from the Library")
    id("search-close").tap()
    XCTAssertTrue(field.waitForNonExistence(timeout: 5))
    XCTAssertTrue(id("space-header").exists, "✕ stays on the space")
  }
}
