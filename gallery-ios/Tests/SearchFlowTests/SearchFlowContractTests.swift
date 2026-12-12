import CoreAPI
@testable import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
@testable import FeatureSearch
import Foundation
import Synchronization
import Testing
@testable import UITimeline

/// Search results through every seam of this device, against the recorded server (search spec 6.3, slice 21a): the search
/// source over the real REST calls, the real database for the rows that are here, the rows kept for the rest, the facts a
/// grid's pictures load by, the grid's index, and the viewer's library.
@Suite(.timeLimit(.minutes(2)))
struct SearchFlowContractTests {
  static let set = Contracts()
  static let clock = SearchClock(today: CalendarDay(year: 2026, month: 10, day: 23), zone: TimeZone(identifier: "Europe/Berlin")!)
  static let newest = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true)

  func ports(_ server: ContractServer, _ device: Device, _ rows: ServerRows) -> SearchPorts {
    let calls = SearchCalls(ApiCaller(server))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: rows)
    ports.zone = { device.zone }
    return ports
  }

  /// Given Photos searched for Anna, whose photos are two in June 2024 and one in September 2023, and one of the June ones
  /// synced on this device: the grid shows three photos under their days, two months and two years; the synced one is the
  /// device's own row, the others are rows of the answer whose pictures load by their ids; the viewer opens the synced one
  /// from the database, shows an unsynced one at once from the answer and asks the server for it by its id.
  @Test func anUnsyncedResultOpensInTheViewerByItsId() async throws {
    let me = Self.set.id("user:me"), kyoto1 = Self.set.id("asset:kyoto-1")
    let kyoto2 = Self.set.id("asset:kyoto-2"), lisbon = Self.set.id("asset:lisbon-1")
    let device = try await Device(user: me)
    defer { Task { await device.close() } }
    try await device.synced(kyoto1, owner: me, name: "kyoto-1.png", at: "2024-06-03T10:00:00Z")
    let server = ContractServer(Self.set.named([
      "mode-photos-anna-timeline-buckets", "mode-photos-anna-timeline-bucket-2024-06-01", "mode-photos-anna-timeline-bucket-2023-09-01",
    ]))
    let rows = ServerRows()
    var state = SearchState()
    let anna = SearchPerson(filterId: "person:\(Self.set.id("person:anna"))", name: "Anna")
    state.pick(.person(SearchPersonOption(anna)))
    let plan = SearchPlan(.photos(), state, on: Self.newest, clock: Self.clock)
    #expect(plan.source == .timeline)
    let source = SearchTimeline(plan, beside: .main(.both), ports(server, device, rows))
    let seen = await states(of: source) { $0.count == 3 }
    let s = try #require(seen.last)
    #expect(server.served.sorted() == [
      "mode-photos-anna-timeline-bucket-2023-09-01", "mode-photos-anna-timeline-bucket-2024-06-01", "mode-photos-anna-timeline-buckets",
    ] && server.unmatched == [])

    // The rows: the synced one is the device's, the others the answer's.
    let mine = try #require(try await device.rowKey(kyoto1))
    #expect((0..<3).map { s.key($0) } == [mine, RowKey(server: kyoto2), RowKey(server: lisbon)])
    #expect(s.days.map { CalendarDay(number: Int($0)).iso } == ["2024-06-03", "2024-06-02", "2023-09-10"])
    #expect(s.tile(0).contains(.onServer) && s.tile(1) == .onServer && s.tile(2) == [.onServer, .favorite])
    let index = TimelineIndex(s)
    #expect(index.starts(.month) == [0, 2] && index.starts(.year) == [0, 2] && index.find(RowKey(server: lisbon)) == 2)

    // What the grid's pictures are loaded by: the database's facts and the answer's, each by its row.
    let timelines = device.timelines
    let facts = try await rows.facts((0..<3).map { s.key($0) }) { try await timelines.facts($0) }
    #expect(facts[mine]?.ref.remote == kyoto1 && facts[mine]?.name == "kyoto-1.png")
    #expect(facts[RowKey(server: lisbon)]?.ref.remote == lisbon && facts[RowKey(server: lisbon)]?.ref.device == nil)
    #expect(facts[RowKey(server: lisbon)]?.owner == me && facts[RowKey(server: kyoto2)]?.kind == .image)

    // The viewer.
    let viewer = ServerRowsLibrary(DatabaseViewerLibrary(device.db), rows: rows, assets: ServerAssetCalls(ApiCaller(server)), viewer: me)
    let own = try await viewer.row(mine)
    #expect(own?.name == "kyoto-1.png" && own?.ref.remote == kyoto1)
    let first = try await viewer.row(RowKey(server: lisbon))
    #expect(first?.ref.remote == lisbon && first?.isFavorite == true && first?.name == "" && server.unmatched == [])
    var followed: [ViewerRow?] = []
    do {
      for try await row in viewer.rows(RowKey(server: lisbon)) { followed.append(row) }
    } catch {}
    // Nothing recorded answers it: the request is what this proves; the real server's answer is SearchFlowServerTests'.
    #expect(followed.count == 1 && followed[0]?.ref.remote == lisbon)
    #expect(server.unmatched == ["GET assets/\(lisbon)"])
  }

  /// Given stock Immich, which has no months: one metadata page and the total. The rows stand under their days, newest
  /// first, and the months are counted from them.
  @Test func stockImmichsPagesAreGroupedIntoMonths() async throws {
    let device = try await Device(user: Self.set.id("user:me"))
    defer { Task { await device.close() } }
    let server = ContractServer(Self.set.named(["stock-search-metadata-photos-unfiltered", "stock-search-statistics-photos-unfiltered"]))
    let plan = SearchPlan(.photos(), SearchState(), on: .stock, clock: Self.clock)
    #expect(plan.source == .metadata && plan.asksForTotal)
    let rows = ServerRows()
    let source = SearchTimeline(plan, beside: .main(.both), ports(server, device, rows))
    let seen = await states(of: source) { $0.count == 8 }
    let s = try #require(seen.last)
    let days = s.days.map { Int($0) }
    #expect(days == days.sorted(by: >) && s.count == 8)
    #expect((0..<8).allSatisfy { s.key($0).isServerOnly && rows.result(s.key($0)) != nil })
    let answer = source.answer.value
    #expect(answer.isComplete && answer.total == 8 && answer.months.reduce(0) { $0 + $1.count } == 8)
    #expect(TimelineIndex(s).starts(.month).count == answer.months.count)
    #expect(Set(server.served) == ["stock-search-metadata-photos-unfiltered", "stock-search-statistics-photos-unfiltered"])
  }

  /// When the Photos tab first shows: what the server can do, then the Library's availability and every list, each its own
  /// recorded request, kept for the first search.
  @Test func theWarmUpAsksForTheLibrarysOptions() async throws {
    let names = ["server-version", "server-features"]
      + ["availability", "total", "time", "people", "tags", "places", "cameras", "ratings", "mediaTypes"].map { "dimension-photos-\($0)" }
    let server = ContractServer(Self.set.named(names))
    let device = try await Device(user: Self.set.id("user:me"))
    defer { Task { await device.close() } }
    let feature = await SearchFeature(ports(server, device, ServerRows()))
    await feature.prime(.photos())
    let warmed = try #require(await feature.warmed[.photos()])
    #expect(Set(server.served) == Set(names) && server.unmatched == [])
    // The newest server, with the features its answer declares, which widgets gate on (search spec 6.15).
    let read = try #require(await feature.server)
    #expect(
      SearchServer(
        isGallery: read.isGallery, hasOptions: read.hasOptions, localTakenRange: read.localTakenRange,
        favoritesAcrossSpaces: read.favoritesAcrossSpaces) == Self.newest)
    #expect(read.features.isSuperset(of: ["searchOptions", "localTakenRange", "searchFavoritesAcrossSpaces"]))
    #expect(warmed.availability?.hasAssets == true && warmed.lists.total != nil && warmed.lists.people != nil)
    #expect(warmed.lists.countries != nil && warmed.lists.months != nil && !warmed.hasError)
  }
}
