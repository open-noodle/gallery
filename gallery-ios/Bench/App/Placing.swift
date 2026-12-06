import CoreAPI
import CoreModel
import FeatureActions
import FeatureDetails
import FeaturePlaces
@_spi(Bench) import FeatureViewer
import Foundation
import GalleryStrings
import SwiftUI
import Synchronization
import UIDesign
import UIKit
import UIMotion

/// Places and the map (24) over made-up places, with a map style of the bench's own: a grid of lines on a plain ground, from a
/// file, so no tile host is asked anything. Launch arguments: -page places|map|picker, -styleFails 1, -mapOff 1, -noPlaces 1,
/// -offline 1, -refuse 1, -latency 0.4.
@MainActor final class Placing {
  let places: PlacesModel
  let map: MapModel
  let edits: LocationEdits
  let whereabouts = SystemWhereabouts()
  private weak var presented: UIViewController?

  init(_ viewing: Viewing, _ acting: Acting?, _ details: PhotoEdits?, _ o: Options) {
    let d = UserDefaults.standard
    let library = BenchPlaces(empty: d.bool(forKey: "noPlaces"), latency: o.latency, refuse: o.refuse)
    var s = PlacesServices(library: library, server: library, strings: viewing.timeline.model.strings, toasts: acting?.toasts ?? Toasts())
    s.user = { BenchPeople.me }
    let styles = BenchStyle.styles(fails: d.bool(forKey: "styleFails"), off: d.bool(forKey: "mapOff"))
    s.styles = { styles }
    s.isOffline = { o.offline }
    s.isReadOnly = { o.readOnly }
    let kept = Mutex(MapOptions())
    s.options = { kept.withLock { $0 } }
    s.setOptions = { next in kept.withLock { $0 = next } }
    s.picture = { asset, px in await BenchPlaces.picture(asset, px) }
    s.feel = { Haptics.shared.play($0) }
    places = PlacesModel(s)
    map = MapModel(s)
    edits = LocationEdits(s)
    edits.whereabouts = whereabouts
    // -mapList 1: the places in sight as a list, as VoiceOver users get them.
    map.showsList = d.bool(forKey: "mapList")
    edits.hooks.present = { [weak self, weak viewing] view in
      guard let window = viewing?.timeline.model.view?.window ?? UIApplication.shared.connectedScenes
        .compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first
      else { return }
      var top = window.rootViewController
      while let next = top?.presentedViewController { top = next }
      let host = UIHostingController(rootView: view)
      self?.presented = host
      top?.present(host, animated: true)
    }
    edits.hooks.dismiss = { [weak self] in self?.presented?.dismiss(animated: true) }
    map.hooks.openPhoto = { [weak self, weak viewing] row, _ in
      self?.map.cover(true)
      viewing?.onClose = { [weak self] in self?.map.cover(false) }
      viewing?.show(row, nil)
    }
    // What the app would do: the viewer's place section, the details' pencil and the selection's action open the picker.
    let edits = edits
    viewing.services.details.append(ViewerDetailsSection("place", order: 100) { row, facts in edits.section(row, facts) })
    details?.hooks.editLocation = { [weak edits] rows in edits?.edit(rows) }
    acting?.actions.hooks.others[.editLocation] = { [weak edits] rows, _, done in edits?.edit(rows, done: done) }
  }
}

/// The Library's places, its pages and the map, as a tab of the bench.
struct PlacesStandIn: View {
  let placing: Placing
  @State private var path: [Stop] = []

  enum Stop: Hashable { case places, place(String), map(Coordinate?) }

  var body: some View {
    NavigationStack(path: $path) {
      List {
        PlacesShelf(placing.places) { path.append(.places) }.listRowSeparator(.hidden)
        Button("Edit the location of photo 3") {
          placing.edits.edit([BenchPlaces.row(3)])
        }
      }
      .navigationTitle("Library")
      .navigationDestination(for: Stop.self) { stop in
        switch stop {
        case .places: PlacesPage(placing.places)
        case let .place(city): PlacePage(placing.places, city: city) { BenchPlacePhotos(markers: BenchPlaces.markers.filter { $0.city == city }) }
        case let .map(at):
          MapPage(placing.map, whereabouts: placing.whereabouts, at: at) { bounds in
            AnyView(BenchPlacePhotos(markers: BenchPlaces.markers.filter { bounds.contains(latitude: $0.latitude, longitude: $0.longitude) }) {
              placing.map.hooks.openPhoto?($0, bounds)
            })
          }
        }
      }
    }
    .onAppear {
      placing.places.hooks.openPlace = { path.append(.place($0)) }
      placing.places.hooks.openMap = { path.append(.map($0)) }
      placing.edits.hooks.openMap = placing.places.hooks.openMap
      switch UserDefaults.standard.string(forKey: "page") {
      case "places": if path.isEmpty { path = [.places] }
      case "map": if path.isEmpty { path = [.map(nil)] }
      case "picker": placing.edits.edit([BenchPlaces.row(3)])
      default: break
      }
    }
  }
}

/// What the host's timeline would show: the photos, newest first.
struct BenchPlacePhotos: View {
  let markers: [MapMarker]
  var open: ((RowKey) -> Void)?

  var body: some View {
    ScrollView {
      LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 2)], spacing: 2) {
        ForEach(markers.prefix(300), id: \.row) { m in
          Button { open?(m.row) } label: { BenchThumb(asset: m.asset) }.buttonStyle(.plain)
            .accessibilityLabel(m.city ?? "Photo")
        }
      }
    }
  }
}

private struct BenchThumb: View {
  let asset: RemoteId
  @State private var image: CGImage?

  var body: some View {
    Rectangle().fill(Color(hue: Double(asset.low % 24) / 24, saturation: 0.3, brightness: 0.8))
      .aspectRatio(1, contentMode: .fill)
      .overlay { if let image { Image(decorative: image, scale: 1).resizable().scaledToFill() } }
      .clipped()
      .task(id: asset) { image = await BenchPlaces.picture(asset, 200) }
  }
}

/// Made-up places: around a dozen cities, two of them on either side of the 180th meridian. Rows are the bench timeline's,
/// so a photo opens in its viewer.
final class BenchPlaces: PlacesLibrary, LocationServer {
  let empty: Bool, latency: Double, refuse: Bool

  init(empty: Bool, latency: Double, refuse: Bool) {
    self.empty = empty
    self.latency = latency
    self.refuse = refuse
  }

  static let cities: [(String, String, Double, Double)] = [
    ("Lisbon", "Portugal", 38.72, -9.14), ("Porto", "Portugal", 41.15, -8.61), ("Paris", "France", 48.86, 2.35),
    ("Berlin", "Germany", 52.52, 13.40), ("Zürich", "Switzerland", 47.37, 8.54), ("Kraków", "Poland", 50.06, 19.94),
    ("Tokyo", "Japan", 35.68, 139.69), ("New York", "United States", 40.71, -74.0), ("Suva", "Fiji", -18.14, 178.44),
    ("Apia", "Samoa", -13.83, -171.76), ("القاهرة", "مصر", 30.04, 31.24), ("São Paulo", "Brasil", -23.55, -46.63),
  ]

  static let markers: [MapMarker] = {
    var rng = Rng(s: 24)
    return (0..<1_500).map { n in
      let c = cities[(n * 7 + n / 13) % cities.count]
      let spread = n % 11 == 0 ? 0.6 : 0.05
      let lat = c.2 + (Double(rng.int(2_000)) / 1_000 - 1) * spread
      let lon = c.3 + (Double(rng.int(2_000)) / 1_000 - 1) * spread
      return MapMarker(
        row: RowKey(low: Int64(n)), asset: RemoteId(high: 7, low: UInt64(n)), latitude: lat, longitude: (lon + 540).truncatingRemainder(dividingBy: 360) - 180,
        isOwn: n % 9 != 0, city: n % 17 == 0 ? nil : c.0, country: n % 17 == 0 ? nil : c.1)
    }
  }()

  static func row(_ n: Int64) -> ViewerRow {
    var r = ViewerRow(ref: AssetRef(row: RowKey(low: n), remote: RemoteId(high: 7, low: UInt64(n)))!, createdAt: 0)
    r.owner = BenchPeople.me
    return r
  }

  func places(of viewer: RemoteId) -> AsyncThrowingStream<[Place], any Error> {
    let list: [Place] = empty ? [] : Self.cities.map { c in
      Place(city: c.0, cover: Self.markers.first { $0.city == c.0 }?.asset ?? RemoteId(high: 7, low: 0), country: c.1)
    }.sorted { Array($0.city.utf8).lexicographicallyPrecedes(Array($1.city.utf8)) }
    let wait = latency
    return AsyncThrowingStream { go in
      Task {
        try? await Task.sleep(for: .seconds(wait))
        go.yield(list)
      }
    }
  }

  /// Favorites are every fifth, partners' every ninth, and "within" keeps the first ones, which are the newest.
  func markers(of viewer: RemoteId, _ o: MapOptions, now: @escaping @Sendable () -> Int64) -> AsyncThrowingStream<[MapMarker], any Error> {
    let list = empty ? [] : Self.markers.filter { m in
      (!o.onlyFavorites || m.row.low % 5 == 0) && (o.withPartners || m.isOwn) && (o.relativeDays == 0 || m.row.low < Int64(o.relativeDays) * 4)
    }
    return AsyncThrowingStream { $0.yield(list) }
  }

  func location(of asset: RemoteId) async throws -> Coordinate? {
    Self.markers.first { $0.asset == asset }.map(\.coordinate)
  }

  func setLocation(_ assets: [RemoteId], _ at: Coordinate) async throws {
    try await Task.sleep(for: .seconds(latency))
    if refuse { throw AppError.forbidden }
  }

  static func picture(_ asset: RemoteId, _ px: Int) async -> CGImage? {
    guard let url = Fixtures.url(Int(asset.low) % max(Fixtures.photos.count, 1), big: false) else { return nil }
    return await Task.detached { UIImage(contentsOfFile: url.path)?.cgImage }.value
  }
}

/// A style of lines every 15 degrees on a plain ground, light and dark, written where the app keeps its caches.
enum BenchStyle {
  static func styles(fails: Bool, off: Bool) -> MapStyles {
    let folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
    let light = folder.appendingPathComponent("bench-light.json"), dark = folder.appendingPathComponent("bench-dark.json")
    try? style(ground: "#e4e9ec", lines: "#b7c2c9").write(to: light, atomically: true, encoding: .utf8)
    try? style(ground: "#1b2025", lines: "#3a444d").write(to: dark, atomically: true, encoding: .utf8)
    if fails { return MapStyles(light: folder.appendingPathComponent("missing.json"), dark: folder.appendingPathComponent("missing.json")) }
    return MapStyles(light: light, dark: dark, isOff: off)
  }

  private static func style(ground: String, lines: String) -> String {
    var features: [String] = []
    for lon in stride(from: -180, through: 180, by: 15) {
      features.append(#"{"type":"Feature","geometry":{"type":"LineString","coordinates":[[\#(lon),-85],[\#(lon),85]]}}"#)
    }
    for lat in stride(from: -75, through: 75, by: 15) {
      features.append(#"{"type":"Feature","geometry":{"type":"LineString","coordinates":[[-180,\#(lat)],[180,\#(lat)]]}}"#)
    }
    return """
      {"version":8,"name":"bench","sources":{"grid":{"type":"geojson","data":{"type":"FeatureCollection","features":[\(features.joined(separator: ","))]}}},
      "layers":[{"id":"ground","type":"background","paint":{"background-color":"\(ground)"}},
      {"id":"grid","type":"line","source":"grid","paint":{"line-color":"\(lines)","line-width":1}}]}
      """
  }
}
