import CoreAPI
import CoreModel
import CoreREST
import FeatureSearch
import FeatureShell
import Foundation
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion
import UITimeline

/// A Gallery server's search over the bundled library, for the shell's drive tests (search spec 21b, 21d). It answers no wider
/// than the scope it is asked for, as the server does: the Library, an album's, a space's or a space album's photos, a person's,
/// favorites. Each photo has made-up facts by its position (`Facts`): people, tags, a place, a camera, stars, an album. Every
/// filter narrows by them, and the options count them as the server does: each list with every other filter, a single-choice
/// list without its own. A text keeps every fifth photo of what is left, "nothing" none, and "fail" is a server that cannot be
/// reached. Every photo is one this device has, by its row.
final class BenchSearchServer: SearchResultCalls, SearchOptionCalls, LocalResultRows, @unchecked Sendable {
  private let whole: IndexSnapshot
  private let albums: BenchAlbumLibrary
  private let spaces: BenchSpaceLibrary
  /// Answers this much later, so that "Searching…" can be seen (`-searchDelay` seconds).
  private let delay = UserDefaults.standard.double(forKey: "searchDelay")
  /// With smart search, unless `-noSmartSearch YES`: a server that has it off.
  static let server = SearchServer(
    isGallery: true, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true,
    features: UserDefaults.standard.bool(forKey: "noSmartSearch") ? [] : ["smartSearch"])
  private static let high: UInt64 = 0x5EA

  init(_ whole: IndexSnapshot, albums: BenchAlbumLibrary, spaces: BenchSpaceLibrary) {
    self.whole = whole
    self.albums = albums
    self.spaces = spaces
  }

  static func id(_ key: RowKey) -> RemoteId { RemoteId(high: high, low: UInt64(bitPattern: key.low)) }

  /// The positions in the library of what `plan` finds, newest first or oldest first.
  private func found(_ plan: SearchPlan) async throws -> [Int] {
    let out = try await found(plan.params)
    return plan.sort == .oldest ? out.reversed() : out
  }

  /// The last answers, by what was asked: a browse asks once for its months and then once per month, and reading the whole
  /// library for each of them kept every core busy for minutes.
  private let answers = NSLock()
  private var kept: [(SearchParams, [Int])] = []

  /// Newest first.
  private func found(_ p: SearchParams) async throws -> [Int] {
    if delay > 0 { try await Task.sleep(for: .seconds(delay)) }
    if let known = answers.withLock({ kept.first { $0.0 == p }?.1 }) { return known }
    let out = try await scan(p)
    answers.withLock {
      kept.removeAll { $0.0 == p }
      kept.append((p, out))
      if kept.count > 4 { kept.removeFirst() }
    }
    return out
  }

  private func scan(_ p: SearchParams) async throws -> [Int] {
    var keep: Set<Int64>?
    func narrow(_ rows: Set<RowKey>) { keep = (keep ?? Set(rows.map(\.low))).intersection(rows.map(\.low)) }
    if let album = p.albumId.flatMap(RemoteId.init) {
      narrow(try await albums.rows(of: album).union(try await spaces.rows(inAlbum: album)))
    }
    if let space = p.spaceId.flatMap(RemoteId.init) { narrow(try await spaces.rows(of: space)) }
    if p.query == "fail" { throw AppError.unreachable }
    let people = (p.personIds ?? []) + (p.spacePersonIds ?? [])
    let after = Self.day(p.takenAfter), before = Self.day(p.takenBefore)
    var out: [Int] = []
    for i in 0..<whole.count {
      if i % 4096 == 0 { try Task.checkCancellation() }
      let flags = whole.tile(i), f = Facts(i)
      if let keep, !keep.contains(whole.key(i).low) { continue }
      if !people.allSatisfy({ id in f.people.contains { Facts.matches(id, $0) } }) { continue }
      if let tags = p.tagIds {
        let has = tags.filter { f.tags.map(Facts.tagId).contains($0) }
        if p.query == nil ? has.isEmpty : has.count < tags.count { continue }
      }
      if p.untagged, !f.tags.isEmpty { continue }
      if let country = p.country, f.place?.0 != country { continue }
      if let city = p.city, f.place?.1 != city { continue }
      if let make = p.make, f.camera.0 != make { continue }
      if let model = p.model, f.camera.1 != model { continue }
      if let stars = p.minRating, f.stars < stars { continue }
      if p.isInAlbum == true, !f.inAlbum { continue }
      if p.isNotInAlbum == true, f.inAlbum { continue }
      let day = Int(whole.days[i])
      if let after, day < after { continue }
      if let before, day >= before { continue }
      if p.isFavorite == true, !flags.contains(.favorite) { continue }
      if p.type == .video, !flags.contains(.video) { continue }
      if p.type == .image, flags.contains(.video) { continue }
      if p.visibility == .archive { continue }
      out.append(i)
    }
    switch p.query {
    case "nothing"?: out = []
    case .some: out = out.enumerated().filter { $0.offset % 5 == 0 }.map(\.element)
    case nil: break
    }
    return out
  }

  /// The day number of a `localTakenRange` bound, `2024-01-01T00:00:00.000Z`.
  private static func day(_ text: String?) -> Int? {
    let parts = text?.prefix(10).split(separator: "-").compactMap { Int($0) } ?? []
    return parts.count == 3 ? CalendarDay(year: parts[0], month: parts[1], day: parts[2]).number : nil
  }

  private func result(_ i: Int) -> ServerResult {
    let wall = Int64(whole.days[i]) * 86_400_000 + 12 * 3_600_000
    var r = ServerResult(id: Self.id(whole.key(i)), takenAt: wall)
    r.localTakenAt = wall
    r.kind = whole.tile(i).contains(.video) ? .video : .image
    r.isFavorite = whole.tile(i).contains(.favorite)
    return r
  }

  private func month(of i: Int) -> (Int, Int) {
    let day = CalendarDay(number: Int(whole.days[i]))
    return (day.year, day.month)
  }

  func months(_ plan: SearchPlan) async throws -> [SearchMonth] {
    var out: [SearchMonth] = []
    for i in try await found(plan) {
      let (y, m) = month(of: i)
      if let last = out.last, last.year == y, last.month == m {
        out[out.count - 1] = SearchMonth(year: y, month: m, count: last.count + 1)
      } else {
        out.append(SearchMonth(year: y, month: m, count: 1))
      }
    }
    return out
  }

  func month(_ plan: SearchPlan, _ month: SearchMonth) async throws -> [ServerResult] {
    try await found(plan).filter { self.month(of: $0) == (month.year, month.month) }.map(result)
  }

  func page(_ plan: SearchPlan, _ number: Int) async throws -> (results: [ServerResult], next: Int?) {
    let all = try await found(plan), size = SearchCalls.pageSize, from = (number - 1) * size
    guard from < all.count else { return ([], nil) }
    let to = min(all.count, from + size)
    return (all[from..<to].map(result), to < all.count ? number + 1 : nil)
  }

  func total(_ plan: SearchPlan) async throws -> Int { try await found(plan).count }

  func capabilities() async throws -> SearchServer { Self.server }
  func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart { SearchOptionsPart() }
  func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount] { [] }

  /// As the server: availability with every filter; people and tags with every filter, theirs included; the single-choice
  /// lists without their own, so that another value can be chosen.
  func options(_ p: SearchParams, _ dimensions: Set<SearchDimension>) async throws -> SearchOptionsPart {
    var part = SearchOptionsPart()
    guard let dimension = dimensions.first else {
      let all = try await found(p).map(Facts.init), flags = try await found(p).map { whole.tile($0) }
      part.availability = SearchAvailability(
        hasAssets: !all.isEmpty, hasPeople: all.contains { !$0.people.isEmpty }, hasTags: all.contains { !$0.tags.isEmpty },
        hasPlaces: all.contains { $0.place != nil }, hasCameras: !all.isEmpty, hasRatings: all.contains { $0.stars > 0 },
        hasImages: flags.contains { !$0.contains(.video) }, hasVideos: flags.contains { $0.contains(.video) },
        hasFavorites: flags.contains { $0.contains(.favorite) }, hasAssetsInAlbum: all.contains(where: \.inAlbum),
        hasAssetsNotInAlbum: all.contains { !$0.inAlbum })
      return part
    }
    var without = p
    switch dimension {
    case .time: (without.takenAfter, without.takenBefore) = (nil, nil)
    case .places: (without.country, without.city) = (nil, nil)
    case .cameras: (without.make, without.model) = (nil, nil)
    case .ratings: without.minRating = nil
    case .mediaTypes: without.type = nil
    case .total, .people, .tags: break
    }
    let positions = try await found(without), all = positions.map(Facts.init)
    func counted<K: Hashable>(_ keys: [K]) -> [K: Int] { keys.reduce(into: [:]) { $0[$1, default: 0] += 1 } }
    switch dimension {
    case .total: part.total = all.count
    case .time:
      var months: [SearchMonth] = []
      for i in positions {
        let (y, m) = month(of: i)
        if let last = months.last, last.year == y, last.month == m {
          months[months.count - 1] = SearchMonth(year: y, month: m, count: last.count + 1)
        } else {
          months.append(SearchMonth(year: y, month: m, count: 1))
        }
      }
      part.months = months
    case .people:
      let counts = counted(all.flatMap(\.people))
      part.people = Facts.people.indices.filter { counts[$0] != nil }.sorted { counts[$0]! > counts[$1]! }.map { k in
        let person = Facts.people[k]
        return SearchPersonOption(
          SearchPerson(filterId: "person:\(Facts.personId(k))", name: person.name, profile: PersonProfile(id: "\(Facts.personId(k))", kind: .person)),
          count: counts[k], isPet: person.isPet)
      }
    case .tags:
      let counts = counted(all.flatMap(\.tags))
      part.tags = Facts.tags.indices.filter { counts[$0] != nil }.sorted { counts[$0]! > counts[$1]! }.map {
        SearchTagOption(SearchTag(id: Facts.tagId($0), value: Facts.tags[$0].name), count: counts[$0])
      }
    case .places:
      let countries = counted(all.compactMap { $0.place?.0 }), cities = counted(all.compactMap { $0.place.map { "\($0.0)/\($0.1)" } })
      part.countries = countries.keys.sorted { countries[$0]! > countries[$1]! }.map { country in
        SearchCountry(country, count: countries[country], cities: cities.keys.filter { $0.hasPrefix(country + "/") }
          .sorted { cities[$0]! > cities[$1]! }.map { SearchNamedCount(String($0.dropFirst(country.count + 1)), count: cities[$0]) })
      }
    case .cameras:
      let makes = counted(all.map(\.camera.0)), models = counted(all.map { "\($0.camera.0)/\($0.camera.1)" })
      part.cameras = makes.keys.sorted { makes[$0]! > makes[$1]! }.map { make in
        SearchCameraMake(make, count: makes[make], models: models.keys.filter { $0.hasPrefix(make + "/") }
          .map { SearchNamedCount(String($0.dropFirst(make.count + 1)), count: models[$0]) })
      }
    case .ratings: part.ratings = (1...5).map { stars in SearchRating(stars, count: all.filter { $0.stars >= stars }.count) }
    case .mediaTypes:
      let videos = positions.filter { whole.tile($0).contains(.video) }.count
      part.mediaTypes = [SearchNamedCount("IMAGE", count: positions.count - videos), SearchNamedCount("VIDEO", count: videos)]
    }
    return part
  }

  /// With `-searchServerRows YES` every third photo is one this device has no row of, as a space's photo not synced yet is:
  /// the grid shows it from the answer, and asks which spaces it is in (B15).
  private let serverRows = UserDefaults.standard.bool(forKey: "searchServerRows")

  func tiles(of assets: [RemoteId]) async throws -> [RemoteId: LocalTile] {
    var position: [Int64: Int] = [:]
    for i in 0..<whole.count { position[whole.key(i).low] = i }
    var out: [RemoteId: LocalTile] = [:]
    for id in assets where id.high == Self.high {
      guard let i = position[Int64(bitPattern: id.low)], !serverRows || i % 3 != 0 else { continue }
      out[id] = LocalTile(key: whole.key(i), color: whole.colors[i], flags: whole.tile(i), shape: whole.shapes?[i] ?? 0)
    }
    return out
  }
}

extension BenchSearchServer: AssetSpaceCalls {
  func spaces(of assets: [RemoteId]) async throws -> [RemoteId: [RemoteId]] {
    let held = spaces.spaces(holding: assets.map { Int64(bitPattern: $0.low) })
    return Dictionary(uniqueKeysWithValues: assets.compactMap { id in held[Int64(bitPattern: id.low)].map { (id, $0) } })
  }

  var spaceColors: [RemoteId: SpaceColor] { spaces.colors }
}

/// What the bench's server knows of a photo, by its position in the library.
struct Facts {
  /// With `-morePeople YES` six more, in fewer photos than Mia, so that they come after her: a list longer than any
  /// screen, whether or not the keyboard takes part of it.
  static let people: [(name: String, every: Int, isPet: Bool)] = [
    ("Anna", 3, false), ("Ben", 4, false), ("Cleo", 5, false), ("Rex", 6, true), ("Dan", 7, false), ("Eva", 11, false),
    ("Finn", 13, false), ("Gus", 17, false), ("Mia", 19, false),
  ] + (UserDefaults.standard.bool(forKey: "morePeople") ? more : []) + (UserDefaults.standard.bool(forKey: "lonePerson") ? [lone] : [])
  /// With `-lonePerson YES`: Zoe, in every odd photo, so never with Ben, Rex or anyone in even ones only: choosing Ben leaves
  /// her nothing, and the picker greys her (#910).
  private static let lone = (name: "Zoe", every: 2, isPet: false)
  private static let more: [(name: String, every: Int, isPet: Bool)] = [
    ("Nora", 23, false), ("Otto", 29, false), ("Pia", 31, false), ("Quinn", 37, false), ("Rosa", 41, false), ("Sam", 43, false),
  ]
  static let tags: [(name: String, every: Int, at: Int)] = [
    ("kyoto-trip", 5, 1), ("beach", 6, 2), ("family", 4, 3), ("food", 9, 4), ("sunset", 8, 6), ("hiking", 12, 7),
  ]
  static let places: [(String, String)?] = [
    ("Japan", "Kyoto"), ("Japan", "Kyoto"), ("Japan", "Tokyo"), ("Portugal", "Lisbon"), ("Portugal", "Lisbon"), ("Portugal", "Porto"),
    ("France", "Paris"), ("Germany", "Berlin"), ("Spain", "Madrid"), nil,
  ]
  static let cameras = [("Fujifilm", "X100V"), ("Apple", "iPhone 15 Pro"), ("Sony", "A7 IV")]

  /// Anna is the bench's person page (`BenchPeopleTab.anna`).
  static func personId(_ k: Int) -> RemoteId { RemoteId(high: 0x9E0, low: UInt64(k + 1)) }
  static func tagId(_ k: Int) -> String { "tag-\(k)" }
  /// A request names a person by a filter token or, on their page, by the bare id.
  static func matches(_ asked: String, _ k: Int) -> Bool { asked == "\(personId(k))" || asked == "person:\(personId(k))" }

  let people: [Int]
  let tags: [Int]
  let place: (String, String)?
  let camera: (String, String)
  let stars: Int
  let inAlbum: Bool

  init(_ i: Int) {
    people = Self.people.indices.filter { Self.people[$0] == Self.lone ? i % 2 == 1 : i % Self.people[$0].every == 0 }
    tags = Self.tags.indices.filter { i % Self.tags[$0].every == Self.tags[$0].at % Self.tags[$0].every }
    place = Self.places[i % Self.places.count]
    camera = Self.cameras[i % Self.cameras.count]
    stars = i % 6
    inAlbum = i % 2 == 0
  }
}

/// A list page of the bundled library, as the app's favorites and person pages are (`ListPhotosGrid` under a navigation bar):
/// a grid of some of its photos, registered for the shell, with search's count where its name was.
struct BenchListPage: View {
  let t: Timeline
  let title: String
  let place: ShellPlace
  let keep: (Int, TileFlags) -> Bool
  @State private var grid: TimelineModel?
  @Environment(GridStage.self) private var stage
  @Environment(\.layoutDirection) private var direction

  var body: some View {
    ZStack {
      if let grid { TimelineLayers(grid, head: 8, foot: Approved.Shell.foot, overviewHead: 8, rtl: direction == .rightToLeft) }
    }
    .navigationTitle(title)
    .toolbar {
      if let search = grid?.searchHeader { ToolbarItem(placement: .principal) { search(.bar(nil)) } }
    }
    .onAppear {
      let grid = grid ?? make()
      self.grid = grid
      stage.appear(grid, in: place.rawValue)
    }
    .onDisappear { if let grid { stage.disappear(grid, in: place.rawValue) } }
  }

  private func make() -> TimelineModel {
    let all = t.index.snapshot
    let kept = (0..<all.count).filter { keep($0, all.tile($0)) }
    let s = IndexSnapshot(
      version: 1, keysHigh: nil, keysLow: kept.map { all.key($0).low }, days: kept.map { all.days[$0] },
      colors: kept.map { all.colors[$0] }, flags: kept.map { all.flags[$0] }, sectionStarts: [], shapes: all.shapes.map { s in kept.map { s[$0] } }
    )
    let grid = TimelineModel(t.model.thumbs, details: t.details, strings: t.model.strings)
    grid.update(TimelineIndex(s), fresh: true)
    return grid
  }
}

/// The people of the bench, each opening a person's page.
struct BenchPeopleTab: View {
  static let anna = RemoteId(high: 0x9E0, low: 1)

  var body: some View {
    List {
      NavigationLink(value: Route.person(Self.anna)) { Label("Anna", systemImage: "person.crop.circle") }
      // Ann of the bench's People page, whose page has the app's Search (search spec 6.11).
      NavigationLink(value: Route.person(RemoteId(high: 2, low: 1))) { Label("Ann", systemImage: "person.crop.circle") }
    }
    .navigationTitle("People")
    .shellToolbar()
  }
}

/// What the bench keeps of its shell for a relaunch with `-restore YES`: where the user was and the open search.
enum BenchSaved {
  private static let key = "benchShellSaved"

  static var shell: ShellModel.Saved {
    if UserDefaults.standard.bool(forKey: "searchNothing") { return nothing }
    guard UserDefaults.standard.bool(forKey: "restore"), let text = UserDefaults.standard.string(forKey: key),
      let saved = try? JSONDecoder().decode(ShellModel.Saved.self, from: Data(text.utf8))
    else { return ShellModel.Saved() }
    return saved
  }

  /// `-searchNothing YES`: the app comes back searching the Library for videos of 1999, which nothing matches (search spec
  /// 6.3). Without 1999 the videos come back; without Videos nothing would, so it is not offered.
  static var nothing: ShellModel.Saved {
    var session = SearchSession(place: ShellPlace.photos.rawValue, depth: 0, scope: .photos(.both))
    session.state.filters.date = .year(1999)
    session.state.filters.mediaType = .video
    return ShellModel.Saved(place: ShellPlace.photos.rawValue, search: session)
  }

  static func keep(_ saved: ShellModel.Saved) {
    guard let data = try? JSONEncoder().encode(saved) else { return }
    UserDefaults.standard.set(String(decoding: data, as: UTF8.self), forKey: key)
  }
}

/// The bench's `searchLayout`, from its launch arguments, as `AppSettings` would keep it: `-searchWidgets people:large,tags:small`
/// lists the widgets and their sizes (those left out are then new to the layout, and appended at their default sizes),
/// `-searchHidden when,camera` hides some, `-searchQuick people,when,favorites` arranges the quick filters.
enum BenchSearchLayout {
  /// Where `-searchKeep NAME` keeps the layout: a name of the test's own, so that no other test reads it.
  private static var kept: String? { UserDefaults.standard.string(forKey: "searchKeep").map { "benchSearchLayout.\($0)" } }

  static func keep(_ text: String?) {
    guard let kept else { return }
    UserDefaults.standard.set(text, forKey: kept)
  }

  static var stored: String? {
    let defaults = UserDefaults.standard
    if let kept, let text = defaults.string(forKey: kept) { return text }
    let widgets = defaults.string(forKey: "searchWidgets"), hidden = defaults.string(forKey: "searchHidden")
    let quick = defaults.string(forKey: "searchQuick")
    guard widgets != nil || hidden != nil || quick != nil else { return nil }
    var layout = SearchLayout.defaults
    if let widgets {
      layout.widgets = widgets.split(separator: ",").map { pair in
        let parts = pair.split(separator: ":").map(String.init)
        return SearchLayout.Entry(id: parts[0], size: parts.count > 1 ? parts[1] : "tile")
      }
    }
    if let hidden { layout.hidden = hidden.split(separator: ",").map(String.init) }
    if let quick { layout.quick = quick.split(separator: ",").map(String.init) }
    return layout.text
  }
}
