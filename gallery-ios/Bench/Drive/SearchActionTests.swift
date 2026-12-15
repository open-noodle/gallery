import XCTest

/// Acting from the search field and search from elsewhere, in the bench's shell over
/// the bundled library: photos selected in the Library flow into search through the selection bar's search button, its actions
/// first; adding them to an album found by typing, by "+ N" on its row, or to a new album named by the text; what a viewer may
/// not do is absent; with nothing selected the actions work on the results; and a photo's Similar photos, a tag chip and a
/// person's Search each open the Library's search with what they name.
final class SearchActionTests: XCTestCase {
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

  private func at(_ x: Double, _ y: Double) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)) }

  private var field: XCUIElement { id("search-field") }
  private var toast: XCUIElement { id("toast") }

  /// Two photos of the Library selected: a hold, then a tap.
  private func selectTwo(line: UInt = #line) {
    XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).firstMatch.waitToExist(timeout: 15))
    settleScreen(2)
    at(0.15, 0.35).press(forDuration: 0.8)
    at(0.5, 0.35).tap()
    XCTAssertTrue(labelled("label == '2 selected'").waitToExist(timeout: 5), "two selected", line: line)
  }

  /// The selection bar's search button: the panel with the selection's actions first, the keyboard up.
  private func searchWithSelection(line: UInt = #line) {
    XCTAssertTrue(app.tapButton("selection-search"), "the bar's search button", line: line)
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened", line: line)
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "typing opened", line: line)
  }

  private func openSearch(line: UInt = #line) {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'"))
    XCTAssertTrue(all.firstMatch.waitToExist(timeout: 15), line: line)
    all.allElementsBoundByIndex.last { $0.isHittable }?.tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), line: line)
    waitUntil(NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), id("search-count"), timeout: 15)
  }

  /// Given two photos selected in the Library, when the bar's search button is tapped, then the panel lists "2 selected" with
  /// Add to album…, Create album, Add to space…, Share and More actions, and the field reads "Search or act on 2"; Add to
  /// album… → "dolo" → Dolomites puts them there: the toast says so, the selection clears, and the search stays.
  func testSelectInTheLibraryTapSearchAddToAnAlbum() {
    launch()
    selectTwo()
    searchWithSelection()
    XCTAssertTrue(labelled("label == '2 selected'").exists)
    for action in ["addToAlbum", "createAlbum", "addToSpace", "selection:share"] {
      XCTAssertTrue(id("typing-action-\(action)").exists, "\(action) first")
    }
    XCTAssertTrue(id("typing-more").exists, "More actions")
    XCTAssertEqual(field.placeholderValue, "Search or act on 2")
    id("typing-action-addToAlbum").tap()
    XCTAssertTrue(labelled("label CONTAINS 'Add 2 photos to'").waitToExist(timeout: 5), "the album picker")
    XCTAssertTrue(id("typing-newAlbum").exists, "New album…")
    field.typeText("dolo")
    let dolomites = labelled("identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH 'Dolomites'")
    XCTAssertTrue(dolomites.waitToExist(timeout: 5))
    dolomites.tap()
    XCTAssertTrue(toast.waitToExist(timeout: 10), "the toast")
    XCTAssertEqual(toast.label, "Added to Dolomites")
    XCTAssertTrue(labelled("label == '2 selected'").waitToGo(timeout: 5), "the selection cleared")
    XCTAssertTrue(field.exists && id("search-close").waitToExist(timeout: 5), "the search stays, the keyboard went")
  }

  /// Given two photos selected and two letters of an album's name typed, then its row has "+ 2", which adds them without a
  /// picker; from three letters it is the top hit, whose "Add 2" does the same.
  func testPlusNAndAddNAddTheSelection() {
    launch()
    selectTwo()
    searchWithSelection()
    field.typeText("do")
    let plus = labelled("identifier BEGINSWITH 'typing-add-scope-album' AND label == 'Add 2'")
    XCTAssertTrue(plus.waitToExist(timeout: 5), "+ 2 on an album's row")
    plus.tap()
    XCTAssertTrue(toast.waitToExist(timeout: 10))
    XCTAssertTrue(toast.label.hasPrefix("Added to "), toast.label)
    XCTAssertTrue(labelled("label == '2 selected'").waitToGo(timeout: 5), "the selection cleared")
    // A tap returns once the app has come to rest. With the selection's and the search's tab bar visibility said in two places
    // the app never did here, and each touch waited out XCTest's whole minute (twice a test, in one run of two).
    let closing = Date()
    id("search-close").tap()
    XCTAssertLessThan(Date().timeIntervalSince(closing), 15, "the app comes to rest once the search closes")
    XCTAssertTrue(field.waitToGo(timeout: 5))
    selectTwo()
    searchWithSelection()
    field.typeText("dolo")
    let add = id("search-top-hit-add")
    XCTAssertTrue(add.waitToExist(timeout: 5), "Add 2 on the top hit")
    XCTAssertEqual(add.label, "Add 2")
    add.tap()
    // The same two photos: Dolomites may have them from the row's "+ 2" already.
    waitUntil(NSPredicate(format: "label IN {'Added to Dolomites', 'Already in Dolomites'}"), toast, timeout: 10)
  }

  /// Given Create album and a name typed, then Create makes the album with the photos, said by the toast, and `/` finds it.
  func testCreateAnAlbumNamedByTheText() {
    launch()
    selectTwo()
    searchWithSelection()
    id("typing-action-createAlbum").tap()
    XCTAssertTrue(id("search-create-album").waitToExist(timeout: 5), "the new album's name")
    XCTAssertFalse(id("search-create-album").isEnabled, "nothing typed creates nothing")
    field.typeText("Road trip")
    XCTAssertEqual(id("search-new-album-name").label, "Road trip")
    id("search-create-album").tap()
    XCTAssertTrue(toast.waitToExist(timeout: 10))
    XCTAssertEqual(toast.label, "Created “Road trip” with 2 photos")
    field.tap()
    field.typeText("/road")
    XCTAssertTrue(labelled("identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH 'Road trip'").waitToExist(timeout: 5))
  }

  /// Given a viewer of every space, then Add to space… is not offered and no space row has "+ N"; the albums still do.
  func testAViewerOfASpaceIsOfferedNoAddToIt() {
    launch(["-spaceRole", "viewer"])
    selectTwo()
    searchWithSelection()
    XCTAssertTrue(id("typing-action-addToAlbum").exists)
    XCTAssertFalse(id("typing-action-addToSpace").exists, "no Add to space… for a viewer")
    field.typeText("family")
    XCTAssertTrue(labelled("identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH 'Family'").waitToExist(timeout: 5))
    XCTAssertFalse(labelled("identifier BEGINSWITH 'typing-add-scope-space'").exists, "no + N on a viewer's space")
    XCTAssertFalse(id("search-top-hit-add").exists, "no Add N on the space's top hit")
  }

  /// Given nothing selected, then `>` lists the results actions and Go to; Select all selects every result and the panel then
  /// offers the selection's actions.
  func testWithNothingSelectedTheActionsWorkOnTheResults() {
    launch()
    openSearch()
    field.tap()
    field.typeText(">")
    let all = labelled("identifier == 'typing-action-selectAll' AND label BEGINSWITH 'Select all'")
    XCTAssertTrue(all.waitToExist(timeout: 5))
    XCTAssertTrue(id("typing-action-addAllToAlbum").exists && labelled("label == 'Go to'").exists)
    XCTAssertFalse(id("typing-action-selection:share").exists, "no selection, none of its actions")
    all.tap()
    XCTAssertTrue(labelled("label ENDSWITH ' selected' AND identifier == ''").waitToExist(timeout: 5) || labelled("label ENDSWITH ' selected'").exists)
    XCTAssertTrue(id("typing-action-addToAlbum").waitToExist(timeout: 5), "the selection's actions")
  }

  /// Given a photo open in the viewer, when Similar photos is chosen from its menu, then the Library is searched for photos like
  /// it: the field holds "Similar to this photo", and the results come.
  func testSimilarPhotosFromTheViewer() {
    launch()
    XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).firstMatch.waitToExist(timeout: 15))
    settleScreen(2)
    at(0.5, 0.2).tap()
    XCTAssertTrue(app.buttons["More"].waitToExist(timeout: 10), "the viewer")
    app.buttons["More"].tap()
    let similar = labelled("label == 'View similar photos'")
    XCTAssertTrue(similar.waitToExist(timeout: 5))
    similar.tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened")
    waitUntil(NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), id("search-count"), timeout: 15)
    XCTAssertEqual(field.value as? String, "Photos, Similar to this photo", "two tokens, Photos only and the photo, in words; nothing typed")
    XCTAssertTrue(app.buttons["More"].waitToGo(timeout: 5), "the viewer closed")
  }

  /// Given a similar-photos search with a filter, when the ✕ inside the field is tapped, then the text, the filter and the photo
  /// all go at once (issue 1420), and both tokens were on the field's one line before.
  func testTheFieldsClearButtonStartsTheSearchOver() {
    launch()
    XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).firstMatch.waitToExist(timeout: 15))
    settleScreen(2)
    at(0.5, 0.2).tap()
    XCTAssertTrue(app.buttons["More"].waitToExist(timeout: 10), "the viewer")
    app.buttons["More"].tap()
    labelled("label == 'View similar photos'").tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened")
    waitUntil(NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), id("search-count"), timeout: 15)
    XCTAssertEqual(field.value as? String, "Photos, Similar to this photo")
    let clear = field.buttons["Clear text"]
    XCTAssertTrue(clear.waitToExist(timeout: 5), "the ✕ shows with filters and nothing typed")
    clear.tap()
    waitUntil(NSPredicate(format: "value == nil OR value == '' OR value == placeholderValue"), field, timeout: 5)
    XCTAssertFalse((field.value as? String ?? "").contains("Similar"), "the photo's token went")
    XCTAssertFalse((field.value as? String ?? "").contains("Photos,"), "the filter went")
    XCTAssertTrue(id("search-close").exists, "search stays open")
  }

  /// Given a photo's details, when a tag chip is tapped, then the viewer closes and the Library is searched with that tag.
  func testATagChipSearchesTheLibrary() {
    launch(["-searchQuick", "people,when,tags"])
    XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'")).firstMatch.waitToExist(timeout: 15))
    settleScreen(2)
    at(0.3, 0.2).tap()
    XCTAssertTrue(app.buttons["Details"].waitToExist(timeout: 10))
    app.buttons["Details"].firstMatch.tap()
    settleScreen(1)
    at(0.5, 0.8).press(forDuration: 0.05, thenDragTo: at(0.5, 0.55))
    let chip = app.buttons.matching(NSPredicate(format: "label == 'Family'")).firstMatch
    XCTAssertTrue(chip.waitToExist(timeout: 10), "the tag chip")
    chip.tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened")
    XCTAssertTrue(id("quick-tags").waitToExist(timeout: 10), "the Library's quick bar")
    XCTAssertEqual(id("quick-tags").value as? String, "#Family", "the tag is the filter")
  }

  /// Given a person's page, when its Search is tapped, then the Library is searched with that person, in the Photos tab.
  func testAPersonsSearch() {
    launch(["-bar", "photos,people,library,search"])
    let people = app.tabBars.buttons["People"]
    XCTAssertTrue(people.waitToExist(timeout: 15))
    people.tap()
    let ann = app.buttons["Ann"]
    XCTAssertTrue(ann.waitToExist(timeout: 10), "People's list")
    ann.tap()
    let search = app.navigationBars.buttons["Search"]
    XCTAssertTrue(search.waitToExist(timeout: 10), "the person page's Search")
    search.tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), "search opened")
    XCTAssertTrue(id("quick-people").waitToExist(timeout: 10), "the Library's quick bar")
    XCTAssertEqual(id("quick-people").value as? String, "Ann", "Ann is the filter")
    XCTAssertTrue(id("search-count").exists, "on the Library's page")
  }
}
