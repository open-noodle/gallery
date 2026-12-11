import XCTest

/// Each of the selection bar's buttons tells accessibility its own frame, not the bar's (Findings B22): VoiceOver draws its
/// focus there, and a tap aimed at one button must not land on another.
final class SelectionBarFrameTests: XCTestCase {
  private var app = XCUIApplication()

  override func setUp() { continueAfterFailure = false }

  /// Every element of the bar, by identifier, with its type and label so a failure says what answered.
  private func frames() -> [(String, CGRect)] {
    let all = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'selection-'"))
    return all.allElementsBoundByIndex.filter(\.exists).map { e in
      ("\(e.identifier) \(e.elementType.rawValue) '\(e.label)'", e.frame)
    }
  }

  private func checkEachButtonIsNarrow(_ args: [String], when: String, second: Bool = false) {
    app = XCUIApplication()
    app.launchArguments = args
    app.launchWhole()
    let photo = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, '")).firstMatch
    XCTAssertTrue(photo.waitToExist(timeout: 15), "the photos are there")
    settleScreen(1)
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.4)).press(forDuration: 0.9)
    let selecting = app.descendants(matching: .any).matching(NSPredicate(format: "identifier IN {'clear-selection', 'selected'}"))
    XCTAssertTrue(selecting.firstMatch.waitToExist(timeout: 5), "selecting")
    // A second photo changes what the bar offers while it still slides in.
    if second { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35)).tap() }
    // Read while the bar slides in and after it rests: a frame wrong at either is wrong.
    for look in 0..<8 {
      let seen = frames()
      XCTAssertGreaterThanOrEqual(seen.count, 4, "\(when) look \(look): the bar's buttons")
      for (id, f) in seen {
        XCTAssertLessThan(f.width, 150, "\(when) look \(look): \(id) answers with \(f), all: \(seen)")
      }
      Thread.sleep(forTimeInterval: 0.4)
    }
  }

  func testInTheLibrary() { checkEachButtonIsNarrow(["-shell", "YES"], when: "library") }

  func testInTheLibraryWithTwoSelected() { checkEachButtonIsNarrow(["-shell", "YES"], when: "library, two", second: true) }

  func testOnTheBenchPhotos() { checkEachButtonIsNarrow([], when: "bench photos") }
}
