import XCTest

/// Pins with a widget of their own on the Collections page (#1425), at their five sizes, against a server of
/// `gallery-android/tools/testserver.sh` (alice's photos, albums and spaces): the installed GalleryPreview app, driven from
/// outside, with the pins and a stored layout handed in at launch through the launch arguments' `settings`, which stand above
/// what the app keeps, as `CollectionsSizesTests` does. Skipped unless the run names the server
/// (`TEST_RUNNER_COLLECTIONS_SERVER`); `TEST_RUNNER_COLLECTIONS_SHOTS`, a folder of the Mac's, keeps a screenshot of each.
final class CollectionsPinTests: XCTestCase {
  private let app = XCUIApplication(bundleIdentifier: "de.opennoodle.gallery.preview")

  override func setUp() {
    continueAfterFailure = false
  }

  private func id(_ identifier: String) -> XCUIElement { app.descendants(matching: .any).matching(identifier: identifier).firstMatch }

  // MARK: The server's albums and spaces

  private struct Found {
    var albums: [String: (id: String, photos: Int)] = [:]
    var spaces: [String: String] = [:]
  }

  /// Alice's albums (by name, with their photo counts) and spaces, as the server lists them.
  private static func found(_ server: String) throws -> Found {
    func ask(_ method: String, _ path: String, token: String? = nil, body: [String: Any]? = nil) throws -> Any {
      var request = URLRequest(url: URL(string: server + "/api" + path)!)
      request.httpMethod = method
      if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
      if let body {
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
      }
      var answer: Data?
      let done = XCTestExpectation(description: path)
      URLSession.shared.dataTask(with: request) { data, _, _ in
        answer = data
        done.fulfill()
      }.resume()
      _ = XCTWaiter.wait(for: [done], timeout: 20)
      return try JSONSerialization.jsonObject(with: try XCTUnwrap(answer, "\(path) answered"))
    }
    let login = try ask("POST", "/auth/login", body: ["email": "alice@test.local", "password": "password"]) as? [String: Any]
    let token = try XCTUnwrap(login?["accessToken"] as? String, "signed in")
    var found = Found()
    for album in (try ask("GET", "/albums", token: token) as? [[String: Any]]) ?? [] {
      if let name = album["albumName"] as? String, let id = album["id"] as? String {
        found.albums[name] = (id, album["assetCount"] as? Int ?? 0)
      }
    }
    for space in (try ask("GET", "/shared-spaces", token: token) as? [[String: Any]]) ?? [] {
      if let name = space["name"] as? String, let id = space["id"] as? String { found.spaces[name] = id }
    }
    return found
  }

  // MARK: Pins and layout

  /// A pin's text as the app keeps it in `libraryPins`.
  private static func pin(_ kind: String, _ value: String) -> String { #"{"\#(kind)":{"_0":"\#(value)"}}"# }

  /// `libraryLayout` with these widgets first: the sections it does not name follow by their own rule.
  private static func layout(_ widgets: [(String, String)]) throws -> String {
    let list = widgets.map { ["id": $0.0, "size": $0.1] }
    let stored: [String: Any] = ["v": 1, "hidden": [String](), "touched": [String](), "widgets": list]
    return String(decoding: try JSONSerialization.data(withJSONObject: stored, options: [.sortedKeys]), as: UTF8.self)
  }

  private var kept: String?

  /// Launches with these pins and this layout over the settings the app keeps, signed in, the albums' and spaces' lists read.
  private func launch(_ server: String, pins: [String], layout: String) throws {
    kept = Self.keptSettings()
    var settings = kept.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] } ?? [
      "whatsNewSeen": "99.0.0"
    ]
    settings["libraryPins"] = pins
    settings["libraryLayout"] = layout
    settings["libraryLayoutOf"] = nil
    let json = String(decoding: try JSONSerialization.data(withJSONObject: settings), as: UTF8.self)
    // An argument's value is read as a property list: quoted, it is the text itself rather than the dictionary it spells.
    let quoted = "\"" + json.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: "\"", with: "\\\"") + "\""
    app.launchArguments = ["-settings", quoted]
    app.launchWhole()
    signIn(server)
    // Their lists are read by their pages: an album's or a space's pin shows once they are known.
    tab("Albums")
    tab("Spaces")
    tab("Collections")
  }

  private func server() throws -> String {
    guard let server = ProcessInfo.processInfo.environment["COLLECTIONS_SERVER"], !server.isEmpty else {
      throw XCTSkip("no test server")
    }
    return server
  }

  /// What was handed in must not stay: the next run of the untouched page's test would find it.
  override func tearDown() {
    app.terminate()
    guard kept != nil else { return super.tearDown() }
    let now = Self.keptSettings().flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    let was = kept.flatMap { try? JSONSerialization.jsonObject(with: Data($0.utf8)) as? [String: Any] }
    XCTAssertEqual(now?["libraryLayout"] as? String, was?["libraryLayout"] as? String, "the app kept the layout handed in")
    XCTAssertEqual(now?["libraryPins"] as? [String], was?["libraryPins"] as? [String], "the app kept the pins handed in")
    super.tearDown()
  }

  /// The app's settings as it keeps them, read from its preferences in this simulator's folders; nil where not found.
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

  /// A pin's widget, scrolled into sight.
  private func widget(_ pin: String) -> XCUIElement {
    let widget = id("collections-pin:" + pin)
    XCTAssertTrue(widget.waitToExist(timeout: 15), "\(pin) on the page")
    var tries = 0
    while !widget.isHittable || widget.frame.maxY > app.windows.firstMatch.frame.maxY - 120, tries < 8 {
      app.swipeUp(velocity: .slow)
      tries += 1
    }
    return widget
  }

  private func inside(_ widget: XCUIElement, _ identifier: String) -> XCUIElement {
    widget.descendants(matching: .any).matching(identifier: identifier).firstMatch
  }

  private var strip: XCUIElement { app.otherElements["Photos"] }

  // MARK: The tests

  /// Given an album of four photos pinned at medium, when its third photo is tapped, then the viewer opens over Collections
  /// on that photo, among the album's photos only; a swipe shows the album's next photo; closing it, Collections is there,
  /// with no page pushed under the viewer.
  func testAMediumAlbumOpensItsThirdPhotoInTheViewerOverCollections() throws {
    let server = try server()
    let album = try XCTUnwrap(try Self.found(server).albums["Summer in Nice"], "the seeded album")
    XCTAssertGreaterThanOrEqual(album.photos, 4)
    let pin = Self.pin("album", album.id)
    try launch(server, pins: [Self.pin("photoList", "favorites"), pin], layout: try Self.layout([("pin:" + pin, "medium")]))
    let medium = widget(pin)
    let third = inside(medium, "pin-photo-2")
    XCTAssertTrue(third.waitToExist(timeout: 15), "the mosaic's third photo")
    XCTAssertTrue(inside(medium, "pin-photo-3").exists && !inside(medium, "pin-photo-4").exists, "four photos, each shown")
    shot("medium-album")
    third.tap()
    XCTAssertTrue(strip.waitToExist(timeout: 15), "the viewer opened")
    XCTAssertEqual(strip.value as? String, "Photo 3 of \(album.photos)", "on the third photo, among the album's")
    app.swipeLeft()
    XCTAssertTrue(waitForValue(strip, "Photo 4 of \(album.photos)"), "the album's next photo: \(String(describing: strip.value))")
    app.buttons["Back"].firstMatch.tap()
    XCTAssertTrue(strip.waitToGo(timeout: 10), "the viewer closed")
    XCTAssertFalse(app.buttons["BackButton"].exists, "no page was pushed under the viewer")
    XCTAssertTrue(id("collections-pin:" + pin).waitToExist(timeout: 10), "back on Collections")
    XCTAssertTrue(app.tabBars.buttons["Collections"].isSelected, "Collections is showing")
  }

  /// The viewer's More menu: whether it offers this item. The menu is closed again.
  private func menuOffers(_ label: String) -> Bool {
    let more = app.buttons.matching(NSPredicate(format: "label == 'More'")).allElementsBoundByIndex.first { $0.isHittable }
    XCTAssertNotNil(more, "the viewer's More")
    more?.tap()
    settleScreen(1)
    // Share Link is the menu's alone: it shows the menu opened.
    XCTAssertTrue(app.buttons["Share Link"].firstMatch.waitToExist(timeout: 5), "the menu opened")
    let offers = app.buttons[label].firstMatch.exists
    // Out of the menu: a touch at its top left, on the viewer.
    app.coordinate(withNormalizedOffset: CGVector(dx: 0.08, dy: 0.3)).tap()
    settleScreen(1)
    return offers
  }

  /// Given an album of alice's pinned at medium, when a photo of the album is opened from the album's own page, then the
  /// viewer's menu offers Set as album cover (the control); when a photo is opened from the pin's mosaic on Collections, then
  /// it does not: that viewer is over Collections, not the album's page, whose model the item works on.
  func testAMosaicsViewerDoesNotOfferTheAlbumPagesOwnItems() throws {
    let server = try server()
    let album = try XCTUnwrap(try Self.found(server).albums["Summer in Nice"], "the seeded album")
    let pin = Self.pin("album", album.id)
    try launch(server, pins: [Self.pin("photoList", "favorites"), pin], layout: try Self.layout([("pin:" + pin, "medium")]))
    // The control: from the album's page.
    tab("Albums")
    let row = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Summer in Nice'"))
      .allElementsBoundByIndex.first { $0.isHittable }
    XCTAssertNotNil(row, "the album in Albums")
    row?.tap()
    let photos = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH 'Photo, '"))
    XCTAssertTrue(photos.firstMatch.waitToExist(timeout: 15), "the album's photos")
    let photo = photos.allElementsBoundByIndex.first { $0.isHittable }
    XCTAssertNotNil(photo, "a photo of the album to open")
    photo?.tap()
    XCTAssertTrue(strip.waitToExist(timeout: 15), "the viewer opened over the album")
    XCTAssertTrue(menuOffers("Set as album cover"), "the album page's viewer offers its cover")
    app.buttons["Back"].firstMatch.tap()
    XCTAssertTrue(strip.waitToGo(timeout: 10), "the viewer closed")
    // From the mosaic.
    tab("Collections")
    let third = inside(widget(pin), "pin-photo-2")
    XCTAssertTrue(third.waitToExist(timeout: 15), "the mosaic's third photo")
    third.tap()
    XCTAssertTrue(strip.waitToExist(timeout: 15), "the viewer opened over Collections")
    shot("mosaic-viewer")
    XCTAssertFalse(menuOffers("Set as album cover"), "not offered over Collections")
    XCTAssertFalse(menuOffers("Remove from album"), "nor the album page's Remove")
    app.buttons["Back"].firstMatch.tap()
    XCTAssertTrue(strip.waitToGo(timeout: 10), "the viewer closed")
  }

  private func waitForValue(_ element: XCUIElement, _ value: String) -> Bool {
    let done = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == %@", value), object: element)
    return XCTWaiter.wait(for: [done], timeout: 10) == .completed
  }

  /// Given pins at every size (a list as a tile and a strip, a space small, an album medium, a long list large, an empty list
  /// medium), when Collections opens, then each fills its cell: a strip two tiles wide, a small two rows high, medium and
  /// large the grid's width; the large one is three by three, the album's four photos are four, the empty list is its cover;
  /// a tile and a mosaic's name open their page.
  func testEveryPinSizeFillsItsCellAndOpens() throws {
    let server = try server()
    let found = try Self.found(server)
    let album = try XCTUnwrap(found.albums["Summer in Nice"], "the seeded album")
    let space = try XCTUnwrap(found.spaces.values.sorted().first, "a space")
    let favorites = Self.pin("photoList", "favorites"), videos = Self.pin("photoList", "videos")
    let recent = Self.pin("photoList", "recentlyAdded"), archive = Self.pin("photoList", "archive")
    let albumPin = Self.pin("album", album.id), spacePin = Self.pin("space", space)
    try launch(
      server, pins: [favorites, videos, spacePin, albumPin, recent, archive],
      layout: try Self.layout([
        ("pin:" + favorites, "tile"), ("pin:" + videos, "strip"), ("pin:" + spacePin, "small"), ("pin:" + albumPin, "medium"),
        ("pin:" + recent, "large"), ("pin:" + archive, "medium"),
      ]))
    let tile = widget(favorites), strip = id("collections-pin:" + videos), small = id("collections-pin:" + spacePin)
    let medium = id("collections-pin:" + albumPin)
    for w in [strip, small, medium] { XCTAssertTrue(w.waitToExist(timeout: 15), w.debugDescription) }
    shot("sizes-top")
    XCTAssertEqual(tile.frame.minY, strip.frame.minY, accuracy: 1, "a tile and a strip on one row")
    XCTAssertGreaterThan(strip.frame.width, tile.frame.width * 1.9, "a strip is two tiles wide")
    XCTAssertGreaterThan(small.frame.height, strip.frame.height * 1.9, "a small one is two rows high")
    XCTAssertEqual(medium.frame.width, small.frame.width * 2 + (strip.frame.minX - tile.frame.maxX), accuracy: 2, "four columns")
    XCTAssertTrue(inside(medium, "pin-photo-3").waitToExist(timeout: 15) && !inside(medium, "pin-photo-4").exists, "four of four")
    let large = widget(recent)
    XCTAssertTrue(inside(large, "pin-photo-8").waitToExist(timeout: 15), "large: three by three")
    XCTAssertEqual(large.frame.width, medium.frame.width, accuracy: 1)
    XCTAssertGreaterThan(large.frame.height, medium.frame.height * 1.9, "large is four rows")
    let empty = widget(archive)
    shot("sizes-low")
    XCTAssertTrue(inside(empty, "pin-widget-photoList0archive").waitToExist(timeout: 10), "the empty list's name")
    XCTAssertFalse(inside(empty, "pin-photo-0").exists, "an empty list is its cover, not a mosaic")
    // The large one's name opens its page; a tile opens its page.
    inside(large, "pin-widget-photoList0recentlyAdded").tap()
    let back = app.buttons["BackButton"]
    XCTAssertTrue(back.waitToExist(timeout: 15), "the pinned page opened")
    XCTAssertTrue(app.navigationBars["Recently added"].waitToExist(timeout: 10), "Recently added")
    back.tap()
    XCTAssertTrue(back.waitToGo(timeout: 10))
    widget(favorites).tap()
    XCTAssertTrue(back.waitToExist(timeout: 15), "the tile's page opened")
    XCTAssertTrue(app.navigationBars["Favorites"].waitToExist(timeout: 10), "Favorites")
    back.tap()
    XCTAssertTrue(back.waitToGo(timeout: 10))
  }
}
