import Foundation

// What the map and the places pages decide, without a map. Pure.

/// A rectangle of the earth, as the map shows it. `west` greater than `east` crosses the 180th meridian
/// (`map.repository.dart` `inBounds`).
public struct MapBounds: Hashable, Sendable {
  public var south: Double, west: Double, north: Double, east: Double

  public init(south: Double, west: Double, north: Double, east: Double) {
    self.south = south
    self.west = west
    self.north = north
    self.east = east
  }

  /// The whole earth, where nothing was shown yet.
  public static let world = MapBounds(south: -90, west: -180, north: 90, east: 180)

  public var crossesAntimeridian: Bool { west > east }

  public func contains(latitude: Double, longitude: Double) -> Bool {
    guard latitude >= south, latitude <= north else { return false }
    return crossesAntimeridian ? longitude >= west || longitude <= east : longitude >= west && longitude <= east
  }
}

public enum MapTheme: String, CaseIterable, Sendable {
  case system, light, dark

  /// Which of the server's two styles: the system's appearance decides only under `system` (`map_theme_override.dart`).
  public func isDark(systemIsDark: Bool) -> Bool {
    switch self {
    case .system: systemIsDark
    case .light: false
    case .dark: true
    }
  }
}

/// The map's options, as Flutter keeps them (`map_state.provider.dart`). Kept on the device, never on the server.
public struct MapOptions: Hashable, Sendable {
  public var theme = MapTheme.system
  public var onlyFavorites = false
  public var includeArchived = false
  public var withPartners = false
  /// Within this many days of now; 0 is any time. Ignored while a custom range is set.
  public var relativeDays = 0
  /// A custom range, in milliseconds; either end may be open.
  public var from: Int64?
  public var to: Int64?

  public init() {}

  public var hasCustomRange: Bool { from != nil || to != nil }

  /// The photos' instants that are shown: a custom range wins over the relative one (`map.repository.dart`).
  public func range(now: Int64) -> (from: Int64?, to: Int64?) {
    if hasCustomRange { return (from, to) }
    if relativeDays > 0 { return (now - Int64(relativeDays) * 86_400_000, nil) }
    return (nil, nil)
  }

  /// What "within" offers, in days (`map_settings_time_dropdown.dart`): any time, a day, a week, 30 days, and a year and three
  /// years back to the same day and time of the device's calendar, so a leap year counts its day.
  public static func relativeChoices(now: Date, calendar: Calendar = .current) -> [RelativeChoice] {
    func back(_ years: Int) -> Int {
      guard let then = calendar.date(byAdding: .year, value: -years, to: now) else { return years * 365 }
      return Int((now.timeIntervalSince(then) / 86_400).rounded(.down))
    }
    return [.init(days: 0, kind: .all), .init(days: 1, kind: .day), .init(days: 7, kind: .days), .init(days: 30, kind: .days),
            .init(days: back(1), kind: .year), .init(days: back(3), kind: .years(3))]
  }
}

/// One of the choices of "within", with what names it.
public struct RelativeChoice: Hashable, Sendable {
  public enum Kind: Hashable, Sendable { case all, day, days, year, years(Int) }
  public let days: Int
  public let kind: Kind
}

/// One photo with a place on the map. Markers come the newest first.
public struct MapMarker: Hashable, Sendable {
  public let row: RowKey
  public let asset: RemoteId
  public let latitude: Double
  public let longitude: Double
  /// The viewer's own, which decides where the map starts.
  public let isOwn: Bool
  /// For the list that stands in for the map under VoiceOver; nil where the server named none.
  public let city: String?
  public let country: String?

  public init(
    row: RowKey, asset: RemoteId, latitude: Double, longitude: Double, isOwn: Bool = true, city: String? = nil,
    country: String? = nil
  ) {
    self.row = row
    self.asset = asset
    self.latitude = latitude
    self.longitude = longitude
    self.isOwn = isOwn
    self.city = city
    self.country = country
  }

  public var coordinate: Coordinate { Coordinate(latitude: latitude, longitude: longitude) }
}

/// What the map shows, by place, for those who cannot see it: the most photos first, then by name. Photos without a city
/// are one group with a nil name, last.
public struct PlaceGroup: Hashable, Sendable, Identifiable {
  public let city: String?
  public let country: String?
  public let count: Int
  /// Where they all are, to show them.
  public let bounds: MapBounds
  public var id: String { (city ?? "") + "\u{1}" + (country ?? "") }
}

public func placeGroups(_ markers: [MapMarker]) -> [PlaceGroup] {
  var sums: [String: (city: String?, country: String?, count: Int, bounds: MapBounds)] = [:]
  for m in markers {
    let key = (m.city ?? "") + "\u{1}" + (m.country ?? "")
    var entry = sums[key] ?? (m.city, m.country, 0, MapBounds(south: 90, west: 180, north: -90, east: -180))
    entry.count += 1
    entry.bounds.south = min(entry.bounds.south, m.latitude)
    entry.bounds.north = max(entry.bounds.north, m.latitude)
    entry.bounds.west = min(entry.bounds.west, m.longitude)
    entry.bounds.east = max(entry.bounds.east, m.longitude)
    sums[key] = entry
  }
  return sums.values.map { PlaceGroup(city: $0.city, country: $0.country, count: $0.count, bounds: $0.bounds) }
  .sorted { a, b in
    if (a.city == nil) != (b.city == nil) { return b.city == nil }
    if a.count != b.count { return a.count > b.count }
    return utf16Order(a.city ?? "", b.city ?? "") < 0
  }
}

/// A city of the viewer's photos, with the photo that shows it (`remote_asset.repository.dart` `getPlaces`).
public struct Place: Hashable, Sendable, Identifiable {
  public let city: String
  public let cover: RemoteId
  /// Its country, as its newest photo says; nil where that one does not.
  public let country: String?
  public var id: String { city }

  public init(city: String, cover: RemoteId, country: String? = nil) {
    self.city = city
    self.cover = cover
    self.country = country
  }
}

// MARK: the location picker

/// One of the picker's two fields (`location_picker.dart`). It shows four decimals but keeps the whole value until it is
/// edited, accepts a comma for the point, and takes only what lies strictly inside the range.
public struct CoordinateField: Hashable, Sendable {
  public enum Axis: Sendable { case latitude, longitude }

  public let axis: Axis
  public private(set) var text: String
  /// The last value the text was; the start until it is edited.
  public private(set) var value: Double
  public private(set) var isValid = true

  public init(_ axis: Axis, _ value: Double?) {
    self.axis = axis
    self.value = value ?? 0
    text = Self.shown(value ?? 0)
  }

  /// Four decimals with a point, whatever the language: what Flutter's `toStringAsFixed(4)` shows.
  public static func shown(_ value: Double) -> String {
    let scaled = (abs(value) * 10_000).rounded()
    let whole = Int(scaled / 10_000), part = Int(scaled.truncatingRemainder(dividingBy: 10_000))
    let digits = String(part), fraction = String(repeating: "0", count: 4 - digits.count) + digits
    return (value < 0 && scaled > 0 ? "-" : "") + "\(whole).\(fraction)"
  }

  public func parse(_ text: String) -> Double? {
    let clean = text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
    guard clean.wholeMatch(of: /[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?/) != nil, let v = Double(clean) else { return nil }
    let limit = axis == .latitude ? 90.0 : 180.0
    return v > -limit && v < limit ? v : nil
  }

  /// Typing: the value follows while the text is a number in range, and stays where it was otherwise.
  public mutating func edit(_ text: String) {
    self.text = text
    if let v = parse(text) { value = v }
  }

  /// Done or Update: says whether the text is a coordinate.
  @discardableResult
  public mutating func check() -> Bool {
    isValid = parse(text) != nil
    return isValid
  }

  /// From the map: both are set, shown with four decimals.
  public mutating func set(_ value: Double) {
    self.value = value
    text = Self.shown(value)
    isValid = true
  }
}

/// A place a photo is moved to.
public struct Coordinate: Hashable, Sendable {
  public let latitude: Double
  public let longitude: Double
  public init(latitude: Double, longitude: Double) {
    self.latitude = latitude
    self.longitude = longitude
  }
}

/// Both fields, checked together: nothing is saved when either is wrong, and both say so.
public func pickedCoordinate(_ latitude: inout CoordinateField, _ longitude: inout CoordinateField) -> Coordinate? {
  let a = latitude.check(), b = longitude.check()
  return a && b ? Coordinate(latitude: latitude.value, longitude: longitude.value) : nil
}

/// Apple Maps for a place, as Flutter opens it on iOS (`exif_map.dart`): the system hands it to the Maps app. Only on
/// the user's word, since the place then goes to Apple.
public func appleMapsLink(_ c: Coordinate, zoom: Int = 16) -> URL? {
  let at = plainDecimal(c.latitude) + "," + plainDecimal(c.longitude)
  return URL(string: "https://maps.apple.com/?ll=\(at)&q=\(at)&z=\(zoom)")
}

/// The maps app a photo's place opens in, as the user chose it.
public enum MapsApp: String, CaseIterable, Sendable {
  case apple, google

  public func link(_ c: Coordinate) -> URL? {
    switch self {
    case .apple: appleMapsLink(c)
    case .google: googleMapsLink(c)
    }
  }
}

/// Google Maps for a place, by its documented address (Maps URLs), which needs no key. The system opens it in the Google Maps app
/// where that is installed and in the browser otherwise. The comma is escaped, as Google asks. Only on the user's word, since the
/// place then goes to Google.
public func googleMapsLink(_ c: Coordinate) -> URL? {
  URL(string: "https://www.google.com/maps/search/?api=1&query=\(plainDecimal(c.latitude))%2C\(plainDecimal(c.longitude))")
}

/// Never as `1e-05`, which is no coordinate to a maps app, and the same in every language: seven decimals at most (about a
/// centimetre), trailing zeros dropped, at least one kept.
public func plainDecimal(_ value: Double) -> String {
  guard value.isFinite else { return "0.0" }
  let scaled = (abs(value) * 10_000_000).rounded()
  guard scaled < 9e15 else { return "0.0" }
  let whole = UInt64(scaled) / 10_000_000, part = UInt64(scaled) % 10_000_000
  var fraction = String(part)
  fraction = String(repeating: "0", count: 7 - fraction.count) + fraction
  while fraction.count > 1, fraction.hasSuffix("0") { fraction.removeLast() }
  return (value < 0 && scaled > 0 ? "-" : "") + "\(whole).\(fraction)"
}

extension Route {
  /// The map, where `at` is when there is one.
  public static func map(_ at: Coordinate?) -> Route { at.map { .mapAt(latitude: $0.latitude, longitude: $0.longitude) } ?? .map }

  /// Where the map route opens; nil for the map as it was left.
  public var coordinate: Coordinate? {
    if case let .mapAt(latitude, longitude) = self { return Coordinate(latitude: latitude, longitude: longitude) }
    return nil
  }
}
