import XCTest

/// Typing in the field (search spec 6.7, slice 21g), in the bench's shell over the bundled library with its stand-in server:
/// the panel instead of the quick bar while the keyboard is up, the prefix row, a filter added from the panel as a token and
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
    XCTAssertTrue(all.firstMatch.waitForExistence(timeout: 10), line: line)
    guard let search = all.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("no Search", line: line) }
    search.tap()
    XCTAssertTrue(field.waitForExistence(timeout: 10), "the field came", line: line)
    settle(line: line)
  }

  /// The count once the answer for what is set is in.
  @discardableResult private func settle(line: UInt = #line) -> String {
    expectation(for: NSPredicate(format: "exists == true AND NOT (label BEGINSWITH 'Searching')"), evaluatedWith: count)
    waitForExpectations(timeout: 15)
    return count.label
  }

  private func changes(from before: String, line: UInt = #line) -> String {
    expectation(for: NSPredicate(format: "label != %@ AND NOT (label BEGINSWITH 'Searching')", before), evaluatedWith: count)
    waitForExpectations(timeout: 15)
    return count.label
  }

  private func startTyping(line: UInt = #line) {
    field.tap()
    XCTAssertTrue(id("search-hide-keyboard").waitForExistence(timeout: 5), "the round button hides the keyboard", line: line)
    XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5), "the keyboard is up", line: line)
  }

  /// Given a search, when the field is tapped, then the keyboard opens and the quick bar gives way; the round button hides the
  /// keyboard, and the bar comes back.
  func testTheFieldOpensTypingAndHidingTheKeyboardBringsTheBarBack() {
    launch()
    openSearch()
    XCTAssertTrue(id("search-quick-bar").waitForExistence(timeout: 10), "the quick bar before typing")
    XCTAssertFalse(app.keyboards.firstMatch.exists, "the keyboard does not open by itself")
    startTyping()
    XCTAssertFalse(id("search-quick-bar").exists, "the panel stands where the bar was")
    XCTAssertTrue(id("search-prefix-@").exists && id("search-prefix-#").exists && id("search-prefix-/").exists && id("search-prefix->").exists)
    id("search-hide-keyboard").tap()
    XCTAssertTrue(id("search-quick-bar").waitForExistence(timeout: 5), "the bar is back")
    XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "the keyboard went")
    XCTAssertTrue(id("search-close").exists, "✕ is back")
  }

  /// Given the prefix row, when @ is tapped, then only people are listed; tapping one adds them as a token, empties the text
  /// and narrows the results; Backspace in the empty text takes the token away again.
  func testAtListsPeopleAndBackspaceTakesTheTokenAway() {
    launch()
    openSearch()
    let all = count.label
    startTyping()
    id("search-prefix-@").tap()
    XCTAssertTrue(panel.waitForExistence(timeout: 5), "the panel")
    XCTAssertTrue(labelled("label == 'People'").exists, "the People section")
    let anna = labelled("identifier BEGINSWITH 'typing-people:' AND label BEGINSWITH 'Anna'")
    XCTAssertTrue(anna.waitForExistence(timeout: 5), "Anna is listed")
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
    XCTAssertTrue(kyoto.waitForExistence(timeout: 5), "Kyoto among the filters")
    XCTAssertTrue(id("typing-smart").exists, "Photos that look like stays listed")
    field.typeText("\n")
    let inKyoto = changes(from: all)
    XCTAssertTrue(app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "Return shows the results")
    XCTAssertTrue(id("quick-places").isSelected, "the place is on")
    startTyping()
    field.typeText("dogs\n")
    let dogs = changes(from: inKyoto)
    XCTAssertTrue(dogs.contains("photos") || dogs.contains("match"), dogs)
    XCTAssertTrue(id("quick-places").waitForExistence(timeout: 5) && id("quick-places").isSelected, "the place stayed")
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
    XCTAssertTrue(field.waitForNonExistence(timeout: 5))
    openSearch()
    XCTAssertEqual(count.label, all)
    startTyping()
    let recent = labelled("identifier BEGINSWITH 'typing-recent-' AND label CONTAINS 'dogs'")
    XCTAssertTrue(recent.waitForExistence(timeout: 5), "the search is a recent")
    XCTAssertTrue(labelled("label == 'Recent'").exists)
    recent.tap()
    XCTAssertEqual(changes(from: all), dogs, "the recent ran again")
    startTyping()
    id("search-recent-clear").tap()
    XCTAssertTrue(recent.waitForNonExistence(timeout: 5), "cleared")
  }

  /// Given three letters of an album's name, then it is the top hit with Search in it, which moves the search into the album
  /// (21h): its page opens with the search, its own count and the keyboard down; there the card says you're searching here.
  func testTheTopHit() {
    launch(["-albums", "YES"])
    openSearch()
    startTyping()
    field.typeText("dolo")
    XCTAssertTrue(labelled("label == 'Top hit'").waitForExistence(timeout: 10), "the top hit")
    let card = id("search-top-hit")
    XCTAssertTrue(card.waitForExistence(timeout: 5))
    card.tap()
    XCTAssertTrue(id("album-header").waitForExistence(timeout: 10), "the album opened")
    XCTAssertTrue(field.exists && app.keyboards.firstMatch.waitForNonExistence(timeout: 5), "the search moved there, keyboard down")
    settle()
    startTyping()
    field.typeText("dolo")
    XCTAssertTrue(id("search-top-hit-here").waitForExistence(timeout: 5), "You're searching here")
    id("search-hide-keyboard").tap()
    id("search-close").tap()
    XCTAssertTrue(field.waitForNonExistence(timeout: 5))
    // Opened, it is the first of "Recently opened".
    openSearch()
    startTyping()
    XCTAssertTrue(labelled("label == 'Recently opened'").waitForExistence(timeout: 5))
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
    XCTAssertTrue(smart.waitForExistence(timeout: 5), "still listed")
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
    XCTAssertTrue(id("typing-smart").waitForExistence(timeout: 5))
    id("search-hide-keyboard").tap()
    XCTAssertTrue(id("search-quick-bar").waitForExistence(timeout: 5), "the bar is back")
    XCTAssertFalse((field.value as? String ?? "").contains("kyo"), "the text went: \(field.value ?? "")")
    XCTAssertEqual(count.label, all, "nothing ran")
    startTyping()
    XCTAssertFalse(id("typing-smart").exists, "nothing typed")
  }

  /// Given the largest text, so that the panel cannot show all its rows, when text is typed that lists a top hit, filters and
  /// Photos that look like, then the row Return runs is in view, inside the panel.
  func testTheRowReturnRunsIsInView() {
    launch(["-albums", "YES", "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
    openSearch()
    startTyping()
    for text in ["kyo", "dolo", "sum"] {
      field.typeText(text)
      let smart = id("typing-smart")
      XCTAssertTrue(smart.waitForExistence(timeout: 5), text)
      sleep(1)
      let shown = panel.frame
      XCTAssertTrue(smart.isHittable && shown.contains(CGPoint(x: smart.frame.midX, y: smart.frame.maxY - 2)), "\(text): \(smart.frame) in \(shown)")
      for _ in text { field.typeText(XCUIKeyboardKey.delete.rawValue) }
    }
  }
}
