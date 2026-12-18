import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIDesign
import UIMotion
@testable import FeaturePlaces

/// The places pages, the map's state and moving photos, over a library and a server that record what they were asked.
@MainActor struct PlacesModelTests {
  static let me = RemoteId(high: 1, low: 1)
  static let them = RemoteId(high: 1, low: 2)

  final class Library: PlacesLibrary {
    let asked = Mutex<[MapOptions]>([])
    let markers: [MapMarker]
    let places: [Place]
    let located: Coordinate?

    init(markers: [MapMarker] = [], places: [Place] = [], located: Coordinate? = nil) {
      self.markers = markers
      self.places = places
      self.located = located
    }

    func places(of viewer: RemoteId) -> AsyncThrowingStream<[Place], any Error> {
      let list = places
      return AsyncThrowingStream { $0.yield(list) }
    }

    func markers(of viewer: RemoteId, _ options: MapOptions, now: @escaping @Sendable () -> Int64)
      -> AsyncThrowingStream<[MapMarker], any Error>
    {
      asked.withLock { $0.append(options) }
      let list = markers
      return AsyncThrowingStream { $0.yield(list) }
    }

    func location(of asset: RemoteId) async throws -> Coordinate? { located }
  }

  final class Server: LocationServer {
    let sent = Mutex<[([RemoteId], Coordinate)]>([])
    let refuses: Bool
    init(refuses: Bool = false) { self.refuses = refuses }

    func setLocation(_ assets: [RemoteId], _ at: Coordinate) async throws {
      sent.withLock { $0.append((assets, at)) }
      if refuses { throw AppError.forbidden }
    }
  }

  private func services(
    _ library: Library = Library(), _ server: Server = Server(), toasts: Toasts = Toasts(), offline: Bool = false, readOnly: Bool = false
  ) -> PlacesServices {
    var s = PlacesServices(library: library, server: server, strings: StringCatalog.shared.strings(.english), toasts: toasts)
    s.user = { Self.me }
    s.isOffline = { offline }
    s.isReadOnly = { readOnly }
    return s
  }

  private func row(_ n: UInt64, owner: RemoteId?, remote: Bool = true) -> ViewerRow {
    let ref = AssetRef(row: RowKey(low: Int64(n)), remote: remote ? RemoteId(high: 5, low: n) : nil, device: remote ? nil : DeviceKey("d\(n)"))!
    var r = ViewerRow(ref: ref, createdAt: 0)
    r.owner = owner
    return r
  }

  private func settle() async { for _ in 0..<20 { await Task.yield() }; try? await Task.sleep(for: .milliseconds(30)) }

  /// Waits for what a busy machine may take a while over, up to ten seconds.
  private func until(_ what: Comment, _ done: () -> Bool) async {
    for _ in 0..<1_000 where !done() { try? await Task.sleep(for: .milliseconds(10)) }
    #expect(done(), what)
  }

  // MARK: moving photos (`edit_action_test.dart` EditLocationAction)

  /// Offered for the viewer's own photos on the server; never another's, a device photo, or while read-only.
  @Test func onlyTheViewersOwnPhotosMove() {
    let edits = LocationEdits(services())
    let rows = [row(1, owner: Self.me), row(2, owner: Self.them), row(3, owner: nil, remote: false), row(4, owner: Self.me)]
    #expect(edits.movable(rows) == [RemoteId(high: 5, low: 1), RemoteId(high: 5, low: 4)])
    #expect(LocationEdits(services(readOnly: true)).movable(rows).isEmpty)
  }

  /// Saved for every photo at once, with the count said; the picker starts where one photo was.
  @Test func savingMovesEveryPhotoAndSaysHowMany() async {
    let server = Server(), toasts = Toasts()
    let edits = LocationEdits(services(Library(located: Coordinate(latitude: 1, longitude: 2)), server, toasts: toasts))
    let ids = [RemoteId(high: 5, low: 1), RemoteId(high: 5, low: 2)]
    #expect(await edits.start([ids[0]]) == Coordinate(latitude: 1, longitude: 2))
    #expect(await edits.start(ids) == nil, "of several nothing is known")
    #expect(await edits.save(ids, Coordinate(latitude: 45.4642, longitude: 9.19)))
    #expect(server.sent.withLock { $0.map(\.0) } == [ids])
    #expect(toasts.current?.text == "2 location edited")
  }

  /// Offline nothing is sent, nothing waits to be, and the toast says why.
  @Test func offlineNothingIsSentOrKept() async {
    let server = Server()
    let edits = LocationEdits(services(Library(), server, offline: true))
    #expect(!(await edits.save([RemoteId(high: 5, low: 1)], Coordinate(latitude: 1, longitude: 1))))
    #expect(server.sent.withLock { $0.isEmpty })
  }

  @Test func aRefusalIsSaid() async {
    let toasts = Toasts()
    #expect(!(await LocationEdits(services(Library(), Server(refuses: true), toasts: toasts)).save([RemoteId(high: 5, low: 1)], Coordinate(latitude: 1, longitude: 1))))
    #expect(toasts.current?.text == "Unable to update location")
  }

  // MARK: the map (`map.widget.dart`, `map_bottom_sheet_timeline_test.dart`)

  /// While a viewer lies over the map nothing it shows changes, and it reads again when it is uncovered (appendix A).
  @Test func underAnOpenViewerTheMapStaysAsItWas() async {
    let library = Library(markers: [
      MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 38.7, longitude: -9.1),
    ])
    let map = MapModel(services(library))
    map.appear()
    await settle()
    map.show(MapBounds(south: 30, west: -20, north: 60, east: 10), zoom: 5)
    await until("the area is read") { map.area != nil && map.areaCount == 1 && map.clusters.count == 1 }
    let area = map.area
    map.cover(true)
    map.show(MapBounds(south: -10, west: -10, north: 10, east: 10), zoom: 5)
    try? await Task.sleep(for: MapModel.rest + .milliseconds(100))
    #expect(map.area == area && map.clusters.count == 1, "the list the viewer was opened from stays")
    let asked = library.asked.withLock { $0.count }
    map.cover(false)
    await until("read again once uncovered") { library.asked.withLock { $0.count } == asked + 1 }
  }

  /// A move of the map changes what is listed without reading the markers again; an option reads them again and is kept.
  @Test func aMoveIsNotAReadButAnOptionIs() async {
    let library = Library()
    var kept: [MapOptions] = []
    var s = services(library)
    s.setOptions = { kept.append($0) }
    let map = MapModel(s)
    map.appear()
    await settle()
    map.show(MapBounds(south: 0, west: 0, north: 1, east: 1), zoom: 3)
    map.show(MapBounds(south: 1, west: 1, north: 2, east: 2), zoom: 3)
    await settle()
    #expect(library.asked.withLock { $0.count } == 1)
    map.choose { $0.withPartners = true }
    await settle()
    #expect(library.asked.withLock { $0.map(\.withPartners) } == [false, true])
    #expect(kept.map(\.withPartners) == [true])
    map.choose { $0.theme = .dark }
    await settle()
    #expect(library.asked.withLock { $0.count } == 2, "a theme draws the map anew and reads nothing")
  }

  /// A photo alone opens among those in sight; several are shown closer.
  @Test func aTapOpensOneOrShowsSeveral() async {
    let library = Library(markers: [
      MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 38.7, longitude: -9.1),
      MapMarker(row: RowKey(low: 2), asset: RemoteId(high: 5, low: 2), latitude: 38.7001, longitude: -9.1),
      MapMarker(row: RowKey(low: 3), asset: RemoteId(high: 5, low: 3), latitude: 48.85, longitude: 2.35),
    ])
    let map = MapModel(services(library))
    var opened: [RowKey] = []
    map.hooks.openPhoto = { row, _ in opened.append(row) }
    map.appear()
    await settle()
    map.show(.world, zoom: 3)
    let lisbon = map.clusters.first { $0.count == 2 }, paris = map.clusters.first { $0.count == 1 }
    #expect(lisbon.flatMap { map.tapped($0) }.map { $0.zoom > 3 } == true && opened.isEmpty)
    #expect(paris.flatMap { map.tapped($0) } == nil && opened == [RowKey(low: 3)])
  }

  /// Given a cluster tapped, then the map always goes closer, centred on it: by as many levels as bring its photos apart,
  /// one at least and four at most. Photos at one spot, or a map already at its closest, can never be told apart: they open
  /// as a single photo does (the Map page's tap that did nothing, #1425).
  @Test func aTapOnAClusterAlwaysGoesCloserOrOpens() async throws {
    let library = Library(markers: [
      // Two at one spot, as the test server's pairs.
      MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 41.9, longitude: 12.5),
      MapMarker(row: RowKey(low: 2), asset: RemoteId(high: 5, low: 2), latitude: 41.9, longitude: 12.5),
      // Two a few metres apart.
      MapMarker(row: RowKey(low: 3), asset: RemoteId(high: 5, low: 3), latitude: 38.7, longitude: -9.1),
      MapMarker(row: RowKey(low: 4), asset: RemoteId(high: 5, low: 4), latitude: 38.70001, longitude: -9.1),
    ])
    let map = MapModel(services(library))
    var opened: [RowKey] = []
    map.hooks.openPhoto = { row, _ in opened.append(row) }
    map.appear()
    await settle()

    map.show(MapBounds(south: 41.89, west: 12.49, north: 41.91, east: 12.51), zoom: 14)
    let rome = try #require(map.clusters.first { $0.count == 2 })
    #expect(map.tapped(rome) == nil, "one spot: nothing closer would tell them apart")
    #expect(opened.count == 1, "they open as a photo does")

    opened = []
    map.show(MapBounds(south: 38.6, west: -9.2, north: 38.8, east: -9.0), zoom: 10)
    let lisbon = try #require(map.clusters.first { $0.count == 2 })
    let tap = map.tapped(lisbon)
    #expect(tap?.zoom == 14, "a tiny cluster: four levels closer")
    #expect(tap.map { abs($0.at.latitude - 38.700005) < 0.001 && abs($0.at.longitude + 9.1) < 0.001 } == true, "centred on it")
    #expect(opened.isEmpty)

    map.show(MapBounds(south: 38.6, west: -9.2, north: 38.8, east: -9.0), zoom: MapModel.closest)
    let close = map.clusters.first { $0.count == 2 }
    if let close {
      #expect(map.tapped(close) == nil && opened.count == 1, "at the map's closest: they open")
    }
  }

  /// The Collections page's still map frames every photo, and says how many it shows; before the photos are read and
  /// without any, it frames nothing.
  @Test func aStillMapFramesEveryPhotoAndSaysHowMany() async {
    let library = Library(markers: [
      MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 38.7, longitude: -9.1),
      MapMarker(row: RowKey(low: 2), asset: RemoteId(high: 5, low: 2), latitude: 48.85, longitude: 2.35),
      MapMarker(row: RowKey(low: 3), asset: RemoteId(high: 5, low: 3), latitude: 35.68, longitude: 139.69),
    ])
    let map = MapModel(services(library))
    #expect(map.glance == nil && map.photosInSight == nil, "nothing read yet")
    map.appear()
    await settle()
    #expect(map.glance == MapBounds(south: 35.68, west: -9.1, north: 48.85, east: 139.69))
    map.show(.world, zoom: 1)
    await until("the area is read") { map.area != nil }
    #expect(map.photosInSight == "3 photos")
    let none = MapModel(services(Library()))
    none.appear()
    await settle()
    #expect(none.glance == nil)
  }

  /// Fitted to its photos, the Map page keeps its room around them, and a widget's map keeps a quarter of its size.
  @Test func aSmallMapIsPaddedInProportion() {
    #expect(MapFit.padding(width: 402, height: 874) == (72, 48, 72, 48), "the Map page on a phone")
    #expect(MapFit.padding(width: 174, height: 123) == (30.75, 43.5, 30.75, 43.5), "a small widget")
  }

  /// What the page says over the map: nothing to show, or no map to show it on.
  @Test func theMapSaysWhatIsMissing() async {
    var s = services(Library())
    s.styles = { MapStyles(light: "https://tiles.example/l.json", dark: "https://tiles.example/d.json", isOff: false) }
    let empty = MapModel(s)
    empty.appear()
    await settle()
    #expect(empty.note == "No photos with a location")
    let some = MapModel({
      var t = services(Library(markers: [MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 1, longitude: 1)]))
      t.styles = s.styles
      return t
    }())
    some.appear()
    await settle()
    #expect(some.note == nil)
    some.styleLoaded(false)
    #expect(some.note?.hasPrefix("The map cannot be loaded") == true)
    let unstyled = MapModel(services(Library(markers: [MapMarker(row: RowKey(low: 1), asset: RemoteId(high: 5, low: 1), latitude: 1, longitude: 1)])))
    unstyled.appear()
    await settle()
    #expect(unstyled.note?.hasPrefix("The map cannot be loaded") == true, "no style from the server is no map")
  }

  // MARK: places (`place.page.dart`)

  @Test func placesAreFilteredAsTyped() async {
    let model = PlacesModel(services(Library(places: ["Paris", "Porto", "Évora"].map { Place(city: $0, cover: RemoteId(high: 5, low: 1)) })))
    model.appear()
    await settle()
    #expect(model.shown.map(\.city) == ["Paris", "Porto", "Évora"])
    model.search = "evo"
    #expect(model.shown.map(\.city) == ["Évora"])
  }

  /// The list's search: a city by its own name with a typo or by its country, in the list's order; ending it
  /// gives the list back as it was.
  @Test func theListsSearchFindsCountriesAndCities() async {
    let cover = RemoteId(high: 5, low: 1)
    let places = [Place(city: "Kyoto", cover: cover, country: "Japan"), Place(city: "Lisbon", cover: cover, country: "Portugal"),
                  Place(city: "Porto", cover: cover, country: "Portugal")]
    let model = PlacesModel(services(Library(places: places)))
    model.appear()
    await settle()
    let before = model.shown
    model.startSearch()
    #expect(model.isSearching)
    model.search = "portugal"
    #expect(model.shown.map(\.city) == ["Lisbon", "Porto"])
    model.search = "lisbn"
    #expect(model.shown.map(\.city) == ["Lisbon"])
    model.endSearch()
    #expect(!model.isSearching && model.search.isEmpty && model.shown == before)
  }

  /// Given Places at large or extra large, then its places are square cards in rows that fill its height, two rows at large
  /// and at extra large the most whose cards are no smaller than a large one's (never fewer than two), the newest places first (those
  /// taken at the same time in the Places page's order), eight columns of them before See all.
  @Test func theLargerSizesAreRowsOfCardsOfTheNewestPlaces() {
    let cover = RemoteId(high: 5, low: 1)
    // The Places page's order, by the bytes of the name.
    let page = [("Oslo", 200), ("Paris", 100), ("Zürich", 300), ("Évora", 300)].map {
      Place(city: $0.0, cover: cover, newest: Int64($0.1))
    }
    #expect(PlacesCards.newestFirst(page).map(\.city) == ["Zürich", "Évora", "Oslo", "Paris"])
    // A phone's large (four rows of cells, less the title) and extra large (ten).
    #expect(PlacesCards.rows(.large, height: 211) == 2)
    #expect(PlacesCards.side(rows: 2, height: 211) == 100.5)
    #expect(PlacesCards.rows(.xlarge, height: 607) == 5, "five cards of 113 points: six would be smaller than large's")
    #expect(PlacesCards.side(rows: 5, height: 607) == 113.4)
    #expect(PlacesCards.rows(.xlarge, height: 150) == 2, "at the largest text, as many rows as large at least")
    #expect(PlacesCards.most(rows: 2) == 16 && PlacesCards.most(rows: 5) == 40)
  }
}
