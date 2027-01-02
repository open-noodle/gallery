import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// Places and the map as synced: `map_repository_test.dart`, the `place()` and `map()` cases of
/// `timeline_repository_test.dart`, and the permission matrix they share (`_shared_permission_matrix.dart`).
struct PlaceQueriesTests {
  private func exif(_ w: World, _ asset: String, _ lat: Double?, _ lon: Double?, city: String? = nil, country: String? = nil) async throws {
    try await w.upsert(
      .remoteExif, w.id(asset), city, nil, country, nil, "", nil, nil, nil, nil, nil, nil, lat, lon, nil, nil, nil, nil, nil, nil, nil, nil)
  }

  private func first<T>(_ stream: AsyncThrowingStream<T, any Error>) async throws -> T? {
    for try await value in stream { return value }
    return nil
  }

  private func markers(_ w: World, _ o: MapOptions = MapOptions(), now: Int64 = millis("2026-01-01T00:00:00Z")) async throws -> [String] {
    try await first(DatabasePlaces(w.db).markers(of: w.id(w.viewer), o) { now })?.map { w.name($0.asset) } ?? []
  }

  private func all() -> MapOptions {
    var o = MapOptions()
    o.withPartners = true
    return o
  }

  // MARK: who sees what (`runPermissionMatrix`)

  /// Every path of the matrix, on the markers, the list below the map and a place's page alike. Partners count on the map only
  /// when asked for; a place's page has them as the timeline does.
  @Test func theMapShowsWhatTheTimelineShows() async throws {
    try await world { w in
      try await w.partner("partner")
      try await w.upsert(.partner, w.id("quiet"), w.id(w.viewer), false)
      for (name, owner) in [
        ("mine", "viewer"), ("partners", "partner"), ("quiets", "quiet"), ("strangers", "stranger"), ("spaced", "owner"),
        ("hiddenSpace", "owner"), ("libraried", "owner"), ("albumed", "owner"), ("hiddenAlbum", "owner"),
      ] {
        try await w.asset(name, owner: owner, library: name == "libraried" ? "lib" : nil)
        try await exif(w, name, 48.85, 2.35, city: "Paris")
      }
      try await w.space("shown")
      try await w.member("shown")
      try await w.inSpace("shown", "spaced")
      try await w.linkLibrary("shown", "lib")
      try await w.linkAlbum("shown", "album")
      try await w.inAlbum("album", "albumed")
      try await w.linkAlbum("shown", "hidden album")
      try await w.inAlbum("hidden album", "hiddenAlbum")
      try await w.hide("shown", "hidden album")
      try await w.space("off")
      try await w.member("off", shown: false)
      try await w.inSpace("off", "hiddenSpace")

      let expected: Set = ["mine", "partners", "spaced", "libraried", "albumed"]
      #expect(Set(try await markers(w, all())) == expected)
      #expect(Set(try await markers(w)) == expected.subtracting(["partners"]), "partners only when asked for")
      let viewer = w.id(w.viewer)
      #expect(Set(try await w.photos(MapTimeline(viewer: viewer, options: all(), bounds: .world, now: 0))) == expected)
      #expect(Set(try await w.photos(PlaceTimeline(viewer: viewer, city: "Paris"))) == expected)
      // The same as the main timeline shows: the map is no way around a space's or a viewer's own hiding.
      #expect(Set(try await w.timeline()) == expected)
    }
  }

  @Test func aSpacePhotoGoesWithItsLink() async throws {
    try await world { w in
      try await w.asset("a1", owner: "owner")
      try await exif(w, "a1", 48.85, 2.35)
      try await w.space("space1")
      try await w.member("space1")
      try await w.inSpace("space1", "a1")
      let stream = DatabasePlaces(w.db).markers(of: w.id(w.viewer), MapOptions()) { 0 }
      var seen: [[String]] = []
      for try await list in stream {
        seen.append(list.map { w.name($0.asset) })
        if seen.count == 1 { try await w.db.write { [w] in try $0.delete(.sharedSpaceAsset, w.id("space1"), w.id("a1")) } }
        if seen.count == 2 { break }
      }
      #expect(seen == [["a1"], []], "markers are read again when a sync changes what shows (`map_state_provider_test.dart`)")
    }
  }

  /// `map() bucket stream re-emits` and `place() bucket stream re-emits when a shared_space_asset row is deleted`.
  @Test func theListsAreReadAgainWhenALinkGoes() async throws {
    try await world { w in
      try await w.asset("a1", owner: "owner")
      try await exif(w, "a1", 38.7, -9.1, city: "Lisbon")
      try await w.space("space1")
      try await w.member("space1")
      let viewer = w.id(w.viewer)
      let timelines: [any DatabaseTimeline] = [
        MapTimeline(viewer: viewer, options: MapOptions(), bounds: .world, now: 0), PlaceTimeline(viewer: viewer, city: "Lisbon"),
      ]
      for timeline in timelines {
        try await w.inSpace("space1", "a1")
        var seen: [[String]] = []
        for try await snapshot in w.db.observe(timeline.statements, { try timeline.snapshot($0, version: 0) }) {
          seen.append(try await w.names(snapshot))
          if seen.count == 1 { try await w.db.write { [w] in try $0.delete(.sharedSpaceAsset, w.id("space1"), w.id("a1")) } }
          if seen.count == 2 { break }
        }
        #expect(seen == [["a1"], []], "\(type(of: timeline))")
      }
    }
  }

  // MARK: the options (`map.repository.dart`)

  @Test func archivedFavoritesAndTimeAreOptions() async throws {
    try await world { w in
      try await w.asset("old", at: "2020-01-01T12:00:00Z")
      try await w.asset("new", at: "2025-12-30T12:00:00Z", favorite: true)
      try await w.asset("archived", at: "2025-06-01T12:00:00Z", visibility: "archive")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("gone", deleted: true)
      try await w.asset("nowhere")
      for a in ["old", "new", "archived", "locked", "gone"] { try await exif(w, a, 1, 1) }
      try await exif(w, "nowhere", nil, nil, city: "Paris")

      #expect(try await markers(w) == ["new", "old"], "the newest first; never locked, trashed or placeless")
      var o = MapOptions()
      o.includeArchived = true
      #expect(try await markers(w, o) == ["new", "archived", "old"])
      o.onlyFavorites = true
      #expect(try await markers(w, o) == ["new"])
      o = MapOptions()
      o.relativeDays = 7
      #expect(try await markers(w, o, now: millis("2026-01-01T00:00:00Z")) == ["new"])
      o.from = millis("2019-01-01T00:00:00Z")
      o.to = millis("2021-01-01T00:00:00Z")
      #expect(try await markers(w, o) == ["old"], "a range wins over days back, and both its ends belong to it")
      o.from = millis("2020-01-01T12:00:00Z")
      o.to = millis("2020-01-01T12:00:00Z")
      #expect(try await markers(w, o) == ["old"])
    }
  }

  /// `map() hides out-of-bounds asset even when viewer-visible`, and the 180th meridian.
  @Test func theListBelowTheMapIsWhatIsInSight() async throws {
    try await world { w in
      for (name, lat, lon) in [("lisbon", 38.7, -9.1), ("fiji", -17.7, 178.0), ("samoa", -13.8, -172.0), ("paris", 48.85, 2.35)] {
        try await w.asset(name)
        try await exif(w, name, lat, lon)
      }
      let viewer = w.id(w.viewer)
      let europe = MapBounds(south: 30, west: -20, north: 60, east: 10)
      #expect(Set(try await w.photos(MapTimeline(viewer: viewer, options: MapOptions(), bounds: europe, now: 0))) == ["lisbon", "paris"])
      let pacific = MapBounds(south: -30, west: 170, north: 0, east: -170)
      #expect(Set(try await w.photos(MapTimeline(viewer: viewer, options: MapOptions(), bounds: pacific, now: 0))) == ["fiji", "samoa"])
      let edge = MapBounds(south: 38.7, west: -9.1, north: 38.7, east: -9.1)
      #expect(try await w.photos(MapTimeline(viewer: viewer, options: MapOptions(), bounds: edge, now: 0)) == ["lisbon"])
    }
  }

  /// The map's search: the list is of the places found and in sight, by city or country, whatever the names hold; no place
  /// found is no photo, and no search is all of them.
  @Test func theListBelowTheMapIsOfThePlacesSearched() async throws {
    try await world { w in
      for (name, lat, lon, city, country) in [
        ("lisbon", 38.7, -9.1, "Lisbon", "Portugal"), ("coast", 38.9, -9.4, nil, "Portugal"), ("paris", 48.85, 2.35, "Paris", "France"),
        ("quoted", 48.9, 2.4, "L'\"Île\"", "France"), ("nowhere", 40, 0, nil, nil),
      ] as [(String, Double, Double, String?, String?)] {
        try await w.asset(name)
        try await exif(w, name, lat, lon, city: city, country: country)
      }
      let viewer = w.id(w.viewer)
      func list(_ places: Set<String>?, _ bounds: MapBounds = .world) async throws -> Set<String> {
        Set(try await w.photos(MapTimeline(viewer: viewer, options: MapOptions(), bounds: bounds, places: places, now: 0)))
      }
      #expect(try await list(nil).count == 5)
      #expect(try await list(["Portugal"]) == ["lisbon", "coast"])
      #expect(try await list(["Paris", "Lisbon"]) == ["paris", "lisbon"])
      #expect(try await list(["L'\"Île\""]) == ["quoted"])
      #expect(try await list([]).isEmpty)
      #expect(try await list(["Portugal"], MapBounds(south: 40, west: -20, north: 60, east: 10)).isEmpty, "found, but out of sight")
    }
  }

  // MARK: places (`getPlaces`, `place()`)

  /// The viewer's own photos of the timeline, by city, each with its newest; by the bytes of the name, as Flutter orders them.
  @Test func placesAreTheViewersOwnCities() async throws {
    try await world { w in
      try await w.asset("p1", at: "2024-01-01T12:00:00Z")
      try await w.asset("p2", at: "2025-01-01T12:00:00Z")
      try await w.asset("z1")
      try await w.asset("e1")
      try await w.asset("theirs", owner: "stranger")
      try await w.asset("archived", visibility: "archive")
      try await w.asset("gone", deleted: true)
      try await exif(w, "p1", nil, nil, city: "Paris")
      try await exif(w, "p2", nil, nil, city: "Paris")
      try await exif(w, "z1", nil, nil, city: "Zürich")
      try await exif(w, "e1", nil, nil, city: "Évora")
      try await exif(w, "theirs", nil, nil, city: "Oslo")
      try await exif(w, "archived", nil, nil, city: "Rome")
      try await exif(w, "gone", nil, nil, city: "Rome")
      let places = try await first(DatabasePlaces(w.db).places(of: w.id(w.viewer))) ?? []
      #expect(places.map(\.city) == ["Paris", "Zürich", "Évora"])
      #expect(places.first.map { w.name($0.cover) } == "p2", "its newest photo")
    }
  }

  /// Each city carries its country, as its newest photo says, so that list search finds a city by its country;
  /// a city whose newest photo has none has none.
  @Test func eachPlaceCarriesTheCountryOfItsNewestPhoto() async throws {
    try await world { w in
      try await w.asset("old", at: "2024-01-01T12:00:00Z")
      try await w.asset("new", at: "2025-01-01T12:00:00Z")
      try await w.asset("bare")
      try await exif(w, "old", nil, nil, city: "Porto", country: "Portugal (old)")
      try await exif(w, "new", nil, nil, city: "Porto", country: "Portugal")
      try await exif(w, "bare", nil, nil, city: "Atlantis")
      let places = try await first(DatabasePlaces(w.db).places(of: w.id(w.viewer))) ?? []
      #expect(places.map(\.city) == ["Atlantis", "Porto"])
      #expect(places.map(\.country) == [nil, "Portugal"])
    }
  }

  /// `place() hides assets with wrong city` and `hides stranger asset with matching city`.
  @Test func aPlacesPageIsItsCityAlone() async throws {
    try await world { w in
      try await w.asset("here")
      try await w.asset("there")
      try await w.asset("stranger's", owner: "stranger")
      try await w.asset("archived", visibility: "archive")
      try await exif(w, "here", 1, 1, city: "Lisbon")
      try await exif(w, "there", 1, 1, city: "Porto")
      try await exif(w, "stranger's", 1, 1, city: "Lisbon")
      try await exif(w, "archived", 1, 1, city: "Lisbon")
      #expect(try await w.photos(PlaceTimeline(viewer: w.id(w.viewer), city: "Lisbon")) == ["here"])
    }
  }

  @Test func whereOnePhotoWasTaken() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await exif(w, "a", 37.760078, -122.509567)
      try await exif(w, "b", nil, nil, city: "Paris")
      let places = DatabasePlaces(w.db)
      #expect(try await places.location(of: w.id("a")) == Coordinate(latitude: 37.760078, longitude: -122.509567))
      #expect(try await places.location(of: w.id("b")) == nil)
      #expect(try await places.location(of: w.id("none")) == nil)
    }
  }

  // MARK: the two ways to read a map

  private func rows(_ w: World, _ sql: String, _ args: [(any Bindable)?], _ columns: Int32) async throws -> [String] {
    try await w.db.read { try $0.query(sql, args) { row in (0..<columns).map { row.textOrNil($0) ?? "-" }.joined(separator: "|") } }
  }

  /// Each on its own, whichever the app would take: the same rows, columns and order.
  @Test(arguments: 300..<330 as Range<UInt64>) func aMapReadByPhotoIsTheMapReadByPlace(seed: UInt64) async throws {
    try await world { w in
      var random = SplitMix64(seed)
      try await w.partner("partner")
      let days = (1...4).flatMap { day in (0..<3).map { "2024-01-0\(day)T12:00:0\($0)Z" } }
      for i in 0..<40 {
        let at = random.one(of: days)
        try await w.asset(
          "photo \(i)", owner: random.one(of: ["viewer", "viewer", "partner", "stranger"]), at: at, local: .some(random.one(of: days)),
          visibility: random.chance(80) ? "timeline" : random.one(of: ["archive", "hidden", "locked"]), deleted: random.chance(10),
          favorite: random.chance(40))
        guard random.chance(80) else { continue }
        let (lat, lon) = random.one(of: [(50.0, 10.0), (-10.0, 179.0), (-10.0, -179.0), (90.0, 180.0), (0.0, 0.0)])
        let city = random.one(of: ["Berlin", "Lisbon", nil])
        if random.chance(90) { try await exif(w, "photo \(i)", lat, lon, city: city) } else { try await exif(w, "photo \(i)", nil, nil, city: city) }
      }
      var count = 0
      for favorites in [false, true] {
        for from in [nil, millis("2024-01-02T00:00:00Z")] {
          for to in [nil, millis("2024-01-02T12:00:01Z")] {
            var o = all()
            (o.onlyFavorites, o.from, o.to) = (favorites, from, to)
            let filter = MapFilter(w.id(w.viewer), o, millis("2026-01-01T00:00:00Z"))
            let markers = try await rows(w, DatabasePlaces.markers.byPlace, filter.arguments, 7)
            #expect(try await rows(w, DatabasePlaces.markers.byPhoto, filter.arguments, 7) == markers, "\(o)")
            count += markers.count
            for (bounds, places) in [
              (MapBounds.world, nil), (MapBounds(south: -20, west: 170, north: 60, east: -170), nil),
              (MapBounds(south: 40, west: 0, north: 60, east: 20), nil), (MapBounds.world, Set(["Berlin"])),
            ] as [(MapBounds, Set<String>?)] {
              let args = filter.arguments(bounds, places)
              let list = try await rows(w, MapTimeline.photos.byPlace, args, 4)
              #expect(try await rows(w, MapTimeline.photos.byPhoto, args, 4) == list, "\(o) \(bounds)")
            }
          }
        }
      }
      #expect(count > 20, "\(count)")
    }
  }

  /// Measured with 200,000 photos: reading by photo takes about 0.3 s however few there are, by place as long as there are many.
  @Test func aMapOfMostPhotosIsReadByPhotoAnyOtherByPlace() async throws {
    try await world { w in
      func isFull(_ o: MapOptions = MapOptions(), _ bounds: MapBounds = .world) async throws -> Bool {
        let filter = MapFilter(w.id(w.viewer), o, 0)
        return try await w.db.read { try filter.isFull($0, bounds) }
      }
      for i in 1...12 { try await w.asset("photo \(i)") }
      for i in 1...5 { try await exif(w, "photo \(i)", 50, 10) }
      #expect(try await !isFull(), "five of twelve")
      try await exif(w, "photo 6", -10, 179)
      #expect(try await isFull(), "half")
      var archived = MapOptions()
      archived.includeArchived = true
      #expect(try await !isFull(archived), "the archive is not in the timeline's index")
      #expect(try await !isFull(MapOptions(), MapBounds(south: 40, west: 0, north: 60, east: 20)), "part of the map")
      for i in 7...12 { try await exif(w, "photo \(i)", -10, -179) }
      #expect(try await isFull(MapOptions(), MapBounds(south: -20, west: 170, north: 0, east: -170)), "across the date line")
      #expect(try await !isFull(MapOptions(), MapBounds(south: -20, west: 170, north: 0, east: -179.5)), "only one of them lies here")
      #expect(try await !isFull(MapOptions(), MapBounds(south: -20, west: -170, north: 0, east: 170)), "and not the other way around")
    }
  }

  @Test func aMapThatIsOpenFollowsWhatIsSyncedWhicheverWayItIsRead() async throws {
    try await world { w in
      for i in 1...6 { try await w.asset("photo \(i)") }
      try await exif(w, "photo 1", 50, 10)
      let opened = DatabasePlaces(w.db).markers(of: w.id(w.viewer), MapOptions()) { 0 }
      let (sizes, heard) = AsyncStream<Int>.makeStream()
      let map = Task { for try await found in opened { heard.yield(found.count) } }
      defer { map.cancel() }
      func becomes(_ count: Int) async throws {
        try await within(.seconds(10)) { for await size in sizes where size == count { return } }
      }
      try await becomes(1)
      for i in 2...5 { try await exif(w, "photo \(i)", 50, 10) }
      try await becomes(5)
      let filter = MapFilter(w.id(w.viewer), MapOptions(), 0)
      #expect(try await w.db.read { try filter.isFull($0, .world) })
      try await exif(w, "photo 6", 50, 10)
      try await becomes(6)
      for i in 2...6 { try await w.asset("photo \(i)", visibility: "archive") }
      try await becomes(1)
    }
  }

  @Test func readByPhotoAMapFollowsTheTimelinesIndexAndItsListIsNotSorted() async throws {
    try await world { w in
      func plan(_ sql: String, _ count: Int) async throws -> [String] {
        try await w.db.read { try $0.query("EXPLAIN QUERY PLAN " + sql, [(any Bindable)?](repeating: nil, count: count)) { $0.text(3) } }
      }
      let list = try await plan(MapTimeline.photos.byPhoto, 11)
      for plan in [list, try await plan(DatabasePlaces.markers.byPhoto, 5)] {
        #expect(plan.first == "SCAN r USING INDEX remote_asset_timeline", "\(plan)")
        #expect(plan.contains { $0.hasPrefix("SEARCH e USING") && $0.hasSuffix("(asset_id=?)") }, "\(plan)")
      }
      #expect(!list.contains { $0.contains("TEMP B-TREE") }, "\(list)")
      #expect(try await plan(MapTimeline.photos.byPlace, 11).contains { $0.hasPrefix("SEARCH e USING INDEX remote_exif_place") })
    }
  }
}
