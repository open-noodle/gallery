import CoreAPI
import CoreModel
import Foundation

/// Places and the map's photos as synced. The map shows what the timeline shows, by the timeline's own rule of spaces
/// (`SpacePaths`), with the map's options on top (`map.repository.dart`): archived ones on request, favorites only, partners
/// who are in the timeline only on request, and a range of time.
public struct DatabasePlaces: PlacesLibrary {
  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  public func places(of viewer: RemoteId) -> AsyncThrowingStream<[Place], any Error> {
    db.observe([Self.places]) { sql in
      try sql.query(Self.places, viewer) { Place(city: $0.text(0), cover: $0.id(1), country: $0.textOrNil(3)) }
    }
  }

  public func markers(of viewer: RemoteId, _ options: MapOptions, now: @escaping @Sendable () -> Int64)
    -> AsyncThrowingStream<[MapMarker], any Error>
  {
    db.observe([Self.markers.byPlace] + MapFilter.paths) { sql in
      try MapFilter(viewer, options, now()).markers(sql)
    }
  }

  public func location(of asset: RemoteId) async throws -> Coordinate? {
    try await db.read {
      try $0.single(Self.location, asset) { Coordinate(latitude: $0.real(0), longitude: $0.real(1)) }
    }
  }

  /// The viewer's own photos of the timeline, by city, each with its newest one: SQLite takes the other columns from the row
  /// that `max` picked, the country too. By the bytes of the name, as Flutter's query orders them.
  static let places = """
    SELECT e.city, r.id, max(r.created_at), e.country
    FROM remote_exif e INDEXED BY remote_exif_city
    CROSS JOIN remote_asset r ON r.id = e.asset_id
    WHERE e.city IS NOT NULL AND r.owner_id = ?1 AND r.deleted_at IS NULL AND r.visibility = 'timeline'
    GROUP BY e.city
    ORDER BY e.city
    """

  static let markers = MapFilter.select(
    "r.row_key, r.id, e.latitude, e.longitude, \(MapFilter.owner), e.city, e.country", bounded: false,
    order: "r.created_at DESC, r.row_key DESC")

  static let location = """
    SELECT latitude, longitude FROM remote_exif WHERE asset_id = ?1 AND latitude IS NOT NULL AND longitude IS NOT NULL
    """
}

/// The photos the map shows in one part of it, for the list below the map (`geographicMap`): the same ones as its markers,
/// in the timeline's order.
public struct MapTimeline: DatabaseTimeline {
  private let filter: MapFilter
  private let bounds: MapBounds
  private let places: Set<String>?

  /// `places`: only photos taken in one of these cities or countries, as the map's search found them; nil is anywhere.
  public init(viewer: RemoteId, options: MapOptions, bounds: MapBounds, places: Set<String>? = nil, now: Int64) {
    filter = MapFilter(viewer, options, now)
    self.bounds = bounds
    self.places = places
  }

  public var statements: [String] { [Self.photos.byPlace] + MapFilter.paths }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    let paths = try SpacePaths(sql, filter.viewer, .both)
    var out = IndexBuilder(expected: 0)
    // A search by place is for few of them.
    let isFull = try places == nil && filter.isFull(sql, bounds)
    try sql.each(isFull ? Self.photos.byPhoto : Self.photos.byPlace, filter.arguments(bounds, places)) {
      let key = $0.long(0)
      guard paths.shows(key, owner: filter.owner($0.long(3))) else { return }
      out.add(key, Tile($0.long(1)), more: ($0.bool(2) ? TileFlags.onDevice.rawValue : 0) | paths.badges.flags(key))
    }
    return out.build(version: version)
  }

  static let photos = MapFilter.select(
    "r.row_key, r.tile, \(onDevice), \(MapFilter.owner)", bounded: true,
    order: "r.group_day DESC, r.created_at DESC, r.row_key DESC")
}

/// One city's photos (`place()`): the viewer's, partners' who are in the timeline, and what spaces bring into it.
public struct PlaceTimeline: DatabaseTimeline {
  private let viewer: RemoteId
  private let city: String

  public init(viewer: RemoteId, city: String) {
    self.viewer = viewer
    self.city = city
  }

  public var statements: [String] { [Self.photos] + MapFilter.paths }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    let paths = try SpacePaths(sql, viewer, .both)
    var out = IndexBuilder(expected: 0)
    try sql.each(Self.photos, [viewer, city]) {
      let key = $0.long(0)
      guard paths.shows(key, owner: $0.long(3)) else { return }
      out.add(key, Tile($0.long(1)), more: ($0.bool(2) ? TileFlags.onDevice.rawValue : 0) | paths.badges.flags(key))
    }
    return out.build(version: version)
  }

  static let photos = """
    SELECT r.row_key, r.tile, \(onDevice), \(MapFilter.owner)
    FROM remote_exif e INDEXED BY remote_exif_city
    CROSS JOIN remote_asset r ON r.id = e.asset_id
    WHERE e.city = ?2 AND r.deleted_at IS NULL AND r.visibility = 'timeline'
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// The map's options as SQL. Arguments: ?1 viewer, ?2 archived too, ?3 favorites only, ?4 from, ?5 to, and with bounds ?6
/// south, ?7 north, ?8 west, ?9 east, ?10 whether they cross the 180th meridian, ?11 the places searched as a JSON list.
struct MapFilter: Sendable {
  let viewer: RemoteId
  let options: MapOptions
  let from: Int64?
  let to: Int64?

  init(_ viewer: RemoteId, _ options: MapOptions, _ now: Int64) {
    self.viewer = viewer
    self.options = options
    (from, to) = options.range(now: now)
  }

  /// 0 the viewer's, 1 a partner's who is in the timeline, 2 anyone else's, as `SpacePaths.shows` reads it.
  static let owner = "CASE WHEN r.owner_id = ?1 THEN 0 WHEN r.owner_id IN \(MainTimeline.owners) THEN 1 ELSE 2 END"

  /// Without partners a partner's photo is anyone's: it shows only through a space (`timelineUsersProvider`).
  func owner(_ code: Int64) -> Int64 { code == 1 && !options.withPartners ? 2 : code }

  /// What decides which rows show, for `observe`.
  static let paths = [MainTimeline.directPaths, MainTimeline.albumPaths, MainTimeline.libraryPaths, MainTimeline.spaces]

  /// The same rows in the same order, read in one of two ways.
  struct Query {
    /// From the places: each photo is looked up, all over the table. What there is to do is as much as there are places.
    let byPlace: String
    /// From the timeline's index, which has only what is in the timeline: both tables are read nearly as they lie, and no photo
    /// of another time is looked up, but every photo of the library is passed, however few have a place. None of the archive.
    let byPhoto: String
  }

  static func select(_ columns: String, bounded: Bool, order: String) -> Query {
    func from(_ tables: String) -> String {
      """
      SELECT \(columns)
      FROM \(tables)
      WHERE e.latitude IS NOT NULL AND e.longitude IS NOT NULL
      AND r.deleted_at IS NULL AND (r.visibility = 'timeline' OR ?2 AND r.visibility = 'archive')
      AND (NOT ?3 OR r.is_favorite = 1)
      AND (?4 IS NULL OR r.created_at >= ?4) AND (?5 IS NULL OR r.created_at <= ?5)
      \(bounded ? Self.inBounds : "")
      ORDER BY \(order)
      """
    }
    return Query(
      byPlace: from("remote_exif e INDEXED BY remote_exif_place CROSS JOIN remote_asset r ON r.id = e.asset_id"),
      byPhoto: from(
        """
        remote_asset r INDEXED BY remote_asset_timeline CROSS JOIN remote_exif e
        ON e.asset_id = r.id AND r.visibility = 'timeline' AND r.deleted_at IS NULL
        """))
  }

  /// With one photo in so many on the map, both ways take as long; with more, by photo is faster.
  private static let full = 2

  /// Row keys count up, so the last is at least how many there are. Nothing but the index of places is read, and no more of it
  /// than decides.
  static let fullness = """
    SELECT (SELECT count(*) FROM (
      SELECT 1 FROM remote_exif e INDEXED BY remote_exif_place WHERE e.latitude BETWEEN ?1 AND ?2
      AND (CASE WHEN ?5 THEN e.longitude >= ?3 OR e.longitude <= ?4 ELSE e.longitude BETWEEN ?3 AND ?4 END)
      LIMIT (SELECT max(row_key) / \(full) FROM remote_asset)
    )) >= (SELECT max(row_key) / \(full) FROM remote_asset)
    """

  /// Whether so many photos are within `b` that the map is read by photo.
  func isFull(_ sql: Sql, _ b: MapBounds) throws -> Bool {
    guard !options.includeArchived else { return false }
    return try sql.single(Self.fullness, b.south, b.north, b.west, b.east, b.crossesAntimeridian) { $0.longOrNil(0) == 1 } ?? false
  }

  /// Edges belong to it (`inBounds`).
  static let inBounds = """
    AND e.latitude BETWEEN ?6 AND ?7
    AND (CASE WHEN ?10 THEN e.longitude >= ?8 OR e.longitude <= ?9 ELSE e.longitude BETWEEN ?8 AND ?9 END)
    AND (?11 IS NULL OR e.city IN (SELECT value FROM json_each(?11)) OR e.country IN (SELECT value FROM json_each(?11)))
    """

  var arguments: [(any Bindable)?] {
    [viewer, options.includeArchived, options.onlyFavorites, from, to]
  }

  func arguments(_ b: MapBounds, _ places: Set<String>?) -> [(any Bindable)?] {
    arguments + [b.south, b.north, b.west, b.east, b.crossesAntimeridian, places.map(Self.json)]
  }

  private static func json(_ places: Set<String>) -> String {
    // A list of strings always encodes.
    String(decoding: (try? JSONEncoder().encode(places.sorted())) ?? Data("[]".utf8), as: UTF8.self)
  }

  func markers(_ sql: Sql) throws -> [MapMarker] {
    let paths = try SpacePaths(sql, viewer, .both)
    var out: [MapMarker] = []
    let markers = DatabasePlaces.markers
    try sql.each(try isFull(sql, .world) ? markers.byPhoto : markers.byPlace, arguments) {
      let key = $0.long(0), code = $0.long(4)
      guard paths.shows(key, owner: owner(code)) else { return }
      out.append(
        MapMarker(
          row: RowKey(low: key), asset: $0.id(1), latitude: $0.real(2), longitude: $0.real(3), isOwn: code == 0,
          city: $0.textOrNil(5), country: $0.textOrNil(6)))
    }
    return out
  }
}

/// A photo of the server is on the device if some device photo has its bytes.
private let onDevice = "EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)"
