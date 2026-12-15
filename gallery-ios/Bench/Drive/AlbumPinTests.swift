import XCTest

/// Album pinning (specs/2026-12-15-native-album-pinning-design.md): a pinned album leads the list with its badge in the grid and its
/// pin in the list, the owner pins and unpins it from the album's menu, and nobody else, nor an owner on an older server, is offered
/// it.
final class AlbumPinTests: XCTestCase {
  private var app: XCUIApplication!
  private let words = "Pinned album"

  override func setUp() { continueAfterFailure = false }

  private func launch(_ args: [String]) {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES"] + args
    app.launchWhole()
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  private func tap(_ label: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label))
    _ = found.firstMatch.waitToExist(timeout: 10)
    guard let e = found.allElementsBoundByIndex.last(where: { $0.isHittable }) else { return XCTFail("nothing called \(label)", line: line) }
    e.tap()
  }

  private func open(_ name: String, line: UInt = #line) {
    let found = app.descendants(matching: .any).matching(identifier: "album").matching(NSPredicate(format: "label BEGINSWITH %@", name))
    _ = found.firstMatch.waitToExist(timeout: 10)
    guard let e = found.allElementsBoundByIndex.first(where: { $0.isHittable }) else { return XCTFail("nothing called \(name)", line: line) }
    e.tap()
    XCTAssertTrue(id("album-header").waitToExist(timeout: 10), "the album opened", line: line)
  }

  /// The album cards or rows in reading order: the name, and whether it is said to be pinned (the card's value, the row's label).
  private func albums() -> [(name: String, pinned: Bool)] {
    app.descendants(matching: .any).matching(identifier: "album").allElementsBoundByIndex.filter(\.isHittable)
      .sorted { ($0.frame.minY, $0.frame.minX) < ($1.frame.minY, $1.frame.minX) }
      .map { (String($0.label.prefix { $0 != "," }), $0.label.contains(words) || (($0.value as? String)?.contains(words) ?? false)) }
  }

  private func showList() {
    id("album-options").tap()
    tap("List")
    settleScreen(1)
  }

  private func menuHasPin() -> Bool {
    id("album-menu").tap()
    let options = app.buttons["Options"].firstMatch
    XCTAssertTrue(options.waitToExist(timeout: 10), "the menu opened")
    let has = app.buttons["Pin album"].exists || app.buttons["Unpin album"].exists
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.9)).tap()
    return has
  }

  private func back() {
    app.navigationBars.buttons.firstMatch.tap()
    XCTAssertTrue(id("album").waitToExist(timeout: 10), "back to the list")
    settleScreen(1)
  }

  func testAPinnedAlbumLeadsWithItsBadgeInTheGridAndItsPinInTheList() {
    launch(["-pinned", "Garden"])
    tap("Albums")
    XCTAssertTrue(id("album").waitToExist(timeout: 10))
    settleScreen(1)
    for view in ["grid", "list"] {
      if view == "list" { showList() }
      let shown = albums()
      XCTAssertEqual(shown.first?.name, "Garden", view)
      XCTAssertEqual(shown.filter(\.pinned).map(\.name), ["Garden"], "only the pinned one is said to be, in the \(view)")
    }
  }

  func testTheOwnerPinsFromTheMenuAndUnpinsAgain() throws {
    launch([])
    tap("Albums")
    XCTAssertTrue(id("album").waitToExist(timeout: 10))
    settleScreen(1)
    let before = albums()
    XCTAssertFalse(before.contains(where: \.pinned), "none is pinned")
    let chosen = try XCTUnwrap(before.dropFirst().first?.name)
    open(chosen)
    id("album-menu").tap()
    tap("Pin album")
    back()
    XCTAssertEqual(albums().first?.name, chosen, "pinned, first")
    XCTAssertEqual(albums().filter(\.pinned).map(\.name), [chosen])
    showList()
    XCTAssertEqual(albums().first?.name, chosen, "first in the list too")
    XCTAssertEqual(albums().filter(\.pinned).map(\.name), [chosen])
    open(chosen)
    id("album-menu").tap()
    tap("Unpin album")
    back()
    // The list shows more at once than the grid it was read in.
    XCTAssertEqual(Array(albums().map(\.name).prefix(before.count)), before.map(\.name), "back in its place")
    XCTAssertFalse(albums().contains(where: \.pinned))
  }

  func testNobodyButTheOwnerOnAServerWithPinningIsOfferedIt() throws {
    for (args, offered) in [([String](), true), (["-role", "editor"], false), (["-role", "viewer"], false), (["-featureLevel", "3"], false)] {
      launch(args)
      tap("Albums")
      XCTAssertTrue(id("album").waitToExist(timeout: 10))
      settleScreen(1)
      // Not the editor's album the bench always has, Family.
      open(try XCTUnwrap(albums().first { $0.name != "Family" }?.name))
      XCTAssertEqual(menuHasPin(), offered, "\(args)")
      app.terminate()
    }
  }
}
