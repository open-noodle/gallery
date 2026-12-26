@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

private func asset(_ n: UInt64, _ more: String = "", type: String = "IMAGE") -> String {
  #"{"id":"\#(RemoteId.number(n))","ownerId":"\#(RemoteId.number(1))","type":"\#(type)","visibility":"timeline"\#(more)}"#
}

private func memory(_ n: UInt64, _ assets: String..., saved: Bool = false, more: String = "") -> String {
  #"""
  {"id":"\#(RemoteId.number(n))","ownerId":"\#(RemoteId.number(1))","type":"on_this_day","isSaved":\#(saved),"data":{"year":2020},
  "memoryAt":"2020-05-10T00:00:00.000Z","assets":[\#(assets.joined(separator: ","))]\#(more)}
  """#
}

/// Answers by the query, and remembers what it was asked.
private final class MemoryServer: HTTPTransport {
  let answer = Shared<@Sendable (ApiRequest) throws -> String>({ _ in "[]" })
  let sent = Shared<[String]>([])
  let changes = Shared<[String]>([])
  /// Holds answers back while it is closed.
  let gate = Shared<Latch?>(nil)

  func execute(_ request: ApiRequest) async throws -> Data {
    let query = request.query.map { "\($0.0)=\($0.1.joined(separator: ","))" }.joined(separator: "&")
    if request.method != "GET" {
      changes.change { $0.append("\(request.method) \(request.path.joined(separator: "/")) \(String(decoding: request.body ?? Data(), as: UTF8.self))") }
      return Data(try answer.value(request).utf8)
    }
    sent.change { $0.append(request.path.joined(separator: "/") + (query.isEmpty ? "" : "?" + query)) }
    let answer = answer.value
    await gate.value?.wait()
    return Data(try answer(request).utf8)
  }
}

/// `memory_api_repository_test.dart`.
struct MemoryCallsTests {
  private let server = MemoryServer()
  private var calls: MemoryCalls { MemoryCalls(transport: server) }
  private let day = CalendarDay(year: 2026, month: 5, day: 3)

  @Test func theLaneIsAskedForOneDayAsAPlainDate() async throws {
    _ = try await calls.lane(day)
    _ = try await calls.lane(CalendarDay(year: 2026, month: 11, day: 24))
    #expect(server.sent.value == ["memories?for=2026-05-03", "memories?for=2026-11-24"])
  }

  /// A Buddhist or Japanese calendar, Arabic digits, and a zone in which it is another day than in UTC.
  @Test func theDateIsGregorianAndOfTheViewersDay() {
    let late = Date(timeIntervalSince1970: 1_777_766_400)  // 2026-05-03T00:00:00Z
    #expect(CalendarDay(late, in: TimeZone(identifier: "America/Los_Angeles")!).iso == "2026-05-02")
    #expect(CalendarDay(late, in: TimeZone(identifier: "Pacific/Kiritimati")!).iso == "2026-05-03")
    #expect(CalendarDay(year: 7, month: 1, day: 2).iso == "0007-01-02")
  }

  @Test func aMemoryIsReadWithItsPhotosInTheServersOrder() async throws {
    let first = asset(
      11,
      #"""
      ,"originalFileName":"ä.mov","fileCreatedAt":"2020-05-10T01:30:00.123+02:00","localDateTime":"2020-05-10T01:30:00.123Z",
      "width":4000,"height":3000,"duration":4200,"isEdited":true,"thumbhash":"AQID","exifInfo":{"city":"Köln"}
      """#, type: "VIDEO")
    server.answer.value = { _ in
      "[" + memory(2, first, asset(10), saved: true, more: #","showAt":"2026-05-03T00:00:00.000Z","hideAt":"2026-05-04T00:00:00.000Z""#) + "," + memory(1, asset(10)) + "]"
    }
    let found = try await calls.lane(day)
    #expect(found.map(\.id) == [.number(2), .number(1)])
    #expect(found[0].isSaved && found[0].showAt == 1_777_766_400_000 && found[0].hideAt == 1_777_852_800_000)
    let photo = found[0].photos[0]
    #expect(photo.isVideo && photo.name == "ä.mov" && photo.city == "Köln" && photo.width == 4000 && photo.milliseconds == 4200)
    #expect(photo.createdAt == 1_589_067_000_123 && photo.localDateTime == 1_589_074_200_123 && photo.isEdited)
    #expect(found[0].photos.map(\.id) == [.number(11), .number(10)])
    let shown = try #require(found[0].memory(KnownPhotos()))
    #expect(shown.kind == .onThisDay && shown.day == CalendarDay(year: 2020, month: 5, day: 10))
    #expect(!shown.cover.isHere && shown.cover.id == .number(11) && shown.cover.facts.thumbHash == [1, 2, 3])
  }

  @Test func whatAnOlderOrOtherServerLeavesOutTakesNothingWithIt() async throws {
    server.answer.value = { _ in
      "[7,{},"
        + #"{"id":"\#(RemoteId.number(5))","type":"later","data":[],"memoryAt":7,"assets":[{"id":"\#(RemoteId.number(10))","duration":"0:00:04.200000"},{"id":"x"},9]}"#
        + "," + memory(6) + "," + memory(7, asset(1, #","isTrashed":true"#), #"{"id":"\#(RemoteId.number(2))","visibility":"locked"}"#) + "]"
    }
    let found = try await calls.lane(day)
    #expect(found.map(\.id) == [.number(5)], "without photos that can be shown it is none")
    #expect(found[0].photos.map(\.milliseconds) == [4200] && found[0].data == "{}" && found[0].memoryAt == 0)
    #expect(found[0].memory(KnownPhotos())?.kind == .rule)
  }

  @Test(arguments: ["", "{}", "nothing"]) func whatIsNoListIsAFailure(_ body: String) async {
    server.answer.value = { _ in body }
    #expect(await kind { try await calls.lane(day) } == "bug")
  }

  @Test func aRefusalIsAFailure() async {
    server.answer.value = { _ in throw AppError.validation("for") }
    #expect(await kind { try await calls.lane(day) } == "validation(for)")
  }

  @Test func timesAreReadInTheForms() {
    #expect(MemoryCalls.time("1970-01-02") == 86_400_000)
    #expect(MemoryCalls.time("1970-01-02T00:00:00") == 86_400_000)
    #expect(MemoryCalls.time("1970-01-01T00:00:00.5Z") == 500)
    #expect(MemoryCalls.time("1500-03-01T00:00:00.000Z") == -14_826_672_000_000, "Gregorian before there was one")
    for bad in ["", "1970-13-01", "1970-01-01T25:00:00Z", "soon", "1970-01-01Tx"] { #expect(MemoryCalls.time(bad) == nil) }
    #expect(MemoryCalls.time(7) == nil && MemoryCalls.duration("1:00") == nil && MemoryCalls.duration(0) == nil)
    #expect(MemoryCalls.duration("1:01:01.5") == 3_661_500 && MemoryCalls.duration(1e18) == nil)
  }

  // MARK: The list

  /// `count` rows of which the server shows those in `shown`, by page.
  private func pages(total: Int?, _ shown: @escaping @Sendable (Int) -> [UInt64]) {
    server.answer.value = { request in
      if request.path.last == "statistics" {
        guard let total else { throw AppError.gone }
        return #"{"total":\#(total)}"#
      }
      let page = request.query.first { $0.0 == "page" }.flatMap { Int($0.1[0]) } ?? 0
      return "[" + shown(page).map { memory($0, asset(1000 + $0)) }.joined(separator: ",") + "]"
    }
  }

  private func all(saved: Bool = false) async throws -> [[UInt64]] {
    var found: [[UInt64]] = [], cursor: MemoryCursor?
    repeat {
      let page = try await calls.page(saved: saved, after: cursor)
      found.append(page.memories.map { $0.id.low & 0xFFFF })
      cursor = page.next
    } while cursor != nil
    return found
  }

  @Test func thePagesGoOnToWhatTheServerCounts() async throws {
    pages(total: 250) { [UInt64($0 * 10), UInt64($0 * 10 + 1)] }
    #expect(try await all() == [[10, 11], [20, 21], [30, 31]])
    #expect(server.sent.value == [
      "memories/statistics?isUpcoming=false", "memories?page=1&size=100&isUpcoming=false", "memories?page=2&size=100&isUpcoming=false",
      "memories?page=3&size=100&isUpcoming=false",
    ], "counted once, no day, nothing that is still to come, and no page beyond")
  }

  @Test func aPageThatTheServerLeftEmptyIsNotTheLast() async throws {
    pages(total: 300) { $0 == 2 ? [] : [UInt64($0)] }
    #expect(try await all() == [[1], [3]])
  }

  @Test func withoutACountAnEmptyPageIsTheEnd() async throws {
    pages(total: nil) { $0 < 3 ? [UInt64($0)] : [] }
    #expect(try await all() == [[1], [2], []])
  }

  @Test func savedIsAskedOfTheCountAndOfThePages() async throws {
    pages(total: 1) { _ in [1] }
    #expect(try await all(saved: true) == [[1]])
    #expect(server.sent.value == ["memories/statistics?isUpcoming=false&isSaved=true", "memories?page=1&size=100&isUpcoming=false&isSaved=true"])
  }

  @Test func aServerThatIgnoresPagesIsNotAskedForEver() async throws {
    pages(total: 100_000) { _ in [1, 2] }
    #expect(try await all() == [[1, 2], []])
    pages(total: nil) { _ in [1, 2] }
    #expect(try await all() == [[1, 2], []])
    pages(total: 100_000) { _ in [] }
    server.sent.value = []
    #expect(try await all() == [[]])
    #expect(server.sent.value.count == 51)
  }
}

@Suite(.timeLimit(.minutes(1)))
struct LiveMemoriesTests {
  private final class Cache: ServerCache {
    let kept = Shared<[String: String]>([:])
    func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.value["\(account.local) \(key)"] }
    func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.change { $0["\(account.local) \(key)"] = value } }
    func clear(_: AccountKey) async throws { kept.value = [:] }
  }

  private struct Sessions: SessionPort {
    let state: LiveValue<SessionState>
    func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(
      _ session: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
    ) async throws -> Outcome {
      let done = try await work()
      guard state.value == .active(session) else { return .dropped }
      try await commit(done)
      return .committed
    }
  }

  private final class Local: SyncedMemories {
    let today = Shared<[Memory]>([])
    let saved = Shared<[Memory]>([])
    let photos = Shared(KnownPhotos())
    let days = Shared<[CalendarDay]>([])
    let memories = AsyncStream.makeStream(of: Void.self), photoNews = AsyncStream.makeStream(of: Void.self)
    let failure = Shared(false)

    func lane(of _: AccountKey, on day: CalendarDay) async throws -> [Memory] {
      if failure.value { throw AppError.gone }
      days.change { $0.append(day) }
      return today.value
    }

    func all(of _: AccountKey, by _: CalendarDay, saved isSaved: Bool) async throws -> [Memory] { isSaved ? saved.value : today.value }
    func one(of _: AccountKey, _ id: RemoteId) async throws -> Memory? { today.value.first { $0.id == id } }
    func known(_: [RemoteId]) async throws -> KnownPhotos { photos.value }
    func space(with photo: RemoteId, for _: RemoteId) async throws -> RemoteId? {
      if failure.value { throw AppError.gone }
      return .number(photo.low & 0xFFFF + 500)
    }

    func memoryChanges() -> AsyncStream<Void> { memories.stream }
    func photoChanges() -> AsyncStream<Void> { photoNews.stream }
  }

  private let anna = AccountKey(userId: .number(1), local: "anna"), ben = AccountKey(userId: .number(2), local: "ben")
  private let server = MemoryServer(), cache = Cache(), local = Local()
  private let state: LiveValue<SessionState>
  private let link = LiveValue<ServerLink?>(ServerLink(address: "x", state: .reachable))
  private let preferences = LiveValue<UserPreferences?>(nil), status = LiveValue(SyncStatus())
  private let clock = Shared(Date(timeIntervalSince1970: 1_778_407_200))  // 2026-05-10T10:00:00Z
  private let rests = Shared<[Duration]>([])
  private let naps = Shared<CheckedContinuation<Void, Never>?>(nil)

  init() { state = LiveValue(.active(Session(account: AccountKey(userId: .number(1), local: "anna"), generation: 1))) }

  private func make() -> LiveMemories {
    let clock = clock, rests = rests, naps = naps, server = server
    return LiveMemories(
      Sessions(state: state), link: link, preferences: preferences, status: status, local: local, cache: cache, transport: { _ in server },
      now: { clock.value }, zone: { TimeZone(identifier: "UTC")! },
      rest: { time in
        // Of the two that rest, the one that waits for the next day never does for exactly one second here.
        if time == .seconds(1) { return }
        rests.change { $0.append(time) }
        // As `Task.sleep`: it ends when its task does, and one nap never takes another's place unwoken.
        let take: @Sendable () -> CheckedContinuation<Void, Never>? = {
          var taken: CheckedContinuation<Void, Never>?
          naps.change { taken = $0; $0 = nil }
          return taken
        }
        await withTaskCancellationHandler {
          await withCheckedContinuation { nap in
            var before: CheckedContinuation<Void, Never>?
            naps.change { before = $0; $0 = nap }
            before?.resume()
            if Task.isCancelled { take()?.resume() }
          }
        } onCancel: {
          take()?.resume()
        }
      }
    )
  }

  private func wake() {
    let nap = naps.value
    naps.value = nil
    nap?.resume()
  }

  private func says(_ ids: UInt64...) {
    let text = "[" + ids.map { memory($0, asset(100 + $0)) }.joined(separator: ",") + "]"
    server.answer.value = { _ in text }
  }

  private func refuses() { server.answer.value = { _ in throw AppError.unreachable } }

  private func synced(_ n: UInt64, owner: UInt64 = 1) -> Memory {
    let id = RemoteId.number(100 + n)
    let facts = PhotoFacts(ref: AssetRef(row: RowKey(low: Int64(n)), remote: id)!, owner: .number(owner))
    return Memory(id: .number(n), kind: .onThisDay, data: Data(#"{"year":2020}"#.utf8), photos: [MemoryPhoto(facts)])!
  }

  private func ids(_ memories: LiveMemories) -> [UInt64]? { memories.lane.value?.map { $0.id.low & 0xFFFF } }

  @Test func theServersListIsShownWithWhatIsSharedWithTheViewer() async {
    says(3, 1)
    local.today.value = [synced(9)]
    let memories = make()
    await eventually("lane") { ids(memories) == [3, 1] }
    #expect(server.sent.value == ["memories?for=2026-05-10"])
    #expect(local.days.value.isEmpty, "what was synced is not asked")
  }

  private func recap(_ n: UInt64, seen: Bool = false) -> String {
    #"""
    {"id":"\#(RemoteId.number(n))","type":"rule","data":{"ruleId":"year_recap","context":{"year":2025}},"showAt":"2026-05-09T00:00:00.000Z",
    \#(seen ? #""seenAt":"2026-05-10T08:00:00.000Z","# : "")"assets":[\#(asset(100 + n))]}
    """#
  }

  /// Whatever order they come in, also of a start without the server.
  @Test func aNewYearRecapIsFirstUntilItIsOpened() async {
    let new = "[\(memory(3, asset(103))),\(recap(1))]", seen = "[\(memory(3, asset(103))),\(recap(1, seen: true))]"
    server.answer.value = { _ in new }
    let memories = make()
    await eventually("the recap first") { ids(memories) == [1, 3] }
    #expect(memories.lane.value?.first?.recapYear == 2025)
    server.answer.value = { _ in seen }
    await memories.markSeen(.number(1))
    await eventually("the recap in its place") { ids(memories) == [3, 1] }
    #expect(server.changes.value == ["PATCH memories/\(RemoteId.number(1)) {\"seenAt\":\"2026-05-10T10:00:00Z\"}"])
  }

  @Test func aMemoryIsSavedByTheServerOrNotAtAll() async {
    says(3)
    let memories = make()
    await eventually("lane") { ids(memories) == [3] }
    #expect(await memories.setSaved(.number(3), true))
    #expect(server.changes.value == ["PATCH memories/\(RemoteId.number(3)) {\"isSaved\":true}"])
    refuses()
    #expect(await !memories.setSaved(.number(3), false))
  }

  @Test func noMemoriesOfTheServersIsAnAnswer() async {
    local.today.value = [synced(9)]
    let memories = make()
    await eventually("lane") { ids(memories) == [] }
    #expect(local.days.value.isEmpty)
  }

  @Test func whatWasSyncedStandsInWhereTheServerFails() async {
    refuses()
    local.today.value = [synced(9)]
    let memories = make()
    await eventually("lane") { ids(memories) == [9] }
    #expect(local.days.value.allSatisfy { $0 == CalendarDay(year: 2026, month: 5, day: 10) })
    says(3)
    memories.refresh()
    await eventually("the server's again") { ids(memories) == [3] }
  }

  @Test func aStartWithoutTheServerShowsWhatItSaidToday() async {
    says(3)
    let first = make()
    await eventually("lane") { ids(first) == [3] }
    await eventually("kept") { cache.kept.value["anna memory-lane"] != nil }
    refuses()
    link.set(ServerLink(address: "x", state: .unreachable))
    local.today.value = [synced(9)]
    let second = make()
    await eventually("kept") { ids(second) == [3] }
  }

  @Test func onAnotherDayOnlyWhatStillLastsOfTheKeptLaneIsShownBesideWhatWasSynced() async {
    let lasting = memory(3, asset(103), more: #","showAt":"2026-05-01T00:00:00.000Z","hideAt":"2026-06-01T00:00:00.000Z""#)
    let over = memory(4, asset(104), more: #","hideAt":"2026-05-10T00:00:00.000Z""#)
    server.answer.value = { _ in "[\(lasting),\(over),\(memory(9, asset(109)))]" }
    let first = make()
    await eventually("lane") { ids(first) == [3, 4, 9] }
    await eventually("kept") { cache.kept.value["anna memory-lane"] != nil }
    refuses()
    clock.change { $0.addTimeInterval(86_400) }
    local.today.value = [synced(9)]
    let second = make()
    await eventually("lane") { ids(second) == [9, 3] }
  }

  @Test func photosThatAreNoLongerToBeShownLeave() async {
    says(3, 4)
    let memories = make()
    await eventually("lane") { ids(memories) == [3, 4] }
    local.photos.value = KnownPhotos(gone: [.number(103)])
    local.photoNews.continuation.yield()
    await eventually("without it") { ids(memories) == [4] }
    #expect(server.sent.value.count == 1, "which memories there are has not changed")
  }

  @Test func aPhotoThatIsHereIsShownAsItIsHere() async {
    says(3)
    local.photos.value = KnownPhotos(shown: [.number(103): synced(3).cover])
    let memories = make()
    await eventually("lane") { memories.lane.value?.first?.cover.isHere == true }
  }

  @Test func switchedOffThereIsNoneAndNothingIsAsked() async {
    var off = UserPreferences()
    off.memories = false
    preferences.set(off)
    says(3)
    let memories = make()
    await eventually("none") { ids(memories) == [] }
    await aMoment()
    #expect(server.sent.value.isEmpty)
    #expect(await (try? memories.page(saved: false, after: nil)) == MemoryPage([]))
    #expect(server.sent.value.isEmpty)
    preferences.set(UserPreferences())
    await eventually("lane") { ids(memories) == [3] }
  }

  @Test func theNextDayIsAskedForAFewSecondsAfterMidnight() async {
    clock.value = Date(timeIntervalSince1970: 1_778_457_570)  // 23:59:30
    says(3)
    let memories = make()
    await eventually("lane") { ids(memories) == [3] }
    await eventually("sleeps") { naps.value != nil }
    #expect(rests.value == [.seconds(35)])
    says(4)
    clock.change { $0.addTimeInterval(35) }
    wake()
    await eventually("the next day's") { ids(memories) == [4] }
    #expect(server.sent.value == ["memories?for=2026-05-10", "memories?for=2026-05-11"])
    await eventually("sleeps again") { naps.value != nil }
    #expect(rests.value.last == .seconds(60), "and looks at the clock every minute")
  }

  @Test func itIsAskedAgainWhenTheServerAnswersAgain() async {
    refuses()
    link.set(ServerLink(address: "x", state: .unreachable))
    let memories = make()
    await eventually("none") { ids(memories) == [] }
    says(3)
    link.set(ServerLink(address: "x", state: .reachable))
    await eventually("lane") { ids(memories) == [3] }
  }

  @Test func aSyncThatChangedAMemoryAsksAgainAndOneThatDidNotDoesNot() async {
    says(3)
    let memories = make()
    await eventually("lane") { ids(memories) == [3] }
    says(4)
    func finish(_ at: Int64) { status.update { $0.completedAt = at } }
    await aMoment()
    finish(1)
    await aMoment()
    #expect(ids(memories) == [3])
    local.memories.continuation.yield()
    await aMoment()
    #expect(ids(memories) == [3], "not before the sync is done")
    finish(2)
    await eventually("lane") { ids(memories) == [4] }
  }

  @Test func nobodySeesTheOneBefore() async {
    says(3)
    let memories = make()
    await eventually("lane") { ids(memories) == [3] }
    let gate = Latch()
    server.gate.value = gate
    state.set(.active(Session(account: ben, generation: 2)))
    #expect(memories.lane.value == nil, "at once")
    #expect(cache.kept.value["ben memory-lane"] == nil)
    says(4)
    gate.open()
    await eventually("ben's") { ids(memories) != nil }
  }

  @Test func anAnswerToTheOneBeforeIsDropped() async {
    let gate = Latch()
    server.gate.value = gate
    says(3)
    let memories = make()
    await eventually("asked") { server.sent.value.count == 1 }
    refuses()
    state.set(.active(Session(account: ben, generation: 2)))
    await eventually("asked for ben") { server.sent.value.count == 2 }
    gate.open()
    await eventually("ben has none") { ids(memories) == [] }
    #expect(cache.kept.value.isEmpty)
  }

  @Test func aListThatCannotBeReadIsNotShownAsEmpty() async {
    refuses()
    local.failure.value = true
    let memories = make()
    await aMoment()
    #expect(memories.lane.value == nil)
    local.failure.value = false
    memories.refresh()
    await eventually("lane") { ids(memories) == [] }
  }

  @Test func theListComesFromTheServerAndItsStandInsAreAskedFor() async throws {
    server.answer.value = { request in request.path.last == "statistics" ? #"{"total":1}"# : "[\(memory(3, asset(103)))]" }
    local.today.value = [synced(9)]
    local.saved.value = [synced(8)]
    let memories = make()
    #expect(try await memories.page(saved: false, after: nil).memories.map(\.id) == [.number(3)])
    #expect(await memories.synced(saved: false).map(\.id) == [.number(9)])
    #expect(await memories.synced(saved: true).map(\.id) == [.number(8)])
    #expect(await memories.one(.number(9))?.id == .number(9))
    #expect(await memories.one(.number(3)) == nil, "a link is never about somebody else's")
  }

  @Test func onlyAPhotoOfAnothersIsLookedForInSpaces() async {
    let memories = make()
    #expect(await memories.space(of: synced(1, owner: 1).cover) == nil)
    #expect(await memories.space(of: synced(1, owner: 2).cover) == .number(601))
    local.failure.value = true
    #expect(await memories.space(of: synced(1, owner: 2).cover) == nil, "the jump happens either way")
  }

  @Test func whatTheServerWroteIsOneLineAsItReads() async {
    server.answer.value = { _ in
      let text = memory(3, asset(103)).replacingOccurrences(of: #"{"year":2020}"#, with: "{\"title\":\"A\\u202e\\nB\",\"context\":{\"city\":\"C\\u0007D\"}}")
      return "[\(text)]"
    }
    let memories = make()
    await eventually("lane") { memories.lane.value != nil }
    let text = String(decoding: memories.lane.value?.first?.data ?? Data(), as: UTF8.self)
    #expect(text == #"{"context":{"city":"C D"},"title":"A B"}"#)
  }
}
