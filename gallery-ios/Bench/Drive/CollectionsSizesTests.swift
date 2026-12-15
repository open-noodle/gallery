import XCTest

/// The Collections page's sections at every size (#1425), against a server of `gallery-android/tools/testserver.sh`: the
/// installed GalleryPreview app, driven from outside, with a stored layout handed in at launch through the launch arguments'
/// `settings`, which stand above what the app keeps. Skipped unless the run names the server (`TEST_RUNNER_COLLECTIONS_SERVER`);
/// `TEST_RUNNER_COLLECTIONS_SHOTS`, a folder of the Mac's, keeps a screenshot of each layout.
final class CollectionsSizesTests: XCTestCase {
  private let app = XCUIApplication(bundleIdentifier: "de.opennoodle.gallery.preview")

  override func setUp() {
    continueAfterFailure = false
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  /// Pinned at medium, and every section that has a small size at small.
  private static let small = layout([
    ("pinned", "medium"), ("albums", "small"), ("spaces", "small"), ("favorites", "tile"), ("videos", "tile"), ("recentlyAdded", "tile"), ("people", "small"), ("places", "small"),
    ("memories", "small"),
  ])

  /// Every section that has a large size at large.
  private static let large = layout([
    ("pinned", "row"), ("albums", "large"), ("spaces", "large"), ("favorites", "tile"), ("videos", "tile"), ("recentlyAdded", "tile"), ("people", "large"), ("places", "medium"),
    ("memories", "large"),
  ])

  /// Every section that has an extra large size at extra large: Places a map as tall as the rest.
  private static let xlarge = layout([
    ("pinned", "row"), ("albums", "xlarge"), ("spaces", "xlarge"), ("favorites", "tile"), ("videos", "tile"), ("recentlyAdded", "tile"), ("people", "xlarge"), ("places", "xlarge"),
    ("memories", "xlarge"),
  ])

  /// `libraryLayout` as the app writes it, Albums and Spaces touched so that the bar does not take them off the page.
  private static func layout(_ widgets: [(String, String)]) -> String {
    let list = widgets.map { #"{"id":"\#($0.0)","size":"\#($0.1)"}"# }.joined(separator: ",")
    return #"{"hidden":[],"touched":["albums","spaces"],"v":1,"widgets":[\#(list)]}"#
  }

  /// The settings the app starts with: those it keeps, with the layout, so that what it may write back while it runs (a page
  /// keeping its zoom, say) is its own settings with nothing but the layout changed; else two pins that every server has.
  /// They come in the launch arguments, which stand above what the app keeps. `tearDown` checks the layout was not kept.
  private func launch(_ layout: String) throws -> String {
    let env = ProcessInfo.processInfo.environment
    guard let server = env["COLLECTIONS_SERVER"], !server.isEmpty else { throw XCTSkip("no test server") }
    kept = Self.keptSettings()
    var settings = kept.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] } ?? [
      "libraryPins": [#"{"photoList":{"_0":"favorites"}}"#, #"{"photoList":{"_0":"videos"}}"#],
      "whatsNewSeen": "99.0.0",
    ]
    settings["libraryLayout"] = layout
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    // An argument's value is read as a property list: quoted, it is the text itself rather than the dictionary it spells.
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    // Their lists are read by their pages, as the untouched page's test does.
    tab("Albums")
    tab("Spaces")
    tab("Collections")
    return server
  }

  private var kept: String?

  /// The layout handed in must not stay: the next run of the untouched page's test would find it.
  override func tearDown() {
    app.terminate()
    guard kept != nil else { return super.tearDown() }
    let now = Self.keptSettings().flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    let was = kept.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    XCTAssertEqual(now?["libraryLayout"] as? String, was?["libraryLayout"] as? String, "the app kept the layout handed in")
    super.tearDown()
  }

  /// The app's settings as it keeps them, read from its preferences in this simulator's folders (the runner's home is one
  /// of the apps' data folders); nil where they cannot be found.
  private static func keptSettings() -> String? {
    let apps = URL(fileURLWithPath: NSHomeDirectory()).deletingLastPathComponent()
    let folders = (try? FileManager.default.contentsOfDirectory(at: apps, includingPropertiesForKeys: nil)) ?? []
    for folder in folders {
      let file = folder.appendingPathComponent("Library/Preferences/de.opennoodle.gallery.preview.plist")
      if let data = try? Data(contentsOf: file),
        let plist = try? PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any],
        let settings = plist["settings"] as? String
      {
        return settings
      }
    }
    return nil
  }

  private func signIn(_ server: String) {
    let address = app.textFields["address"]
    guard address.waitToExist(timeout: 6) else { return }
    address.tapWhenStill()
    address.typeText(server + "\n")
    let email = app.textFields["email"]
    XCTAssertTrue(email.waitToExist(timeout: 15), "the server answered")
    email.tapWhenStill()
    email.typeText("alice@test.local\n")
    app.typeText("password\n")
    let later = app.buttons["Not Now"]
    if later.waitToExist(timeout: 8) { later.tap() }
  }

  private func tab(_ label: String) {
    let button = app.tabBars.buttons[label]
    XCTAssertTrue(button.waitToExist(timeout: 20), "the \(label) tab")
    button.tap()
    settleScreen(2)
  }

  private func shot(_ name: String) {
    guard let folder = ProcessInfo.processInfo.environment["COLLECTIONS_SHOTS"] else { return }
    try? FileManager.default.createDirectory(atPath: folder, withIntermediateDirectories: true)
    settleScreen(2)
    try? XCUIScreen.main.screenshot().pngRepresentation.write(to: URL(fileURLWithPath: "\(folder)/\(name).png"))
  }

  /// The section's widget, scrolled into sight.
  private func section(_ name: String) -> XCUIElement {
    let widget = id("collections-\(name)")
    XCTAssertTrue(widget.waitToExist(timeout: 15), "\(name) on the page")
    var tries = 0
    while !widget.isHittable || widget.frame.maxY > app.windows.firstMatch.frame.maxY - 120, tries < 8 {
      app.swipeUp(velocity: .slow)
      tries += 1
    }
    return widget
  }

  /// Opens the first `identifier` inside `name`'s widget and sees its page come, with a way back and its name (`page`, from
  /// the item's label) in its header or bar; then back to Collections.
  private func open(_ name: String, _ identifier: String, page: (String) -> String = { $0 }) {
    let item = section(name).descendants(matching: .any).matching(identifier: identifier).firstMatch
    XCTAssertTrue(item.waitToExist(timeout: 15), "a \(identifier) in \(name)")
    let title = page(item.label)
    item.tap()
    let back = app.buttons["BackButton"]
    XCTAssertTrue(back.waitToExist(timeout: 15), "\(name): a page opened for \(title)")
    let named = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", title))
      .matching(NSPredicate(format: "elementType == %d OR elementType == %d", XCUIElement.ElementType.staticText.rawValue,
        XCUIElement.ElementType.navigationBar.rawValue)).firstMatch
    XCTAssertTrue(named.waitToExist(timeout: 15), "\(name): the page of \(title)")
    back.tap()
    XCTAssertTrue(back.waitToGo(timeout: 10), "back on Collections from \(title)")
    XCTAssertTrue(id("collections-\(name)").waitToExist(timeout: 10))
    settleScreen(1)
  }

  /// A memory opens over the page, and closes back to it.
  private func openMemory() {
    let card = section("memories").descendants(matching: .any).matching(identifier: "memory-card").firstMatch
    XCTAssertTrue(card.waitToExist(timeout: 15), "a memory in Memories")
    card.tap()
    XCTAssertTrue(id("memory-photo").waitToExist(timeout: 15), "the memory opened")
    id("memory-close").tap()
    XCTAssertTrue(id("memory-photo").waitToGo(timeout: 10), "the memory closed")
    XCTAssertTrue(id("collections-memories").waitToExist(timeout: 10), "back on Collections")
  }

  /// Favorites, Videos and Recently added at their three sizes beyond a tile.
  private static let lists = layout([
    ("pinned", "row"), ("albums", "medium"), ("spaces", "medium"), ("favorites", "strip"), ("videos", "small"),
    ("recentlyAdded", "medium"), ("people", "medium"), ("places", "medium"), ("memories", "medium"),
  ])

  /// Given Favorites a strip, Videos small and Recently added medium, when Collections opens, then each is drawn at its
  /// size (a strip one row of cells high, small two, medium the grid's width) and a tap opens its list.
  func testTheThreeListsTakeTheirSizesAndOpen() throws {
    _ = try launch(Self.lists)
    let favorites = section("favorites"), videos = id("collections-videos"), recent = id("collections-recentlyAdded")
    XCTAssertTrue(videos.waitToExist(timeout: 15) && recent.waitToExist(timeout: 15))
    let cell = 57.0, gap = 9.0
    XCTAssertEqual(favorites.frame.height, cell, accuracy: 1, "a strip is one row")
    XCTAssertEqual(videos.frame.height, 2 * cell + gap, accuracy: 1, "small is two rows")
    XCTAssertEqual(favorites.frame.minY, videos.frame.minY, accuracy: 1, "the strip and small side by side")
    XCTAssertGreaterThan(recent.frame.width, videos.frame.width * 1.8, "medium spans the grid")
    shot("lists")
    favorites.tap()
    XCTAssertTrue(app.buttons["BackButton"].waitToExist(timeout: 15), "Favorites opened")
    XCTAssertTrue(app.navigationBars["Favorites"].waitToExist(timeout: 15), "the Favorites page")
    app.buttons["BackButton"].tap()
    XCTAssertTrue(id("collections-favorites").waitToExist(timeout: 10), "back on Collections")
  }

  /// Given Pinned at medium and Albums, Spaces, People, Places and Memories small, when Collections opens, then each is
  /// there, Pinned spans the page with cards twice the row's, the small ones sit two to a row of four columns, and one item
  /// of each opens its page.
  func testEverySmallSizeDrawsAndOpens() throws {
    _ = try launch(Self.small)
    let pinned = section("pinned"), albums = id("collections-albums"), spaces = id("collections-spaces")
    XCTAssertTrue(albums.waitToExist(timeout: 15) && spaces.waitToExist(timeout: 15))
    shot("small-top")
    let card = pinned.descendants(matching: .any).matching(identifier: "pin-photoList0favorites").firstMatch
    XCTAssertTrue(card.waitToExist(timeout: 10), "Favorites in the row")
    XCTAssertGreaterThan(card.frame.width, 160, "a medium row's card is about twice the row's 86 pt")
    XCTAssertGreaterThan(pinned.frame.width, albums.frame.width * 1.8, "Pinned is a band, Albums a cell")
    XCTAssertEqual(albums.frame.minY, spaces.frame.minY, accuracy: 1, "small Albums and Spaces side by side")
    XCTAssertLessThan(albums.frame.maxX, spaces.frame.minX, "Albums before Spaces")
    XCTAssertEqual(id("collections-people").frame.minY, id("collections-places").frame.minY, accuracy: 1, "People beside Places")
    open("pinned", "pin-photoList0favorites")
    open("albums", "album")
    open("spaces", "space") { String($0.split(separator: ",").first ?? "") }
    open("people", "person")
    _ = section("places")
    shot("small-low")
    open("places", "places-widget") { _ in "Map" }
    openMemory()
  }

  /// Given Albums, Spaces, People and Memories large, when Collections opens, then each spans the grid's four columns inside
  /// the page's margins, one under another on a phone and side by side on a wide screen, and one item of each opens its page.
  func testEveryLargeSizeDrawsAndOpens() throws {
    _ = try launch(Self.large)
    let albums = section("albums")
    shot("large-top")
    let spaces = id("collections-spaces")
    XCTAssertTrue(spaces.waitToExist(timeout: 15))
    XCTAssertEqual(albums.frame.width, spaces.frame.width, accuracy: 1, "both the grid's width")
    XCTAssertFalse(albums.frame.intersects(spaces.frame), "Albums and Spaces apart")
    if app.windows.firstMatch.frame.width < 600 {
      XCTAssertLessThan(albums.frame.maxY, spaces.frame.minY, "four columns on a phone: Spaces under Albums")
    } else {
      XCTAssertEqual(albums.frame.minY, spaces.frame.minY, accuracy: 1, "more columns on a wide screen: Spaces beside Albums")
    }
    XCTAssertGreaterThan(albums.frame.height, 200, "four rows of cells")
    XCTAssertGreaterThanOrEqual(albums.frame.minX - app.windows.firstMatch.frame.minX, 17, "a cell stands inside the margins; a band does not")
    open("albums", "album")
    open("spaces", "space") { String($0.split(separator: ",").first ?? "") }
    open("people", "person")
    _ = section("memories")
    shot("large-low")
    openMemory()
  }
  /// Given every section at extra large, when Collections opens, then each spans the grid's four columns and ten rows (651
  /// points, about what a phone shows between the header and the tab bar), and one item of each opens its page.
  func testEveryExtraLargeSizeDrawsAndOpens() throws {
    _ = try launch(Self.xlarge)
    for name in ["albums", "spaces", "people", "places", "memories"] {
      let widget = section(name)
      XCTAssertEqual(widget.frame.height, 10 * 57 + 9 * 9, accuracy: 1, "\(name): ten rows of cells")
      shot("xlarge-\(name)")
    }
    open("albums", "album")
    open("spaces", "space") { String($0.split(separator: ",").first ?? "") }
    open("people", "person")
    open("places", "places-widget") { _ in "Map" }
    openMemory()
  }

  /// Given Places at small, then large, then extra large, when Collections opens, then its map shows the viewer's photos as
  /// the Map page does, all of them in sight: the map says how many it shows, more than none, and as many at every size.
  func testThePlacesMapShowsEveryPhotoAtEverySize() throws {
    var counts: [String: String] = [:]
    for size in ["small", "large", "xlarge"] {
      _ = try launch(Self.layout([
        ("pinned", "row"), ("albums", "medium"), ("spaces", "medium"), ("favorites", "tile"), ("videos", "tile"),
        ("recentlyAdded", "tile"), ("people", "medium"), ("places", size), ("memories", "medium"),
      ]))
      let map = section("places").descendants(matching: .any).matching(identifier: "places-widget").firstMatch
      XCTAssertTrue(map.waitToExist(timeout: 15), "\(size): the map")
      let photos = NSPredicate(format: "value MATCHES %@", "[1-9][0-9]* photos?")
      waitUntil(photos, map, timeout: 20)
      counts[size] = map.value as? String
      shot("places-\(size)")
    }
    XCTAssertEqual(Set(counts.values).count, 1, "every photo in sight at every size: \(counts)")
  }

  /// Given Places at large, then at extra large, when Collections opens, then its map is a strip at the top, one button that
  /// opens the Map page, and under it the places in the Places page's order, as many as fit and ending the widget, each a
  /// button with its name and how many photos, that opens the place's photos; extra large lists more of them. The title keeps
  /// Map beside it.
  func testPlacesAtItsLargerSizesIsAMapStripOverItsPlaces() throws {
    var rows: [String: Int] = [:]
    for size in ["large", "xlarge"] {
      _ = try launch(Self.layout([
        ("pinned", "row"), ("albums", "medium"), ("spaces", "medium"), ("favorites", "tile"), ("videos", "tile"),
        ("recentlyAdded", "tile"), ("people", "medium"), ("places", size), ("memories", "medium"),
      ]))
      let widget = section("places")
      // The whole widget in sight, for its rows to be counted.
      for _ in 0..<4 where widget.frame.maxY > app.windows.firstMatch.frame.maxY - 90 { app.swipeUp(velocity: .slow) }
      for _ in 0..<3 where widget.frame.minY < 140 { app.swipeDown(velocity: .slow) }
      let strip = widget.descendants(matching: .any).matching(identifier: "places-widget").firstMatch
      XCTAssertTrue(strip.waitToExist(timeout: 15), "\(size): the map strip")
      XCTAssertEqual(strip.label, "Map", "\(size): the strip is one button, the map")
      XCTAssertTrue(widget.buttons["Map"].exists, "\(size): Map beside the title")
      XCTAssertGreaterThanOrEqual(strip.frame.height, 84, "\(size): a strip that reads as a map")

      let places = widget.descendants(matching: .any).matching(identifier: "places-place")
      XCTAssertTrue(places.firstMatch.waitToExist(timeout: 15), "\(size): places under the map")
      let list = places.allElementsBoundByIndex
      rows[size] = list.count
      for place in list {
        XCTAssertGreaterThan(place.frame.minY, strip.frame.maxY - 1, "\(size): \(place.label) under the map")
        XCTAssertLessThanOrEqual(place.frame.maxY, widget.frame.maxY + 1, "\(size): \(place.label) inside the widget")
        XCTAssertTrue((place.value as? String)?.range(of: #"^[1-9][0-9]* photos?$"#, options: .regularExpression) != nil,
          "\(size): \(place.label) says how many photos: \(place.value ?? "nil")")
      }
      XCTAssertEqual(list.map(\.frame.maxY).max() ?? 0, widget.frame.maxY, accuracy: 2, "\(size): the map takes the rest, the last place ends the widget")
      let names = list.map(\.label)
      XCTAssertEqual(names, names.sorted { $0.utf8.lexicographicallyPrecedes($1.utf8) }, "\(size): the Places page's order")
      shot("places-strip-\(size)")
      open("places", "places-place")
      open("places", "places-widget") { _ in "Map" }
    }
    XCTAssertGreaterThan(rows["xlarge"] ?? 0, rows["large"] ?? 0, "extra large lists more places: \(rows)")
  }

  /// Given the Map page opened with the bars folded (Collections scrolled down to Places), when its photos are pulled down,
  /// then the bars unfold (the grouping row and the tab bar) and nothing else moves: the photos' panel keeps its top, and the
  /// map its markers. The panel's photos moved down and the map with them as the bars took their room back.
  func testTheMapPageStaysStillWhileTheBarsFold() throws {
    _ = try launch(Self.layout([
      ("pinned", "row"), ("albums", "medium"), ("spaces", "medium"), ("favorites", "tile"), ("videos", "tile"),
      ("recentlyAdded", "tile"), ("people", "medium"), ("places", "small"), ("memories", "medium"),
    ]))
    let widget = section("places").descendants(matching: .any).matching(identifier: "places-widget").firstMatch
    XCTAssertTrue(widget.waitToExist(timeout: 15), "the Places map")
    widget.tap()
    XCTAssertTrue(app.buttons["BackButton"].waitToExist(timeout: 15), "the Map page opened")
    let markers = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Map marker'"))
    XCTAssertTrue(markers.firstMatch.waitToExist(timeout: 30), "markers on the map")
    let heading = app.staticTexts.matching(NSPredicate(format: "label MATCHES %@", "[1-9][0-9]* photos?")).firstMatch
    XCTAssertTrue(heading.waitToExist(timeout: 20), "the panel's heading")
    let tiles = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, ' OR label BEGINSWITH 'Video, '"))
    XCTAssertTrue(tiles.firstMatch.waitToExist(timeout: 15), "photos in the panel")
    // The grouping row's Years: where it is says whether the bars are folded.
    let years = app.buttons["Years"]
    XCTAssertTrue(years.waitToExist(timeout: 10), "the grouping row")
    settleScreen(3)
    func still() -> [String] {
      ["panel \(Int(heading.frame.minY.rounded()))", "photos \(Int(tiles.firstMatch.frame.minY.rounded()))"] + markers.allElementsBoundByIndex
        .map { "\($0.label) \(Int($0.frame.midX.rounded())),\(Int($0.frame.midY.rounded()))" }.sorted()
    }
    let bar = { Int(years.frame.minY.rounded()) }
    let folded = bar(), before = still()
    shot("map-bars-folded")
    // Pulled down at their top, the photos ask for the bars.
    let window = app.windows.firstMatch.frame, low = heading.frame.maxY + 20
    for _ in 0..<2 {
      app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: window.midX, dy: low))
        .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: window.midX, dy: window.maxY - 40)))
      settleScreen(2)
    }
    settleScreen(2)
    shot("map-bars-open")
    XCTAssertLessThan(bar(), folded - 20, "the bars unfolded")
    XCTAssertEqual(still(), before, "the panel and the map stayed where they were while the bars unfolded")
  }

  /// Given the Map page, when a cluster of photos is tapped, then each tap moves the map closer to it, until it splits or its
  /// photos open: a cluster whose photos share one spot (the test server has such pairs), or at the map's closest, opens
  /// them as a single photo does. A tap that changes nothing fails.
  func testTappingAMapClusterAlwaysGoesCloser() throws {
    _ = try launch(Self.layout([
      ("pinned", "row"), ("albums", "medium"), ("spaces", "medium"), ("favorites", "tile"), ("videos", "tile"),
      ("recentlyAdded", "tile"), ("people", "medium"), ("places", "small"), ("memories", "medium"),
    ]))
    let widget = section("places").descendants(matching: .any).matching(identifier: "places-widget").firstMatch
    XCTAssertTrue(widget.waitToExist(timeout: 15), "the Places map")
    widget.tap()
    XCTAssertTrue(app.buttons["BackButton"].waitToExist(timeout: 15), "the Map page opened")
    let clusters = app.descendants(matching: .any).matching(NSPredicate(format: "label MATCHES %@", ".*, [0-9]+ items"))
    XCTAssertTrue(clusters.firstMatch.waitToExist(timeout: 30), "clusters on the map")
    settleScreen(3)
    let viewer = app.buttons.matching(NSPredicate(format: "label == 'Back' AND identifier != 'BackButton'")).firstMatch
    // The cluster with the fewest photos: the likeliest to be photos at one spot.
    func counts() -> [(String, Int)] {
      clusters.allElementsBoundByIndex.compactMap { e in
        guard let n = Int(e.label.split(separator: " ").dropLast().last ?? "") else { return nil }
        return (e.label, n)
      }
    }
    let label = try XCTUnwrap(counts().min { $0.1 < $1.1 }?.0, "a cluster")
    for step in 0..<12 {
      let target = clusters.matching(NSPredicate(format: "label == %@", label)).firstMatch
      guard target.exists else { return }  // it split: its photos are told apart
      // The map centres on what is tapped, so the marker may stay where it was: the screen tells a tap that moved nothing.
      let before = XCUIScreen.main.screenshot().pngRepresentation
      target.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
      if viewer.waitToExist(timeout: 4) { return }  // its photos opened
      settleScreen(3)
      shot("map-tap-\(step + 1)")
      let moved = XCUIScreen.main.screenshot().pngRepresentation != before
      XCTAssertTrue(moved, "tap \(step + 1) on \(label) changed nothing")
      if !moved { return }
    }
    XCTFail("still a cluster after 12 taps: \(label)")
  }

  /// Given every section at small, then at large, then at extra large, when Collections opens, then each looks as its default size does: the
  /// shelf's title (as tall as the Pinned row's, and no symbol beside it) and the page's own background behind it, no card.
  func testEverySizeKeepsTheShelfsTitleAndThePagesBackground() throws {
    for layout in [Self.small, Self.large, Self.xlarge] {
      _ = try launch(layout)
      let pinned = section("pinned").staticTexts["Pinned"]
      XCTAssertTrue(pinned.waitToExist(timeout: 10), "the Pinned row's title")
      let shelf = pinned.frame.height
      for (name, title) in [("albums", "Albums"), ("spaces", "Spaces"), ("people", "People"), ("places", "Places"), ("memories", "Memories")] {
        let widget = section(name)
        // Clear of the header, whose blur would stand between the widget and the screen.
        for _ in 0..<3 where widget.frame.minY < 140 { app.swipeDown(velocity: .slow) }
        settleScreen(1)
        let heading = widget.buttons.matching(NSPredicate(format: "label == %@", title)).firstMatch
        XCTAssertTrue(heading.exists, "\(name): a title that opens all of it")
        XCTAssertEqual(heading.frame.height, shelf, accuracy: 1, "\(name): the shelf's title, as tall as Pinned's")
        XCTAssertLessThan(heading.frame.minX - widget.frame.minX, 1, "\(name): nothing before the title, no symbol")
        // The widget's top corner beside its title, against the page's margin at the same height.
        let screen = XCUIScreen.main.screenshot().image
        let y = widget.frame.minY + 12
        let corner = Self.pixel(screen, x: widget.frame.maxX - 12, y: y), margin = Self.pixel(screen, x: 4, y: y)
        XCTAssertTrue(zip(corner, margin).allSatisfy { abs($0 - $1) <= 8 }, "\(name): the page behind it, not a card (\(corner) against \(margin))")
      }
      app.terminate()
    }
  }

  /// The colour at a point of the screen, as red, green and blue from 0 to 255.
  private static func pixel(_ image: UIImage, x: CGFloat, y: CGFloat) -> [Int] {
    guard let cg = image.cgImage else { return [] }
    let scale = CGFloat(cg.width) / image.size.width
    var rgba = [UInt8](repeating: 0, count: 4)
    let context = CGContext(
      data: &rgba, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    context?.translateBy(x: -x * scale, y: -(CGFloat(cg.height) - y * scale - 1))
    context?.draw(cg, in: CGRect(x: 0, y: 0, width: cg.width, height: cg.height))
    return rgba.prefix(3).map(Int.init)
  }
}
