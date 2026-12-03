import Foundation
import Testing
@testable import CoreModel

/// people_sort_test.dart
struct PeopleSortTests {
  private func sorted(_ sort: PeopleSort, _ people: [(id: String, name: String, count: Int?, favorite: Bool)]) -> [String] {
    sortedPeople(people, by: sort) { PersonOrder(id: $0.id, name: $0.name, isFavorite: $0.favorite, photoCount: $0.count) }.map(
      \.id)
  }

  @Test func favoritesThenNamedThenTheSort() {
    let people =
      [
        ("zoe", "Zoe", 5, false), ("unnamed", "", 99, false), ("fav", "Zzz", 1, true), ("alice", "alice", 10, false),
        ("blank", "  ", 98, false),
      ] as [(id: String, name: String, count: Int?, favorite: Bool)]
    #expect(sorted(.photoCount, people) == ["fav", "alice", "zoe", "unnamed", "blank"])
    #expect(sorted(.name, people) == ["fav", "alice", "zoe", "unnamed", "blank"])
    #expect(sorted(.name, [("f2", "", 1, true), ("f1", "B", 0, true), ("n", "A", 9, false)]) == ["f1", "f2", "n"])
  }

  @Test func theOtherOneBreaksATieAndTheIdTheLast() {
    #expect(sorted(.name, [("fewer", "Same", 1, false), ("more", "same ", 9, false)]) == ["more", "fewer"])
    #expect(sorted(.photoCount, [("zoe", "Zoe", 5, false), ("alice", "Alice", 5, false)]) == ["alice", "zoe"])
    #expect(
      sorted(.photoCount, [("null", "A", nil, false), ("has", "B", 4, false)]) == ["has", "null"]
        && sorted(.name, [("b", "S", nil, false), ("a", "S", 0, false)]) == ["a", "b"])
    // By name first, whatever the photos; by photos first, whatever the names.
    let two = [("b", "Bea", 9, false), ("a", "Ada", 1, false)] as [(id: String, name: String, count: Int?, favorite: Bool)]
    #expect(sorted(.name, two) == ["a", "b"] && sorted(.photoCount, two) == ["b", "a"])
    // Without names there is nothing to sort by but the photos.
    #expect(sorted(.name, [("u1", "", 1, false), ("u2", "", 2, false)]) == ["u2", "u1"])
  }

  @Test func namesGoByUnits() {
    #expect(sorted(.name, [("1", "\u{E9}", 0, false), ("2", "f", 0, false), ("3", "e\u{301}", 0, false)]) == ["3", "2", "1"])
  }
}

/// album_stack_collapse_test.dart
struct AlbumStackTests {
  private func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }
  private let me = RemoteId(high: 1, low: 1), other = RemoteId(high: 1, low: 2)

  private func shown(_ rows: [(UInt64, stack: UInt64?, at: Int64)], primary: UInt64, owner: RemoteId, viewer: RemoteId?)
    -> [UInt64]
  {
    let list = rows.map { AlbumStackRow(id: id($0.0), stack: $0.stack.map(id), createdAt: $0.at) }
    let hidden = hiddenInStacks(list, stacks: [id(100): AlbumStack(owner: owner, primary: id(primary))], viewer: viewer)
    return zip(rows, hidden).filter { !$0.1 }.map(\.0.0)
  }

  @Test func thePrimaryShowsElseTheEarliest() {
    let rows: [(UInt64, stack: UInt64?, at: Int64)] = [(1, 100, 30), (2, 100, 10), (3, nil, 5), (4, 100, 20)]
    #expect(shown(rows, primary: 4, owner: me, viewer: me) == [3, 4] && shown(rows, primary: 1, owner: me, viewer: me) == [1, 3])
    // Not in the album, trashed, or in another period: the rows do not have it.
    #expect(shown(rows, primary: 9, owner: me, viewer: me) == [2, 3])
    #expect(shown([(7, 100, 10), (5, 100, 10), (6, 100, 10)], primary: 9, owner: me, viewer: me) == [5])
    #expect(shown(Array(rows.reversed()), primary: 4, owner: me, viewer: me) == [4, 3])
  }

  @Test func onlyMyOwnStacksCollapse() {
    let rows: [(UInt64, stack: UInt64?, at: Int64)] = [(1, 100, 30), (2, 100, 10), (8, 200, 1), (9, 200, 2)]
    #expect(
      shown(rows, primary: 1, owner: other, viewer: me).count == 4 && shown(rows, primary: 1, owner: me, viewer: nil).count == 4)
    // 200 is a stack that has not been synced.
    #expect(shown(rows, primary: 1, owner: me, viewer: me) == [1, 8, 9])
  }

  @Test func idsAreOrderedWhole() {
    let a = AlbumStackRow(id: RemoteId(high: 2, low: 0), stack: id(1), createdAt: 1),
      b = AlbumStackRow(id: RemoteId(high: 1, low: 9), stack: id(1), createdAt: 1)
    #expect(hiddenInStacks([a, b], stacks: [id(1): AlbumStack(owner: me, primary: id(7))], viewer: me) == [true, false])
  }
}

struct DayTests {
  private func d(_ y: Int, _ m: Int, _ day: Int) -> CalendarDay { CalendarDay(year: y, month: m, day: day) }

  @Test func everyDayHasItsNumber() {
    #expect(
      d(1970, 1, 1).number == 0 && d(1969, 12, 31).number == -1 && d(2000, 3, 1).number == 11_017 && d(2026, 10, 23).weekday == 5)
    var utc = Calendar(identifier: .gregorian)
    utc.timeZone = TimeZone(identifier: "UTC")!
    for n in stride(from: -60_000, through: 60_000, by: 37) {
      let day = CalendarDay(number: n),
        c = utc.dateComponents([.year, .month, .day, .weekday], from: Date(timeIntervalSince1970: Double(n) * 86_400))
      #expect(day == d(c.year!, c.month!, c.day!) && day.number == n && day.weekday % 7 + 1 == c.weekday!)
    }
  }

  @Test func daysAreInAZone() {
    let instant = Date(timeIntervalSince1970: 1_719_784_800) // 2024-06-30T22:00Z
    #expect(
      CalendarDay(instant, in: TimeZone(identifier: "Europe/Berlin")!) == d(2024, 7, 1)
        && CalendarDay(instant, in: TimeZone(identifier: "UTC")!) == d(2024, 6, 30))
    #expect(d(2024, 1, 31) < d(2024, 2, 1) && d(5, 1, 2).iso == "0005-01-02" && d(2024, 2, 28).adding(2) == d(2024, 3, 1))
    #expect(CalendarDay.lastDay(year: 2023, month: 2).day == 28 && CalendarDay.lastDay(year: 2024, month: 12) == d(2024, 12, 31))
  }

  @Test func whatIsOnScreenIsALineAndAYear() {
    func text(_ a: CalendarDay, _ b: CalendarDay, _ by: TimelineGrouping, _ locale: String = "en_US") -> [String] {
      let t = DateRangeText(from: a, to: b, by: by, locale: Locale(identifier: locale))
      return [t.title, t.detail]
    }
    #expect(
      text(d(2024, 6, 3), d(2024, 6, 3), .day) == ["3 June", "Monday, 2024"]
        && text(d(2024, 6, 2), d(2024, 6, 2), .day)[1] == "Sunday, 2024")
    #expect(text(d(2024, 6, 3), d(2024, 6, 12), .day) == ["3 – 12 June", "2024"])
    #expect(text(d(2024, 6, 3), d(2024, 7, 12), .day) == ["3 Jun – 12 Jul", "2024"])
    #expect(text(d(2023, 6, 3), d(2024, 6, 12), .day) == ["3 Jun – 12 Jun", "2023 – 2024"])
    #expect(
      text(d(2024, 6, 3), d(2024, 6, 12), .month) == ["June", "2024"]
        && text(d(2024, 5, 3), d(2024, 6, 12), .month) == ["May – Jun", "2024"])
    #expect(text(d(2023, 6, 3), d(2024, 6, 12), .month) == ["Jun – Jun", "2023 – 2024"])
    #expect(
      text(d(2023, 6, 3), d(2024, 6, 12), .year) == ["2023 – 2024", ""]
        && text(d(2024, 1, 3), d(2024, 6, 12), .year) == ["2024", ""])
    #expect(text(d(2024, 3, 3), d(2024, 3, 3), .day, "de_DE") == ["3 März", "Sonntag, 2024"])
  }
}

/// memory_card_text_test.dart and memory_title_test.dart
struct MemoryTitleTests {
  private func title(_ kind: MemoryKind = .rule, _ json: String, photo: Int? = nil, date: Bool = false) -> MemoryTitle {
    MemoryFacts(json: Data(json.utf8)).title(kind, thisYear: 2026, photoYear: photo, prefersDate: date)
  }

  private func rule(_ id: String, _ context: String) -> MemoryTitle {
    title(.rule, "{\"ruleId\": \"\(id)\", \"context\": \(context)}")
  }

  @Test func eachRuleHasItsWords() {
    #expect(rule("month_recap", #"{"year": 2025, "month": 9, "count": 12}"#) == .month(year: 2025, month: 9))
    #expect(rule("season_recap", #"{"seasonYear": 2025, "season": "autumn", "year": 1}"#) == .season(.autumn, year: 2025))
    #expect(
      rule("trip_anniversary", #"{"placeLabel": "Munich, Germany", "yearsAgo": 2}"#) == .tripAnniversary(place: "Munich, Germany")
    )
    #expect(
      rule("recent_trip", #"{"placeLabel": "Paris"}"#) == .recentTrip(place: "Paris")
        && rule("birthday", #"{"personName": "Alice"}"#) == .happyBirthday(name: "Alice"))
    #expect(rule("favorites_throwback", #"{"year": 2023, "month": 7}"#) == .favorites(year: 2023, month: 7))
    #expect(rule("video_moments", #"{"year": 2023, "month": 8}"#) == .videoMoments(year: 2023, month: 8))
    #expect(rule("on_this_day_place", #"{"city": "Lisbon", "years": [1]}"#) == .onThisDay(place: "Lisbon"))
    #expect(rule("people_together", #"{"personAName": "Anna", "personBName": "Ben"}"#) == .together("Anna", "Ben"))
    #expect(rule("themed", #"{"year": 2023, "theme": "city_night"}"#) == .theme(.cityNight, year: 2023))
    #expect(rule("person_throwback", #"{"personName": "Anna", "month": 8}"#) == .person("Anna"))
  }

  @Test(arguments: [
    "some_future_rule", "month_recap", "season_recap", "trip_anniversary", "recent_trip", "birthday", "favorites_throwback",
    "video_moments",
    "on_this_day_place", "people_together", "themed", "person_throwback",
  ])
  func withoutItsFactsItIsAMemory(_ id: String) {
    #expect(rule(id, "{}") == .memory && title(.rule, "{\"ruleId\": \"\(id)\"}") == .memory)
    #expect(
      rule(
        id,
        #"{"year": true, "month": 13, "season": "monsoon", "theme": "x", "personAName": "A", "personName": 4, "placeLabel": null, "city": 1}"#
      ) == .memory)
  }

  @Test func aFlagIsNoYearAndThereAreTwelveMonths() {
    #expect(
      rule("month_recap", #"{"year": true, "month": 1}"#) == .memory
        && rule("month_recap", #"{"year": 2025, "month": true}"#) == .memory)
    #expect(
      rule("month_recap", #"{"year": 2025, "month": 13}"#) == .memory
        && rule("month_recap", #"{"year": 2025, "month": 0}"#) == .memory)
    #expect(rule("month_recap", #"{"year": 1e300, "month": 1}"#) == .memory)
  }

  @Test func theServersOwnTitleWins() {
    #expect(
      title(.rule, #"{"ruleId": "month_recap", "title": "September 2025", "context": {"year": 1, "month": 1}}"#)
        == .text("September 2025"))
    #expect(title(.rule, #"{"title": ""}"#) == .memory && title(.rule, "nonsense") == .memory)
    // Only a rule's.
    #expect(title(.onThisDay, #"{"year": 2024, "title": "x"}"#) == .yearsAgo(2))
  }

  @Test func onThisDayAndBirthdays() {
    #expect(
      title(.onThisDay, #"{"year": 2023.0}"#) == .yearsAgo(3) && title(.onThisDay, "{}") == .memory
        && title(.onThisDay, #"{"year": 2023}"#, date: true) == .date)
    let alice = #"{"year": 1990, "personName": "Alice"}"#
    #expect(
      title(.birthday, alice) == .birthday(name: "Alice", age: nil)
        && title(.birthday, alice, photo: 1991) == .birthday(name: "Alice", age: 1))
    #expect(
      title(.birthday, alice, photo: 2010, date: true) == .birthday(name: "Alice", age: 20)
        && title(.birthday, alice, photo: 1990) == .birthday(name: "Alice", age: nil))
    #expect(
      title(.birthday, #"{"personName": "A"}"#, photo: 2010) == .birthday(name: "A", age: nil)
        && title(.birthday, #"{"year": 1990, "personName": ""}"#) == .birthdayOfUnknown)
  }

  @Test func everyKeyIsTranslated() throws {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .deletingLastPathComponent()
    var keys: Set<String> = []
    for file in ["i18n/en.json", "i18n/gallery/en.json"] {
      keys.formUnion(
        (try JSONSerialization.jsonObject(with: Data(contentsOf: repo.appendingPathComponent(file))) as! [String: Any]).keys)
    }
    let titles: [MemoryTitle] = [
      .yearsAgo(1), .memory, .favorites(year: 1, month: 1), .videoMoments(year: 1, month: 1), .season(.spring, year: 1),
      .theme(.beach, year: 1),
      .onThisDay(place: ""), .recentTrip(place: ""), .tripAnniversary(place: ""), .happyBirthday(name: ""), .together("", ""),
      .person(""),
      .birthday(name: "", age: nil), .birthday(name: "", age: 1), .birthdayOfUnknown,
    ]
    let wanted = titles.compactMap(\.key) + MemoryTitle.Season.allCases.map(\.key) + MemoryTitle.Theme.allCases.map(\.key)
    #expect(Set(wanted).count == wanted.count && Set(wanted).subtracting(keys) == [])
    #expect(MemoryTitle.Season.allCases.map(\.key) == MemoryTitle.Season.allCases.map { "memory_season_\($0.rawValue)" })
    #expect(MemoryTitle.Theme.allCases.map(\.key) == MemoryTitle.Theme.allCases.map { "memory_theme_\($0.rawValue)" })
    #expect([MemoryTitle.text(""), .date, .month(year: 1, month: 1)].allSatisfy { $0.key == nil })
  }
}

struct WebLinkTests {
  private let a = "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d", b = "1a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"
  private func route(_ link: String) -> Route? {
    if case let .open(r) = DeepLinkParser.parse(link, signedIn: true) { r } else { nil }
  }

  @Test(arguments: ["my.immich.app", "my.noodle.gallery", "MY.IMMICH.APP"]) func bothHostsOpenWhatThePathNames(host: String) {
    let ida = RemoteId(a)!, idb = RemoteId(b)!
    #expect(
      route("https://\(host)/photos/\(a)") == .asset(ida) && route("https://\(host)/albums/\(a)") == .album(ida)
        && route("https://\(host)/people/\(a)?x=1") == .person(ida))
    #expect(
      route("https://\(host)/albums/\(b)/photos/\(a)") == .asset(ida, album: idb) && route("https://\(host)/memory") == .memory())
    #expect(route("https://\(host)/x/photos/nope/photos/\(a.uppercased())/more") == .asset(ida))
    #expect(DeepLinkParser.parse("https://\(host)/albums/\(a)", signedIn: false) == .needsSession(.album(ida)))
  }

  @Test func othersOpenNothing() {
    for link in [
      "https://my.immich.app", "https://my.immich.app/photos", "https://my.immich.app/photos/abc",
      "https://my.immich.app/memory/", "https://my.immich.app/spaces/\(a)",
      "https://evil.example/photos/\(a)", "http://my.immich.app/photos/\(a)", "https://my.immich.app.evil.example/photos/\(a)",
    ] { #expect(DeepLinkParser.parse(link, signedIn: true) == .unsupported, "\(link)") }
  }

  /// 31.3: the signed-in server's own web addresses open what they name.
  @Test(arguments: ["https://photos.example/api", "https://photos.example:443/api/", "https://PHOTOS.example/api"])
  func theSignedInServersAddressesOpenWhatTheyName(server: String) {
    let ida = RemoteId(a)!, idb = RemoteId(b)!
    func route(_ link: String) -> Route? {
      if case let .open(r) = DeepLinkParser.parse(link, signedIn: true, server: server) { r } else { nil }
    }
    #expect(route("https://photos.example/photos/\(a)") == .asset(ida))
    #expect(route("https://photos.example/albums/\(b)/photos/\(a)") == .asset(ida, album: idb))
    #expect(route("https://photos.example/spaces/\(a)") == .space(ida) && route("https://photos.example/people/\(a)") == .person(ida))
    #expect(route("https://photos.example/memory?id=\(a)") == .memory(ida) && route("https://photos.example/memory") == .memory())
    #expect(route("https://photos.example:443/albums/\(a)") == .album(ida))
  }

  @Test func aLinkOfAnotherServerIsNotFollowed() {
    let server = "https://photos.example/gallery/api"
    for link in [
      "https://other.example/gallery/photos/\(a)", "http://photos.example/gallery/photos/\(a)",
      "https://photos.example:8443/gallery/photos/\(a)", "https://photos.example/photos/\(a)",
      "https://photos.example/gallery-evil/photos/\(a)", "https://photos.example.evil/gallery/photos/\(a)",
      "https://user@photos.example/gallery/photos/\(a)", "https://photos.example/gallery/nothing/\(a)",
    ] { #expect(DeepLinkParser.parse(link, signedIn: true, server: server) == .unsupported, "\(link)") }
    #expect(DeepLinkParser.parse("https://photos.example/gallery/photos/\(a)", signedIn: true, server: server) == .open(.asset(RemoteId(a)!)))
    // Signed out there is no server it could belong to.
    #expect(DeepLinkParser.parse("https://photos.example/gallery/photos/\(a)", signedIn: false, server: server) == .unsupported)
    #expect(DeepLinkParser.parse("http://photos.example/photos/\(a)", signedIn: true) == .unsupported)
  }
}

/// space_album_folders_test.dart
struct SpaceFolderTests {
  private func folder(_ id: String, _ parent: String? = nil) -> SpaceFolder {
    SpaceFolder(id: id, name: "N\(id)", parent: parent)
  }

  private func album(
    _ id: String, _ folder: String? = nil, name: String = "", about: String? = nil, cover: Bool = true, at: Double = 0
  ) -> FolderAlbum {
    FolderAlbum(id: id, name: name, description: about, folder: folder, hasCover: cover, recency: Date(timeIntervalSince1970: at))
  }

  private func level(_ f: SpaceFolders, _ id: String?) -> [String] {
    let shown = f.contents(of: id)
    return shown.folders.map(\.id) + shown.albums.map { "*\($0.id)" }
  }

  @Test func levelsNest() {
    let f = SpaceFolders([folder("a"), folder("b", "a"), folder("c", "b")], [album("1"), album("2", "a"), album("3", "c")])
    #expect(level(f, nil) == ["a", "*1"] && level(f, "a") == ["b", "*2"] && level(f, "c") == ["*3"] && level(f, "gone") == [])
    #expect(f.path("c").map(\.id) == ["a", "b", "c"] && f.path(nil) == [] && f.path("gone") == [])
    #expect(
      f.isDescendant("c", of: "a") && !f.isDescendant("a", of: "c") && !f.isDescendant("a", of: "a")
        && !f.isDescendant("c", of: "gone") && !f.isDescendant("gone", of: "a"))
  }

  @Test func whatHasNotComeYetIsAtTheTop() {
    let f = SpaceFolders([folder("a", "gone"), folder("b", "a")], [album("1", "gone"), album("2", "b")])
    #expect(level(f, "gone") == [])
    #expect(level(f, nil) == ["a", "*1"] && level(f, "a") == ["b"] && f.summaries()["a"]?.albumCount == 1)
  }

  @Test func ringsEndAndTheirMembersAreRoots() {
    let f = SpaceFolders(
      [folder("a", "b"), folder("b", "c"), folder("c", "a"), folder("x", "a"), folder("s", "s"), folder("y", "x")],
      [album("1", "x"), album("2", "s")])
    #expect(level(f, nil) == ["a", "b", "c", "s"] && level(f, "x") == ["y", "*1"] && level(f, "s") == ["*2"])
    #expect(f.path("y").map(\.id) == ["c", "b", "a", "x", "y"])
    #expect(f.summaries()["a"]?.albumCount == 1 && f.summaries()["s"]?.albumCount == 1)
    #expect(f.isDescendant("y", of: "b") && !f.isDescendant("s", of: "s"))
  }

  @Test func aTileShowsTheMostRecentCovers() {
    let folders = [folder("a"), folder("b", "a")]
    let albums = [
      album("1", "a", at: 1), album("2", "b", at: 5), album("3", "a", cover: false, at: 9), album("5", "a", at: 3),
      album("4", "b", at: 3), album("6", "a", at: 2),
    ]
    let s = SpaceFolders(folders, albums).summaries()
    #expect(
      s["a"]?.albumCount == 6 && s["a"]?.previews.map(\.id) == ["2", "4", "5", "6"] && s["b"]?.previews.map(\.id) == ["2", "4"])
  }

  @Test func aTileCountsToTheBottom() {
    let f = SpaceFolders([folder("a"), folder("b", "a"), folder("c", "b")], [album("1", "c"), album("2", "c"), album("3")])
    #expect(["a", "b", "c"].map { f.summaries()[$0]?.albumCount } == [2, 2, 2])
  }

  @Test func searchSaysWhereAnAlbumIs() {
    let f = SpaceFolders(
      [folder("a"), folder("b", "a")],
      [album("1", "b", name: "Alps"), album("2", nil, about: "the ALPS"), album("3", "gone", name: "Italy")])
    #expect(f.search(" alps ").map { "\($0.album.id) \($0.path.joined(separator: "/"))" } == ["1 Na/Nb", "2 "])
    #expect(f.search("  ").isEmpty && f.search("ital").first?.path == [])
  }
}
