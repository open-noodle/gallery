import XCTest

/// Plays a script from the environment (tools/drive.sh) and saves screenshots. Steps are separated by ";".
///   shot NAME | wait S | up | down | flick | tap LABEL | at X Y | hold X Y | drag X1 Y1 X2 Y2 [hold] | slow X1 Y1 X2 Y2 | pinch SCALE | type TEXT | rotate l|p
/// Coordinates are fractions of the screen.
final class Drive: XCTestCase {
  func testDrive() {
    let env = ProcessInfo.processInfo.environment
    let app = XCUIApplication()
    app.launchArguments = (env["ARGS"] ?? "").split(separator: " ").map(String.init)
    app.launch()
    func p(_ x: String, _ y: String) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: Double(x)!, dy: Double(y)!)) }
    for step in (env["STEPS"] ?? "").split(separator: ";") {
      let a = step.trimmingCharacters(in: .whitespaces).split(separator: " ").map(String.init)
      guard let op = a.first else { continue }
      switch op {
      case "shot":
        let png = XCUIScreen.main.screenshot().pngRepresentation
        try? png.write(to: URL(fileURLWithPath: "\(env["OUT"]!)/\(a[1]).png"))
      case "wait": Thread.sleep(forTimeInterval: Double(a[1])!)
      case "up": app.swipeUp()
      case "down": app.swipeDown()
      case "flick": app.swipeUp(velocity: .fast)
      case "tap":
        let label = a.dropFirst().joined(separator: " ")
        let e = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex.last { $0.isHittable }
        if let e { e.tap() } else { print("DRIVE missing \(label)") }
      case "at": p(a[1], a[2]).tap()
      case "double": p(a[1], a[2]).doubleTap()
      case "hold": p(a[1], a[2]).press(forDuration: 0.8)
      case "drag": p(a[1], a[2]).press(forDuration: a.count > 5 ? 0.7 : 0.02, thenDragTo: p(a[3], a[4]))
      case "slow": p(a[1], a[2]).press(forDuration: 0.02, thenDragTo: p(a[3], a[4]), withVelocity: .slow, thenHoldForDuration: 0.2)
      case "dragshot":
        let q = DispatchQueue(label: "shot")
        for (k, d) in [0.75, 1.1, 1.6, 2.2, 3.0].enumerated() {
          q.asyncAfter(deadline: .now() + d) { try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(env["OUT"]!)/\(a[5])\(k).png")) }
        }
        p(a[1], a[2]).press(forDuration: 0.3, thenDragTo: p(a[3], a[4]), withVelocity: 260, thenHoldForDuration: 1.2)
        q.sync {}
      case "pinch": app.pinch(withScale: Double(a[1])!, velocity: Double(a[1])! > 1 ? 2 : -2)
      case "two":
        let e = app.scrollViews.allElementsBoundByIndex.last { $0.isHittable && $0.frame.height > 500 }
        if let e { e.tap(withNumberOfTaps: 1, numberOfTouches: 2) } else { print("DRIVE no scroll view") }
      case "type": app.typeText(a.dropFirst().joined(separator: " "))
      case "rotate": XCUIDevice.shared.orientation = a[1] == "l" ? .landscapeLeft : .portrait
      case "tree": print(app.debugDescription)
      default: print("DRIVE unknown \(op)")
      }
    }
  }
}
