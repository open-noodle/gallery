import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIMotion

/// What the places pages and the map ask of the rest. The app makes one per account.
@MainActor public struct PlacesServices {
  public let library: any PlacesLibrary
  public let server: any LocationServer
  public let strings: Strings
  public let toasts: Toasts
  public var user: () -> RemoteId? = { nil }
  /// The server's styles and whether its map is on, as last read: they are kept for offline use by whoever reads them.
  public var styles: () -> MapStyles = { MapStyles() }
  public var isOffline: () -> Bool = { false }
  public var isReadOnly: () -> Bool = { false }
  /// The map's options, as the user left them on this device.
  public var options: () -> MapOptions = { MapOptions() }
  public var setOptions: (MapOptions) -> Void = { _ in }
  /// A photo's small picture, `pixels` on its longer side; nil where there is none.
  public var picture: (RemoteId, Int) async -> CGImage? = { _, _ in nil }
  public var now: @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
  public var feel: (Haptic) -> Void = { _ in }

  public init(library: any PlacesLibrary, server: any LocationServer, strings: Strings, toasts: Toasts) {
    self.library = library
    self.server = server
    self.strings = strings
    self.toasts = toasts
  }
}

/// What other slices do from places. Without one, its control is not shown.
@MainActor public struct PlacesHooks {
  /// A city's page.
  public var openPlace: ((String) -> Void)?
  /// The map, at a place or where it starts by itself.
  public var openMap: ((Coordinate?) -> Void)?
  /// A photo of the map, among those in sight (the viewer).
  public var openPhoto: ((RowKey, MapBounds) -> Void)?
  /// Shows a sheet above whatever is on screen; `dismiss` is called by the sheet when it is done.
  public var present: ((AnyView) -> Void)?
  public var dismiss: (() -> Void)?
  public init() {}
}

/// Read from a stream until it ends; nil before the first value, an error after a failure.
enum Loaded<Value> {
  case loading
  case ready(Value)
  case failed

  var value: Value? { if case let .ready(v) = self { v } else { nil } }
}

// MARK: the list of places

@MainActor @Observable public final class PlacesModel {
  @ObservationIgnored public let services: PlacesServices
  @ObservationIgnored public var hooks = PlacesHooks()
  /// What is typed in the list's search, which the shell's field drives.
  public var search = ""
  /// The list's search is open.
  public private(set) var isSearching = false
  private(set) var places: Loaded<[Place]> = .loading
  @ObservationIgnored private var reading: Task<Void, Never>?

  public init(_ services: PlacesServices) { self.services = services }

  /// By fuzzy matching on the city or its country, in the list's order.
  var shown: [Place] { places.value.map { placesMatching($0, search) } ?? [] }
  /// Known, and there are some: the Library shows its shelf.
  public var hasSome: Bool { places.value?.isEmpty == false }
  var strings: Strings { services.strings }

  /// Reads while somebody looks, and again after every sync that changes it.
  public func appear() {
    guard reading == nil else { return }
    guard let user = services.user() else {
      places = .ready([])
      return
    }
    let stream = services.library.places(of: user)
    reading = Task { [weak self] in
      do {
        for try await list in stream {
          self?.places = .ready(list)
        }
      } catch {
        if self?.places.value == nil { self?.places = .failed }
      }
    }
  }

  public func disappear() {
    reading?.cancel()
    reading = nil
  }

  public func startSearch() { isSearching = true }

  /// ✕: nothing typed; the list is as before the search.
  public func endSearch() {
    isSearching = false
    search = ""
  }

  public func retry() {
    disappear()
    places = .loading
    appear()
  }
}

// MARK: the map

/// The map of every photo that knows where it was taken. `show` is told where it rests; the photos there are listed a moment
/// later. While another page lies over it (`cover`) nothing is read and nothing changes: an open viewer keeps the list it was
/// opened from (`map.widget.dart`, appendix A).
@MainActor @Observable public final class MapModel {
  @ObservationIgnored public let services: PlacesServices
  @ObservationIgnored public var hooks = PlacesHooks()
  public private(set) var options: MapOptions
  private(set) var markers: Loaded<[MapMarker]> = .loading
  private(set) var index: MarkerIndex?
  /// Where the map rests, and its zoom.
  private(set) var view: (bounds: MapBounds, zoom: Double)?
  private(set) var clusters: [MapCluster] = []
  /// The part whose photos are listed: where the map rested a moment.
  public private(set) var area: MapBounds?
  public private(set) var isCovered = false
  /// What the map said of its style.
  var ground = Ground.loading
  /// Under VoiceOver, or when chosen: the places in sight as a list instead of the map.
  public var showsList = false
  @ObservationIgnored private var reading: Task<Void, Never>?
  @ObservationIgnored private var resting: Task<Void, Never>?
  /// While moved from one place to the next, those between are not read.
  static let rest: Duration = .milliseconds(200)

  enum Ground: Equatable { case loading, shown, failed }

  public init(_ services: PlacesServices) {
    self.services = services
    options = services.options()
  }

  var strings: Strings { services.strings }
  var styles: MapStyles { services.styles() }

  /// Where the map starts by itself: around most of the viewer's own photos.
  var home: Coordinate? { index?.home() }

  /// What the page says over the map; nil when the map speaks for itself.
  var note: String? {
    if markers.value?.isEmpty == true { return strings(S.map_no_photos) }
    if ground == .failed || styles.style(dark: false) == nil && styles.style(dark: true) == nil {
      return strings(S.map_needs_connection)
    }
    return nil
  }

  /// Where a still map of the photos is framed, as the Collections page's Places map shows them: around all of them. Nil until
  /// they are read, and without any.
  public var glance: MapBounds? { index?.bounds }

  /// What the map says of itself to VoiceOver: the photos in sight, in the words of the Map page's caption.
  public var photosInSight: String? {
    areaCount.map { strings(S.map_assets_in_bounds, ["count": .number($0)]) }
  }

  /// How many photos are listed below the map: those of the markers in the area, which the list reads by the same rule.
  var areaCount: Int? {
    guard let area, let list = markers.value else { return nil }
    return list.reduce(0) { $0 + (area.contains(latitude: $1.latitude, longitude: $1.longitude) ? 1 : 0) }
  }

  /// The places in sight, for the list that stands in for the map.
  var groups: [PlaceGroup] {
    guard let markers = markers.value else { return [] }
    let bounds = view?.bounds ?? .world
    return placeGroups(markers.filter { bounds.contains(latitude: $0.latitude, longitude: $0.longitude) })
  }

  public func appear() {
    guard reading == nil else { return }
    read()
  }

  public func disappear() {
    reading?.cancel()
    reading = nil
    resting?.cancel()
  }

  private func read() {
    reading?.cancel()
    guard let user = services.user() else {
      markers = .ready([])
      return
    }
    let stream = services.library.markers(of: user, options, now: services.now)
    reading = Task { [weak self] in
      do {
        for try await list in stream {
          guard let self, !Task.isCancelled else { return }
          // Under another page what was there stays; the next look reads it again.
          if isCovered { continue }
          let made = await Task.detached(priority: .userInitiated) { () -> MarkerIndex in
            let index = MarkerIndex(list)
            _ = index.bounds
            return index
          }.value
          guard !Task.isCancelled else { return }
          markers = .ready(list)
          index = made
          recluster()
        }
      } catch {
        if self?.markers.value == nil { self?.markers = .failed }
      }
    }
  }

  /// The map moved and rests.
  public func show(_ bounds: MapBounds, zoom: Double) {
    guard !isCovered else { return }
    view = (bounds, zoom)
    recluster()
    resting?.cancel()
    resting = Task { [weak self] in
      try? await Task.sleep(for: Self.rest)
      guard let self, !Task.isCancelled, !isCovered else { return }
      area = bounds
    }
  }

  private func recluster() {
    guard let index, let view else {
      clusters = []
      return
    }
    clusters = index.clusters(in: view.bounds, zoom: view.zoom)
  }

  /// Another page lies over this one.
  public func cover(_ on: Bool) {
    isCovered = on
    if !on, reading != nil { read() }
  }

  public func choose(_ edit: (inout MapOptions) -> Void) {
    var next = options
    edit(&next)
    guard next != options else { return }
    let filterChanged = next.onlyFavorites != options.onlyFavorites || next.includeArchived != options.includeArchived
      || next.withPartners != options.withPartners || next.relativeDays != options.relativeDays || next.from != options.from
      || next.to != options.to
    options = next
    services.setOptions(next)
    if filterChanged {
      markers = .loading
      read()
    }
  }

  func styleLoaded(_ ok: Bool) { ground = ok ? .shown : .failed }

  /// The closest the map goes for a tap: where the clusters stop splitting (`MarkerIndex`).
  static let closest = Double(MarkerIndex.deepest)

  /// Where a tap on a cluster takes the map: centred on it, closer.
  struct Closer: Equatable {
    let at: Coordinate
    let zoom: Double
  }

  /// A photo alone opens. Several are shown closer, centred on them: by as many levels as bring them apart (from how much of
  /// the map they take), one at least and four at most, so that a tap never does nothing. Photos at one spot, or a map at
  /// its closest, can never be told apart: they open as a single photo does, at the newest.
  func tapped(_ cluster: MapCluster) -> Closer? {
    guard let markers = markers.value, markers.indices.contains(cluster.newest) else { return nil }
    let zoom = view?.zoom ?? 0, b = cluster.bounds
    let height = b.north - b.south, width = b.crossesAntimeridian ? b.east + 360 - b.west : b.east - b.west
    let oneSpot = height < 1e-7 && width < 1e-7
    if cluster.count == 1 || oneSpot || zoom >= Self.closest - 1e-9 {
      hooks.openPhoto?(markers[cluster.newest].row, area ?? cluster.bounds)
      return nil
    }
    // A cluster spanning a fraction r of the view is apart after about log2(1/r) levels, less the room kept around photos.
    var steps = 4.0
    if let view {
      let viewHeight = view.bounds.north - view.bounds.south
      let viewWidth = view.bounds.crossesAntimeridian ? view.bounds.east + 360 - view.bounds.west : view.bounds.east - view.bounds.west
      let r = max(height / max(viewHeight, 1e-12), width / max(viewWidth, 1e-12))
      if r > 0 { steps = min(max((log2(0.5 / r)).rounded(.down), 1), 4) }
    }
    return Closer(at: cluster.at, zoom: min(zoom + steps, Self.closest))
  }

  func marker(_ cluster: MapCluster) -> MapMarker? {
    guard let list = markers.value, list.indices.contains(cluster.newest) else { return nil }
    return list[cluster.newest]
  }
}

/// The room left around photos a map is fitted to: the Map page's, and in proportion on a map too small for it (a widget of
/// the Collections page): a quarter of its size, so the photos keep half of it and a marker (52 points) on the edge of them
/// stays whole.
enum MapFit {
  static func padding(width: Double, height: Double) -> (top: Double, left: Double, bottom: Double, right: Double) {
    (min(72, height / 4), min(48, width / 4), min(72, height / 4), min(48, width / 4))
  }
}

// MARK: changing where photos were taken

/// Who may: the owner of a photo that is on the server, as Flutter's `ownedAssetsActionProvider`, never while read-only.
@MainActor public final class LocationEdits {
  public let services: PlacesServices
  public var hooks = PlacesHooks()
  /// For "my location" in the picker; nil hides it.
  public var whereabouts: (any Whereabouts)?
  public init(_ services: PlacesServices) { self.services = services }

  /// Those of `rows` the viewer may move; empty when none.
  public func movable(_ rows: [ViewerRow]) -> [RemoteId] {
    guard let me = services.user(), !services.isReadOnly() else { return [] }
    return rows.filter { $0.owner == me }.compactMap(\.ref.remote)
  }

  /// Where the picker opens: the photo's own place when it is one photo that has one (`edit_location.action.dart`).
  public func start(_ assets: [RemoteId]) async -> Coordinate? {
    guard assets.count == 1 else { return nil }
    return try? await services.library.location(of: assets[0])
  }

  /// True when the server took it. Offline nothing is sent and nothing waits to be.
  @discardableResult
  public func save(_ assets: [RemoteId], _ at: Coordinate) async -> Bool {
    guard !assets.isEmpty else { return false }
    if services.isOffline() { return refused(AppError.offline) }
    do {
      try await services.server.setLocation(assets, at)
      services.feel(.confirm)
      services.toasts.say(services.strings(S.edit_location_action_prompt, ["count": .number(assets.count)]))
      return true
    } catch {
      return refused(error)
    }
  }

  private func refused(_ error: any Error) -> Bool {
    services.feel(.reject)
    let away = if case AppError.offline = error { true } else { false }
    services.toasts.say(services.strings(S.errors_unable_to_update_location) + (away ? " · " + services.strings(S.offline) : ""))
    return false
  }
}

/// Places at large and extra large (#1425): no map, its places as square cards of their cover, name and how many photos, in
/// rows that fill the widget and run sideways, ending with See all. Two rows at large; at extra large the most rows whose cards
/// are no smaller than a large one's, about `card` points on a phone. The newest places first, by when their newest photo
/// was taken; eight columns of them.
public enum PlacesCards {
  /// Between two cards, both ways.
  public static let gap = 10.0
  /// About a card's side at large on a phone: four rows of cells less the title, in two rows.
  public static let card = 100.0

  /// By when their newest photo was taken, the newest first; those taken at the same time in the order given (the Places
  /// page's).
  public static func newestFirst(_ places: [Place]) -> [Place] {
    places.enumerated().sorted { ($0.element.newest, $1.offset) > ($1.element.newest, $0.offset) }.map(\.element)
  }

  public static func rows(_ size: WidgetSize, height: Double) -> Int {
    guard size == .xlarge else { return 2 }
    return max(2, Int(((height + gap) / (card + gap)).rounded(.down)))
  }

  /// The rows and the gaps between them fill the height.
  public static func side(rows: Int, height: Double) -> Double {
    max(0, (height - gap * Double(rows - 1)) / Double(max(rows, 1)))
  }

  public static func most(rows: Int) -> Int { rows * 8 }
}
