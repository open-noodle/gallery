import XCTest

/// The app driven at random for a long time, and killed and started again many times (tools/soak.sh). Not part of the screen
/// tests: each runs only when its variable is set, `SOAK_MINUTES` or `RELAUNCHES` (as `TEST_RUNNER_…` through xcodebuild).
/// Both print their seed; `SOAK_SEED` plays the same run again. The app shows its footprint, the longest time its main thread
/// took to answer and how many photos show a picture in a label (`-health 1`, Bench/App/Health.swift), which is read here.
///
/// Fails on: the app gone (a crash), the main thread not answering for more than two seconds, the footprint growing by more
/// than `SOAK_GROWTH_MB` (120) from after the warm-up to the end, or over `SOAK_PEAK_MB` at any time (none by default: a
/// simulator's footprint is not a device's), and for the relaunches a start that shows no photos within 30 s.
final class SoakTests: XCTestCase {
  private var app = XCUIApplication()
  private var random = Seeded(0)
  private var log: [String] = []

  override func setUp() { continueAfterFailure = false }

  private static let env = ProcessInfo.processInfo.environment
  private static func number(_ name: String) -> Double? { env[name].flatMap(Double.init) }

  private func launch() {
    app = XCUIApplication()
    app.launchArguments = ["-shell", "YES", "-big", "1", "-health", "1", "-reduced", "1"]
    app.launch()
  }

  // MARK: what the app says

  struct Health: Equatable {
    var memory = 0, peak = 0, longest = 0.0, hangs = 0, shown = 0

    init() {}

    /// "mem=312 peak=420 longest=0.21 hangs=0 shown=24"
    init?(_ text: String) {
      var values: [String: String] = [:]
      for pair in text.split(separator: " ") {
        let kv = pair.split(separator: "=", maxSplits: 1)
        if kv.count == 2 { values[String(kv[0])] = String(kv[1]) }
      }
      guard let m = values["mem"].flatMap(Int.init), let p = values["peak"].flatMap(Int.init), let l = values["longest"].flatMap(Double.init),
            let h = values["hangs"].flatMap(Int.init), let s = values["shown"].flatMap(Int.init)
      else { return nil }
      memory = m
      peak = p
      longest = l
      hangs = h
      shown = s
    }
  }

  private var healthLabel: XCUIElement { app.staticTexts.matching(identifier: "health").firstMatch }

  private func health() -> Health? {
    guard healthLabel.exists else { return nil }
    return Health(healthLabel.label)
  }

  private func say(_ text: String) {
    print("SOAK \(text)")
    log.append(text)
  }

  /// The app still there, its main thread never held more than two seconds.
  private func checkAlive(_ after: String, _ step: Int) {
    if app.state != .runningForeground {
      say("gone after \(after), step \(step)")
      XCTFail("the app is gone (\(app.state.rawValue)) after \(after), step \(step), seed \(random.seed): a crash? See ~/Library/Logs/DiagnosticReports")
    }
  }

  // MARK: actions

  /// Buttons only: XCTest answers a query inside the app, on its main thread, and a query of every element of any type took
  /// seconds there (once ten), which the watchdog counts as the app not answering.
  private func id(_ identifier: String) -> XCUIElement { app.buttons[identifier] }
  private func at(_ x: Double, _ y: Double) -> XCUICoordinate { app.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y)) }

  private var viewerOpen: Bool { app.buttons["Back"].exists }
  private var searching: Bool { id("search-close").exists }
  private var selecting: Bool { id("clear-selection").exists }

  /// One thing a person might do next, given where the app is.
  private func act() -> String {
    // A page over the photos hides the label: the viewer with its controls hidden (zoomed, or tapped away).
    // As a person would: a double tap takes a zoomed photo back, a tap brings the controls.
    if !healthLabel.exists && !viewerOpen {
      switch random.next(3) {
      case 0:
        at(0.5, 0.5).doubleTap()
        Thread.sleep(forTimeInterval: 0.6)
      default: break
      }
      at(0.5, 0.3).tap()
      if app.buttons["Back"].waitForExistence(timeout: 1.5) {
        app.buttons["Back"].tap()
        return "viewer: controls back, close"
      }
      app.swipeDown(velocity: .fast)
      return "covered: swipe down"
    }
    if viewerOpen {
      switch random.next(5) {
      case 0: app.swipeLeft()
        return "viewer: next"
      case 1: app.swipeRight()
        return "viewer: previous"
      case 2: app.windows.firstMatch.pinch(withScale: 2.5, velocity: 4)
        return "viewer: zoom"
      default: app.buttons["Back"].tap()
        return "viewer: close"
      }
    }
    if searching {
      switch random.next(3) {
      case 0: app.swipeUp()
        return "search: scroll"
      default: id("search-close").tap()
        return "search: close"
      }
    }
    if selecting {
      switch random.next(3) {
      case 0: app.swipeUp()
        return "select: scroll"
      default: id("clear-selection").tap()
        return "select: clear"
      }
    }
    switch random.next(14) {
    case 0, 1: app.swipeUp()
      return "scroll down"
    case 2: app.swipeDown()
      return "scroll up"
    case 3: app.swipeUp(velocity: .fast)
      return "fling down"
    case 4: app.swipeDown(velocity: .fast)
      return "fling up"
    case 5: app.windows.firstMatch.pinch(withScale: 0.5, velocity: -1.5)
      return "pinch out"
    case 6: app.windows.firstMatch.pinch(withScale: 1.8, velocity: 1.5)
      return "pinch in"
    case 7, 8:
      at(0.3 + 0.4 * random.unit(), 0.35 + 0.3 * random.unit()).tap()
      return "open a photo"
    case 9:
      at(0.5, 0.5).press(forDuration: 0.8)
      return "select a photo"
    case 10:
      let mode = ["grouping-years", "grouping-months", "grouping-all"][random.next(3)]
      let e = id(mode)
      if e.exists && e.isHittable { e.tap() }
      return mode
    case 11:
      let search = app.tabBars.buttons["Search"]
      if search.exists { search.tap() }
      return "search: open"
    default:
      let tabs = app.tabBars.buttons.allElementsBoundByIndex.filter { $0.isHittable && $0.label != "Search" }
      guard !tabs.isEmpty else { return "no tabs" }
      let tab = random.next(3) == 0 ? tabs[random.next(tabs.count)] : (tabs.first { $0.label == "Photos" } ?? tabs[0])
      let name = tab.label
      tab.tap()
      return "tab \(name)"
    }
  }

  // MARK: the soak

  func testSoak() throws {
    guard let minutes = Self.number("SOAK_MINUTES") else { throw XCTSkip("SOAK_MINUTES is not set") }
    let seed = Self.env["SOAK_SEED"].flatMap(UInt64.init) ?? UInt64.random(in: 1...999_999)
    random = Seeded(seed)
    let growth = Self.number("SOAK_GROWTH_MB") ?? 120, peakLimit = Self.number("SOAK_PEAK_MB")
    say("seed \(seed), \(minutes) min, growth bound \(Int(growth)) MB, peak bound \(peakLimit.map { "\(Int($0)) MB" } ?? "none")")
    launch()
    XCTAssertTrue(healthLabel.waitForExistence(timeout: 30), "no health label: launched without -health?")
    let began = Date(), end = began.addingTimeInterval(minutes * 60)
    var samples: [(t: Double, h: Health)] = []
    var nextSample = began
    var step = 0
    while Date() < end {
      step += 1
      let did = act()
      checkAlive(did, step)
      if Date() >= nextSample {
        // A page over the photos (the viewer) hides the label from the tree: read it once that page has gone.
        guard let h = health() else {
          if Date().timeIntervalSince(nextSample) > 120 {
            let shot = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
            shot.lifetime = .keepAlways
            add(shot)
            XCTFail("a page over the photos that nothing took away for two minutes, by step \(step) (\(did)), seed \(seed)")
            return
          }
          continue
        }
        nextSample = Date().addingTimeInterval(15)
        let t = Date().timeIntervalSince(began)
        samples.append((t, h))
        say(String(format: "t=%.0f step=%d mem=%d peak=%d longest=%.2f hangs=%d last=%@", t, step, h.memory, h.peak, h.longest, h.hangs, did))
        if h.hangs > 0 { XCTFail("the main thread did not answer for \(h.longest) s, by step \(step) (\(did)), seed \(seed)") }
        if let peakLimit, Double(h.peak) > peakLimit { XCTFail("\(h.peak) MB at most, over \(Int(peakLimit)), seed \(seed)") }
      }
    }
    let verdict = Self.growth(samples.map { ($0.t, $0.h.memory) }, total: minutes * 60)
    say("steps \(step), \(verdict.text)")
    if let by = verdict.by, Double(by) > growth { XCTFail("the footprint grew by \(by) MB (\(verdict.text)), seed \(seed)") }
  }

  /// From the median after the warm-up (the first fifth, at least a minute) to the median of the last fifth.
  static func growth(_ samples: [(t: Double, mb: Int)], total: Double) -> (by: Int?, text: String) {
    let warm = max(60, total / 5)
    let after = samples.filter { $0.t >= warm }
    let early = after.filter { $0.t < warm + total / 5 }.map(\.mb), late = after.filter { $0.t >= total * 0.8 }.map(\.mb)
    guard !early.isEmpty, !late.isEmpty else { return (nil, "too short to tell growth (\(samples.count) samples)") }
    func median(_ a: [Int]) -> Int { a.sorted()[a.count / 2] }
    let (a, b) = (median(early), median(late))
    return (b - a, "after warm-up \(a) MB, at the end \(b) MB, most \(samples.map(\.mb).max() ?? 0) MB")
  }

  // MARK: killed and started again

  func testRelaunch() throws {
    guard let count = Self.number("RELAUNCHES").map(Int.init) else { throw XCTSkip("RELAUNCHES is not set") }
    let seed = Self.env["SOAK_SEED"].flatMap(UInt64.init) ?? UInt64.random(in: 1...999_999)
    random = Seeded(seed)
    say("relaunch seed \(seed), \(count) times")
    for n in 1...count {
      launch()
      if random.next(3) == 0 {
        // While it still starts.
        let wait = random.unit() * 1.5
        Thread.sleep(forTimeInterval: wait)
        checkAlive("starting", n)
        say(String(format: "%d killed %.2f s after the launch returned", n, wait))
      } else {
        let shown = photosShown(within: 30)
        guard let h = shown else {
          XCTFail("launch \(n) showed no photos within 30 s, seed \(seed): \(healthLabel.exists ? healthLabel.label : "no label")")
          return
        }
        var did: [String] = []
        for _ in 0..<random.next(4) {
          did.append(relaunchAct())
          checkAlive(did.last ?? "", n)
        }
        let wait = random.unit() * 2
        Thread.sleep(forTimeInterval: wait)
        checkAlive("waiting", n)
        say(String(format: "%d up with %d photos, mem=%d; %@; killed after %.2f s", n, h.shown, h.memory, did.joined(separator: ", "), wait))
      }
      app.terminate()
    }
    launch()
    XCTAssertNotNil(photosShown(within: 30), "after \(count) kills the app came up without photos, seed \(seed)")
    say("came up after \(count) kills")
  }

  /// No tab or search: the page it comes back to is the photos'.
  private func relaunchAct() -> String {
    if viewerOpen {
      app.buttons["Back"].tap()
      return "viewer: close"
    }
    switch random.next(5) {
    case 0: app.swipeUp(velocity: .fast)
      return "fling"
    case 1: at(0.5, 0.5).tap()
      return "open a photo"
    case 2: app.windows.firstMatch.pinch(withScale: 0.5, velocity: -1.5)
      return "pinch out"
    case 3:
      let e = id(["grouping-years", "grouping-months", "grouping-all"][random.next(3)])
      if e.exists && e.isHittable { e.tap() }
      return "grouping"
    default: app.swipeUp()
      return "scroll"
    }
  }

  private func photosShown(within seconds: TimeInterval) -> Health? {
    let end = Date().addingTimeInterval(seconds)
    while Date() < end {
      if let h = health(), h.shown > 0 { return h }
      Thread.sleep(forTimeInterval: 0.25)
    }
    return nil
  }

  // MARK: the parts that are logic

  func testTheHealthLabelReads() {
    let h = Health("mem=312 peak=420 longest=0.21 hangs=1 shown=24")
    XCTAssertEqual(h?.memory, 312)
    XCTAssertEqual(h?.peak, 420)
    XCTAssertEqual(h?.longest, 0.21)
    XCTAssertEqual(h?.hangs, 1)
    XCTAssertEqual(h?.shown, 24)
    XCTAssertNil(Health("starting"))
  }

  func testGrowthIsFromAfterTheWarmUpToTheEnd() {
    // Ten minutes, a sample every 15 s: up to 400 MB in the first two minutes, then flat, then 150 MB more at the end.
    let flat = stride(from: 0.0, to: 600, by: 15).map { t in (t: t, mb: t < 120 ? 200 + Int(t) : t >= 480 ? 450 : 300) }
    XCTAssertEqual(Self.growth(flat, total: 600).by, 150)
    let steady = stride(from: 0.0, to: 600, by: 15).map { t in (t: t, mb: t < 120 ? 200 + Int(t) : 300) }
    XCTAssertEqual(Self.growth(steady, total: 600).by, 0, "the warm-up is not growth")
    XCTAssertNil(Self.growth([(0, 100)], total: 30).by)
  }

  func testTheSeedPlaysTheSameRunAgain() {
    var a = Seeded(42), b = Seeded(42), c = Seeded(43)
    let first = (0..<20).map { _ in a.next(14) }
    XCTAssertEqual(first, (0..<20).map { _ in b.next(14) })
    XCTAssertNotEqual(first, (0..<20).map { _ in c.next(14) })
    XCTAssertTrue(first.allSatisfy { (0..<14).contains($0) })
  }
}

/// SplitMix64: the same numbers from the same seed, on any machine.
struct Seeded {
  let seed: UInt64
  private var state: UInt64

  init(_ seed: UInt64) {
    self.seed = seed
    state = seed
  }

  mutating func raw() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }

  mutating func next(_ n: Int) -> Int { Int(raw() % UInt64(n)) }
  mutating func unit() -> Double { Double(raw() >> 11) / Double(1 << 53) }
}
