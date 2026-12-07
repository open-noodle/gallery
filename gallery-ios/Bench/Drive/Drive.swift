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

/// How often the waits below look: XCTest's own `waitForExistence`, `waitForNonExistence` and predicate expectations look once
/// a second, so each one of them cost a second even when what it waited for was there already (a fifth of a whole run).
let lookEvery: TimeInterval = 0.1

/// Until two screenshots a tenth of a second apart are the same, for at most `seconds`. XCTest's once-a-second waits left a
/// second after what they waited for came, and the tests leaned on it: a tap right after the search's count appeared found
/// the field still moving in and the keyboard did not come; a selection cleared while the tab bar still slid away left it
/// away. So each wait below returns once what it waited for is there and the screen has come to rest.
func screenStill(upTo seconds: TimeInterval = 1) {
  let end = Date().addingTimeInterval(seconds)
  var last = XCUIScreen.main.screenshot().pngRepresentation
  while Date() < end {
    Thread.sleep(forTimeInterval: lookEvery)
    let now = XCUIScreen.main.screenshot().pngRepresentation
    if now == last { return }
    last = now
  }
}

extension XCUIElement {
  /// `waitForExistence(timeout:)`, looking ten times a second, then until the screen is still.
  @discardableResult func waitToExist(timeout: TimeInterval) -> Bool {
    let end = Date().addingTimeInterval(timeout)
    while !exists {
      if Date() >= end { return false }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    screenStill()
    return true
  }

  /// `waitForNonExistence(timeout:)`, looking ten times a second, then until the screen is still.
  @discardableResult func waitToGo(timeout: TimeInterval) -> Bool {
    let end = Date().addingTimeInterval(timeout)
    while exists {
      if Date() >= end { return false }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    screenStill()
    return true
  }
}

extension XCTestCase {
  /// `expectation(for:evaluatedWith:)` and `waitForExpectations(timeout:)`, looking ten times a second. The element is read
  /// only while it exists, so a predicate on its label waits for it to come.
  func waitUntil(
    _ predicate: NSPredicate, _ element: XCUIElement, timeout: TimeInterval, file: StaticString = #filePath, line: UInt = #line
  ) {
    let end = Date().addingTimeInterval(timeout)
    while !(element.exists && predicate.evaluate(with: element)) {
      if Date() >= end {
        let now = element.exists ? "\(element.label) \(String(describing: element.value))" : "nothing"
        return XCTFail("\(timeout) s without \(predicate.predicateFormat) for \(element): \(now)", file: file, line: line)
      }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    screenStill()
  }

  /// In place of `sleep(seconds)` before reading what the screen shows: until two screenshots a tenth of a second apart are
  /// the same, and never longer than the sleep was. What still moves (a scroll coming to rest, a page closing, a bar
  /// sliding) keeps it waiting; a change that has not started yet does not, so a wait for one waits on that change.
  func settleScreen(_ seconds: TimeInterval = 1) { screenStill(upTo: seconds) }
}

extension XCUIApplication {
  /// Taps the selection bar's button with this identifier once it has stood still for three looks, to a point: at the middle
  /// of where it stood, or where it last was when the time is up. The bar's buttons often tell accessibility the whole bar's
  /// frame (362 by 62 points), while it comes in and, once it has come to rest, for good: a tap at that middle went to
  /// Archive (the More of SelectionChromeTests archived a photo). The button's symbol (`symbol`, an image inside it) keeps
  /// its own frame, so then the tap goes to the symbol inside the bar. Elements bound by index are not kept: the bar coming
  /// and going shifts the indexes.
  @discardableResult func tapButton(_ identifier: String, label: String, symbol: String, timeout: TimeInterval = 10) -> Bool {
    let end = Date().addingTimeInterval(timeout)
    let all = descendants(matching: .any).matching(identifier: identifier)
    let named = buttons.matching(NSPredicate(format: "label == %@", label))
    let drawn = images.matching(identifier: symbol)
    var last = CGRect.null
    var still = 0
    var seen: [CGRect] = []
    func narrow(_ f: CGRect) -> Bool { f.width >= 20 && f.width < 150 && f.height >= 20 }
    func frames(_ q: XCUIElementQuery) -> [CGRect] { (0..<q.count).map { q.element(boundBy: $0) }.filter(\.exists).map(\.frame) }
    func tap(_ f: CGRect) { coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: f.midX, dy: f.midY)).tap() }
    while Date() < end {
      seen = frames(all)
      let bars = seen.filter { !narrow($0) }
      let found = seen.last(where: narrow)
        ?? (bars.isEmpty ? nil : frames(named).last { f in narrow(f) && bars.contains { $0.contains(CGPoint(x: f.midX, y: f.midY)) } })
        ?? (bars.isEmpty ? nil : frames(drawn).last { f in f.width < 60 && bars.contains { $0.contains(CGPoint(x: f.midX, y: f.midY)) } })
      if let f = found {
        let same = !last.isNull && abs(f.minX - last.minX) < 1 && abs(f.minY - last.minY) < 1 && abs(f.width - last.width) < 1
        still = same ? still + 1 : 0
        last = f
        if still >= 2 {
          tap(f)
          return true
        }
      }
      Thread.sleep(forTimeInterval: lookEvery)
    }
    if last.isNull {
      XCTFail("\(identifier) \(label): no button \(timeout) s; what answered stood at \(seen), buttons so named at \(frames(named)), its symbol at \(frames(drawn))")
      return false
    }
    tap(last)
    return true
  }

  /// Launches, and waits until the window has grown out of the app's icon to the whole screen, slowest at the first launch
  /// after an install: a tap while it grows was aimed at a tab of a window a third of its size ("Computed hit point {-1, -1}")
  /// and went nowhere.
  func launchWhole() {
    // TEST_RUNNER_CENSUS=1 (or a folder of the Mac's) in the environment of a run: the app writes what animates
    // (Bench/App/Census.swift).
    if let to = ProcessInfo.processInfo.environment["CENSUS"] {
      launchArguments += ["-census", "1"] + (to.hasPrefix("/") ? ["-censusTo", to] : [])
    }
    launch()
    let window = windows.firstMatch
    _ = window.waitToExist(timeout: 15)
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
