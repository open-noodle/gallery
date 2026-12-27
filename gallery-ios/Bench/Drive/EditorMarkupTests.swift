import XCTest

/// Adding text in the editor's Markup tab, over the bundled library with the bench's own server.
final class EditorMarkupTests: XCTestCase {
  private var app: XCUIApplication!

  override func setUp() { continueAfterFailure = false }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func openMarkup() {
    app = XCUIApplication()
    app.launchArguments = ["-page", "editor"]
    app.launchWhole()
    XCTAssertTrue(id("editor-tools").waitToExist(timeout: 20), "the editor opened")
    let tab = id("editor-tab-markup")
    if tab.exists { tab.tapWhenStill() } else { app.buttons["Markup"].firstMatch.tapWhenStill() }
    XCTAssertTrue(id("markup-shapes").waitToExist(timeout: 5), "the Markup tab")
  }

  private func add(_ kind: String) {
    if id("markup-text-done").exists { id("markup-text-done").tapWhenStill() }
    if !["text", "signature"].contains(kind) { id("markup-shapes").tapWhenStill() }
    let item = id("markup-add-\(kind)")
    XCTAssertTrue(item.waitToExist(timeout: 5), "\(kind) is offered")
    item.tapWhenStill()
  }

  private func type(_ words: String, line: UInt = #line) {
    XCTAssertTrue(app.keyboards.firstMatch.waitToExist(timeout: 5), "the keyboard is up", line: line)
    app.typeText(words)
    // The first letter takes the place of the example, and the others follow it.
    waitUntil(NSPredicate(format: "value == %@", words), id("markup-text"), timeout: 5, line: line)
  }

  /// Given no text yet, when one is added, then what is typed replaces the example.
  func testTypingReplacesTheExampleOfTheFirstText() {
    openMarkup()
    add("text")
    type("abc")
  }

  /// The same for the next one, and for one that is added while a shape is selected, or another text.
  func testTypingReplacesTheExampleOfLaterTexts() {
    openMarkup()
    add("text")
    type("abc")
    add("text")
    type("xyz")
    add("star")
    add("text")
    type("last")
    // The text under the star is chosen by a touch, and nobody types in it.
    add("star")
    id("markup-delete").tapWhenStill()
    id("markup-pad").tap()
    XCTAssertTrue(id("markup-text").waitToExist(timeout: 5), "the text is selected")
    XCTAssertFalse(app.keyboards.firstMatch.exists, "nobody types")
    add("text")
    type("new")
  }

  /// Undo and Reset are in the bar for every tool, and the photo stays where it is whichever is open.
  func testTheBarAndThePanelStayWhereTheyAre() {
    openMarkup()
    add("star")
    let top = id("editor-tools").frame.minY, undo = id("editor-undo").frame
    // Not Portrait, whose spinner the test would wait for.
    for tool in ["transform", "looks", "adjust", "markup"] {
      id("editor-tab-\(tool)").tapWhenStill()
      XCTAssertEqual(id("editor-tools").frame.minY, top, accuracy: 1, tool)
      XCTAssertEqual(id("editor-undo").frame, undo, tool)
    }
    id("editor-tab-looks").tapWhenStill()
    id("editor-undo").tapWhenStill()
    XCTAssertFalse(id("editor-undo").isEnabled, "the star is gone, from another tab")
    id("editor-redo").tapWhenStill()
    id("editor-more").tapWhenStill()
    id("editor-reset").tapWhenStill()
    XCTAssertTrue(id("editor-undo").isEnabled)
    XCTAssertFalse(id("editor-redo").isEnabled)
  }

  /// A menu after typing does not bring the keyboard back.
  func testTheKeyboardStaysAwayAfterTyping() {
    openMarkup()
    add("text")
    type("abc")
    id("markup-text-done").tapWhenStill()
    XCTAssertTrue(app.keyboards.firstMatch.waitToGo(timeout: 5))
    id("editor-more").tapWhenStill()
    XCTAssertTrue(id("editor-reset").waitToExist(timeout: 5))
    screenStill(upTo: 2)
    XCTAssertFalse(app.keyboards.firstMatch.exists)
  }

  /// Two fingers zoom, and leave what is under them alone.
  func testAPinchZoomsAndDrawsNothing() {
    openMarkup()
    add("star")
    let bar = id("markup-bar").frame, undo = id("editor-undo")
    id("markup-pad").pinch(withScale: 2, velocity: 2)
    screenStill()
    XCTAssertLessThan(id("markup-bar").frame.minY, bar.minY - 10, "the star is larger, so its bar is higher")
    undo.tapWhenStill()
    XCTAssertFalse(undo.isEnabled, "adding the star was the only step")
  }

  /// On its side a phone has the tools beside the photo, all of them on the screen.
  func testAPhoneOnItsSideHasTheToolsBesideThePhoto() {
    openMarkup()
    XCUIDevice.shared.orientation = .landscapeLeft
    defer { XCUIDevice.shared.orientation = .portrait }
    waitUntil(NSPredicate { _, _ in self.app.frame.width > self.app.frame.height }, app, timeout: 5)
    screenStill(upTo: 2)
    let stage = id("editor-stage").frame, shapes = id("markup-shapes").frame
    XCTAssertGreaterThanOrEqual(shapes.minX, stage.maxX - 1)
    XCTAssertLessThanOrEqual(shapes.maxY, app.frame.maxY)
    XCTAssertGreaterThan(stage.height, app.frame.height * 0.6)
  }

  /// With another tool one finger moves the zoomed photo. Seen in the picture: the frame of what lies on it ends at the stage.
  func testOneFingerMovesTheZoomedPhotoOutsideMarkup() {
    openMarkup()
    add("star")
    id("editor-tab-looks").tapWhenStill()
    let stage = id("editor-stage")
    func moves() -> Bool {
      let before = stage.screenshot().pngRepresentation
      stage.swipeLeft(velocity: .slow)
      screenStill()
      return stage.screenshot().pngRepresentation != before
    }
    screenStill()
    XCTAssertFalse(moves(), "all of the photo is there to see")
    stage.pinch(withScale: 2.5, velocity: 2)
    screenStill()
    XCTAssertTrue(moves(), "the zoomed photo went to the left")
  }
}
