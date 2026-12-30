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
  /// The maps app the user chose for a photo's place.
  public var mapsApp: () -> MapsApp = { .apple }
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
  /// What the map has no place for is searched in the Library: "dog" is no place, but may well be in a photo.
  public var searchEverywhere: ((String) -> Void)?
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
  var shown: [Place] { places.value.map { placesMatching($0, search, locale: strings.locale.locale) } ?? [] }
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
  /// What is typed in the map's search, which the shell's field drives.
  public var search = "" { didSet { if search != oldValue { find() } } }
  /// The map's search is open.
  public private(set) var isSearching = false
  /// The cities and countries the search found, for the photos listed; nil while nothing is typed.
  public private(set) var places: Set<String>?
  /// Where the search wants the map: around what it found, and back where it was once it ends. A number, so that the same
  /// place asked for twice is gone to twice.
  private(set) var aim: (at: Aim, number: Int)?
  enum Aim: Equatable {
    case found(MapBounds)
    /// Where the map was before its search moved it, which the page kept.
    case back
  }
  /// Every photo of the map as read, whatever is searched.
  @ObservationIgnored private var all: [MapMarker]?
  /// Those that show: with a search, the ones it found.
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
  @ObservationIgnored private var finding: Task<Void, Never>?
  /// The places it went to last; nil while the map is where the user left it.
  @ObservationIgnored private var gone: Set<String>?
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
    if markers.value?.isEmpty == true { return strings(places == nil ? S.map_no_photos : S.search_mode_places_none) }
    if ground == .failed || styles.style(dark: false) == nil && styles.style(dark: true) == nil {
      return strings(S.map_needs_connection)
    }
    return nil
  }

  /// Nothing on the map is called what is typed: the Library may still have photos of it.
  var offersEverywhere: Bool { places?.isEmpty == true && all?.isEmpty == false && hooks.searchEverywhere != nil }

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
    finding?.cancel()
  }

  // MARK: its search

  public func startSearch() { isSearching = true }

  /// ✕: every photo again, and the map where it was before the search moved it.
  public func endSearch() {
    isSearching = false
    search = ""
  }

  /// What is typed narrows the pins at once; the map goes to them when the typing rests, so it does not jump at every letter.
  private func find() {
    finding?.cancel()
    guard let all else { return }
    let typed = search, locale = services.strings.locale.locale
    finding = Task { [weak self] in
      let found = await Task.detached(priority: .userInitiated) { mapPlacesMatching(all, typed, locale: locale) }.value
      guard let self, !Task.isCancelled else { return }
      if found != places { await narrow(all, to: found) }
      // Letters that name the same places keep the map where it went for them.
      guard !Task.isCancelled, isSearching, found != nil, found != gone else { return }
      try? await Task.sleep(for: Self.rest)
      guard !Task.isCancelled else { return }
      guard let bounds = index?.bounds else { return }
      gone = found
      go(.found(bounds))
    }
  }

  private func go(_ at: Aim) { aim = (at, (aim?.number ?? 0) + 1) }

  /// The photos of `places` on the map: its pins, their count and the places in sight are all made of them.
  private func narrow(_ list: [MapMarker], to found: Set<String>?) async {
    let (shown, made) = await Task.detached(priority: .userInitiated) { () -> ([MapMarker], MarkerIndex) in
      let shown = markersIn(list, found)
      let index = MarkerIndex(shown)
      _ = index.bounds
      return (shown, index)
    }.value
    guard !Task.isCancelled else { return }
    places = found
    markers = .ready(shown)
    index = made
    recluster()
    // Nothing is typed any more: back where the map was.
    if found == nil, gone != nil {
      gone = nil
      go(.back)
    }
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
          all = list
          let typed = search, locale = services.strings.locale.locale
          let found = await Task.detached(priority: .userInitiated) { mapPlacesMatching(list, typed, locale: locale) }.value
          await narrow(list, to: found)
          // Typed meanwhile: that search looked through the photos of before.
          if typed != search { find() }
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
      all = nil
      markers = .loading
      read()
    }
  }

  func styleLoaded(_ ok: Bool) { ground = ok ? .shown : .failed }

  /// A photo alone opens; several are shown closer.
  func tapped(_ cluster: MapCluster) -> MapBounds? {
    guard let markers = markers.value, markers.indices.contains(cluster.newest) else { return nil }
    if cluster.count == 1, let open = hooks.openPhoto {
      open(markers[cluster.newest].row, area ?? cluster.bounds)
      return nil
    }
    return cluster.bounds
  }

  func marker(_ cluster: MapCluster) -> MapMarker? {
    guard let list = markers.value, list.indices.contains(cluster.newest) else { return nil }
    return list[cluster.newest]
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
