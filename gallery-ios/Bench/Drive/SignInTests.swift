import XCTest

/// The sign-in form with `-connect YES` (Connecting.swift): a stand-in finds every address at once as a plain-http server.
final class SignInTests: XCTestCase {
  private let app = XCUIApplication()

  override func setUp() {
    continueAfterFailure = false
  }

  private func launch() {
    app.launchArguments = ["-connect", "YES"]
    app.launch()
  }

  private func hasFocus(_ element: XCUIElement) -> Bool { (element.value(forKey: "hasKeyboardFocus") as? Bool) ?? false }

  /// Given the form's first second, then its address field and Next answer a touch: the intro is no reason to wait.
  func testTheFormAnswersDuringTheIntro() {
    launch()
    let start = Date()
    let next = app.buttons["next"]
    XCTAssertTrue(next.waitForExistence(timeout: 10))
    while !next.isHittable, Date().timeIntervalSince(start) < 10 { Thread.sleep(forTimeInterval: 0.05) }
    XCTAssertLessThan(Date().timeIntervalSince(start), 1.5, "Next can be touched while the intro plays (it ends at 4.7 s)")
    // The first touch, with no address yet: Next asks for one rather than only ending the intro.
    next.tap()
    let asks = app.staticTexts.matching(NSPredicate(format: "label == 'Enter a server URL.'")).firstMatch
    XCTAssertTrue(asks.waitForExistence(timeout: 3), "Next answered the first touch")
    XCTAssertLessThan(Date().timeIntervalSince(start), 4.7, "while the intro would still play")
  }

  /// Given the e-mail on the password step, when Return is pressed, then what is typed next is the password.
  func testReturnOnTheEmailMovesToThePassword() {
    launch()
    let address = app.textFields["address"]
    XCTAssertTrue(address.waitForExistence(timeout: 10))
    let end0 = Date().addingTimeInterval(10)
    while !address.isHittable, Date() < end0 { Thread.sleep(forTimeInterval: 0.1) }
    address.tapWhenStill()
    address.typeText("photos.test\n")
    let email = app.textFields["email"]
    XCTAssertTrue(email.waitForExistence(timeout: 10))
    email.tapWhenStill()
    email.typeText("a@b.test\n")
    let password = app.secureTextFields["password"]
    let end = Date().addingTimeInterval(3)
    while !hasFocus(password), Date() < end { Thread.sleep(forTimeInterval: 0.1) }
    XCTAssertTrue(hasFocus(password), "the password field has the keyboard")
    XCTAssertFalse(hasFocus(email))
  }
}
