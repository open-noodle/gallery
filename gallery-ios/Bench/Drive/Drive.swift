import XCTest

extension XCUIElement {
  /// Taps once the element has stopped moving: a tap is aimed where the element is when it is sent, and something still
  /// sliding in has not reached its place. Look a button up as a button: a container that holds it can answer to its
  /// identifier too, and a tap at the container's middle hits another button (the selection bar's Archive).
  func tapWhenStill(timeout: TimeInterval = 5) {
    waitUntilStill(timeout: timeout)
    tap()
  }

  /// Until its frame has not changed for three tenths of a second at a real size: a panel that the keyboard is still pushing
  /// up has not yet shown what it will, and something still too small to touch is not there yet. (The selection bar's Archive
  /// taken for its search button was the bar itself answering to the button's identifier, 362 points wide: see `tapWhenStill`.)
  func waitUntilStill(timeout: TimeInterval = 5) {
    var last = frame
    var still = 0
    let end = Date().addingTimeInterval(timeout)
    while still < 3 && Date() < end {
      Thread.sleep(forTimeInterval: 0.1)
      let now = frame
      still = now == last && now.width >= 20 && now.height >= 20 ? still + 1 : 0
      last = now
    }
  }
}

extension XCUIApplication {
  /// Launches, and waits until the window has grown out of the app's icon to the whole screen, slowest at the first launch
  /// after an install: a tap while it grows was aimed at a tab of a window a third of its size ("Computed hit point {-1, -1}")
  /// and went nowhere.
  func launchWhole() {
    launch()
    let window = windows.firstMatch
    _ = window.waitForExistence(timeout: 15)
    window.waitUntilStill(timeout: 10)
  }
}

/// Plays a script from the environment (tools/drive.sh) and saves screenshots. The prototype's steps, and it can drive the
/// prototype too (tools/side.sh). Steps are separated by ";".
///   shot NAME | burst NAME N | wait S | up | down | flick | tap LABEL | at X Y | hold X Y | drag X1 Y1 X2 Y2 [hold] |
///   slow X1 Y1 X2 Y2 | dragshot X1 Y1 X2 Y2 NAME | pinch SCALE | pinchat X Y SCALE [ID] | two | type TEXT (\n is Return) | key K [cmd] |
///   flickdown | rotate l|p | tree | mark NAME |
///   id IDENTIFIER | holdid IDENTIFIER | has IDENTIFIER | row IDPREFIX LABEL | home | front | again | allow BUTTON
/// Coordinates are fractions of the screen.
final class Drive: XCTestCase {
  func testDrive() throws {
    let env = ProcessInfo.processInfo.environment
    guard let steps = env["STEPS"], let out = env["OUT"] else { throw XCTSkip("no script") }
    let app = env["APP"].flatMap { $0.isEmpty ? nil : XCUIApplication(bundleIdentifier: $0) } ?? XCUIApplication()
    app.launchArguments = (env["ARGS"] ?? "").split(separator: " ").map(String.init)
    app.launch()
    func p(_ x: String, _ y: String) -> XCUICoordinate {
      app.coordinate(withNormalizedOffset: CGVector(dx: Double(x) ?? 0.5, dy: Double(y) ?? 0.5))
    }
    func save(_ name: String) {
      try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(out)/\(name).png"))
    }
    for step in steps.split(separator: ";") {
      let a = step.trimmingCharacters(in: .whitespaces).split(separator: " ").map(String.init)
      guard let op = a.first else { continue }
      switch op {
      case "shot": save(a[1])
      case "burst":
        for k in 0..<(Int(a[2]) ?? 5) { save("\(a[1])\(k)") }
      case "wait": Thread.sleep(forTimeInterval: Double(a[1]) ?? 1)
      case "up": app.swipeUp()
      case "down": app.swipeDown()
      case "flick": app.swipeUp(velocity: .fast)
      case "flickdown": app.swipeDown(velocity: .fast)
      case "tap":
        let label = a.dropFirst().joined(separator: " ")
        let e = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex.last {
          $0.isHittable
        }
        if let e { e.tap() } else { print("DRIVE missing \(label)") }
      case "id":
        let e = app.descendants(matching: .any).matching(identifier: a[1]).allElementsBoundByIndex.last { $0.isHittable }
        if let e { e.tap() } else { print("DRIVE missing id \(a[1])") }
      case "row":
        // The element whose identifier starts with IDPREFIX and whose label starts with LABEL: a row of a list.
        let label = a.dropFirst(2).joined(separator: " ")
        let e = app.descendants(matching: .any)
          .matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", a[1], label))
          .allElementsBoundByIndex.last { $0.isHittable }
        if let e { e.tap() } else { print("DRIVE missing row \(a[1]) \(label)") }
      case "holdid":
        let e = app.descendants(matching: .any).matching(identifier: a[1]).allElementsBoundByIndex.last { $0.isHittable }
        if let e { e.press(forDuration: 0.9) } else { print("DRIVE missing id \(a[1])") }
      case "has":
        // `app`: the whole window, so the middle of the screen.
        let e = a[1] == "app" ? app : app.descendants(matching: .any).matching(identifier: a[1]).firstMatch
        print("DRIVE \(a[1]) \(e.exists ? e.label : "none")")
      case "home": XCUIDevice.shared.press(.home)
      case "front": app.activate()
      case "again":
        app.terminate()
        app.launch()
      case "allow":
        let board = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let button = board.buttons.allElementsBoundByIndex.first { b in a.dropFirst().joined(separator: " ") == b.label }
        if let button { button.tap() } else { print("DRIVE no alert: \(board.buttons.allElementsBoundByIndex.map(\.label))") }
      case "at": p(a[1], a[2]).tap()
      case "double": p(a[1], a[2]).doubleTap()
      case "hold": p(a[1], a[2]).press(forDuration: 0.8)
      case "drag": p(a[1], a[2]).press(forDuration: a.count > 5 ? 0.7 : 0.02, thenDragTo: p(a[3], a[4]))
      case "slow":
        p(a[1], a[2]).press(forDuration: 0.02, thenDragTo: p(a[3], a[4]), withVelocity: .slow, thenHoldForDuration: 0.2)
      case "dragshot":
        let q = DispatchQueue(label: "shot")
        for (k, d) in [0.75, 1.1, 1.6, 2.2, 3.0].enumerated() {
          q.asyncAfter(deadline: .now() + d) { save("\(a[5])\(k)") }
        }
        p(a[1], a[2]).press(forDuration: 0.3, thenDragTo: p(a[3], a[4]), withVelocity: 260, thenHoldForDuration: 1.2)
        q.sync {}
      case "pinchshot":
        // pinchshot IDENTIFIER SCALE NAME [VELOCITY]: pinches the element and saves frames while the fingers move. A full-screen
        // element (another app's toolbar) pinches what lies under the middle of the screen.
        let s = Double(a[2]) ?? 1, v = a.count > 4 ? Double(a[4]) ?? 1 : 1
        // `app`: the whole window, so the middle of the screen.
        let e = a[1] == "app" ? app : app.descendants(matching: .any).matching(identifier: a[1]).firstMatch
        let q = DispatchQueue(label: "shot")
        for k in 0..<12 { q.asyncAfter(deadline: .now() + 0.15 + Double(k) * 0.12) { save("\(a[3])\(k)") } }
        e.pinch(withScale: s, velocity: s > 1 ? v : -v)
        q.sync {}
      case "pinch":
        // On one photo: across the whole screen a finger lands on the tab bar.
        let s = Double(a[1]) ?? 1, mid = CGPoint(x: app.frame.midX, y: app.frame.height * 0.45)
        let list = app.descendants(matching: .any).matching(
          NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, ' OR label BEGINSWITH 'Live Photo, '"))
        func far(_ e: XCUIElement) -> CGFloat { abs(e.frame.midX - mid.x) + abs(e.frame.midY - mid.y) }
        if let e = list.allElementsBoundByIndex.prefix(80).min(by: { far($0) < far($1) }) {
          e.pinch(withScale: s, velocity: s > 1 ? 2 : -2)
        } else {
          print("DRIVE no photo")
        }
      case "pinchat":
        // pinchat X Y SCALE [IDENTIFIER]: on the smallest element under the point that is big enough for two fingers.
        let s = Double(a[3]) ?? 1, at = p(a[1], a[2]).screenPoint
        let all = a.count > 4 ? app.descendants(matching: .any).matching(identifier: a[4]) : app.descendants(matching: .any)
        let under = all.allElementsBoundByIndex.prefix(200).filter {
          $0.frame.contains(at) && $0.frame.width >= 60 && $0.frame.height >= 60 && $0.frame.height < app.frame.height * 0.8
        }
        if let e = under.min(by: { $0.frame.width * $0.frame.height < $1.frame.width * $1.frame.height }) {
          e.pinch(withScale: s, velocity: s > 1 ? 2 : -2)
        } else {
          print("DRIVE nothing to pinch at \(a[1]) \(a[2])")
        }
      case "two":
        let e = app.scrollViews.allElementsBoundByIndex.last { $0.isHittable && $0.frame.height > 500 }
        if let e { e.tap(withNumberOfTaps: 1, numberOfTouches: 2) } else { print("DRIVE no scroll view") }
      case "key":
        // key a cmd | key delete | key escape
        let keys: [String: XCUIKeyboardKey] = ["delete": .delete, "escape": .escape, "return": .return, "left": .leftArrow, "right": .rightArrow]
        app.typeKey(keys[a[1]]?.rawValue ?? a[1], modifierFlags: a.count > 2 ? .command : [])
      case "type": app.typeText(a.dropFirst().joined(separator: " ").replacingOccurrences(of: "\\n", with: "\n"))
      case "rotate": XCUIDevice.shared.orientation = a[1] == "l" ? .landscapeLeft : .portrait
      case "tree": print(app.debugDescription)
      // For a screen recording made beside the run: where in it a step starts.
      case "mark": print("DRIVE mark \(a[1]) \(Date().timeIntervalSince1970)")
      default: print("DRIVE unknown \(op)")
      }
    }
  }
}
