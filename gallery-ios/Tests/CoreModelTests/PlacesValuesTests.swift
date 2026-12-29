import Foundation
import Testing
@testable import CoreModel

/// The map's and the picker's rules, without a map.
struct PlacesValuesTests {
  /// Given a photo's place, when its details' "View in Map" opens the map, then the route keeps the place, so the map opens
  /// there, and it survives being saved; without a place it is the map as it was left.
  @Test func viewInMapCarriesThePlace() throws {
    let at = Coordinate(latitude: 46.5405, longitude: 11.9035)
    let route = Route.map(at)
    #expect(route == .mapAt(latitude: 46.5405, longitude: 11.9035))
    #expect(route.coordinate == at)
    #expect(try JSONDecoder().decode(Route.self, from: JSONEncoder().encode(route)) == route)
    #expect(Route.map(nil) == .map)
    #expect(Route.map.coordinate == nil)
  }

  private static func marker(_ n: Int, _ lat: Double, _ lon: Double, own: Bool = true, city: String? = nil, country: String? = nil) -> MapMarker {
    MapMarker(
      row: RowKey(low: Int64(n)), asset: RemoteId(high: 9, low: UInt64(n)), latitude: lat, longitude: lon, isOwn: own, city: city,
      country: country)
  }

  // MARK: bounds and options

  /// `map.repository.dart` `inBounds`: edges belong to it, and west east of east goes over the 180th meridian.
  @Test func boundsHoldTheirEdgesAndCrossTheAntimeridian() {
    let b = MapBounds(south: 0, west: 10, north: 1, east: 20)
    #expect(b.contains(latitude: 0, longitude: 10) && b.contains(latitude: 1, longitude: 20))
    #expect(!b.contains(latitude: 1.0001, longitude: 15) && !b.contains(latitude: 0.5, longitude: 9.99))
    let pacific = MapBounds(south: -20, west: 170, north: 20, east: -170)
    #expect(pacific.crossesAntimeridian)
    #expect(pacific.contains(latitude: 0, longitude: 179) && pacific.contains(latitude: 0, longitude: -179))
    #expect(!pacific.contains(latitude: 0, longitude: 0))
  }

  /// A custom range wins over "within", which counts back from now; neither is any time (`map.repository.dart`).
  @Test func aCustomRangeWinsOverDaysBack() {
    var o = MapOptions()
    #expect(o.range(now: 10 * 86_400_000) == (nil, nil))
    o.relativeDays = 7
    #expect(o.range(now: 10 * 86_400_000) == (3 * 86_400_000, nil))
    o.to = 5
    #expect(o.range(now: 10 * 86_400_000) == (nil, 5), "the relative choice means nothing beside a range")
    o.from = 2
    #expect(o.range(now: 10 * 86_400_000) == (2, 5))
  }

  /// A year back to the same day and time: 366 days across a 29 February.
  @Test func yearsBackCountTheirLeapDays() throws {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = try #require(TimeZone(identifier: "UTC"))
    let leap = try #require(calendar.date(from: DateComponents(year: 2024, month: 6, day: 1, hour: 12)))
    let choices = MapOptions.relativeChoices(now: leap, calendar: calendar)
    #expect(choices.map(\.days) == [0, 1, 7, 30, 366, 1096])
    #expect(choices.map(\.kind) == [.all, .day, .days, .days, .year, .years(3)])
    let plain = try #require(calendar.date(from: DateComponents(year: 2023, month: 6, day: 1, hour: 12)))
    #expect(MapOptions.relativeChoices(now: plain, calendar: calendar)[4].days == 365)
  }

  @Test func theThemeFollowsTheSystemOnlyWhenAskedTo() {
    #expect(MapTheme.system.isDark(systemIsDark: true) && !MapTheme.system.isDark(systemIsDark: false))
    #expect(MapTheme.dark.isDark(systemIsDark: false) && !MapTheme.light.isDark(systemIsDark: true))
  }

  // MARK: the picker (`location_picker_test.dart`)

  @Test func aCommaIsTheDecimalPoint() {
    var lat = CoordinateField(.latitude, nil), lon = CoordinateField(.longitude, nil)
    lat.edit("45,4642")
    lon.edit("9,19")
    #expect(pickedCoordinate(&lat, &lon) == Coordinate(latitude: 45.4642, longitude: 9.19))
  }

  /// Both typed values are saved, whichever field was finished with Done.
  @Test func bothTypedValuesAreSaved() {
    var lat = CoordinateField(.latitude, nil), lon = CoordinateField(.longitude, nil)
    lat.edit("37.7749")
    lat.check()
    lon.edit("-122.4194")
    #expect(pickedCoordinate(&lat, &lon) == Coordinate(latitude: 37.7749, longitude: -122.4194))
  }

  @Test func outOfRangeSavesNothingAndSaysSo() {
    var lat = CoordinateField(.latitude, nil), lon = CoordinateField(.longitude, nil)
    lat.edit("95")
    lon.edit("9.19")
    #expect(pickedCoordinate(&lat, &lon) == nil)
    #expect(!lat.isValid && lon.isValid)
    // The ends are outside, as Flutter's `l > -90 && l < 90`.
    for (axis, text) in [(CoordinateField.Axis.latitude, "90"), (.latitude, "-90"), (.longitude, "180"), (.longitude, "-180")] {
      #expect(CoordinateField(axis, nil).parse(text) == nil, "\(text)")
    }
    #expect(CoordinateField(.longitude, nil).parse("179.9999") == 179.9999)
    for junk in ["", "abc", "1.2.3", "nan", "inf", "0x10", "--1", "1e400"] { #expect(CoordinateField(.latitude, nil).parse(junk) == nil, "\(junk)") }
  }

  /// Four decimals are shown, the whole value is kept until the text changes.
  @Test func anUneditedPlaceKeepsItsWholeValue() {
    var lat = CoordinateField(.latitude, 37.760078), lon = CoordinateField(.longitude, -122.509567)
    #expect(lat.text == "37.7601" && lon.text == "-122.5096")
    lat.check()
    #expect(pickedCoordinate(&lat, &lon) == Coordinate(latitude: 37.760078, longitude: -122.509567))
    // Typing something wrong keeps the last value, and says so on Update.
    lat.edit("x")
    #expect(lat.value == 37.760078 && pickedCoordinate(&lat, &lon) == nil)
  }

  @Test func shownDigitsAreTheSameInEveryLanguage() {
    #expect(CoordinateField.shown(0) == "0.0000")
    #expect(CoordinateField.shown(-0.00001) == "0.0000", "no minus before nothing")
    #expect(CoordinateField.shown(-0.00005) == "-0.0001")
    #expect(CoordinateField.shown(12.34567) == "12.3457" && CoordinateField.shown(12.34564) == "12.3456")
    #expect(CoordinateField.shown(-179.99999) == "-180.0000")
  }

  /// Never `1e-05`, which no maps app reads as a place (`GeoLink.plain`).
  @Test func linksCarryPlainDecimals() {
    #expect(plainDecimal(0.00001) == "0.00001")
    #expect(plainDecimal(-12.5) == "-12.5" && plainDecimal(3) == "3.0" && plainDecimal(-0.00000001) == "0.0")
    #expect(appleMapsLink(Coordinate(latitude: 0.00001, longitude: -122.4194))?.absoluteString
      == "https://maps.apple.com/?ll=0.00001,-122.4194&q=0.00001,-122.4194&z=16")
    #expect(googleMapsLink(Coordinate(latitude: 0.00001, longitude: -122.4194))?.absoluteString
      == "https://www.google.com/maps/search/?api=1&query=0.00001%2C-122.4194")
  }

  @Test func aPlaceOpensInTheChosenMapsApp() {
    let at = Coordinate(latitude: 38.7, longitude: -9.1)
    #expect(MapsApp.apple.link(at) == appleMapsLink(at) && MapsApp.apple.link(at)?.host() == "maps.apple.com")
    #expect(MapsApp.google.link(at) == googleMapsLink(at) && MapsApp.google.link(at)?.host() == "www.google.com")
  }

  // MARK: places

  @Test func placesMatchWhateverTheirAccentsAndCase() {
    let all = ["Zürich", "São Paulo", "Paris"].map { Place(city: $0, cover: RemoteId(high: 1, low: 1)) }
    #expect(placesMatching(all, "zur").map(\.city) == ["Zürich"])
    #expect(placesMatching(all, " SAO ").map(\.city) == ["São Paulo"])
    #expect(placesMatching(all, "").count == 3)
  }

  /// What VoiceOver reads instead of the map: the most photos first, then by name, those without a city last.
  @Test func placesInSightAreByCount() {
    let groups = placeGroups([
      Self.marker(1, 38.7, -9.1, city: "Lisbon", country: "Portugal"), Self.marker(2, 38.8, -9.2, city: "Lisbon", country: "Portugal"),
      Self.marker(3, 48.8, 2.3, city: "Paris", country: "France"), Self.marker(4, 1, 1),
      Self.marker(5, 52.5, 13.4, city: "Berlin", country: "Germany"),
    ])
    #expect(groups.map(\.city) == ["Lisbon", "Berlin", "Paris", nil])
    #expect(groups[0].count == 2 && groups[0].bounds == MapBounds(south: 38.7, west: -9.2, north: 38.8, east: -9.1))
  }

  // MARK: locating (`map_utils_location_permission_test.dart`)

  /// Services off come first; a refusal is explained before the settings open; nothing is asked before the tap.
  @Test func whatShowMyLocationDoes() {
    #expect(locateStep(servicesOn: false, access: .allowed) == .turnOn)
    #expect(locateStep(servicesOn: true, access: .allowed) == .locate)
    #expect(locateStep(servicesOn: true, access: .notAsked) == .ask)
    #expect(locateStep(servicesOn: true, access: .denied) == .explainAndOpenSettings)
    #expect(locateStep(servicesOn: true, access: .restricted) == .explainAndOpenSettings)
  }

  // MARK: clusters (Android's `MarkerIndexTest`)

  @Test func nearPhotosAreOneFarOnesAreNot() {
    // About 100 m apart in Lisbon, and Paris.
    let index = MarkerIndex([Self.marker(1, 38.7100, -9.1400), Self.marker(2, 38.7109, -9.1400), Self.marker(3, 48.85, 2.35)])
    let world = index.clusters(in: .world, zoom: 3)
    #expect(world.map(\.count).sorted() == [1, 2])
    let near = index.clusters(in: .world, zoom: 18)
    #expect(near.count == 3, "close enough they come apart")
  }

  /// The newest stands for a cluster; markers come newest first, so it is the first of them.
  @Test func theNewestPhotoIsTheClustersPicture() {
    let index = MarkerIndex([Self.marker(7, 10, 10.001), Self.marker(8, 10, 10), Self.marker(9, 10.0005, 10)])
    let one = index.clusters(in: .world, zoom: 4)
    #expect(one.count == 1 && one[0].newest == 0 && one[0].count == 3)
    #expect(one[0].bounds == MapBounds(south: 10, west: 10, north: 10.0005, east: 10.001))
    #expect(index.bounds == one[0].bounds)
  }

  /// A photo alone is where it is, not at a middle.
  @Test func aSinglePhotoKeepsItsPlace() {
    let index = MarkerIndex([Self.marker(1, 12.345678, -45.678901)])
    #expect(index.clusters(in: .world, zoom: 10).first?.at == Coordinate(latitude: 12.345678, longitude: -45.678901))
  }

  @Test func nothingIsJoinedAcrossTheAntimeridian() {
    let index = MarkerIndex([Self.marker(1, 0, 179.9999), Self.marker(2, 0, -179.9999)])
    #expect(index.clusters(in: .world, zoom: 2).count == 2)
    let pacific = MapBounds(south: -10, west: 170, north: 10, east: -170)
    #expect(index.clusters(in: pacific, zoom: 2).count == 2, "both sides are in sight")
    #expect(index.clusters(in: MapBounds(south: -10, west: -10, north: 10, east: 10), zoom: 2).isEmpty)
  }

  /// Where the map starts: most of the viewer's own photos, whoever else has more.
  @Test func homeIsWhereMostOfTheViewersOwnAre() throws {
    var markers = (0..<5).map { Self.marker($0, 52.5 + Double($0) * 0.001, 13.4) }
    markers += (5..<20).map { Self.marker($0, 40.7, -74.0, own: false) }
    let home = try #require(MarkerIndex(markers).home())
    #expect(abs(home.latitude - 52.502) < 0.01 && abs(home.longitude - 13.4) < 0.01)
    #expect(MarkerIndex([Self.marker(1, 1, 1, own: false)]).home() == nil)
    #expect(MarkerIndex([]).home() == nil && MarkerIndex([]).bounds == nil)
  }

  @Test func manyPhotosAreQuick() {
    var markers: [MapMarker] = []
    for n in 0..<50_000 { markers.append(Self.marker(n, Double(n % 180) - 89.5, Double(n % 360) - 179.5)) }
    let index = MarkerIndex(markers)
    let all = index.clusters(in: .world, zoom: 2)
    #expect(all.reduce(0) { $0 + $1.count } == 50_000, "every photo is in one cluster")
  }
}
