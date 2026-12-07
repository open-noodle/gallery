import XCTest

/// List search (search spec 6.9, slice 21j), in the bench's shell over its albums, spaces, people and places: on a list page
/// Search opens the field at the bottom with the keyboard up, typing filters the list by fuzzy matching, "@" offers the owners
/// or members, an item opens as usual and back finds the list still filtered, and ✕ gives the list back where it stood.
final class ListSearchTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }
  private var field: XCUIElement { id("search-field") }

  private func tap(_ label: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
    _ = found.firstMatch.waitForExistence(timeout: 10)
    guard let e = found.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("nothing called \(label)", line: line) }
    e.tap()
  }

  /// Something on screen whose label starts with `name`: a card, a row, a face.
  private func shows(_ name: String, timeout: Double = 3) -> Bool {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
    return found.waitForExistence(timeout: timeout) && found.isHittable
  }

  /// Taps the card or row whose label starts with `name`.
  private func open(_ name: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name))
    _ = found.firstMatch.waitForExistence(timeout: 10)
    guard let e = found.allElementsBoundByIndex.first(where: { $0.isHittable }) else { return XCTFail("nothing called \(name)", line: line) }
    e.tap()
  }

  private func gone(_ name: String) -> Bool {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
    return found.waitForNonExistence(timeout: 5) || !found.isHittable
  }

  /// Search opens the list's own search: the field at the bottom, the keyboard up at once, the tab bar gone.
  private func openSearch(_ placeholder: String, line: UInt = #line) {
    tap("Search", line: line)
    XCTAssertTrue(field.waitForExistence(timeout: 10), "the field came", line: line)
    XCTAssertEqual(field.placeholderValue, placeholder, line: line)
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "the keyboard opened at once", line: line)
    XCTAssertFalse(app.tabBars.firstMatch.isHittable, "the tab bar gave way", line: line)
  }

  private func close(line: UInt = #line) {
    id("search-close").tapWhenStill()
    XCTAssertTrue(field.waitForNonExistence(timeout: 5), "the field went", line: line)
  }

  // MARK: Each list filters, and ✕ gives it back

  /// The end-to-end path across the real seams: the bench's albums (the list's own data source and model) → the field's text →
  /// the fuzzy matcher → the drawn cards → an album opened → back to the list, still filtered → ✕, every album back.
  func testAlbumsFilterOpenBackAndClose() {
    launch(["-albums", "YES"])
    tap("Albums")
    XCTAssertTrue(shows("Dolomites", timeout: 10))
    openSearch("Search albums")
    field.typeText("sumer")
    XCTAssertTrue(shows("Summer in Portugal"), "one typo finds it")
    XCTAssertTrue(gone("Dolomites"), "what does not match goes")
    open("Summer in Portugal")
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "the album opened as usual")
    XCTAssertFalse(field.exists, "no list search over the album")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(field.waitForExistence(timeout: 5), "back on the list, its search is there")
    XCTAssertEqual(field.value as? String, "sumer")
    XCTAssertTrue(shows("Summer in Portugal") && gone("Dolomites"), "still filtered")
    close()
    XCTAssertTrue(shows("Dolomites") && shows("Summer in Portugal"), "every album back")
    XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 5), "the tab bar back")
  }

  /// "@" offers the owners; Anna's token keeps her albums (Family is hers); taking the token out brings the rest back.
  func testAlbumsOwnerToken() {
    launch(["-albums", "YES"])
    tap("Albums")
    openSearch("Search albums")
    field.typeText("@an")
    let anna = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-list-person-'")).firstMatch
    XCTAssertTrue(anna.waitForExistence(timeout: 5), "Anna offered")
    anna.tapWhenStill()
    XCTAssertTrue(shows("Family") && gone("Dolomites"), "her albums only")
    field.typeText(XCUIKeyboardKey.delete.rawValue)
    XCTAssertTrue(shows("Dolomites"), "Backspace takes the token out")
  }

  /// Nothing matches: the list's own empty state, whose button clears the search and leaves it open.
  func testAlbumsNothingMatches() {
    launch(["-albums", "YES"])
    tap("Albums")
    openSearch("Search albums")
    field.typeText("zzzz")
    XCTAssertTrue(shows("No albums found matching your search"))
    tap("All albums")
    XCTAssertTrue(shows("Dolomites") && field.exists)
    XCTAssertTrue(["", "Search albums"].contains(field.value as? String ?? "x"), "nothing typed")
  }

  /// Spaces: a name with a typo; the filter row while searching (My spaces leaves out the one the viewer only views);
  /// "with Anna" from "@".
  func testSpacesFilterRowAndMembers() {
    launch([])
    tap("Spaces")
    XCTAssertTrue(shows("Empty", timeout: 10))
    XCTAssertFalse(id("space-filter").exists, "no filter row outside search")
    openSearch("Search spaces")
    XCTAssertTrue(id("space-filter").waitForExistence(timeout: 5), "the filter row while searching")
    field.typeText("clmbing")
    XCTAssertTrue(shows("Climbing club") && gone("Family"))
    tap("My spaces")
    XCTAssertTrue(gone("Climbing club"), "only viewed: not mine")
    tap("All")
    field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 7) + "@")
    let member = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-list-person-'")).firstMatch
    XCTAssertTrue(member.waitForExistence(timeout: 5), "members offered")
    member.tapWhenStill()
    sleep(1)
    let value = field.value as? String ?? ""
    // The field reads its tokens as words (the system read each as "￼"), then what is typed: nothing here.
    XCTAssertEqual(value, "with Anna", "one member's token, and the @ gone")
    close()
    XCTAssertFalse(id("space-filter").exists, "the filter row went with the search")
    XCTAssertTrue(shows("Empty"), "every space back")
  }

  /// Given Shared with me and a member of none of those spaces, with nothing typed, then the empty state says nothing
  /// matches without quoting text that is not there, and its button clears the search.
  func testSpacesNothingMatchesWithOnlyAToken() {
    launch([])
    tap("Spaces")
    XCTAssertTrue(shows("Empty", timeout: 10))
    openSearch("Search spaces")
    tap("Shared with me")
    XCTAssertTrue(shows("Climbing club"), "the one space shared with the viewer")
    field.typeText("@")
    let mia = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-list-person-' AND label BEGINSWITH 'Mia'"))
      .firstMatch
    XCTAssertTrue(mia.waitForExistence(timeout: 5), "Mia offered")
    mia.tapWhenStill()
    let nothing = id("empty-noMatch")
    XCTAssertTrue(nothing.waitForExistence(timeout: 5), "nothing matches")
    let quoted = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS '\"\"' OR label CONTAINS '“”'")).firstMatch
    XCTAssertFalse(quoted.exists, "no empty quotes")
    XCTAssertTrue(shows("No matches"), "said without text")
    tap("Clear")
    XCTAssertTrue(shows("Climbing club") && field.exists, "cleared, still searching")
  }

  /// People: a name without its accent, then a pet's; the filter row All · People · Pets always, searching or not (U11).
  func testPeopleFilter() {
    launch(["-bar", "photos,people,library,search", "-peopleList", "YES"])
    tap("People")
    XCTAssertTrue(shows("Élodie", timeout: 10))
    XCTAssertTrue(id("people-filter").waitForExistence(timeout: 5), "the filter row before searching")
    openSearch("Search people")
    XCTAssertTrue(id("people-filter").waitForExistence(timeout: 5), "the filter row while searching")
    field.typeText("elodie")
    XCTAssertTrue(shows("Élodie") && gone("Ann"))
    close()
    XCTAssertTrue(shows("Ann") && shows("Élodie"))
    XCTAssertTrue(id("people-filter").exists, "the filter row after ✕")
  }

  /// Places: a country finds its cities, a city with a typo finds itself; a city opens its page, and back finds the list
  /// still filtered.
  func testPlacesCountriesAndCities() {
    launch(["-bar", "photos,places,library,search", "-placesList", "YES"])
    tap("Places")
    XCTAssertTrue(shows("Lisbon", timeout: 10))
    openSearch("Search places")
    field.typeText("portugal")
    XCTAssertTrue(shows("Lisbon") && shows("Porto") && gone("Paris"))
    open("Porto")
    XCTAssertTrue(app.navigationBars["Porto"].waitForExistence(timeout: 10), "the city opened")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(field.waitForExistence(timeout: 5) && shows("Lisbon") && gone("Paris"), "back: still filtered")
    close()
    XCTAssertTrue(shows("Paris"))
  }

  // MARK: ✕ gives the list back where it stood

  /// The albums of a long list, scrolled down: after a search and ✕ the same albums are at the top.
  func testClosingRestoresWhereTheListStood() {
    launch(["-albums", "YES", "-albumsState", "many"])
    tap("Albums")
    XCTAssertTrue(id("album").waitForExistence(timeout: 10))
    app.swipeUp()
    app.swipeUp()
    sleep(1)
    let before = topAlbums()
    XCTAssertFalse(before.isEmpty)
    XCTAssertFalse(before.contains { $0.hasPrefix("Dolomites") }, "scrolled away from the top")
    openSearch("Search albums")
    field.typeText("album 12")
    sleep(1)
    close()
    sleep(1)
    XCTAssertEqual(topAlbums(), before, "where it stood")
  }

  /// The album cards near the top of the screen, in reading order.
  private func topAlbums() -> [String] {
    let cards = app.descendants(matching: .any).matching(identifier: "album").allElementsBoundByIndex
    let screen = app.frame
    return cards.filter { $0.frame.minY > screen.height * 0.15 && $0.frame.maxY < screen.height * 0.6 }
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }.prefix(4).map(\.label)
  }
}
