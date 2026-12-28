import XCTest

/// Typing in the field, in the bench's shell over the bundled library with its stand-in server:
/// the keyboard up as search opens, the panel on the quick bar until something is typed and then in its place, the prefixes typed by hand, a filter added from the panel as a token and
/// taken away by Backspace, Return applying the one exact name or else photos that look like the text, the recent searches,
/// and the top hit.
final class TypingTests: XCTestCase {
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
  private var panel: XCUIElement { id("search-typing") }

  private func openSearch(line: UInt = #line) {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Search'"))
    XCTAssertTrue(all.firstMatch.waitToExist(timeout: 10), line: line)
    guard let search = all.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("no Search", line: line) }
    search.tap()
    XCTAssertTrue(field.waitToExist(timeout: 10), "the field came", line: line)
    settle(line: line)
  }

  /// The count once the answer for what is set is in.
  @discardableResult private func settle(line: UInt = #line) -> String {
    waitUntil(NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), count, timeout: 15)
    return count.label
  }

  @discardableResult private func changes(from before: String, line: UInt = #line) -> String {
    waitUntil(NSPredicate(format: "label != %@ AND NOT (label BEGINSWITH 'Searching')", before), count, timeout: 15)
    return count.label
  }

  /// The keyboard up: search opened with it, and a tap on the field brings it back.
  private func startTyping(line: UInt = #line) {
    if !app.keyboards.firstMatch.waitToExist(timeout: 2) { field.tap() }
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "the keyboard is up", line: line)
  }

  /// Given Search tapped, then the keyboard is up with the quick bar above the field and ✕ beside it; something typed takes the
  /// bar's place and the round button hides the keyboard; the text deleted, the bar is back; ✕ leaves search in one tap.
  func testSearchOpensWithTheKeyboardAndTheQuickBarUntilSomethingIsTyped() {
    launch()
    openSearch()
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "the keyboard opens with the search")
    let bar = id("search-quick-bar")
    XCTAssertTrue(bar.waitToExist(timeout: 10), "the quick bar with the keyboard up")
    settleScreen(1)
    XCTAssertTrue(bar.frame.maxY <= field.frame.minY && field.frame.maxY <= app.keyboards.firstMatch.frame.minY, "bar, field, keyboard, from the top")
    XCTAssertFalse(labelled("identifier BEGINSWITH 'search-prefix-'").exists, "no row of prefixes over the keyboard")
    XCTAssertTrue(id("search-close").exists && !id("search-hide-keyboard").exists, "nothing asked: ✕")
    field.typeText("k")
    XCTAssertTrue(bar.waitToGo(timeout: 5), "the suggestions stand where the bar was")
    XCTAssertTrue(id("search-hide-keyboard").exists && !id("search-close").exists, "something typed: hide the keyboard")
    field.typeText(XCUIKeyboardKey.delete.rawValue)
    XCTAssertTrue(bar.waitToExist(timeout: 5), "the bar is back")
    id("search-close").tap()
    XCTAssertTrue(field.waitToGo(timeout: 5), "one tap leaves search")
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "and the keyboard goes with it")
  }

  /// Given the keyboard up, when a finger scrolls the photos behind it, then the keyboard goes and the search stays, its filter and
  /// what is typed too, in All and in Months; a tap on the field goes on from there.
  func testScrollingThePhotosPutsTheKeyboardAwayAndKeepsWhatIsAsked() {
    launch(["-searchQuick", "people,favorites,when"])
    openSearch()
    startTyping()
    let all = count.label
    id("quick-favorites").tap()
    changes(from: all)
    XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard stays for a toggle")
    // On the photos, between the count and the panel that stands above the field.
    func dragThePhotos() {
      let top = count.frame.maxY + 24
      let bottom = panel.exists ? panel.frame.minY : id("search-quick-bar").frame.minY
      XCTAssertGreaterThan(bottom, top + 40, "photos show above what stands on the keyboard")
      let from = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.midX, dy: bottom - 12))
      from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: top - bottom + 12)))
    }
    dragThePhotos()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "a finger on the photos puts the keyboard away")
    XCTAssertTrue(field.exists && id("quick-favorites").isSelected, "the search and its filter stay")

    count.tap()
    let months = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Months'"))
    XCTAssertTrue(months.firstMatch.waitToExist(timeout: 5), "the count's menu")
    months.allElementsBoundByIndex.last { $0.isHittable }?.tap()
    settleScreen(1)
    startTyping()
    field.typeText("anna")
    XCTAssertTrue(panel.waitToExist(timeout: 5), "suggestions")
    settleScreen(1)
    dragThePhotos()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "in Months too")
    XCTAssertTrue((field.value as? String ?? "").contains("anna"), "what is typed stays: \(String(describing: field.value))")
    startTyping()
    XCTAssertTrue(panel.waitToExist(timeout: 5), "and its suggestions come back")
  }

  /// Given the keyboard up and something typed, when a photo is opened and pulled down, then the search is there with what is typed, and
  /// the keyboard is not; a tap on the field goes on from there.
  func testAPhotoOpenedLeavesTheKeyboardAway() {
    launch()
    openSearch()
    startTyping()
    field.typeText("kyo")
    settleScreen(1)
    app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: app.frame.width * 0.1, dy: count.frame.maxY + 40)).tap()
    let middle = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
    XCTAssertTrue(field.waitToGo(timeout: 10), "the photo covers the page")
    settleScreen(1)
    middle.press(forDuration: 0.02, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
    XCTAssertTrue(field.waitToExist(timeout: 10), "back at the search")
    settleScreen(2)
    XCTAssertFalse(app.keyboards.firstMatch.exists, "the keyboard stays away")
    XCTAssertTrue((field.value as? String ?? "").contains("kyo"), "what is typed stays: \(String(describing: field.value))")
    startTyping()
  }

  /// Given the keyboard up, when a quick filter that opens a picker is tapped, then the keyboard goes and the picker comes; a toggle
  /// flips and the keyboard stays, and the round button then hides it and keeps the search.
  func testQuickFiltersFromAboveTheKeyboard() {
    launch(["-searchQuick", "people,favorites,when"])
    openSearch()
    startTyping()
    let favorites = id("quick-favorites")
    XCTAssertTrue(favorites.waitToExist(timeout: 10))
    favorites.tap()
    waitUntil(NSPredicate(format: "isSelected == true"), favorites, timeout: 10)
    XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard stays for a toggle")
    id("search-hide-keyboard").tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "the keyboard went")
    XCTAssertTrue(field.exists && favorites.isSelected, "the search and its filter stay")
    startTyping()
    id("quick-people").tap()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "the keyboard gives way to the picker")
    XCTAssertTrue(id("picker-people").waitToExist(timeout: 5), "the picker")
  }

  /// Given the keyboard up, when a picker or the Filters page is opened from above it and closed, by its button or by a pull down, with
  /// a filter picked or not, then the keyboard is up again and typing goes on; hidden before, it stays hidden.
  func testTheKeyboardComesBackAfterAFilter() {
    launch(["-searchQuick", "people,favorites,when"])
    openSearch()
    startTyping()
    let keyboard = app.keyboards.firstMatch
    let all = count.label
    for (widget, pulls) in [("when", true), ("people", false)] {
      id("quick-\(widget)").tap()
      let picker = id("picker-\(widget)")
      XCTAssertTrue(picker.waitToExist(timeout: 5), "\(widget)'s picker")
      XCTAssertTrue(keyboard.waitToGo(timeout: 5), "the keyboard gives way to it")
      settleScreen(1)
      if pulls {
        pullDown()
      } else {
        id("person-Anna").tap()
        changes(from: all)
        guard let done = app.buttons.matching(NSPredicate(format: "label == 'Done'")).allElementsBoundByIndex.last(where: { $0.isHittable })
        else { return XCTFail("no ✓") }
        done.tap()
      }
      XCTAssertTrue(picker.waitToGo(timeout: 5), "closed")
      XCTAssertTrue(keyboard.waitToExist(timeout: 5), "the keyboard is back after \(widget)")
      settleScreen(1)
      XCTAssertLessThanOrEqual(field.frame.maxY, keyboard.frame.minY, "the field stands on it")
    }
    id("search-filters").tap()
    XCTAssertTrue(id("filters-page").waitToExist(timeout: 10), "the Filters page")
    id("filters-show").tap()
    XCTAssertTrue(id("filters-page").waitToGo(timeout: 10), "closed")
    XCTAssertTrue(keyboard.waitToExist(timeout: 5), "back after the Filters page")
    app.typeText("kyo")
    XCTAssertTrue(id("typing-smart").waitToExist(timeout: 5), "typing goes on")

    id("search-hide-keyboard").tap()
    XCTAssertTrue(keyboard.waitToGo(timeout: 5))
    id("quick-when").tap()
    XCTAssertTrue(id("picker-when").waitToExist(timeout: 5))
    settleScreen(1)
    pullDown()
    XCTAssertTrue(id("picker-when").waitToGo(timeout: 5))
    XCTAssertFalse(keyboard.waitToExist(timeout: 2), "hidden before, hidden after")
  }

  /// Pulls a half-height sheet away, by the top of it.
  private func pullDown() {
    let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.49))
    from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.99)))
  }

  /// Given typing, when @ is typed, then only people are listed; tapping one adds them as a token, empties the text
  /// and narrows the results; Backspace in the empty text takes the token away again.
  func testAtListsPeopleAndBackspaceTakesTheTokenAway() {
    launch()
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("@")
    XCTAssertTrue(panel.waitToExist(timeout: 5), "the panel")
    XCTAssertTrue(labelled("label == 'People'").exists, "the People section")
    let anna = labelled("identifier BEGINSWITH 'typing-people:' AND label BEGINSWITH 'Anna'")
    XCTAssertTrue(anna.waitToExist(timeout: 5), "Anna is listed")
    XCTAssertFalse(labelled("identifier BEGINSWITH 'typing-tags:'").exists, "no tags under @")
    XCTAssertFalse(labelled("identifier == 'typing-smart'").exists, "@ never runs smart search")
    anna.tap()
    let withAnna = changes(from: all)
    XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard stays for more")
    XCTAssertFalse(labelled("identifier BEGINSWITH 'typing-people:'").exists, "the text emptied: no prefix list")
    field.typeText(XCUIKeyboardKey.delete.rawValue)
    XCTAssertEqual(changes(from: withAnna), all, "Backspace took Anna away")
  }

  /// Given "kyoto", the one exact name, then Return applies the place, and Photos that look like stays listed; given "dogs",
  /// Return runs photos that look like it.
  func testReturnAppliesTheExactNameElseLooksLike() {
    launch()
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("kyoto")
    let kyoto = labelled("identifier BEGINSWITH 'typing-places:' AND label BEGINSWITH 'Kyoto'")
    XCTAssertTrue(kyoto.waitToExist(timeout: 5), "Kyoto among the filters")
    XCTAssertTrue(id("typing-smart").exists, "Photos that look like stays listed")
    field.typeText("\n")
    let inKyoto = changes(from: all)
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5), "Return shows the results")
    XCTAssertTrue(id("quick-places").isSelected, "the place is on")
    startTyping()
    field.typeText("dogs\n")
    let dogs = changes(from: inKyoto)
    XCTAssertTrue(dogs.contains("photos") || dogs.contains("match"), dogs)
    XCTAssertTrue(id("quick-places").waitToExist(timeout: 5) && id("quick-places").isSelected, "the place stayed")
  }

  /// Given a search that ended, when typing opens before anything is typed, then it is a recent; tapping it brings it back;
  /// Clear takes the section away.
  func testARecentComesBackAndClears() {
    launch()
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("dogs\n")
    let dogs = changes(from: all)
    id("search-close").tap()
    XCTAssertTrue(field.waitToGo(timeout: 5))
    openSearch()
    XCTAssertEqual(count.label, all)
    startTyping()
    let recent = labelled("identifier BEGINSWITH 'typing-recent-' AND label CONTAINS 'dogs'")
    XCTAssertTrue(recent.waitToExist(timeout: 5), "the search is a recent")
    XCTAssertTrue(labelled("label == 'Recent'").exists)
    recent.tap()
    XCTAssertEqual(changes(from: all), dogs, "the recent ran again")
    startTyping()
    id("search-recent-clear").tap()
    XCTAssertTrue(recent.waitToGo(timeout: 5), "cleared")
  }

  /// Given three letters of an album's name, then it is the top hit with Search in it, which moves the search into the album
  ///: its page opens with the search, its own count and the keyboard down; there the card says you're searching here.
  func testTheTopHit() {
    launch()
    openSearch()
    startTyping()
    field.typeText("dolo")
    XCTAssertTrue(labelled("label == 'Top hit'").waitToExist(timeout: 10), "the top hit")
    let card = id("search-top-hit")
    XCTAssertTrue(card.waitToExist(timeout: 5))
    card.tap()
    XCTAssertTrue(id("album-header").waitToExist(timeout: 10), "the album opened")
    XCTAssertTrue(field.exists && app.keyboards.firstMatch.waitToGo(timeout: 5), "the search moved there, keyboard down")
    settle()
    startTyping()
    field.typeText("dolo")
    XCTAssertTrue(id("search-top-hit-here").waitToExist(timeout: 5), "You're searching here")
    id("search-hide-keyboard").tap()
    id("search-close").tap()
    XCTAssertTrue(field.waitToGo(timeout: 5))
    // Opened, it is the first of "Recently opened".
    openSearch()
    startTyping()
    XCTAssertTrue(labelled("label == 'Recently opened'").waitToExist(timeout: 5))
    XCTAssertTrue(labelled("identifier BEGINSWITH 'typing-scope-' AND label BEGINSWITH 'Dolomites'").exists)
  }

  /// Given a server with smart search off, when "kyo" is typed, then Photos that look like is greyed and says why, and Return
  /// runs nothing: the count stays and the keyboard stays up.
  func testSmartSearchOffIsGreyedAndReturnDoesNotRunIt() {
    launch(["-noSmartSearch", "YES"])
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("kyo")
    let smart = id("typing-smart")
    XCTAssertTrue(smart.waitToExist(timeout: 5), "still listed")
    XCTAssertFalse(smart.isEnabled, "greyed")
    XCTAssertTrue(smart.label.contains("Smart search is unavailable"), smart.label)
    field.typeText("\n")
    sleep(2)
    XCTAssertEqual(count.label, all, "nothing ran")
    XCTAssertTrue(app.keyboards.firstMatch.exists, "the keyboard stays")
  }

  /// Given "kyo" typed and not run, when the keyboard is hidden, then the text goes with it: the field and the results agree.
  /// Typing again starts from an empty field.
  func testHidingTheKeyboardTakesTheTypedText() {
    launch()
    openSearch()
    let all = count.label
    startTyping()
    field.typeText("kyo")
    XCTAssertTrue(id("typing-smart").waitToExist(timeout: 5))
    id("search-hide-keyboard").tap()
    XCTAssertTrue(id("search-quick-bar").waitToExist(timeout: 5), "the bar is back")
    XCTAssertFalse((field.value as? String ?? "").contains("kyo"), "the text went: \(field.value ?? "")")
    XCTAssertEqual(count.label, all, "nothing ran")
    startTyping()
    XCTAssertFalse(id("typing-smart").exists, "nothing typed")
  }

  /// Given the largest text, so that the panel cannot show all its rows, when text is typed that lists a top hit, filters and
  /// Photos that look like, then the row Return runs is in view, inside the panel.
  func testTheRowReturnRunsIsInView() {
    launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
    openSearch()
    startTyping()
    for text in ["kyo", "dolo", "sum"] {
      field.typeText(text)
      let smart = id("typing-smart")
      XCTAssertTrue(smart.waitToExist(timeout: 5), text)
      settleScreen(1)
      let shown = panel.frame
      XCTAssertTrue(smart.isHittable && shown.contains(CGPoint(x: smart.frame.midX, y: smart.frame.maxY - 2)), "\(text): \(smart.frame) in \(shown)")
      for _ in text { field.typeText(XCUIKeyboardKey.delete.rawValue) }
    }
  }
}
