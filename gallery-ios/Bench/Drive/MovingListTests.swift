import XCTest

/// The first-day test of the timeline with touches: 200,000 photos, the list changing four times a second, while somebody
/// scrolls, flings, pinches, drags a selection, holds the scrubber or has a photo open.
final class MovingListTests: XCTestCase {
  private struct Report: Decodable {
    let moves: Int, jump: Double, blank: Int, stopped: Int, flingsWatched: Int
    let scrolling: Int, flinging: Int, pinching: Int, dragging: Int, selecting: Int, open: Int, scrubbing: Int
    let vanished: Int, vanishedTrue: Int, lost: Int, longest: Double, density: Int, why: [String]
  }

  private var app = XCUIApplication()
  private let gentle = "insertOne,merge,deleteAbove,insertMany,deleteOnScreen,reorder,redate"

  override func setUp() { continueAfterFailure = false }

  private func launch(_ moves: String, _ more: [String] = [], every: String = "0.25", big: Bool = true) {
    app = XCUIApplication()
    app.launchArguments = ["-big", big ? "1" : "0", "-moves", moves, "-every", every, "-jump", big ? "90000" : "2000"] + more
    app.launchWhole()
    XCTAssertTrue(app.staticTexts["monitor"].waitToExist(timeout: 60))
  }

  private func report() throws -> Report {
    let text = app.staticTexts["monitor"].label
    return try JSONDecoder().decode(Report.self, from: Data(text.utf8))
  }

  private func pinch(_ scale: Double, _ velocity: Double) {
    app.otherElements["middle"].firstMatch.pinch(withScale: scale, velocity: velocity)
  }

  private func p(_ x: Double, _ y: Double) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)) }

  private func check(_ r: Report, _ name: String) {
    let a = XCTAttachment(string: "\(name): \(r)")
    a.lifetime = .keepAlways
    add(a)
    print("MOVING \(name) \(r)")
    XCTAssertGreaterThan(r.moves, 5)
    XCTAssertLessThanOrEqual(r.jump, 1, "the held photo jumped")
    XCTAssertEqual(r.blank, 0, "a photo lost its picture")
    XCTAssertEqual(r.stopped, 0, "a fling was stopped: \(r.why)")
    XCTAssertEqual(r.lost, 0, "selected photos that are still there were lost")
    XCTAssertEqual(r.vanished, r.vanishedTrue, "what vanished was not reported")
  }

  private func scrollAndFling(_ density: String, _ moves: String) throws {
    launch(moves, ["-density", density])
    for _ in 0..<3 {
      p(0.5, 0.75).press(forDuration: 0.02, thenDragTo: p(0.5, 0.35), withVelocity: .slow, thenHoldForDuration: 0.6)
      app.swipeUp(velocity: .fast)
      app.swipeUp(velocity: .fast)
      app.swipeDown(velocity: .fast)
    }
    let r = try report()
    XCTAssertGreaterThan(r.scrolling, 0)
    XCTAssertGreaterThan(r.flingsWatched, 0)
    XCTAssertEqual("\(r.density)", density)
    check(r, "scroll and fling at \(density)")
  }

  /// The same touches while nothing changes, so that a fling this Mac stops by itself is not held against the grid.
  func testControl() throws {
    launch("nothing")
    for _ in 0..<3 {
      app.swipeUp(velocity: .fast)
      app.swipeUp(velocity: .fast)
      app.swipeDown(velocity: .fast)
    }
    check(try report(), "control")
  }

  func testScrollAndFling0() throws { try scrollAndFling("0", gentle) }
  func testScrollAndFling2() throws { try scrollAndFling("2", gentle) }
  func testScrollAndFling3() throws { try scrollAndFling("3", gentle) }
  func testScrollAndFling5() throws { try scrollAndFling("5", gentle) }

  func testEachChangeAloneInAFling() throws {
    for m in ["insertOne", "insertMany", "merge", "deleteAbove", "deleteOnScreen", "reorder", "redate", "reset"] {
      launch(m, [], every: "0.2")
      app.swipeUp(velocity: .fast)
      app.swipeUp(velocity: .fast)
      let r = try report()
      XCTAssertGreaterThan(r.flinging, 0, m)
      check(r, m)
    }
  }

  /// A Mac too busy to draw for a while after a change (a run of four simulators beside a build): the fling went on as it
  /// would have, slower by the time that passed. It once read as stopped ("a fling was stopped" by a merge, load 66).
  func testABusyMacStopsNoFling() throws {
    launch("merge,insertOne", ["-stall", "0.25"], every: "0.4")
    // Enough flings that changes land in some of them while they go fast.
    for _ in 0..<3 {
      app.swipeUp(velocity: .fast)
      app.swipeUp(velocity: .fast)
      app.swipeDown(velocity: .fast)
    }
    let r = try report()
    XCTAssertGreaterThan(r.flingsWatched, 0, "a fling watched through a change")
    check(r, "busy")
  }

  func testPinch() throws {
    for d in ["2", "4"] {
      launch(gentle, ["-density", d], every: "0.12")
      for _ in 0..<3 {
        pinch(0.45, -1)
        pinch(1.9, 1.2)
      }
      let r = try report()
      XCTAssertGreaterThan(r.pinching, 0)
      check(r, "pinch from \(d)")
    }
  }

  func testPinchThroughAReset() throws {
    launch("reset", [], every: "0.1")
    for _ in 0..<3 {
      pinch(0.45, -1)
      pinch(1.9, 1.2)
    }
    let r = try report()
    XCTAssertGreaterThan(r.pinching, 0)
    check(r, "reset in a pinch")
  }

  func testDragSelection() throws {
    for d in ["2", "4"] {
      launch(gentle, ["-density", d], every: "0.15")
      // Selects from the first photo on, to the bottom edge where it scrolls by itself.
      p(0.2, 0.3).press(forDuration: 0.7, thenDragTo: p(0.7, 0.93), withVelocity: 120, thenHoldForDuration: 1.5)
      let r = try report()
      XCTAssertGreaterThan(r.dragging, 0)
      XCTAssertGreaterThan(r.selecting, 0)
      check(r, "drag selection at \(d)")
    }
  }

  func testSelectionThroughReset() throws {
    launch("merge,insertOne,reset", [], every: "1.6")
    p(0.2, 0.4).press(forDuration: 0.6)
    Thread.sleep(forTimeInterval: 6)
    let r = try report()
    XCTAssertGreaterThan(r.vanishedTrue, 0)
    check6(r)
  }

  private func check6(_ r: Report) {
    XCTAssertEqual(r.vanished, r.vanishedTrue)
    XCTAssertEqual(r.lost, 0)
    XCTAssertEqual(r.blank, 0)
  }

  /// A long press on a month chip selects the month.
  func testAChipSelectsItsMonth() throws {
    launch("nothing", ["-density", "3"], big: false)
    let chips = app.descendants(matching: .any).matching(NSPredicate(format: "label MATCHES '[A-Z][a-z]+ 20[0-9]{2}'"))
    var chip = chips.firstMatch
    for _ in 0..<6 where !chip.exists || chip.frame.minY < 160 || chip.frame.maxY > app.frame.height - 200 {
      p(0.5, 0.7).press(forDuration: 0.02, thenDragTo: p(0.5, 0.35), withVelocity: .slow, thenHoldForDuration: 0.3)
      chip =
        chips.allElementsBoundByIndex.first { $0.frame.minY > 160 && $0.frame.maxY < app.frame.height - 200 } ?? chips.firstMatch
    }
    let f = chip.frame
    app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: f.midX, dy: f.midY)).press(forDuration: 0.7)
    let text = app.staticTexts["selected"]
    XCTAssertTrue(text.waitToExist(timeout: 5))
    let n = Int(text.label.filter(\.isNumber)) ?? 0
    XCTAssertGreaterThan(n, 20, text.label)
  }

  /// Two fingers rarely land together; neither may pass for a tap.
  func testTwoFingersOpenNothing() throws {
    launch("nothing")
    for _ in 0..<3 { app.otherElements["middle"].firstMatch.tap(withNumberOfTaps: 1, numberOfTouches: 2) }
    XCTAssertFalse(app.staticTexts["viewer"].waitToExist(timeout: 1.5))
    Thread.sleep(forTimeInterval: 0.5)
    p(0.4, 0.4).tap()
    XCTAssertTrue(app.staticTexts["viewer"].waitToExist(timeout: 3), "one finger still does")
  }

  /// What is measured behind something else, or on a screen that is off, costs nothing and says nothing.
  func testTheBenchmarkRefusesACoveredScreen() throws {
    app = XCUIApplication()
    // The bench runs in the shell, as tools/bench-device.sh starts it.
    app.launchArguments = ["-shell", "YES", "-big", "1", "-bench", "covered", "-scenes", "scroll z2"]
    app.launchWhole()
    let state = app.staticTexts["bench"]
    XCTAssertTrue(state.waitToExist(timeout: 60))
    waitUntil(NSPredicate(format: "label == 'measuring'"), state, timeout: 30)
    XCUIDevice.shared.press(.home)
    Thread.sleep(forTimeInterval: 2)
    app.activate()
    waitUntil(NSPredicate(format: "label BEGINSWITH 'refused'"), state, timeout: 30)
  }

  func testScrubberHeld() throws {
    launch(gentle, [], every: "0.15")
    app.swipeUp()
    // The handle shows for a moment after a scroll, about half-way down.
    p(0.975, 0.45).press(forDuration: 0.3, thenDragTo: p(0.975, 0.7), withVelocity: 160, thenHoldForDuration: 1)
    let r = try report()
    XCTAssertGreaterThan(r.scrubbing, 0)
    check(r, "scrubber")
  }

  func testOpenPhoto() throws {
    launch(gentle + ",reset", [], every: "0.2")
    p(0.4, 0.5).tap()
    XCTAssertTrue(app.staticTexts["viewer"].waitToExist(timeout: 3))
    Thread.sleep(forTimeInterval: 4)
    let r = try report()
    XCTAssertGreaterThan(r.open, 0)
    XCTAssertTrue(app.staticTexts["viewer"].exists, "the open photo, or the one that took its place, stays open")
    check(r, "open photo")
  }
}
