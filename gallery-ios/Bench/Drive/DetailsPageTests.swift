import XCTest

/// The page of a photo and its details under a real finger, which the tests inside the app cannot have: the list's own scrolling and
/// the spring that takes over from it.
final class DetailsPageTests: XCTestCase {
  private var app = XCUIApplication()

  override func setUp() {
    continueAfterFailure = false
    // A test that failed turned leaves the next one a turned device.
    XCUIDevice.shared.orientation = .portrait
  }

  override func tearDown() { XCUIDevice.shared.orientation = .portrait }

  /// The photo at 3 is on this device only, with little in its details; the one at 5 is on the server, with people and a description.
  private func open(_ photo: Int = 3, _ more: [String] = []) {
    app = XCUIApplication()
    app.launchArguments = ["-show", "\(photo)"] + more
    app.launchWhole()
    XCTAssertTrue(app.buttons["Share"].waitToExist(timeout: 60), "the viewer did not open")
  }

  /// By `y` points, at a speed, and either held at the end or let go in full speed.
  private func swipe(from: Double, by y: Double, speed: Double, hold: Double = 0, x: Double = 0) {
    let at = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: from))
    at.press(
      forDuration: 0.02, thenDragTo: at.withOffset(CGVector(dx: x, dy: y)), withVelocity: XCUIGestureVelocity(rawValue: speed),
      thenHoldForDuration: hold)
  }

  /// Where the details begin on the screen, by the first line in them.
  private var top: Double { Double(app.staticTexts["details-day"].firstMatch.frame.minY) }
  private var stop: Double { Double(app.windows.firstMatch.frame.height) / 3 }

  private func rests(at y: Double, _ what: String, line: UInt = #line) {
    app.staticTexts["details-day"].firstMatch.waitUntilStill()
    // The line is a little below where they begin.
    XCTAssertEqual(top, y + 45, accuracy: 30, what, line: line)
  }

  func testLetGoAnywhereItEndsAtItsStopOrThePicture() {
    open()
    swipe(from: 0.7, by: -120, speed: 300, hold: 0.4)
    XCTAssertTrue(app.buttons["Share"].waitToGo(timeout: 5))
    rests(at: stop, "slowly up")
    // Now the finger is the list's.
    swipe(from: 0.6, by: 90, speed: 300, hold: 0.4)
    rests(at: stop, "a little back and let go")
    swipe(from: 0.5, by: 150, speed: 2500)
    XCTAssertTrue(app.buttons["Share"].waitToExist(timeout: 5), "flicked back to the picture")
    swipe(from: 0.7, by: -200, speed: 2500)
    XCTAssertTrue(app.buttons["Share"].waitToGo(timeout: 5))
    rests(at: stop, "flicked up")
  }

  func testBackWhileTheListRunsOut() {
    open()
    swipe(from: 0.7, by: -200, speed: 2000)
    rests(at: stop, "open")
    swipe(from: 0.7, by: -250, speed: 3000)
    app.buttons["Back"].firstMatch.tap()
    XCTAssertTrue(app.buttons["Share"].waitToExist(timeout: 5), "back at the picture")
    app.buttons["Share"].waitUntilStill()
    XCTAssertFalse(app.staticTexts["details-day"].exists && app.staticTexts["details-day"].firstMatch.isHittable, "and it stays there")
  }

  func testSidewaysFromTheDetailsAndATapOnThePicture() {
    open()
    swipe(from: 0.7, by: -200, speed: 2000)
    rests(at: stop, "open")
    let day = app.staticTexts["details-day"].firstMatch.label
    swipe(from: 0.7, by: 0, speed: 1500, x: -220)
    let other = app.staticTexts.matching(NSPredicate(format: "identifier == 'details-day' AND label != %@", day)).firstMatch
    XCTAssertTrue(other.waitToExist(timeout: 5), "the next photo's")
    app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.2)).tap()
    XCTAssertTrue(app.buttons["Share"].waitToExist(timeout: 5), "a tap on the picture closes them")
  }

  /// All of the people are in sight: nothing to scroll there, so the swipe is the page's.
  func testASwipeOnAShortRowOfPeopleTurnsThePage() {
    open(5)
    swipe(from: 0.7, by: -200, speed: 2000)
    rests(at: stop, "open")
    let person = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Ann'")).firstMatch
    XCTAssertTrue(person.waitToExist(timeout: 5), app.debugDescription)
    let day = app.staticTexts["details-day"].firstMatch.label
    let at = Double(person.frame.midY / app.windows.firstMatch.frame.height)
    swipe(from: at, by: 0, speed: 1500, x: -220)
    let other = app.staticTexts.matching(NSPredicate(format: "identifier == 'details-day' AND label != %@", day)).firstMatch
    XCTAssertTrue(other.waitToExist(timeout: 5), "the next photo's")
  }

  /// It goes to its end first. From there the swipe is the page's, and back it is the row's again.
  func testALongRowOfPeopleTurnsThePageOnlyAtItsEnd() {
    open(5, ["-manyPeople", "1"])
    swipe(from: 0.7, by: -200, speed: 2000)
    rests(at: stop, "open")
    let person = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Ann'")).firstMatch
    XCTAssertTrue(person.waitToExist(timeout: 5), app.debugDescription)
    let day = app.staticTexts["details-day"].firstMatch.label, start = person.frame.minX
    let at = Double(person.frame.midY / app.windows.firstMatch.frame.height)
    let other = app.staticTexts.matching(NSPredicate(format: "identifier == 'details-day' AND label != %@", day)).firstMatch
    swipe(from: at, by: 0, speed: 1500, x: -220)
    screenStill(upTo: 3)
    XCTAssertLessThan(person.exists ? person.frame.minX : -1, start - 50, "the row went on")
    XCTAssertFalse(other.exists && other.isHittable, "and not the page")
    swipe(from: at, by: 0, speed: 1500, x: 150)
    screenStill(upTo: 3)
    XCTAssertFalse(other.exists && other.isHittable, "back is the row's as well")
    // Far enough for all of them, each time from rest, and once more at its end.
    for _ in 0..<5 where !(other.exists && other.isHittable) {
      swipe(from: at, by: 0, speed: 1500, x: -220)
      screenStill(upTo: 3)
    }
    XCTAssertTrue(other.waitToExist(timeout: 5), "the next photo's")
  }

  /// A field that is written in stays above the keyboard, and what is written stays with its photo.
  func testWritingADescription() {
    open(5)
    swipe(from: 0.7, by: -200, speed: 2000)
    rests(at: stop, "open")
    XCTAssertTrue(field.waitToExist(timeout: 5), app.debugDescription)
    field.tap()
    let keyboard = app.keyboards.firstMatch
    XCTAssertTrue(keyboard.waitToExist(timeout: 10))
    app.typeText("Lake")
    field.waitUntilStill()
    XCTAssertLessThan(field.frame.maxY, keyboard.frame.minY, "above the keyboard")
    XCTAssertLessThan(top, stop, "the page moved up with it")
    swipe(from: 0.3, by: 0, speed: 1500, x: -220)
    XCTAssertTrue(keyboard.waitToGo(timeout: 5), "the edit ends with the photo")
  }

  private var field: XCUIElement { app.textViews.firstMatch.exists ? app.textViews.firstMatch : app.textFields.firstMatch }

  func testHardwareArrowsAndSpaceEditTheDescriptionOnTheSamePhoto() throws {
    open(5, ["-reduced", "1"])
    let strip = app.otherElements["Photos"]
    let original = try XCTUnwrap(strip.value as? String)
    app.buttons["Details"].firstMatch.tap()
    XCTAssertTrue(field.waitToExist(timeout: 5))
    field.tap()
    app.typeText("236")
    app.typeKey(XCUIKeyboardKey.leftArrow.rawValue, modifierFlags: [])
    app.typeKey(XCUIKeyboardKey.leftArrow.rawValue, modifierFlags: [])
    app.typeKey(XCUIKeyboardKey.rightArrow.rawValue, modifierFlags: [])
    app.typeKey(" ", modifierFlags: [])
    let edited = NSPredicate(format: "value CONTAINS %@", "23 6")
    waitUntil(edited, field, timeout: 5)
    app.typeKey(XCUIKeyboardKey.upArrow.rawValue, modifierFlags: [])
    app.typeKey(XCUIKeyboardKey.downArrow.rawValue, modifierFlags: [])
    XCTAssertTrue(field.isHittable)
    app.buttons["Back"].firstMatch.tap()
    XCTAssertTrue(app.buttons["Share"].waitToExist(timeout: 5))
    XCTAssertEqual(strip.value as? String, original)
    app.buttons["Details"].firstMatch.tap()
    XCTAssertTrue(field.waitToExist(timeout: 5))
    waitUntil(edited, field, timeout: 5)
  }

  /// Turned, the page has another height and the keyboard as well.
  func testTurnedWhileWriting() {
    open(5)
    app.buttons["Details"].firstMatch.tap()
    XCTAssertTrue(field.waitToExist(timeout: 5), app.debugDescription)
    field.tap()
    let keyboard = app.keyboards.firstMatch
    XCTAssertTrue(keyboard.waitToExist(timeout: 10))
    app.typeText("Lake")
    field.waitUntilStill()
    // Turned back it is where it was, however often.
    var places = ["portrait": field.frame.minY]
    for (to, name) in [(UIDeviceOrientation.landscapeLeft, "landscape"), (.portrait, "portrait"), (.landscapeRight, "landscape"), (.portrait, "portrait")] {
      XCUIDevice.shared.orientation = to
      let end = Date().addingTimeInterval(10)
      while (app.windows.firstMatch.frame.width > app.windows.firstMatch.frame.height) != (to != .portrait), Date() < end {
        Thread.sleep(forTimeInterval: lookEvery)
      }
      screenStill(upTo: 3)
      field.waitUntilStill()
      XCTAssertLessThan(field.frame.maxY, keyboard.frame.minY, "above the keyboard, \(name)")
      XCTAssertGreaterThan(field.frame.minY, 80, "and no further up than it has to, \(name)")
      XCTAssertEqual(field.frame.minY, places[name] ?? field.frame.minY, accuracy: 3, "where it was, \(name)")
      places[name] = field.frame.minY
    }
  }
}
