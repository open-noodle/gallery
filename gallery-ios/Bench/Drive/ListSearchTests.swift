import XCTest

/// List search, in the bench's shell over its albums, spaces, people and places: on a list page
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
    _ = found.firstMatch.waitToExist(timeout: 10)
    guard let e = found.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("nothing called \(label)", line: line) }
    e.tap()
  }

  /// Something on screen whose label starts with `name`: a card, a row, a face. Any of them, not the first in the tree: on the
  /// map that can be a photo of the sheet under the keyboard, while the row of the list is in sight.
  private func shows(_ name: String, timeout: Double = 3) -> Bool {
    let end = Date().addingTimeInterval(timeout)
    while !isInSight(name) {
      if Date() >= end { return false }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    screenStill()
    return isInSight(name)
  }

  private func isInSight(_ name: String) -> Bool {
    app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name)).allElementsBoundByIndex
      .contains { $0.exists && $0.isHittable }
  }

  /// Taps the card or row whose label starts with `name`.
  private func open(_ name: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", name))
    _ = found.firstMatch.waitToExist(timeout: 10)
    guard let e = found.allElementsBoundByIndex.first(where: { $0.isHittable }) else { return XCTFail("nothing called \(name)", line: line) }
    e.tap()
  }

  private func gone(_ name: String) -> Bool {
    let end = Date().addingTimeInterval(5)
    while isInSight(name) {
      if Date() >= end { return false }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    screenStill()
    return !isInSight(name)
  }

  /// Search opens the list's own search: the field at the bottom, the keyboard up at once, the tab bar gone.
  private func openSearch(_ placeholder: String, line: UInt = #line) {
    XCTAssertTrue(app.tapSearchInBar(), "nothing called Search", line: line)
    XCTAssertTrue(field.waitToExist(timeout: 10), "the field came", line: line)
    XCTAssertEqual(field.placeholderValue, placeholder, line: line)
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "the keyboard opened at once", line: line)
    XCTAssertFalse(app.tabBars.firstMatch.isHittable, "the tab bar gave way", line: line)
  }

  private func close(line: UInt = #line) {
    id("search-close").tapWhenStill()
    XCTAssertTrue(field.waitToGo(timeout: 5), "the field went", line: line)
  }

  // MARK: Each list filters, and ✕ gives it back

  /// The end-to-end path across the real seams: the bench's albums (the list's own data source and model) → the field's text →
  /// the fuzzy matcher → the drawn cards → an album opened → back to the list, still filtered → ✕, every album back.
  func testAlbumsFilterOpenBackAndClose() {
    launch([])
    tap("Albums")
    XCTAssertTrue(shows("Dolomites", timeout: 10))
    openSearch("Search albums")
    field.typeText("sumer")
    XCTAssertTrue(shows("Summer in Portugal"), "one typo finds it")
    XCTAssertTrue(gone("Dolomites"), "what does not match goes")
    open("Summer in Portugal")
    XCTAssertTrue(id("album-header").waitToExist(timeout: 10), "the album opened as usual")
    XCTAssertFalse(field.exists, "no list search over the album")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(field.waitToExist(timeout: 5), "back on the list, its search is there")
    XCTAssertEqual(field.value as? String, "sumer")
    XCTAssertTrue(shows("Summer in Portugal") && gone("Dolomites"), "still filtered")
    close()
    XCTAssertTrue(shows("Dolomites") && shows("Summer in Portugal"), "every album back")
    XCTAssertTrue(app.tabBars.firstMatch.waitToExist(timeout: 5), "the tab bar back")
  }

  /// "@" typed offers the owners, with no row of it over the keyboard; Anna's token keeps her albums (Family is hers); taking the token out brings the rest back.
  func testAlbumsOwnerToken() {
    launch([])
    tap("Albums")
    openSearch("Search albums")
    let row = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'search-prefix-'")).firstMatch
    XCTAssertFalse(row.exists, "no @ People over the keyboard")
    field.typeText("@an")
    let anna = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-list-person-'")).firstMatch
    XCTAssertTrue(anna.waitToExist(timeout: 5), "Anna offered")
    anna.tapWhenStill()
    XCTAssertTrue(shows("Family") && gone("Dolomites"), "her albums only")
    field.typeText(XCUIKeyboardKey.delete.rawValue)
    XCTAssertTrue(shows("Dolomites"), "Backspace takes the token out")
  }

  /// Nothing matches: the list's own empty state, whose button clears the search and leaves it open.
  func testAlbumsNothingMatches() {
    launch([])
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
    XCTAssertTrue(id("space-filter").waitToExist(timeout: 5), "the filter row while searching")
    field.typeText("clmbing")
    XCTAssertTrue(shows("Climbing club") && gone("Family"))
    tap("My spaces")
    XCTAssertTrue(gone("Climbing club"), "only viewed: not mine")
    tap("All")
    field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 7) + "@")
    let member = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'typing-list-person-'")).firstMatch
    XCTAssertTrue(member.waitToExist(timeout: 5), "members offered")
    member.tapWhenStill()
    settleScreen(1)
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
    XCTAssertTrue(mia.waitToExist(timeout: 5), "Mia offered")
    mia.tapWhenStill()
    let nothing = id("empty-noMatch")
    XCTAssertTrue(nothing.waitToExist(timeout: 5), "nothing matches")
    let quoted = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS '\"\"' OR label CONTAINS '“”'")).firstMatch
    XCTAssertFalse(quoted.exists, "no empty quotes")
    XCTAssertTrue(shows("No matches"), "said without text")
    tap("Clear")
    XCTAssertTrue(shows("Climbing club") && field.exists, "cleared, still searching")
  }

  /// People: a name without its accent, then a pet's; the filter row All · People · Pets always, searching or not.
  func testPeopleFilter() {
    launch(["-bar", "photos,people,library,search", "-peopleList", "YES"])
    tap("People")
    XCTAssertTrue(shows("Élodie", timeout: 10))
    XCTAssertTrue(id("people-filter").waitToExist(timeout: 5), "the filter row before searching")
    openSearch("Search people")
    XCTAssertTrue(id("people-filter").waitToExist(timeout: 5), "the filter row while searching")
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
    XCTAssertTrue(app.navigationBars["Porto"].waitToExist(timeout: 10), "the city opened")
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(field.waitToExist(timeout: 5) && shows("Lisbon") && gone("Paris"), "back: still filtered")
    close()
    XCTAssertTrue(shows("Paris"))
  }

  // MARK: Pages that are no list of the bar

  /// The map searches itself, drawn as its list of places in sight: a country far away brings its city into
  /// sight; what is no place offers the whole Library; ✕ gives back the places seen before, still on the map. It starts beside
  /// the date line, where a map that comes back by its bounds shows the whole earth.
  func testMapNarrowsAndStays() {
    launch(["-bar", "photos,places,library,search", "-placesList", "YES", "-mapList", "1"])
    tap("Places")
    XCTAssertTrue(shows("Lisbon", timeout: 10))
    tap("Map")
    XCTAssertTrue(app.navigationBars["Map"].waitToExist(timeout: 10), "the map opened")
    settleScreen(2)
    XCTAssertTrue(shows("Suva", timeout: 10) && gone("Lisbon"), "the map starts in Fiji")
    openSearch("Search places")
    field.typeText("portugal")
    XCTAssertTrue(shows("Lisbon", timeout: 10) && gone("Suva"), "the map goes to the country")
    XCTAssertTrue(app.navigationBars["Map"].exists, "still on the map")
    XCTAssertFalse(id("map-search-everywhere").exists)
    field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 8) + "zzzz")
    XCTAssertTrue(id("map-search-everywhere").waitToExist(timeout: 5), "no place: the Library is offered")
    close()
    XCTAssertTrue(shows("Suva", timeout: 10) && gone("Lisbon"), "back where it was")
    XCTAssertTrue(app.navigationBars["Map"].exists)
  }

  /// A space's albums search themselves with the same field; ✕ gives them back.
  func testSpaceAlbumsFilter() {
    launch([])
    tap("Spaces")
    // Further down the list than the first screen.
    let family = app.descendants(matching: .any).matching(NSPredicate(format: "identifier == 'space' AND label BEGINSWITH 'Family'")).firstMatch
    XCTAssertTrue(family.waitToExist(timeout: 10), "no space to open")
    for _ in 0..<4 where !family.isHittable { app.swipeUp() }
    settleScreen(1)
    family.tap()
    let all = app.buttons["all-albums"].firstMatch
    XCTAssertTrue(all.waitToExist(timeout: 15))
    all.tapWhenStill()
    let albums = app.descendants(matching: .any).matching(identifier: "space-album")
    XCTAssertTrue(albums.firstMatch.waitToExist(timeout: 10))
    let before = albums.count
    openSearch("Search albums")
    field.typeText("hike")
    settleScreen(1)
    XCTAssertTrue(shows("Hikes") && albums.count < before, "only the album named")
    close()
    settleScreen(1)
    XCTAssertEqual(albums.count, before, "every album back")
  }

  // MARK: ✕ gives the list back where it stood

  /// The albums of a long list, scrolled down: after a search and ✕ the same albums are at the top.
  func testClosingRestoresWhereTheListStood() {
    launch(["-albumsState", "many"])
    tap("Albums")
    XCTAssertTrue(id("album").waitToExist(timeout: 10))
    app.swipeUp()
    app.swipeUp()
    settleScreen(1)
    let before = topAlbums()
    XCTAssertFalse(before.isEmpty)
    XCTAssertFalse(before.contains { $0.hasPrefix("Dolomites") }, "scrolled away from the top")
    openSearch("Search albums")
    field.typeText("album 12")
    settleScreen(1)
    close()
    settleScreen(1)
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
