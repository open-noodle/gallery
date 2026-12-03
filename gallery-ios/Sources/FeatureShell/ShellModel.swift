import CoreModel
import Foundation
import GalleryStrings
import Observation
import SwiftUI

/// The places of the app. The first five are the bar's as it comes, in its order; the others are pages the user may put in it.
public enum ShellPlace: String, CaseIterable, Codable, Sendable, Identifiable {
  case photos, albums, spaces, library, search
  case people, places, map, memories, favorites, folders, cleanup
  public var id: String { rawValue }

  public var title: StringKey {
    switch self {
    case .photos: S.photos
    case .albums: S.albums
    case .spaces: S.spaces
    case .library: S.library
    case .search: S.search
    case .people: S.people
    case .places: S.places
    case .map: S.map
    case .memories: S.memories
    case .favorites: S.favorites
    case .folders: S.folders
    case .cleanup: S.cleanup
    }
  }

  /// As the Library's rows and shelves show the same pages.
  public var symbol: String {
    switch self {
    case .photos: "photo.on.rectangle.angled"
    case .albums: "rectangle.stack"
    case .spaces: "person.2"
    case .library: "books.vertical"
    case .search: "magnifyingglass"
    case .people: "person.crop.circle"
    case .places: "mappin.and.ellipse"
    case .map: "map"
    case .memories: "clock.arrow.circlepath"
    case .favorites: "heart"
    case .folders: "folder"
    case .cleanup: "sparkles"
    }
  }

  /// Albums and Spaces share a place in a narrow bar that was never arranged.
  var isPair: Bool { self == .albums || self == .spaces }

  /// The bar as it came before it could be arranged.
  static let standard: [ShellPlace] = [.photos, .albums, .spaces, .library, .search]

  /// Its stack holds the app's routes; cleanup's holds its own pages.
  public var hasRoutes: Bool { self != .cleanup }

  /// Always in the bar. Photos opens it and Search closes it; the Library holds every page the bar does not, so it stays too.
  public var isFixed: Bool { self == .photos || self == .search || self == .library }
}

/// Which places the bar has.
public struct ShellBar: Equatable, Sendable {
  /// The most places a bar has, Search with them: the system's bar on a phone shows five, and with a sixth puts the last ones,
  /// Search and the Library among them, behind a "More" tab (seen on the simulator, 2026-12-03).
  public static let most = 5

  /// What has a page. A place appears when its slice does.
  public var registered: Set<ShellPlace>
  /// Room for both Albums and Spaces.
  public var isWide: Bool
  public var spacesInBar: Bool
  /// The server has none, or it is not known yet whether it has.
  public var hasSpaces: Bool
  /// The server has cleanup; false until that is known.
  public var hasCleanup: Bool
  /// View only: nothing but the photos.
  public var readOnly: Bool
  /// The places the user arranged, in their order. Nil: never arranged, so the bar is as it came (Albums or Spaces on a phone
  /// as `spacesInBar` says, both on a tablet), whatever it had before it could be arranged.
  public var chosen: [ShellPlace]?

  public init(
    registered: Set<ShellPlace>, isWide: Bool = false, spacesInBar: Bool = true, hasSpaces: Bool = true, hasCleanup: Bool = false,
    readOnly: Bool = false, chosen: [ShellPlace]? = nil
  ) {
    self.registered = registered
    self.isWide = isWide
    self.spacesInBar = spacesInBar
    self.hasSpaces = hasSpaces
    self.hasCleanup = hasCleanup
    self.readOnly = readOnly
    self.chosen = chosen
  }

  /// It has a page, and the server has what the page shows. A chosen place that is not is left out of the bar, never an empty tab.
  public func offers(_ place: ShellPlace) -> Bool {
    guard registered.contains(place) else { return false }
    switch place {
    case .spaces: return hasSpaces
    case .cleanup: return hasCleanup
    default: return true
    }
  }

  public var places: [ShellPlace] {
    guard let chosen else { return standard }
    return Self.fitted(Self.arranged(chosen).filter(offers))
  }

  /// What the bar shows now, as the place to start arranging from.
  public var arrangement: [ShellPlace] { chosen.map(Self.arranged) ?? standard }

  /// As it came: Albums or Spaces on a phone, both on a tablet.
  private var standard: [ShellPlace] {
    let spaces = hasSpaces && registered.contains(.spaces)
    let slot: ShellPlace = spaces && (spacesInBar || !registered.contains(.albums)) ? .spaces : .albums
    return ShellPlace.standard.filter { place in
      guard registered.contains(place) else { return false }
      if place == .spaces, !spaces { return false }
      return isWide || !place.isPair || place == slot
    }
  }

  /// Each place once, Photos first, Search last, the Library somewhere between.
  static func arranged(_ list: [ShellPlace]) -> [ShellPlace] {
    var middle: [ShellPlace] = []
    for place in list where place != .photos && place != .search && !middle.contains(place) { middle.append(place) }
    if !middle.contains(.library) { middle.append(.library) }
    return [.photos] + middle + [.search]
  }

  /// No more than `most`: the last of the others go, never one that is fixed.
  static func fitted(_ list: [ShellPlace]) -> [ShellPlace] {
    var list = list
    while list.count > most, let last = list.lastIndex(where: { !$0.isFixed }) { list.remove(at: last) }
    return list
  }

  /// Where someone who is at `place` is when the bar was `before`. The pair's place in the bar is kept when the other one takes it;
  /// when a wide bar becomes a narrow one, the Library holds what left it.
  func place(_ place: ShellPlace, after before: ShellBar) -> ShellPlace {
    let now = places
    if now.contains(place) { return place }
    if place.isPair {
      let hadBoth = before.places.filter(\.isPair).count == 2
      if hadBoth, now.contains(.library) { return .library }
      if let other = now.first(where: \.isPair) { return other }
      if now.contains(.library) { return .library }
    }
    return now.first ?? .photos
  }
}

/// Where the user is: a place of the bar, and what was opened in each.
@MainActor @Observable
public final class ShellModel {
  public private(set) var place: ShellPlace
  public var paths: [ShellPlace: [Route]]
  public private(set) var bar: ShellBar
  /// What a place does when it is tapped while it shows and nothing is open in it, or whenever it is tapped.
  @ObservationIgnored public var onAgain: [ShellPlace: () -> Void] = [:]
  @ObservationIgnored public var onTap: [ShellPlace: () -> Void] = [:]
  /// A place that cannot be gone to.
  @ObservationIgnored public var onRefused: () -> Void = {}

  public init(_ bar: ShellBar, saved: Saved = Saved()) {
    self.bar = bar
    let known = saved.place.flatMap { ShellPlace(rawValue: $0) } ?? .photos
    place = bar.place(known, after: bar)
    paths = [:]
    if bar.readOnly { place = .photos }
    for (name, path) in saved.paths { if let place = ShellPlace(rawValue: name) { paths[place] = path } }
  }

  /// A tap on a place of the bar.
  public func select(_ to: ShellPlace) {
    if bar.readOnly, to != .photos { return onRefused() }
    guard bar.places.contains(to) else { return }
    onTap[to]?()
    guard to == place else { return place = to }
    // Its first page before anything else: what was opened there closes.
    if let path = paths[to], !path.isEmpty {
      paths[to] = []
    } else {
      onAgain[to]?()
    }
  }

  public func set(_ bar: ShellBar) {
    guard bar != self.bar else { return }
    let before = self.bar
    self.bar = bar
    let to = bar.readOnly ? .photos : bar.place(place, after: before)
    if to != place { place = to }
  }

  public func open(_ route: Route, in place: ShellPlace? = nil) {
    if let place, place != self.place, bar.places.contains(place), !bar.readOnly { self.place = place }
    // Cleanup's stack is its own: what opens from it goes over the Library, which is always in the bar.
    if !self.place.hasRoutes { self.place = bar.places.contains(.library) ? .library : .photos }
    paths[self.place, default: []].append(route)
  }

  // MARK: Restoring

  public struct Saved: Codable, Equatable, Sendable {
    public var place: String?
    public var paths: [String: [Route]]

    public init(place: String? = nil, paths: [String: [Route]] = [:]) {
      self.place = place
      self.paths = paths
    }

    private enum Keys: String, CodingKey { case place, paths }

    /// What a later version saved is not an error. A path with a destination this version does not know is none.
    public init(from decoder: any Decoder) throws {
      let box = try decoder.container(keyedBy: Keys.self)
      place = (try? box.decodeIfPresent(String.self, forKey: .place)) ?? nil
      paths = [:]
      guard let inner = try? box.nestedContainer(keyedBy: Name.self, forKey: .paths) else { return }
      for key in inner.allKeys { paths[key.stringValue] = try? inner.decode([Route].self, forKey: key) }
    }

    private struct Name: CodingKey {
      let stringValue: String
      var intValue: Int? { nil }
      init?(stringValue: String) { self.stringValue = stringValue }
      init?(intValue: Int) { nil }
    }
  }

  public var saved: Saved {
    let open = paths.filter { !$0.value.isEmpty }.map { ($0.key.rawValue, $0.value) }
    return Saved(place: place.rawValue, paths: Dictionary(uniqueKeysWithValues: open))
  }
}

/// A link that came while nobody was signed in waits for the sign-in, once.
@MainActor @Observable
public final class PendingLink {
  public private(set) var waiting: Route?

  public init(_ waiting: Route? = nil) { self.waiting = waiting }

  /// Where to go now, if anywhere.
  /// `server` is the signed-in session's address: links to it are followed, links to any other server never.
  public func receive(_ link: String, signedIn: Bool, server: String? = nil) -> Route? {
    switch DeepLinkParser.parse(link, signedIn: signedIn, server: server) {
    case let .open(route): return route
    case let .needsSession(route):
      waiting = route
      return nil
    case .unsupported: return nil
    }
  }

  public func signedIn() -> Route? {
    defer { waiting = nil }
    return waiting
  }
}
