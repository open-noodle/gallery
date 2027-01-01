import XCTest

/// Without XCTest's wait after a touch until nothing moves any more, up to two seconds that would be measured with what is waited for.
/// XCTest has a switch for it that is not in its headers: without it there is no measurement.
@MainActor func atOnce(_ act: () -> Void) {
  let process: AnyClass? = NSClassFromString("XCUIApplicationProcess")
  let skips = NSSelectorFromString("shouldSkipPostEventQuiescence")
  guard let method = process.flatMap({ class_getInstanceMethod($0, skips) }) else { return XCTFail("this XCTest cannot tap without waiting") }
  let yes: @convention(block) (AnyObject) -> Bool = { _ in true }
  let before = method_setImplementation(method, imp_implementationWithBlock(yes))
  defer { method_setImplementation(method, before) }
  act()
}

/// The app that ships over 200,000 photos on a real server, touched as a user would: `gallery-android/tools/realbench/ios.py`, which starts the server
/// and installs the build. `testFirstSync` signs in; the others go on from there, and each says what it reached. It measures builds
/// it was not made with, so it knows the app by what is on the screen only.
@MainActor final class RealAppTests: XCTestCase {
  private let app = XCUIApplication(bundleIdentifier: "de.opennoodle.gallery.preview")
  private let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
  private let given = ProcessInfo.processInfo.environment
  private let newest = 2026, oldest = 2007
  private var scrubTop = 0.0
  private var passes: [[Double]] = []
  /// Every tenth photo is a favorite; 300 pictures share the names.
  private let favorites = 20_000, named = 1...667

  override func setUp() async throws {
    continueAfterFailure = false
    try XCTSkipIf(given["REALBENCH_URL"] == nil, "not asked for")
    XCUIDevice.shared.orientation = .portrait
    try await requireFast(wait: 600)
    app.launchArguments = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
  }

  override func tearDown() async throws { try await requireFast(wait: 0) }

  /// A device that saves power or is too warm is slower than it is. One that is warm from the last journey gets time to cool.
  private func requireFast(wait: TimeInterval) async throws {
    let device = ProcessInfo.processInfo
    let end = Date().addingTimeInterval(wait)
    while device.thermalState.rawValue >= ProcessInfo.ThermalState.serious.rawValue, Date() < end { try await Task.sleep(nanoseconds: 5_000_000_000) }
    keep(["state": ["thermal": device.thermalState.rawValue, "lowPower": device.isLowPowerModeEnabled]])
    XCTAssertFalse(device.isLowPowerModeEnabled, "Low Power Mode is on")
    XCTAssertLessThan(device.thermalState.rawValue, ProcessInfo.ThermalState.serious.rawValue, "the device is too warm")
  }

  // MARK: The journeys

  func testFirstSync() throws {
    app.launch()
    type("address", given["REALBENCH_URL"]!)
    tap("next")
    answerAlerts(until: any("email"))
    type("email", given["REALBENCH_EMAIL"]!)
    let password = app.secureTextFields["password"].firstMatch
    XCTAssertTrue(password.waitToExist(timeout: 10), seen("password"))
    password.tapWhenStill()
    password.typeText(given["REALBENCH_PASSWORD"]!)
    tap("login")
    let sent = Date()
    answerAlerts(until: app.tabBars.firstMatch)
    let line = any("sync-line")
    XCTAssertTrue(line.waitForExistence(timeout: 30), seen("sync-line"))
    // Gone for three seconds: it also goes between two parts of a sync.
    var goneAt: Date?
    while goneAt.map({ Date().timeIntervalSince($0) < 3 }) ?? true {
      if line.exists { goneAt = nil } else if goneAt == nil { goneAt = Date() }
      XCTAssertLessThan(Date().timeIntervalSince(sent), 900, "the sync did not end")
      Thread.sleep(forTimeInterval: 0.1)
    }
    refuseToSavePassword()
    keep(["syncMs": goneAt!.timeIntervalSince(sent) * 1000])
    toTop()
    scrub(to: 1)
    XCTAssertEqual(year(), oldest, "the oldest photos are there")
  }

  func testColdStart() {
    app.terminate()
    measure(metrics: [XCTApplicationLaunchMetric(waitUntilResponsive: false)], options: options(10)) {
      app.launch()
    }
    XCTAssertTrue(photo.waitToExist(timeout: 20), seen("photo"))
  }

  func testTimelineFling() {
    journey {
      let before = photo.label
      for _ in 0..<6 { fling(down: true) }
      XCTAssertNotEqual(photo.label, before, "the photos moved")
      for _ in 0..<2 { fling(down: false) }
    }
  }

  func testTimelineScrub() {
    journey {
      scrub(to: 0.5)
      XCTAssertLessThan(year(), newest - 5, "halfway")
      scrub(from: 0.5, to: 0)
      XCTAssertGreaterThan(year(), newest - 2, "back up")
    }
  }

  func testPhotoAndDetails() {
    journey {
      photo.tap()
      XCTAssertTrue(button("Details").waitForExistence(timeout: 10), seen("Details"))
      button("Details").tapWhenStill()
      XCTAssertTrue(any("details-day").waitForExistence(timeout: 10), seen("details-day"))
      let tags = app.staticTexts["Tags"].firstMatch
      for _ in 0..<8 where !(tags.exists && tags.isHittable) { drag(from: 0.8, to: 0.45, speed: 1500) }
      XCTAssertTrue(tags.exists, seen("Tags"))
      button("Back").tap()
      XCTAssertTrue(button("Share").waitForExistence(timeout: 10), seen("Share"))
      let first = texts()
      for _ in 0..<3 {
        let at = app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.8, dy: 0.5))
        at.press(
          forDuration: 0.02, thenDragTo: app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: 0.5)),
          withVelocity: 2000, thenHoldForDuration: 0)
      }
      XCTAssertNotEqual(texts(), first, "another photo")
      button("Back").tap()
      XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 10), seen("tab bar"))
    }
  }

  func testSearchFilter() {
    var waited: [Double] = []
    journey {
      openSearch()
      tap("search-filters")
      let widget = any("widget-favorites")
      XCTAssertTrue(widget.waitToExist(timeout: 10), seen("widget-favorites"))
      widget.waitUntilStill()
      waited.append(timed(any("filters-show"), { $0 == self.favorites }) { widget.tap() })
      tap("filters-show")
      XCTAssertTrue(photo.waitForExistence(timeout: 10), seen("photo"))
      flingPhotos(3)
    }
    keep(["resultsMs": waited])
  }

  func testSearchName() {
    var waited: [Double] = []
    journey {
      openSearch()
      // Unlike Android, iOS has names on the Filters page only.
      tap("search-filters")
      let field = any("widget-text-field")
      for _ in 0..<6 where !(field.exists && field.isHittable) { drag(from: 0.7, to: 0.4, speed: 1000) }
      tap("widget-text-input")
      XCTAssertTrue(button("Filename").waitToExist(timeout: 10), seen("Filename"))
      button("Filename").tapWhenStill()
      type("widget-text-field", "IMG_0123")
      waited.append(timed(any("filters-show"), { self.named.contains($0) }) { app.typeText("\n") })
      tap("filters-show")
      XCTAssertTrue(photo.waitForExistence(timeout: 10), seen("photo"))
    }
    keep(["resultsMs": waited])
  }

  func testMap() {
    timedJourney { times in
      openCollections()
      reach(button("Map"))
      times.time("mapMs") { button("Map").tap() } until: { marker.exists }
      let map = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Map' AND elementType != %d", XCUIElement.ElementType.button.rawValue)).firstMatch
      XCTAssertTrue(map.exists, seen("Map"))
      let whole = marker.label
      for _ in 0..<3 { map.pinch(withScale: 1.7, velocity: 3) }
      for (from, to) in [(0.8, 0.3), (0.3, 0.8), (0.8, 0.3)] {
        point(from, 0.35).press(forDuration: 0.02, thenDragTo: point(to, 0.35), withVelocity: 1500, thenHoldForDuration: 0)
        Thread.sleep(forTimeInterval: 0.7)
      }
      // Here and not before: the markers follow a moment after the map.
      XCTAssertNotEqual(marker.exists ? marker.label : "", whole, "the map came closer")
      for _ in 0..<3 { map.pinch(withScale: 0.6, velocity: -3) }
      XCTAssertTrue(marker.waitForExistence(timeout: 10), seen("marker"))
    }
  }

  func testPlace() {
    timedJourney { times in
      openCollections()
      reach(button("Places"))
      let row = app.cells.element(boundBy: 1)
      times.time("placesMs") { button("Places").tap() } until: { app.navigationBars["Places"].exists && row.exists }
      for _ in 0..<2 { fling(down: true) }
      toListTop(app.cells)
      // Home, with half of all photos.
      let place = app.cells.containing(NSPredicate(format: "label BEGINSWITH 'Berlin'")).firstMatch
      reach(place, tries: 30)
      XCTAssertFalse(photo.exists, "a photo before the page with it")
      times.time("placeMs") { place.tap() } until: { photo.exists }
      flingPhotos(2)
    }
  }

  func testPeople() {
    timedJourney { times in
      openCollections()
      reach(button("People"))
      let people = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Person '"))
      times.time("peopleMs") { button("People").tap() } until: { app.navigationBars["People"].exists && people.firstMatch.exists }
      for _ in 0..<3 { fling(down: true) }
      toListTop(people)
      let person = people.matching(NSPredicate(format: "label BEGINSWITH 'Person 001'")).firstMatch
      reach(person)
      XCTAssertFalse(photo.exists, "a photo before the page with it")
      times.time("personMs") { person.tap() } until: { photo.exists }
      flingPhotos(2)
    }
  }

  func testAlbum() { collection(tab: "Albums", "album", named: "Album 01") }

  func testSpace() { collection(tab: "Spaces", "space", named: "Space 01") }

  /// A list of them, then the one with ten thousand photos or more.
  private func collection(tab: String, _ identifier: String, named name: String) {
    timedJourney { times in
      let all = app.descendants(matching: .any).matching(identifier: identifier)
      times.time("\(identifier)sMs") { app.tabBars.buttons[tab].firstMatch.tap() } until: { all.firstMatch.exists }
      fling(down: true)
      fling(down: false)
      let big = all.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
      reach(big, tries: 30)
      XCTAssertFalse(photo.exists, "a photo before the page with it")
      times.time("\(identifier)Ms") { big.tap() } until: { photo.exists }
      flingPhotos(4)
    }
  }

  func testMemories() {
    timedJourney { times in
      let card = any("memory-card")
      XCTAssertTrue(card.waitToExist(timeout: 15), seen("memory-card"))
      times.time("memoryMs") { card.tap() } until: { any("memory-photo").exists }
      let shown = any("memory-photo").value as? String
      // It goes on by itself, and then by hand.
      Thread.sleep(forTimeInterval: 8)
      for _ in 0..<3 {
        point(0.85, 0.5).tap()
        Thread.sleep(forTimeInterval: 0.8)
      }
      XCTAssertNotEqual(any("memory-photo").value as? String, shown, "the memory went on")
      tap("memory-close")
      XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 10), seen("tab bar"))
    }
  }

  func testLibraryPages() {
    timedJourney { times in
      for (name, row) in [("favorites", "quick-favorites"), ("trash", "library-trash")] {
        openCollections()
        reach(any(row))
        XCTAssertFalse(photo.exists, "a photo before the page with it")
        times.time("\(name)Ms") { any(row).tap() } until: { photo.exists }
        flingPhotos(2)
      }
      openCollections()
      reach(any("library-folders"))
      times.time("foldersMs") { any("library-folders").tap() } until: { any("folder-row").exists }
      // The server's own folders: one in another down to the photos.
      for _ in 0..<8 where !any("folder-photo").exists {
        any("folder-row").tapWhenStill()
        screenStill(upTo: 2)
      }
      XCTAssertTrue(any("folder-photo").exists, seen("folder-photo"))
      // How many there are in one is not known.
      for _ in 0..<2 { fling(down: true) }
    }
  }

  // MARK: How they are measured

  private func options(_ passes: Int) -> XCTMeasureOptions {
    let options = XCTMeasureOptions()
    // XCTest runs one more, the first, and does not count it.
    options.iterationCount = given["REALBENCH_PASSES"].flatMap(Int.init) ?? passes
    return options
  }

  /// Each pass from the newest photos in a process of its own, which is not measured.
  private func journey(_ act: () -> Void) {
    let options = options(5)
    options.invocationOptions = [.manuallyStart, .manuallyStop]
    // Not XCTHitchMetric: it says 0 for the app of another target, also where Instruments sees late frames.
    measure(metrics: [XCTMemoryMetric(application: app), XCTCPUMetric(application: app)], options: options) {
      app.launch()
      toTop()
      startMeasuring()
      let start = Date().timeIntervalSince1970
      act()
      passes.append([start, Date().timeIntervalSince1970])
      stopMeasuring()
    }
    // For tools/realbench/ios.py, which finds the frames that came late in them.
    keep(["passes": passes])
  }

  /// What the user waits for in a journey, by name, each pass.
  @MainActor private final class Times {
    var all: [String: [Double]] = [:]
    let missing: (String) -> String
    init(_ missing: @escaping (String) -> String) { self.missing = missing }

    /// From the touch to `there`. Making the touch and looking at the screen take XCTest a third of a second or so, which is in it.
    func time(_ name: String, _ act: () -> Void, until there: () -> Bool) {
      let start = Date()
      atOnce(act)
      while !there() {
        guard Date().timeIntervalSince(start) < 30 else { return XCTFail("\(name): \(missing("what it opens"))") }
      }
      all[name, default: []].append(Date().timeIntervalSince(start) * 1000)
    }
  }

  private func timedJourney(_ act: (Times) -> Void) {
    let times = Times(seen)
    journey { act(times) }
    keep(times.all)
  }

  /// From the touch to an answer that is accepted, as `Times.time`.
  private func timed(_ answer: XCUIElement, _ accept: (Int) -> Bool, _ act: () -> Void) -> Double {
    let start = Date()
    atOnce(act)
    var said = ""
    while Date().timeIntervalSince(start) < 20 {
      said = answer.exists ? answer.label : ""
      if let count = Int(said.filter(\.isNumber)), accept(count) { return Date().timeIntervalSince(start) * 1000 }
    }
    XCTFail("last \"\(said)\"; \(seen("the expected number"))")
    return 0
  }

  private func keep(_ measured: [String: Any]) {
    let kept = XCTAttachment(data: try! JSONSerialization.data(withJSONObject: measured), uniformTypeIdentifier: "public.json")
    kept.name = "realbench"
    kept.lifetime = .keepAlways
    add(kept)
  }

  // MARK: The app

  private func any(_ identifier: String) -> XCUIElement {
    app.descendants(matching: .any).matching(identifier: identifier).firstMatch
  }

  /// All that is written on the screen: the viewer says the photo's day and time.
  private func texts() -> [String] { app.staticTexts.allElementsBoundByIndex.map(\.label) }

  private func button(_ label: String) -> XCUIElement { app.buttons[label].firstMatch }

  private var photo: XCUIElement {
    app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, '")).firstMatch
  }

  /// What is not where it should be fails with what is there: a gesture into nothing would be a very fast one.
  private func seen(_ missing: String) -> String { "no \(missing); \(app.debugDescription.prefix(12_000))" }

  private func tap(_ identifier: String) {
    let element = any(identifier)
    XCTAssertTrue(element.waitToExist(timeout: 15), seen(identifier))
    element.tapWhenStill()
  }

  private func type(_ identifier: String, _ text: String) {
    tap(identifier)
    any(identifier).typeText(text)
  }

  private func year() -> Int {
    XCTAssertTrue(photo.waitToExist(timeout: 15), seen("photo"))
    // The app leaves out the year that it is now.
    let label = photo.label
    let found = label.range(of: #"\b(19|20)\d\d\b"#, options: .regularExpression)
    return found.flatMap { Int(label[$0]) } ?? Calendar.current.component(.year, from: Date())
  }

  /// The local network is what the server is reached over. The photos of the device are nobody's business here: never allowed.
  private func answerAlerts(until there: XCUIElement) {
    var triesLeft = 3
    let end = Date().addingTimeInterval(60)
    while !there.exists || springboard.alerts.firstMatch.exists {
      XCTAssertLessThan(Date(), end, seen("next page"))
      let alert = springboard.alerts.firstMatch
      if alert.exists {
        let isNetwork = alert.label.localizedCaseInsensitiveContains("local network") || alert.label.localizedCaseInsensitiveContains("lokalen Netzwerk")
        let answers = alert.buttons.allElementsBoundByIndex
        let refuse = answers.first { ["Don’t Allow", "Don't Allow", "Nicht erlauben"].contains($0.label) }
        let allow = answers.first { ["Allow", "OK", "Erlauben"].contains($0.label) }
        guard let answer = isNetwork ? allow : refuse else { return XCTFail("cannot answer \(alert.debugDescription)") }
        answer.tap()
      } else if app.alerts["Connection not encrypted"].exists {
        // The throwaway server, with a password made for this run.
        app.alerts.buttons["Continue"].firstMatch.tap()
      } else if any("problem").exists, any("next").isHittable, triesLeft > 0 {
        // v6.1.0 says that it may not use the local network while iOS still asks, and does not try again when it may.
        triesLeft -= 1
        any("next").tap()
      }
      Thread.sleep(forTimeInterval: 0.2)
    }
  }

  /// iOS offers to keep the password; the device's owner has no use for it.
  private func refuseToSavePassword() {
    let end = Date().addingTimeInterval(5)
    while Date() < end {
      for shows in [app, springboard] {
        let no = shows.buttons.matching(NSPredicate(format: "label IN {'Not Now', 'Nicht jetzt', 'Jetzt nicht'}")).firstMatch
        if no.exists { return no.tap() }
      }
      Thread.sleep(forTimeInterval: 0.2)
    }
  }

  private func toTop() {
    let end = Date().addingTimeInterval(30)
    while year() != newest {
      XCTAssertLessThan(Date(), end, "not at the top: \(photo.label)")
      app.tabBars.buttons["Library"].firstMatch.tap()
      screenStill(upTo: 2)
    }
    screenStill(upTo: 3)
  }

  /// The first page of the Collections tab, from its top.
  private func openCollections() {
    let tab = app.tabBars.buttons["Collections"].firstMatch
    XCTAssertTrue(tab.waitToExist(timeout: 10), seen("Collections"))
    // Again: back from a page in it, and then to its top.
    for _ in 0..<3 {
      tab.tap()
      screenStill(upTo: 2)
      if app.navigationBars["Collections"].exists { return }
    }
    XCTFail(seen("Collections"))
  }

  /// A page's row or button that may be further down, or above.
  /// On a page of many photos that has just opened.
  private func flingPhotos(_ times: Int) {
    let before = photo.label
    for _ in 0..<times { fling(down: true) }
    XCTAssertNotEqual(photo.label, before, "the photos moved")
  }

  /// Flings a list back until its first row stays where it is.
  private func toListTop(_ rows: XCUIElementQuery) {
    func first() -> String { rows.firstMatch.exists ? "\(rows.firstMatch.label) \(rows.firstMatch.frame)" : "" }
    for _ in 0..<20 {
      let before = first()
      fling(down: false)
      rows.firstMatch.waitUntilStill()
      if first() == before { return }
    }
    XCTFail("the list does not end")
  }

  private func reach(_ element: XCUIElement, tries: Int = 12) {
    let inside = app.windows.firstMatch.frame.insetBy(dx: 0, dy: 130)
    for turn in 0..<tries where !(element.exists && element.isHittable && inside.contains(CGPoint(x: inside.midX, y: element.frame.midY))) {
      let isAbove = element.exists && element.frame.midY < inside.minY
      if isAbove || turn > tries / 2 && !element.exists { drag(from: 0.4, to: 0.7, speed: 1500) } else { drag(from: 0.7, to: 0.4, speed: 1500) }
      Thread.sleep(forTimeInterval: 0.5)
    }
    XCTAssertTrue(element.exists, seen("\(element)"))
    element.waitUntilStill()
  }

  private func point(_ x: Double, _ y: Double) -> XCUICoordinate {
    app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: x, dy: y))
  }

  /// Photos on the map: how many are in one place is said with it.
  private var marker: XCUIElement { app.descendants(matching: .any).matching(NSPredicate(format: "label ENDSWITH ' items'")).firstMatch }

  private func openSearch() {
    XCTAssertTrue(app.tapSearchInBar(), seen("Search"))
    XCTAssertTrue(any("search-field").waitToExist(timeout: 10), seen("search-field"))
  }

  private func drag(from: Double, to: Double, speed: Double) {
    let window = app.windows.firstMatch
    window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: from)).press(
      forDuration: 0.02, thenDragTo: window.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: to)),
      withVelocity: XCUIGestureVelocity(rawValue: speed), thenHoldForDuration: 0)
  }

  private func fling(down: Bool) {
    if down { drag(from: 0.8, to: 0.25, speed: 4000) } else { drag(from: 0.25, to: 0.8, speed: 4000) }
    Thread.sleep(forTimeInterval: 0.9)
  }

  /// Holds the handle at the edge and lets go of it `to` of the way down. It shows itself once the list moves and goes soon after, so
  /// where it will be is found out before: it is where the photos are in the list, `from` of the way down.
  private func scrub(from: Double = 0, to: Double) {
    let window = app.windows.firstMatch
    let size = window.frame.size
    // Scrubber.swift: from a little under the header to 190 above the bottom.
    // Memories stand above the photos and scroll with them.
    if from == 0 {
      let card = any("memory-card")
      scrubTop = min(photo.frame.minY, card.exists ? card.frame.minY : .infinity) + 24
    }
    let top = scrubTop, bottom = size.height - 190
    let origin = window.coordinate(withNormalizedOffset: .zero)
    func handle(_ part: Double) -> XCUICoordinate { origin.withOffset(CGVector(dx: size.width - 14, dy: top + (bottom - top) * part)) }
    let start = handle(from), end = handle(to)
    drag(from: 0.5, to: 0.42, speed: 800)
    start.press(forDuration: 0.15, thenDragTo: end, withVelocity: 300, thenHoldForDuration: 0.3)
  }
}
