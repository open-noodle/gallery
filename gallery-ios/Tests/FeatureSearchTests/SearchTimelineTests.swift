import CoreAPI
import CoreModel
@testable import FeatureSearch
import Foundation
import Synchronization
import Testing
import UITimeline

/// Answers as a server would, and counts what it was asked.
final class FakeResults: SearchResultCalls {
  struct Asked: Sendable {
    var months = 0
    var month: [String] = []
    var pages: [Int] = []
    var totals = 0
  }

  let monthsAnswer: [SearchMonth]
  let rows: [String: [ServerResult]]
  let pagesAnswer: [[ServerResult]]
  let totalAnswer: Int
  let failing = Mutex<Set<String>>([])
  let asked = Mutex(Asked())

  init(months: [SearchMonth] = [], rows: [String: [ServerResult]] = [:], pages: [[ServerResult]] = [], total: Int = 0) {
    monthsAnswer = months
    self.rows = rows
    pagesAnswer = pages
    totalAnswer = total
  }

  static func key(_ m: SearchMonth) -> String { "\(m.year)-\(m.month)" }

  func months(_ plan: SearchPlan) async throws -> [SearchMonth] {
    asked.withLock { $0.months += 1 }
    return monthsAnswer
  }

  func month(_ plan: SearchPlan, _ month: SearchMonth) async throws -> [ServerResult] {
    let key = Self.key(month)
    asked.withLock { $0.month.append(key) }
    if failing.withLock({ $0.contains(key) }) { throw URLError(.timedOut) }
    return rows[key] ?? []
  }

  func page(_ plan: SearchPlan, _ number: Int) async throws -> (results: [ServerResult], next: Int?) {
    asked.withLock { $0.pages.append(number) }
    guard number <= pagesAnswer.count else { return ([], nil) }
    return (pagesAnswer[number - 1], number < pagesAnswer.count ? number + 1 : nil)
  }

  func total(_ plan: SearchPlan) async throws -> Int {
    asked.withLock { $0.totals += 1 }
    return totalAnswer
  }
}

/// The device's rows: those named, with the tiles given.
struct FakeLocal: LocalResultRows {
  let here: [RemoteId: LocalTile]
  func tiles(of assets: [RemoteId]) async throws -> [RemoteId: LocalTile] { here.filter { assets.contains($0.key) } }
}

struct NoOptions: SearchOptionCalls {
  func capabilities() async throws -> SearchServer { .stock }
  func options(_ p: SearchParams, _ dimensions: Set<SearchDimension>) async throws -> SearchOptionsPart { SearchOptionsPart() }
  func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart { SearchOptionsPart() }
  func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount] { [] }
}

func asset(_ n: Int) -> RemoteId { RemoteId(high: 0x1000 + UInt64(n), low: UInt64(n)) }

/// Taken at noon of that wall-clock day, in a zone two hours ahead.
func result(_ n: Int, _ day: String, uploaded: String? = nil, video: Bool = false) -> ServerResult {
  let wall = Int64(CalendarDay(iso: day).number) * 86_400_000 + 12 * 3_600_000
  var r = ServerResult(id: asset(n), takenAt: wall - 2 * 3_600_000)
  r.localTakenAt = wall
  r.uploadedAt = uploaded.map { Int64(CalendarDay(iso: $0).number) * 86_400_000 + 23 * 3_600_000 }
  r.kind = video ? .video : .image
  r.ratio = 1.5
  r.thumbHash = [0x63, 0x08, 0x0A, 0x05, 0x01, 0x02]
  return r
}

extension CalendarDay {
  init(iso: String) {
    let p = iso.split(separator: "-").map { Int($0)! }
    self.init(year: p[0], month: p[1], day: p[2])
  }
}

extension SearchMonth {
  init(_ text: String, _ count: Int) { self.init(bucket: text + "-01", count: count)! }
}

let gallery = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true)
let clock = SearchClock(today: CalendarDay(year: 2026, month: 12, day: 5), zone: TimeZone(identifier: "Europe/Berlin")!)

func plan(_ scope: SearchScope = .photos(), on server: SearchServer = gallery, _ change: (inout SearchState) -> Void = { _ in })
  -> SearchPlan
{
  var state = SearchState()
  change(&state)
  return SearchPlan(scope, state, on: server, clock: clock)
}

/// Reads states until one fits, and gives the last snapshot.
final class Reader: @unchecked Sendable {
  private let lock = NSLock()
  private var states: [TimelineState] = []
  private var task: Task<Void, Never>?

  init(_ source: any TimelineSource) {
    let stream = source.states()
    task = Task { for await s in stream { self.lock.withLock { self.states.append(s) } } }
  }

  deinit { task?.cancel() }

  var all: [TimelineState] { lock.withLock { states } }

  var last: IndexSnapshot? {
    all.reversed().lazy.compactMap { if case let .ready(s) = $0 { s } else { nil } }.first
  }

  var failed: Bool { if case .failed = all.last { true } else { false } }

  func until(_ fits: @escaping (Reader) -> Bool) async {
    for _ in 0..<4_000 where !fits(self) { try? await Task.sleep(for: .milliseconds(1)) }
  }
}

func days(_ s: IndexSnapshot?) -> [String] { (s?.days ?? []).map { CalendarDay(number: Int($0)).iso } }

@Suite(.timeLimit(.minutes(1)))
struct SearchTimelineTests {
  let rows = ServerRows()

  func ports(_ results: FakeResults, local: [RemoteId: LocalTile] = [:]) -> SearchPorts {
    var p = SearchPorts(results: results, options: NoOptions(), local: FakeLocal(here: local), rows: rows)
    p.zone = { TimeZone(identifier: "Europe/Berlin")! }
    return p
  }

  /// Given buckets of two months and one result synced on this device, when the source runs, then every month is read in
  /// order, the synced result is its own row with its tile and the others are server rows whose facts are kept.
  @Test func browsingReadsEveryMonthAndFindsTheRowsThatAreHere() async throws {
    let june = [result(1, "2024-06-03"), result(2, "2024-06-02")], september = [result(3, "2023-09-10")]
    let calls = FakeResults(months: [SearchMonth("2024-06", 2), SearchMonth("2023-09", 1)], rows: ["2024-6": june, "2023-9": september])
    let mine = LocalTile(key: RowKey(low: 42), color: 0xFF11_2233, flags: [.onServer, .onDevice, .favorite], shape: 2048)
    let source = SearchTimeline(plan(), beside: .main(.both), ports(calls, local: [asset(2): mine]))
    let reader = Reader(source)
    await reader.until { $0.last?.count == 3 && source.answer.value.isComplete }
    let s = try #require(reader.last)
    #expect(calls.asked.withLock { $0.month }.sorted() == ["2023-9", "2024-6"])
    #expect(days(s) == ["2024-06-03", "2024-06-02", "2023-09-10"])
    #expect((0..<3).map { s.key($0) } == [RowKey(server: asset(1)), RowKey(low: 42), RowKey(server: asset(3))])
    #expect(s.tile(1) == [.onServer, .onDevice, .favorite] && s.colors[1] == 0xFF11_2233 && s.shape(1) == 0.5)
    #expect(s.tile(0) == .onServer && s.colors[0] != 0 && s.shape(0).map { abs($0 - 1 / 1.5) < 0.01 } == true)
    // The grid groups them as the page does.
    let index = TimelineIndex(s)
    #expect(index.month(0) != index.month(2) && index.size == 3)
    #expect(rows.facts([s.key(0), s.key(1), s.key(2)]).keys.sorted { $0.low < $1.low } == [s.key(0), s.key(2)].sorted { $0.low < $1.low })
    #expect(rows.result(s.key(0))?.id == asset(1) && rows.result(RowKey(low: 42)) == nil)
    #expect(source.answer.value.total == 3 && source.answer.value.months.map(\.count) == [2, 1])
  }

  /// Given 24 months and a user in the thirteenth, when the results open there, then the months around it are read before any is
  /// shown, the first list has them all, and every later one has the earlier one's rows together, in the end all in order.
  @Test func aLongAnswerIsReadFromWhereTheUserIs() async throws {
    let months = (0..<24).map { SearchMonth("\(2024 - $0 / 12)-\(12 - $0 % 12)", 3) }
    var rows: [String: [ServerResult]] = [:]
    for (i, m) in months.enumerated() {
      let day = "\(m.year)-\(m.month)-"
      rows["\(m.year)-\(m.month)"] = [25, 15, 5].enumerated().map { result(i * 3 + $0.offset, day + "\($0.element)") }
    }
    let calls = FakeResults(months: months, rows: rows)
    let day = CalendarDay(year: 2023, month: 12, day: 15).number
    let source = SearchTimeline(plan(), beside: .main(.both), ports(calls), near: SearchNear(day: day, photos: 4))
    #expect(source.opensNear)
    let reader = Reader(source)
    await reader.until { $0.last?.count == 72 && source.answer.value.isComplete }
    // One month on both sides of the closest three, and one more for four photos.
    #expect(Set(calls.asked.withLock { $0.month }.prefix(7)) == Set(months[9...15].map(FakeResults.key)))
    let shown = reader.all.compactMap { if case let .ready(s) = $0 { s } else { nil } }
    let first = try #require(shown.first)
    #expect(first.count >= 21 && days(first).contains("2023-12-15"))
    let all = (0..<72).map { RowKey(server: asset($0)).low }
    #expect(shown.last?.keysLow == all, "in order, whatever came first")
    for s in shown {
      let from = try #require(all.firstIndex(of: s.keysLow[0]))
      #expect(Array(all[from..<from + s.count]) == s.keysLow, "no hole in between")
    }
  }

  @Test func theMonthsReadFirst() {
    let months = (0..<24).map { SearchMonth("\(2024 - $0 / 12)-\(12 - $0 % 12)", 3) }
    func range(_ year: Int, _ month: Int, _ photos: Int, _ least: Int = 1) -> Range<Int> {
      SearchNear(day: CalendarDay(year: year, month: month, day: 5).number, photos: photos, months: least).range(months)
    }
    #expect(range(2023, 12, 1) == 10..<15)
    #expect(range(2023, 12, 1, 5) == 7..<18)
    #expect(range(2023, 12, 1, .max) == 0..<24)
    #expect(range(2023, 12, 10_000) == 0..<24)
    #expect(range(2030, 1, 1) == 0..<3, "newer than all of it")
    #expect(range(2010, 1, 1).upperBound == 24)
    #expect(SearchNear(day: 0, photos: 1).range([]) == 0..<0)
  }

  /// Given pages that have no months, when the results open where the user is, then the pages down to there are read before any is
  /// shown; one too far down opens at its top, and so does relevance.
  @Test func pagesAreReadDownToWhereTheUserIs() async throws {
    let pages = (0..<15).map { p in (0..<100).map { result(p * 100 + $0, "2024-01-\(28 - p)") } }
    func open(_ day: Int, _ text: String? = nil) async -> (SearchTimeline, Int) {
      let p = plan(on: text == nil ? .stock : gallery) { if let text { $0.submit(text) } }
      let near = SearchNear(day: CalendarDay(year: 2024, month: 1, day: day).number, photos: 10)
      let source = SearchTimeline(p, beside: .main(.both), ports(FakeResults(pages: pages, total: 1500)), near: near)
      let reader = Reader(source)
      await reader.until { $0.last != nil }
      let first = reader.all.lazy.compactMap { if case let .ready(s) = $0 { s.count } else { nil } }.first
      return (source, first ?? 0)
    }
    let (near, read) = await open(24)
    #expect(near.opensNear && read == 600)
    let (far, most) = await open(2)
    #expect(!far.opensNear && most == SearchTimeline.far * 100)
    let (ranked, one) = await open(24, "dog")
    #expect(!ranked.opensNear && one == 100)
  }

  /// Given stock Immich, whose pages have no months, then rows stand in the order of their days, newest first or oldest first,
  /// the months are counted from them, and the total is asked for.
  @Test(arguments: [SearchSort.newest, .oldest])
  func pagesAreGroupedByTheirDays(_ sort: SearchSort) async throws {
    let page = [result(1, "2024-05-01"), result(2, "2024-06-03"), result(3, "2024-05-02"), result(4, "2024-06-03")]
    let calls = FakeResults(pages: [page], total: 4)
    let p = plan(on: .stock) { $0.setSort(sort) }
    #expect(p.source == .metadata && p.asksForTotal)
    let source = SearchTimeline(p, beside: .main(.both), ports(calls))
    let reader = Reader(source)
    await reader.until { $0.last?.count == 4 && source.answer.value.isComplete }
    let s = try #require(reader.last)
    let newest = ["2024-06-03", "2024-06-03", "2024-05-02", "2024-05-01"]
    #expect(days(s) == (sort == .newest ? newest : newest.reversed()))
    // Within a day, the server's order.
    let june = (0..<4).filter { days(s)[$0] == "2024-06-03" }.map { s.key($0) }
    #expect(june == [RowKey(server: asset(2)), RowKey(server: asset(4))])
    #expect(source.answer.value.total == 4 && calls.asked.withLock { $0.totals } == 1)
    let months = source.answer.value.months.map { "\($0.year)-\($0.month):\($0.count)" }
    #expect(months == (sort == .newest ? ["2024-6:2", "2024-5:2"] : ["2024-5:2", "2024-6:2"]))
    #expect(TimelineIndex(s).size == 4)
  }

  /// Given a text search sorted by relevance, then the server's order stays.
  @Test func relevanceKeepsTheServersOrder() async throws {
    let page = [result(1, "2024-05-01"), result(2, "2024-06-03"), result(3, "2023-01-02")]
    let calls = FakeResults(pages: [page])
    let p = plan { $0.submit("beach") }
    #expect(p.source == .smart && p.sort == .relevance)
    let reader = Reader(SearchTimeline(p, beside: .main(.both), ports(calls)))
    await reader.until { $0.last?.count == 3 }
    #expect(try #require(reader.last).keysLow == page.map { RowKey(server: $0.id).low })
  }

  /// Given five pages, then two are read ahead of the furthest position the grid reached, and the rest as it reaches them.
  @Test func pagesAreReadAsTheGridReachesThem() async throws {
    let pages = (0..<5).map { p in (0..<100).map { result(p * 100 + $0, "2024-01-\(10 + p)") } }
    let calls = FakeResults(pages: pages)
    let source = SearchTimeline(plan { $0.submit("dog") }, beside: .main(.both), ports(calls))
    let reader = Reader(source)
    await reader.until { $0.last?.count == 200 }
    try await Task.sleep(for: .milliseconds(50))
    #expect(calls.asked.withLock { $0.pages } == [1, 2] && source.answer.value.total == nil)
    source.reach(150)
    await reader.until { $0.last?.count == 400 }
    try await Task.sleep(for: .milliseconds(50))
    #expect(calls.asked.withLock { $0.pages } == [1, 2, 3, 4])
    source.reach(10_000)
    await reader.until { _ in source.answer.value.isComplete }
    #expect(reader.last?.count == 500 && source.answer.value.total == 500)
  }

  /// Given a photo two pages both name, then it shows once.
  @Test func aPhotoNamedTwiceShowsOnce() async throws {
    let calls = FakeResults(pages: [[result(1, "2024-05-01"), result(2, "2024-05-01")], [result(2, "2024-05-01"), result(3, "2024-04-01")]])
    let source = SearchTimeline(plan(on: .stock), beside: .main(.both), ports(calls))
    let reader = Reader(source)
    await reader.until { _ in source.answer.value.isComplete }
    #expect(reader.last?.count == 3)
  }

  /// Given a month that cannot be read, then the source fails, and asking again reads it.
  @Test func aFailureIsSaidAndAskingAgainReads() async throws {
    let calls = FakeResults(months: [SearchMonth("2024-06", 1)], rows: ["2024-6": [result(1, "2024-06-03")]])
    calls.failing.withLock { $0 = ["2024-6"] }
    let source = SearchTimeline(plan(), beside: .main(.both), ports(calls))
    let reader = Reader(source)
    await reader.until { $0.failed }
    #expect(reader.failed && reader.last == nil)
    calls.failing.withLock { $0 = [] }
    source.refresh()
    await reader.until { $0.last?.count == 1 }
    #expect(reader.last?.count == 1)
  }

  /// Given Recently added, then results stand under the day they came, in this device's zone.
  @Test func recentlyAddedIsShownUnderTheDayItCame() async throws {
    let calls = FakeResults(months: [SearchMonth("2025-01", 1)], rows: ["2025-1": [result(1, "2020-03-04", uploaded: "2025-01-05")]])
    let p = plan(.recentlyAdded(owner: asset(99)))
    #expect(p.isByUploadDate)
    let reader = Reader(SearchTimeline(p, beside: .main(.both), ports(calls)))
    await reader.until { $0.last?.count == 1 }
    // 23:00 UTC on the 5th is the 6th in Berlin.
    #expect(days(reader.last) == ["2025-01-06"])
  }
}

/// The server's answer of which of the viewer's spaces show some photos (`POST /assets/spaces`), as the web's badges ask it.
final class FakeSpaces: AssetSpaceCalls {
  let answer: [RemoteId: [RemoteId]]
  let asked = Mutex<[[RemoteId]]>([])
  let failing = Mutex(false)

  init(_ answer: [RemoteId: [RemoteId]]) { self.answer = answer }

  func spaces(of assets: [RemoteId]) async throws -> [RemoteId: [RemoteId]] {
    asked.withLock { $0.append(assets) }
    if failing.withLock({ $0 }) { throw URLError(.badServerResponse) }
    return answer.filter { assets.contains($0.key) }
  }
}

/// Space badges on results the device has no row of (B15): the search answers do not say which spaces a photo is in, so they
/// are asked as the web's badges are, once per page of results, for the server rows only, and kept. Without an answer (an
/// older server, a failure) a row shows no badge.
@Suite(.timeLimit(.minutes(1)))
struct SearchTimelineSpaceBadgeTests {
  static let blue = RemoteId(high: 0x5, low: 1), pink = RemoteId(high: 0x5, low: 2), unknown = RemoteId(high: 0x5, low: 3)
  let rows = ServerRows()

  func ports(_ results: FakeResults, _ spaces: ResultSpaces?, local: [RemoteId: LocalTile] = [:]) -> SearchPorts {
    var p = SearchPorts(results: results, options: NoOptions(), local: FakeLocal(here: local), rows: rows)
    p.zone = { TimeZone(identifier: "Europe/Berlin")! }
    p.spaces = spaces
    return p
  }

  static func badges(_ calls: FakeSpaces) -> ResultSpaces {
    ResultSpaces(calls) { [blue: .blue, pink: .pink] }
  }

  /// Given two pages of server rows and one row on this device, then each page asks once, naming only its server rows; a row
  /// in one space has that space's colour, one in two counts them, one in a space not synced here is counted with no colour,
  /// one in none and the device's own row are as they were.
  @Test func serverRowsGetTheirSpacesOnePageAtATime() async throws {
    let pages = [[result(1, "2024-05-03"), result(2, "2024-05-02"), result(3, "2024-05-01")], [result(4, "2024-04-01"), result(5, "2024-03-01")]]
    let calls = FakeResults(pages: pages)
    let spaces = FakeSpaces([asset(1): [Self.blue], asset(2): [Self.blue, Self.pink], asset(4): [Self.unknown], asset(3): [Self.pink]])
    let mine = LocalTile(key: RowKey(low: 42), color: 0xFF11_2233, flags: [.onServer, .onDevice], shape: 0)
    let source = SearchTimeline(plan(on: .stock), beside: .main(.both), ports(calls, Self.badges(spaces), local: [asset(3): mine]))
    source.reach(10_000)
    let reader = Reader(source)
    await reader.until { $0.last?.count == 5 && source.answer.value.isComplete }
    let s = try #require(reader.last)
    #expect(spaces.asked.withLock { $0 } == [[asset(1), asset(2)], [asset(4), asset(5)]])
    func flags(_ id: RemoteId) -> TileFlags? {
      (0..<s.count).first { s.key($0) == RowKey(server: id) }.map { s.tile($0) }
    }
    #expect(flags(asset(1)) == TileFlags.onServer.union(TileFlags(spaces: 1, color: .blue)))
    #expect(flags(asset(2))?.spaces == 2 && flags(asset(2))?.contains(.onServer) == true)
    #expect(flags(asset(4)) == TileFlags.onServer.union(TileFlags(spaces: 1, color: nil)))
    #expect(flags(asset(5)) == .onServer)
    let here = try #require((0..<s.count).first { s.key($0) == RowKey(low: 42) })
    #expect(s.tile(here) == [.onServer, .onDevice], "the device's row keeps its own tile")
  }

  /// Given the answer kept, then the same photos in another search ask nothing again; given a page of the device's rows only,
  /// nothing is asked.
  @Test func answersAreKept() async throws {
    let spaces = FakeSpaces([asset(1): [Self.blue]]), badges = Self.badges(spaces)
    for _ in 0..<2 {
      let calls = FakeResults(pages: [[result(1, "2024-05-03"), result(2, "2024-05-02")]])
      let reader = Reader(SearchTimeline(plan(on: .stock), beside: .main(.both), ports(calls, badges)))
      await reader.until { $0.last?.count == 2 }
      #expect(reader.last?.tile(0).spaces == 1 && reader.last?.tile(1).spaces == 0)
    }
    #expect(spaces.asked.withLock { $0.count } == 1)
    let mine = LocalTile(key: RowKey(low: 7), color: 0, flags: [.onServer], shape: 0)
    let calls = FakeResults(pages: [[result(9, "2024-05-03")]])
    let reader = Reader(SearchTimeline(plan(on: .stock), beside: .main(.both), ports(calls, badges, local: [asset(9): mine])))
    await reader.until { $0.last?.count == 1 }
    #expect(spaces.asked.withLock { $0.count } == 1)
  }

  /// Given a server that cannot say (an older one, or a failure), then the rows show with no badge, and the next search asks
  /// again rather than keeping the failure.
  @Test func withoutAnAnswerNoBadge() async throws {
    let spaces = FakeSpaces([asset(1): [Self.blue]]), badges = Self.badges(spaces)
    spaces.failing.withLock { $0 = true }
    let first = Reader(SearchTimeline(plan(on: .stock), beside: .main(.both), ports(FakeResults(pages: [[result(1, "2024-05-03")]]), badges)))
    await first.until { $0.last?.count == 1 }
    #expect(first.last?.tile(0) == .onServer && !first.failed)
    spaces.failing.withLock { $0 = false }
    let second = Reader(SearchTimeline(plan(on: .stock), beside: .main(.both), ports(FakeResults(pages: [[result(1, "2024-05-03")]]), badges)))
    await second.until { $0.last?.count == 1 }
    #expect(second.last?.tile(0).spaces == 1 && spaces.asked.withLock { $0.count } == 2)
  }

  /// Given the user's space badges off, then nothing is asked.
  @Test func badgesOffAskNothing() async throws {
    let spaces = FakeSpaces([asset(1): [Self.blue]])
    let badges = ResultSpaces(spaces, colors: { [:] }, isWanted: { false })
    let reader = Reader(SearchTimeline(plan(on: .stock), beside: .main(.both), ports(FakeResults(pages: [[result(1, "2024-05-03")]]), badges)))
    await reader.until { $0.last?.count == 1 }
    #expect(reader.last?.tile(0) == .onServer && spaces.asked.withLock { $0.isEmpty })
  }
}

/// "Add all": every result's id, read anew, whatever the grid has reached.
@Suite(.timeLimit(.minutes(1)))
struct SearchTimelineAllTests {
  let rows = ServerRows()

  func ports(_ results: FakeResults) -> SearchPorts {
    SearchPorts(results: results, options: NoOptions(), local: FakeLocal(here: [:]), rows: rows)
  }

  /// Given buckets of two months, then every month is read, in order, each photo once.
  @Test func everyMonthOfABrowse() async throws {
    let june = [result(1, "2024-06-03"), result(2, "2024-06-02")], september = [result(3, "2023-09-10"), result(2, "2024-06-02")]
    let calls = FakeResults(months: [SearchMonth("2024-06", 2), SearchMonth("2023-09", 2)], rows: ["2024-6": june, "2023-9": september])
    let all = try await SearchTimeline(plan(), beside: .main(.both), ports(calls)).all()
    #expect(all == [asset(1), asset(2), asset(3)])
  }

  /// Given a text search of three pages, then every page is read, though the grid reached none of them.
  @Test func everyPageOfASmartSearch() async throws {
    let calls = FakeResults(pages: [[result(1, "2024-06-03")], [result(2, "2024-06-02")], [result(3, "2023-09-10")]])
    let all = try await SearchTimeline(plan { $0.submit("dogs") }, beside: .main(.both), ports(calls)).all()
    #expect(all == [asset(1), asset(2), asset(3)] && calls.asked.withLock { $0.pages } == [1, 2, 3])
  }
}

/// A server whose month calls do not stop when the caller is cancelled, as the bench's does.
final class DeafResults: SearchResultCalls {
  let asked = Mutex(0)
  let all = (0..<120).map { i in SearchMonth(year: 2020 - i / 12, month: 12 - i % 12, count: 1) }
  func months(_ plan: SearchPlan) async throws -> [SearchMonth] { all }
  func month(_ plan: SearchPlan, _ month: SearchMonth) async throws -> [ServerResult] {
    let n = asked.withLock { $0 += 1; return $0 }
    let deadline = ContinuousClock.now + .milliseconds(15)
    while ContinuousClock.now < deadline { await Task.yield() }
    return [result(n, String(format: "%04d-%02d-01", month.year, month.month))]
  }
  func page(_ plan: SearchPlan, _ number: Int) async throws -> (results: [ServerResult], next: Int?) { ([], nil) }
  func total(_ plan: SearchPlan) async throws -> Int { 0 }
}

@Suite(.timeLimit(.minutes(1)))
struct SearchTimelineCancelTests {
  /// Given a browse of many months that the page stops reading, then no more months are asked for, though the server's calls
  /// do not end early: a search left behind kept every core busy reading every month of the library.
  @Test func aBrowseNobodyReadsAsksForNoMoreMonths() async throws {
    let calls = DeafResults()
    let ports = SearchPorts(results: calls, options: NoOptions(), local: FakeLocal(here: [:]), rows: ServerRows())
    let states = SearchTimeline(plan(), beside: .main(.both), ports).states()
    let page = Task { for await _ in states {} }
    for _ in 0..<2_000 where calls.asked.withLock({ $0 }) < 3 { try await Task.sleep(for: .milliseconds(1)) }
    page.cancel()
    try await Task.sleep(for: .milliseconds(100))
    let then = calls.asked.withLock { $0 }
    try await Task.sleep(for: .milliseconds(800))
    #expect(calls.asked.withLock { $0 } == then)
    #expect(then < 20)
  }
}
