import XCTest

/// What VoiceOver reads, one kind of problem per test (owner's review, 2026-12-06): a symbol's own name standing for a
/// control, a value read as "￼", an element reached twice, two elements under one identifier, a field named by its example.
final class AccessibilityTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func labelled(_ predicate: String, _ args: CVarArg...) -> XCUIElementQuery {
    app.descendants(matching: .any).matching(NSPredicate(format: predicate, argumentArray: args))
  }

  private func tapSearch() {
    let all = labelled("label == 'Search'")
    XCTAssertTrue(all.firstMatch.waitForExistence(timeout: 10))
    all.allElementsBoundByIndex.last { $0.isHittable }?.tap()
    XCTAssertTrue(id("search-field").waitForExistence(timeout: 10), "the field came")
  }

  /// Given a filter in the search field, then the field's value reads it as words, not as the object replacement character
  /// the system reads for a token.
  func testTheSearchFieldReadsItsFiltersAsWords() {
    launch(["-shell", "YES"])
    tapSearch()
    let field = id("search-field")
    field.tap()
    field.typeText("@ann")
    let anna = labelled("identifier BEGINSWITH 'typing-people:' AND label BEGINSWITH 'Anna'").firstMatch
    XCTAssertTrue(anna.waitForExistence(timeout: 5))
    anna.tap()
    id("search-hide-keyboard").tap()
    let value = field.value as? String ?? ""
    XCTAssertTrue(value.contains("Anna"), "the filter in words: \(value)")
    XCTAssertFalse(value.contains("\u{FFFC}"), "no object replacement character: \(value)")
  }

  /// Given a space with news, then its card is one stop, with the news in its words: the dot that marks it is not another.
  func testASpaceCardIsOneStop() {
    launch(["-shell", "YES"])
    labelled("label == 'Spaces'").allElementsBoundByIndex.last { $0.isHittable }?.tap()
    let cards = app.descendants(matching: .any).matching(identifier: "space")
    XCTAssertTrue(cards.firstMatch.waitForExistence(timeout: 10))
    sleep(1)
    XCTAssertEqual(app.descendants(matching: .any).matching(identifier: "new-dot").count, 0, "the dot is not a stop of its own")
    for card in cards.allElementsBoundByIndex where card.isHittable {
      // A stop is a button: the card's own, never a second one around or inside it with the same frame.
      let same = app.buttons.allElementsBoundByIndex
        .filter { $0.frame == card.frame }
      XCTAssertEqual(same.count, 1, "\(card.label): one stop, not \(same.map(\.label))")
    }
  }

  /// What symbols said of themselves in the review: a symbol stands for words said elsewhere, never for its own name.
  private static let symbolNames = [
    "Go Down", "Love", "Plus Rectangle On In A Rectangle", "Remove Map Pin", "Not Uploaded To Icloud", "Selected",
    "Text In A Viewfinder", "Up And Down Chevrons", "Stack Of Rectangles", "Tag With A Slash Through It", "Two People",
  ]

  private func noSymbolNames(_ page: String, line: UInt = #line) {
    let named = labelled("label IN %@", Self.symbolNames).allElementsBoundByIndex.map { "\($0.identifier) '\($0.label)'" }
    XCTAssertEqual(named, [], "\(page): symbols that say their own names", line: line)
  }

  /// Given the Library with its backup done, search with its count, the Filters page, the spaces and photos selected, then no
  /// symbol says its own name ("Love", "Go Down", "Favorite" for each star), and the account says the backup's state.
  func testNoSymbolSaysItsOwnName() {
    launch(["-shell", "YES", "-backedup", "YES"])
    let account = id("account")
    XCTAssertTrue(account.waitForExistence(timeout: 10))
    XCTAssertEqual(account.value as? String, "Everything is backed up", "the badge in words")
    noSymbolNames("Library")
    tapSearch()
    noSymbolNames("search")
    id("search-filters").tap()
    XCTAssertTrue(id("widget-people-open").waitForExistence(timeout: 10), "the Filters page")
    sleep(1)
    noSymbolNames("Filters")
    let stars = app.buttons.matching(identifier: "star").allElementsBoundByIndex.map(\.label)
    XCTAssertEqual(stars, ["1 star", "2 stars", "3 stars", "4 stars", "5 stars"], "each star by its number")
    // A widget's title is one button: wrapped in another, it was there three times.
    let header = id("widget-people-open").frame
    let peopleButtons = app.buttons.matching(NSPredicate(format: "label == 'People'")).allElementsBoundByIndex.filter { $0.frame == header }
    XCTAssertEqual(peopleButtons.count, 1, "the People widget's title is one stop")
  }

  /// Given photos selected, then the selection bar's symbols say their buttons' words.
  func testTheSelectionBarsSymbolsSayTheirButtons() {
    launch(["-shell", "YES"])
    let photo = labelled("label BEGINSWITH 'Photo, '").firstMatch
    XCTAssertTrue(photo.waitForExistence(timeout: 10))
    photo.press(forDuration: 0.8)
    XCTAssertTrue(id("selection-share").waitForExistence(timeout: 10), "selecting")
    noSymbolNames("selection")
  }

  /// Given the sign-in form, then the address field is named by its name, not only by its example; and on the next step the
  /// password field and its Show password button each have an identifier of their own.
  func testTheSignInFieldsAreNamedAndApart() {
    launch(["-connect", "YES"])
    let address = app.textFields["address"]
    XCTAssertTrue(address.waitForExistence(timeout: 10))
    XCTAssertEqual(address.label, "Server Endpoint URL")
    address.tap()
    address.typeText("127.0.0.1:26411\n")
    let password = id("password")
    XCTAssertTrue(password.waitForExistence(timeout: 10), "the next step")
    XCTAssertEqual(app.descendants(matching: .any).matching(identifier: "password").count, 1, "one element is the password")
    XCTAssertEqual(password.elementType, .secureTextField)
    XCTAssertTrue(app.buttons["password-show"].exists, "Show password has its own")
  }
}
