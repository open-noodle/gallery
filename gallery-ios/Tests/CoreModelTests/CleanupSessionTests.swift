import Foundation
import Synchronization
import Testing
@testable import CoreModel

/// A server in memory: a date, a queue, bursts or duplicates, and everything it was asked.
final class FakeCleanup: CleanupServer {
  struct World: Sendable {
    var years: [Int: [CleanupAsset]] = [:]
    var queue: [CleanupAsset] = []
    var groups: [CleanupSeries] = []
    var inSpaces: Set<String> = []
    var external: Set<String> = []
    var skips: Set<String> = []
    var lookupFails = false
    var failCommit = -1
    var failPages: Set<Int> = []
    var failLoad: AppError?
    var refusesGroups: Set<String> = []
    /// Groups the server is done with: it lists them no more, and refuses a whole request that names one, as servers
    /// before `not_found` do.
    var finished: Set<String> = []
    /// The answer to the first request is lost, after the server finished `finished`.
    var losesFirstAnswer = false
    var failRelist = false
    var failStack = false
    /// This page is answered only when released.
    var holdPage = -1
  }

  struct Log: Sendable {
    var calls: [String] = []
    var commits: [CleanupCommit] = []
    var pages: [CleanupFilters] = []
    var resolves: [[CleanupResolve]] = []
    var stacks: [[String]] = []
    var restored: [[String]] = []
  }

  private let state = Mutex((World(), Log()))
  func change(_ body: (inout World) -> Void) { state.withLock { body(&$0.0) } }
  var log: Log { state.withLock { $0.1 } }
  private func call<T>(_ name: String, _ body: (World, inout Log) throws -> T) throws -> T {
    try state.withLock {
      $0.1.calls.append(name)
      return try body($0.0, &$0.1)
    }
  }

  func calendar() async throws -> CleanupCalendar { CleanupCalendar(days: [], daysReviewed: 0, streak: 0) }

  func years(_ monthDay: Int) async throws -> [CleanupYear] {
    try call("years \(monthDay)") { w, _ in
      if let error = w.failLoad { throw error }
      return w.years.map { CleanupYear(year: $0.key, count: $0.value.count) }.sorted { $0.year > $1.year }
    }
  }

  func photos(_ monthDay: Int, year: Int) async throws -> [CleanupAsset] {
    try call("photos \(year)") { w, _ in w.years[year] ?? [] }
  }

  private let held = Mutex<CheckedContinuation<Void, Never>?>(nil)
  func release() { held.withLock { $0.take() }?.resume() }

  func page(_ queue: CleanupQueue, after cursor: String?, limit: Int, _ filters: CleanupFilters) async throws -> CleanupPage {
    await Task.yield()
    let answer = Result { try page(cursor, limit, filters) }
    if state.withLock({ $0.0.holdPage == $0.1.pages.count }) {
      await withCheckedContinuation { waiting in held.withLock { $0 = waiting } }
    }
    return try answer.get()
  }

  private func page(_ cursor: String?, _ limit: Int, _ filters: CleanupFilters) throws -> CleanupPage {
    try call("page \(cursor ?? "-")") { w, log in
      log.pages.append(filters)
      if let error = w.failLoad { throw error }
      if w.failPages.contains(log.pages.count) { throw AppError.unreachable }
      let start = cursor.flatMap { Int($0) } ?? 0, isSeries = !w.groups.isEmpty
      let end = min(start + limit, isSeries ? w.groups.count : w.queue.count), count = isSeries ? w.groups.count : w.queue.count
      return CleanupPage(
        items: isSeries ? [] : Array(w.queue[min(start, end)..<end]),
        groups: isSeries ? Array(w.groups[min(start, end)..<end]) : [],
        next: end < count ? "\(end)" : nil
      )
    }
  }

  func commit(_ commit: CleanupCommit) async throws -> CleanupCommitted {
    try call("commit") { w, log in
      log.commits.append(commit)
      if log.commits.count - 1 == w.failCommit { throw AppError.unreachable }
      return CleanupCommitted(
        trashed: commit.trash.filter { !w.skips.contains($0) }, favorited: commit.favorite.count,
        kept: commit.keep.count + commit.favorite.count,
        skipped: commit.ids.filter(w.skips.contains).map { CleanupSkipped(id: $0, reason: "already_trashed") }
      )
    }
  }

  func lookUp(_ ids: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>) {
    try call("lookup") { w, _ in
      if w.lookupFails { throw AppError.offline }
      return (w.inSpaces.intersection(ids), w.external.intersection(ids))
    }
  }

  func duplicates() async throws -> [CleanupSeries] {
    try call("duplicates") { w, log in
      if let error = w.failLoad { throw error }
      if w.failRelist, !log.resolves.isEmpty { throw AppError.unreachable }
      return log.resolves.isEmpty ? w.groups : w.groups.filter { !w.finished.contains($0.id) }
    }
  }

  func resolve(_ groups: [CleanupResolve]) async throws -> Set<String> {
    try call("resolve") { w, log in
      log.resolves.append(groups)
      if w.losesFirstAnswer, log.resolves.count == 1 { throw AppError.unreachable }
      if groups.contains(where: { w.finished.contains($0.group) }) { throw AppError.validation("Not found") }
      return Set(groups.map(\.group)).subtracting(w.refusesGroups)
    }
  }

  func dismiss(_ group: String) async throws { try call("dismiss \(group)") { _, _ in } }
  func stack(_ ids: [String]) async throws {
    try call("stack") { w, log in
      log.stacks.append(ids)
      if w.failStack { throw AppError.unreachable }
    }
  }
  func restore(_ ids: [String]) async throws { try call("restore") { _, log in log.restored.append(ids) } }
}

actor MemoryStore: CleanupStore {
  private(set) var files: [String: Data] = [:]
  func load(_ key: String) -> Data? { files[key] }
  func save(_ key: String, _ data: Data?) { files[key] = data }
}

/// The first file takes its time.
actor SlowStore: CleanupStore {
  private(set) var files: [String: Data] = [:]
  private var saves = 0
  func load(_ key: String) -> Data? { files[key] }
  func save(_ key: String, _ data: Data?) async {
    saves += 1
    if saves == 1 { try? await Task.sleep(for: .milliseconds(40)) }
    files[key] = data
  }
}

private func photos(_ ids: [String], kept: Set<String> = []) -> [CleanupAsset] {
  ids.map { CleanupAsset(id: $0, kept: kept.contains($0)) }
}

private func until(_ done: @MainActor () -> Bool) async throws {
  for _ in 0..<2000 {
    if await done() { return }
    try await Task.sleep(for: .milliseconds(1))
  }
  Issue.record("never happened")
}

/// library_cleanup_session_test.dart and library_cleanup_queue_test.dart.
@MainActor struct CleanupSessionTests {
  let server = FakeCleanup()
  let store = MemoryStore()

  private func open(
    _ target: CleanupTarget = .rewind(monthDay: 815), user: String = "u1", trash: Bool = true, pageSize: Int = 20,
    _ filters: CleanupFilters? = nil
  ) async -> CleanupSession {
    let s = CleanupSession(target, user: user, server: server, store: store, filters: filters, pageSize: pageSize) { trash }
    await s.load()
    await s.settled()
    return s
  }

  private func twoYears(kept: Set<String> = []) {
    server.change { $0.years = [2022: photos(["p1", "p2"]), 2020: photos(["q1", "q2", "q3"], kept: kept)] }
  }

  private func day(_ n: Int) -> [String] {
    let ids = (1...n).map { "a\($0)" }
    server.change { $0.years = [2020: photos(ids)] }
    return ids
  }

  // MARK: Loading

  @Test func yearsNewestFirstWithoutWhatWasDecided() async {
    twoYears(kept: ["q2"])
    let s = await open()
    #expect(server.log.calls.first == "years 815" && Set(server.log.calls.dropFirst()) == ["photos 2022", "photos 2020"])
    #expect(
      s.state.assets.map(\.id) == ["p1", "p2", "q1", "q3"] && s.state.alreadyDone == 1 && s.state.decided == 1
        && s.state.total == 5)
    #expect(
      s.state.years.map { "\($0.year) \($0.count) \($0.assets.map(\.id))" } == [#"2022 2 ["p1", "p2"]"#, #"2020 3 ["q1", "q3"]"#])
  }

  @Test func aFailedLoadCanBeTriedAgain() async {
    twoYears()
    server.change { $0.failLoad = .unreachable }
    let s = await open()
    guard case .failed(.unreachable) = s.state.load else { return #expect(Bool(false)) }
    server.change { $0.failLoad = nil }
    await s.load()
    #expect(s.state.load.isReady && s.state.assets.count == 5)
  }

  // MARK: Marks

  @Test func markingIsLocal() async {
    twoYears()
    let s = await open()
    let before = server.log.calls.count
    s.mark("p1", .keep)
    s.mark("p2", .favorite)
    s.mark("q1", .trash)
    #expect(s.state.marks.ids == ["p1", "p2", "q1"] && s.state.undecided.map(\.id) == ["q2", "q3"] && s.state.decided == 3)
    s.undo()
    s.undo()
    s.undo()
    s.undo()
    #expect(s.state.marks.isEmpty && server.log.calls.count == before)
  }

  @Test func keepTheRestOfAYearIsOneStep() async {
    twoYears()
    let s = await open()
    s.mark("q2", .trash)
    s.keepTheRest(year: 2020)
    #expect(
      s.state.marks.ids(.keep) == ["q1", "q3"] && s.state.marks["q2"] == .trash && s.untouched() == ["p1", "p2"]
        && s.untouched(year: 2020) == [])
    s.undo()
    #expect(s.state.marks.ids == ["q2"])
    s.keepTheRest()
    #expect(s.state.marks.count == 5)
  }

  @Test func everyChangeIsTold() async {
    twoYears()
    let s = await open()
    var told = 0
    s.onChange = { _ in told += 1 }
    s.mark("p1", .keep)
    #expect(told == 1)
    s.undo()
    s.undo()
    #expect(told == 2)
  }

  // MARK: Applying

  @Test func aDayIsDoneWithTheLastRequestOnly() async {
    let ids = day(2100)
    let s = await open()
    var completed = 0
    s.onDayCompleted = { completed += 1 }
    s.mark(Array(ids.prefix(2050)), .keep)
    let stopped = await s.applyAndStop()
    #expect(
      server.log.commits.map(\.completeMonthDay) == [nil, nil, nil] && stopped.progress == CleanupProgress(done: 3, total: 3)
        && completed == 0)
    #expect(s.state.assets.map(\.id) == Array(ids.suffix(50)) && s.state.alreadyDone == 2050)
    let done = await s.finishDay(keepTheRest: true)
    #expect(
      server.log.commits.last?.completeMonthDay == 815 && server.log.commits.last?.keep == Array(ids.suffix(50))
        && done.dayCompleted && completed == 1)
  }

  @Test func finishingWithNothingMarkedStillFinishes() async {
    twoYears()
    let s = await open()
    let done = await s.finishDay()
    #expect(server.log.commits.count == 1 && server.log.commits[0].ids == [] && done.dayCompleted && s.state.assets.count == 5)
  }

  @Test func keepTheRestComesAfterTheKeeps() async {
    twoYears()
    let s = await open()
    s.mark("p1", .trash)
    s.mark("q2", .keep)
    _ = await s.finishDay(keepTheRest: true)
    #expect(server.log.commits[0].trash == ["p1"] && server.log.commits[0].keep == ["q2", "p2", "q1", "q3"])
    #expect(s.state.marks.isEmpty && s.state.alreadyDone == 4 && s.state.total == 4)
  }

  @Test func whatTheServerSkippedIsToldAndNotDone() async {
    twoYears()
    server.change { $0.skips = ["q1", "p1"] }
    let s = await open()
    s.mark("q1", .trash)
    s.mark("q2", .trash)
    s.mark("p1", .keep)
    s.mark("p2", .keep)
    let r = await s.applyAndStop()
    #expect(
      r.skipped.map(\.id) == ["q1", "p1"] && r.trashed == ["q2"] && s.state.assets.map(\.id) == ["q3"] && s.state.alreadyDone == 1
    )
    try? await s.restore(r)
    #expect(
      server.log.restored == [["q2"]] && s.state.assets.map(\.id) == ["q2", "q3"] && s.state.years.map(\.assets.count) == [0, 2])
  }

  @Test func aFailedRequestLeavesTheRestPending() async {
    let ids = day(1500)
    server.change { $0.failCommit = 1 }
    let s = await open()
    s.mark(ids, .trash)
    let r = await s.finishDay()
    #expect(
      r.status == .failed && r.progress == CleanupProgress(done: 1, total: 2) && !r.dayCompleted && r.trashed.count == 1000
        && r.canUndoTrash)
    if case .unreachable? = r.error {} else { #expect(Bool(false)) }
    #expect(s.state.marks.ids == Array(ids.suffix(500)) && s.state.assets.count == 500 && s.state.applying == nil)
    await s.settled()
    #expect(await store.load("rewind-u1-815").map { CleanupMarks(saved: $0).count } == 500)
    server.change { $0.failCommit = -1 }
    let again = await s.finishDay()
    #expect(again.dayCompleted && server.log.commits.last?.trash.count == 500 && server.log.commits.last?.completeMonthDay == 815)
  }

  @Test func oneApplyAtATime() async {
    twoYears()
    server.change { $0.inSpaces = ["p1"] }
    let s = await open()
    s.mark("p1", .trash)
    var inner: CleanupApplied?
    let outer = await s.applyAndStop { _ in
      inner = await s.applyAndStop { _ in true }
      return true
    }
    #expect(inner?.status == .cancelled && outer.status == .applied && server.log.commits.count == 1 && s.state.applying == nil)
  }

  // MARK: Confirming

  @Test func aPhotoInASpaceOrALibraryIsAskedAbout() async {
    twoYears()
    server.change { $0.inSpaces = ["q1"]; $0.external = ["q2", "q3"] }
    let s = await open()
    for id in ["q1", "q2", "q3"] { s.mark(id, .trash) }
    s.mark("p1", .keep)
    var asked: CleanupTrashCheck?
    let declined = await s.applyAndStop { check in
      asked = check
      return false
    }
    #expect(asked == CleanupTrashCheck(trashCount: 3, inSpaces: 1, external: 2, trashEnabled: true))
    #expect(declined.status == .cancelled && server.log.commits.isEmpty && s.state.marks.count == 4 && s.state.marks.canUndo)
    #expect(await s.applyAndStop().status == .cancelled)
    #expect(await s.applyAndStop { _ in true }.status == .applied)
  }

  @Test func withTheTrashOffItIsAlwaysAskedAndNothingComesBack() async throws {
    twoYears()
    let s = await open(trash: false)
    s.mark("q1", .trash)
    var asked: CleanupTrashCheck?
    let r = await s.applyAndStop { check in
      asked = check
      return true
    }
    #expect(asked?.trashEnabled == false && r.trashed == ["q1"] && !r.canUndoTrash)
    #expect(try await s.restore(r) == [] && server.log.restored.isEmpty)
  }

  @Test func withoutTheLookupNothingIsCommitted() async {
    twoYears()
    server.change { $0.lookupFails = true }
    let s = await open()
    s.mark("q1", .trash)
    let r = await s.applyAndStop { _ in true }
    if case .offline? = r.error {} else { #expect(Bool(false)) }
    #expect(r.status == .lookupFailed && server.log.commits.isEmpty && s.state.marks.ids == ["q1"])
  }

  @Test func nothingToAskIsNotAsked() async {
    twoYears()
    let s = await open()
    s.mark("q1", .trash)
    var asked = false
    _ = await s.applyAndStop { _ in
      asked = true
      return false
    }
    #expect(!asked && server.log.commits.count == 1)
    #expect(s.state.years.map(\.assets.count) == [2, 2])
    s.mark("q2", .keep)
    let lookups = server.log.calls.count { $0 == "lookup" }
    let kept = await s.applyAndStop()
    #expect(server.log.calls.count { $0 == "lookup" } == lookups && !kept.canUndoTrash)
  }

  // MARK: Saved marks

  @Test func marksComeBackWithANewSession() async {
    twoYears()
    let first = await open()
    first.mark("p1", .keep)
    first.mark("q1", .trash)
    first.mark("q2", .favorite)
    await first.settled()
    let second = await open()
    #expect(
      second.state.marks == first.state.marks && second.state.restoredMarks && second.state.decided == 3
        && !first.state.restoredMarks)
    second.undo()
    #expect(second.state.marks.ids == ["p1", "q1"])
    let other = await open(user: "u2")
    #expect(other.state.marks.isEmpty && !other.state.restoredMarks)
    let otherDay = await open(.rewind(monthDay: 816))
    #expect(otherDay.state.marks.isEmpty)
  }

  @Test func theLastOfTwoWritesWins() async {
    twoYears()
    let slow = SlowStore()
    let s = CleanupSession(.rewind(monthDay: 815), user: "u1", server: server, store: slow) { true }
    await s.load()
    s.mark("p1", .keep)
    s.mark("p2", .keep)
    await s.settled()
    try? await Task.sleep(for: .milliseconds(80))
    #expect(await slow.files["rewind-u1-815"].map { CleanupMarks(saved: $0).ids } == ["p1", "p2"])
  }

  @Test func marksOfPhotosThatAreGoneAreLeftOut() async {
    twoYears()
    let first = await open()
    first.mark("p1", .keep)
    first.mark("q1", .trash)
    await first.settled()
    server.change { $0.years[2020]?.removeAll { $0.id == "q1" } }
    #expect(await open().state.marks.ids == ["p1"])
    server.change { $0.years = [:] }
    let empty = await open()
    #expect(empty.state.marks.isEmpty && !empty.state.restoredMarks)
    await empty.settled()
    #expect(await store.load("rewind-u1-815") == nil)
  }

  @Test func appliedAndDiscardedMarksLeaveTheDevice() async {
    twoYears()
    let s = await open()
    s.mark("p1", .keep)
    await s.settled()
    #expect(await store.load("rewind-u1-815") != nil)
    _ = await s.applyAndStop()
    await s.settled()
    #expect(await store.load("rewind-u1-815") == nil)
    s.mark("p2", .keep)
    s.discard()
    await s.settled()
    #expect(await store.load("rewind-u1-815") == nil && s.state.marks.isEmpty && !s.state.marks.canUndo && !s.state.restoredMarks)
  }

  // MARK: Queues

  private func queue(_ n: Int) -> [String] {
    let ids = n == 0 ? [] : (1...n).map { "b\($0)" }
    server.change { $0.queue = photos(ids) }
    return ids
  }

  @Test func aQueueOpensWithItsFiltersAndPagesOnAtTen() async throws {
    let ids = queue(30)
    let s = await open(.queue(.blurry))
    #expect(server.log.pages == [CleanupFilters(.blurry)] && s.state.assets.count == 20 && s.state.hasMore)
    for id in ids.prefix(9) { s.mark(id, .keep) }
    await s.settled()
    #expect(s.state.assets.count == 20)
    s.mark(ids[9], .keep)
    await s.settled()
    #expect(s.state.assets.map(\.id) == ids && !s.state.hasMore && server.log.calls == ["page -", "page 20"])
    s.mark(ids[10], .keep)
    await s.loadMore()
    #expect(server.log.pages.count == 2)
  }

  @Test func shortPagesChainUntilThereAreEnough() async {
    _ = queue(30)
    let s = await open(.queue(.screenshots), pageSize: 4)
    #expect(s.state.assets.count == 12 && server.log.pages.allSatisfy { $0 == CleanupFilters(.screenshots) })
  }

  @Test func theSamePhotoTwiceIsOneCard() async {
    server.change { $0.queue = photos(["a", "b", "a", "c"]) }
    #expect(await open(.queue(.screenshots), pageSize: 2).state.assets.map(\.id) == ["a", "b", "c"])
  }

  @Test func aLaterPageThatFailsLeavesTheCards() async {
    let ids = queue(30)
    server.change { $0.failPages = [2] }
    let s = await open(.queue(.blurry))
    s.mark(Array(ids.prefix(12)), .keep)
    await s.settled()
    if case .unreachable? = s.state.pagingError {} else { #expect(Bool(false)) }
    #expect(s.state.assets.count == 20 && s.state.load.isReady && !s.state.loadingMore)
    // Marks do not hammer a server that fails; asking by hand does it.
    s.mark(ids[13], .keep)
    await s.settled()
    #expect(server.log.pages.count == 2)
    await s.loadMore()
    #expect(s.state.assets.count == 30 && s.state.pagingError == nil)
  }

  @Test func theFirstPageIsAskedForOnce() async throws {
    _ = queue(3)
    server.change { $0.holdPage = 1 }
    let s = CleanupSession(.queue(.blurry), user: "u1", server: server, store: store, pageSize: 20) { true }
    let loading = Task { await s.load() }
    try await until { server.log.pages.count == 1 }
    let more = Task { await s.loadMore() }
    try await Task.sleep(for: .milliseconds(20))
    server.release()
    await loading.value
    await more.value
    await s.settled()
    #expect(server.log.pages.count == 1 && s.state.assets.count == 3)
  }

  @Test func aFirstPageThatFailsIsTheFailure() async {
    _ = queue(3)
    server.change { $0.failPages = [1] }
    let s = await open(.queue(.blurry))
    guard case .failed(.unreachable) = s.state.load else { return #expect(Bool(false)) }
    #expect(s.state.pagingError == nil)
    await s.load()
    #expect(s.state.assets.count == 3)
  }

  @Test func otherFiltersPageFromTheStartAndKeepTheMarks() async {
    _ = queue(30)
    let s = await open(.queue(.blurry))
    s.mark("b1", .trash)
    var strict = CleanupFilters(.blurry)
    strict.strictness = .strict
    strict.reason = .dark
    strict.hidesFaces = false
    await s.setFilters(strict)
    #expect(
      server.log.pages.last == strict && server.log.calls.last == "page -" && s.state.marks.ids == ["b1"]
        && s.state.assets.count == 20)
    let remembered = await open(.queue(.blurry), user: "u2", strict)
    #expect(remembered.state.filters == strict && server.log.pages.last == strict)
    #expect(await open(.rewind(monthDay: 1)).state.filters == nil)
  }

  @Test func aPageOfAnOlderRoundIsDropped() async throws {
    let ids = queue(40)
    server.change { $0.holdPage = 2 }
    let s = await open(.queue(.blurry))
    s.mark(Array(ids.prefix(15)), .keep)
    try await until { server.log.pages.count == 2 }
    // The second page is on its way when the filters change.
    server.change { $0.queue = photos(["n1", "n2"]); $0.holdPage = -1 }
    var strict = CleanupFilters(.blurry)
    strict.strictness = .strict
    await s.setFilters(strict)
    #expect(s.state.assets.map(\.id) == ["n1", "n2"])
    server.release()
    try await Task.sleep(for: .milliseconds(20))
    #expect(s.state.assets.map(\.id) == ["n1", "n2"] && !s.state.hasMore && !s.state.loadingMore && s.state.load.isReady)
  }

  @Test func appliedPhotosLeaveTheQueue() async throws {
    let ids = queue(5)
    let s = await open(.queue(.blurry))
    s.mark("b1", .trash)
    s.mark("b2", .favorite)
    s.mark("b3", .keep)
    let r = await s.applyAndStop()
    let commit = server.log.commits[0]
    #expect(
      commit.queue == .blurry && commit.trash == ["b1"] && commit.favorite == ["b2"] && commit.keep == ["b3"]
        && commit.completeMonthDay == nil)
    #expect(
      s.state.assets.map(\.id) == Array(ids.suffix(2)) && s.state.alreadyDone == 0 && s.state.years == [] && r.favorited == 1
        && r.kept == 2)
    #expect(try await s.restore(r) == ["b1"])
    #expect(s.state.assets.map(\.id) == ["b1", "b4", "b5"])
  }

  @Test func restoredPhotosStayBeforePagesThatCameSince() async throws {
    let ids = queue(40)
    let s = await open(.queue(.blurry))
    s.mark(Array(ids[2..<7]), .trash)
    let r = await s.applyAndStop()
    await s.loadMore()
    #expect(s.state.assets.count == 35)
    try await s.restore(r)
    #expect(s.state.assets.map(\.id) == ids)
  }

  @Test func savedMarksAreLookedForOnLaterPages() async {
    let ids = queue(90)
    let first = await open(.queue(.blurry))
    first.mark("b3", .trash)
    first.mark("b55", .keep)
    await first.settled()
    #expect(!first.state.restoredMarks)
    let calls = server.log.calls.count
    let second = await open(.queue(.blurry))
    #expect(
      second.state.marks.ids == ["b3", "b55"] && second.state.restoredMarks
        && second.state.assets.map(\.id) == Array(ids.prefix(60)))
    #expect(Array(server.log.calls.dropFirst(calls)) == ["page -", "page 20", "page 40"])
    server.change { $0.queue.removeAll { $0.id == "b55" } }
    #expect(await open(.queue(.blurry)).state.marks.ids == ["b3"])
  }
}

/// library_cleanup_series.provider.dart, and the rules cleanup_series_queue_test.dart shows on screen.
@MainActor struct CleanupSeriesTests {
  let server = FakeCleanup()
  let store = MemoryStore()

  private func series(_ id: String, _ n: Int = 3, suggested: [Int] = [2], source: CleanupSeries.Source = .burstId)
    -> CleanupSeries
  {
    CleanupSeries(
      id: id, assets: photos((1...n).map { "\(id)\($0)" }), suggested: Set(suggested.map { "\(id)\($0)" }), source: source)
  }

  private func open(_ all: [CleanupSeries], pageSize: Int = 20) async -> CleanupSeriesSession {
    await open(.bursts, all, pageSize: pageSize)
  }

  private func open(_ queue: CleanupQueue, _ all: [CleanupSeries], trash: Bool = true, pageSize: Int = 20) async
    -> CleanupSeriesSession
  {
    server.change { $0.groups = all }
    let s = CleanupSeriesSession(queue, user: "u1", server: server, store: store, pageSize: pageSize) { trash }
    await s.load()
    await s.settled()
    return s
  }

  @Test func aFrameFollowsTheSuggestionUntilFlipped() async {
    let a = series("a")
    let s = await open([a])
    #expect(
      s.state.outcome(a) == CleanupOutcome(kind: .keepTrash, keep: 1, trash: 2) && s.state.isKept(a, "a2")
        && !s.state.isKept(a, "a1"))
    s.flip("a", "a1")
    #expect(s.state.outcome(a).keep == 2)
    s.flip("a", "a1")
    s.flip("a", "a2")
    #expect(s.state.outcome(a).kind == .trashAll && s.state.decision(for: a) == .asSet)
    s.pick("a", .all)
    #expect(s.state.outcome(a).kind == .keepAll)
    s.pick("a", .suggested)
    #expect(
      s.state.outcome(a) == CleanupOutcome(kind: .keepTrash, keep: 1, trash: 2) && s.state.undecided == [a]
        && !s.state.marks.canUndo)
    s.flip("gone", "x")
    s.set("gone", keep: true)
    #expect(s.state.pendingCount == 0)
  }

  @Test func insteadShowsEveryFrameKept() async {
    let a = series("a")
    let s = await open([a])
    s.pick("a", .instead)
    #expect(s.state.outcome(a).kind == .stack && s.state.showsKept(a, "a1") && !s.state.isKept(a, "a1"))
    // A flip turns it off and flips from what was shown.
    s.flip("a", "a3")
    #expect(!s.state.isInstead(a) && s.state.isKept(a, "a1") && s.state.isKept(a, "a2") && !s.state.isKept(a, "a3"))
    s.pick("a", .instead)
    s.set("a1", keep: false)
    #expect(!s.state.isInstead(a) && !s.state.isKept(a, "a1") && s.state.isKept(a, "a3"))
    s.pick("a", .instead)
    s.pick("a", .instead)
    #expect(!s.state.isInstead(a))
    s.pick("a", .instead)
    s.pick("a", .suggested)
    #expect(!s.state.isInstead(a) && s.state.outcome(a).keep == 1)
  }

  @Test func duplicatesKeepAtLeastOneCopy() async {
    let a = series("a", source: .duplicates)
    let s = await open(.duplicates, [a])
    s.flip("a", "a2")
    #expect(s.state.outcome(a).kind == .refused && s.state.decision(for: a) == nil && !s.decide("a") && s.state.undecided == [a])
    s.pick("a", .instead)
    #expect(s.state.outcome(a).kind == .dismiss && s.decide("a") && s.state.marks.decision("a") == .dismiss)
    #expect(!s.stack("a"))
    // Decided, then made refusable: it is taken back.
    s.pick("a", .suggested)
    #expect(s.state.marks.decision("a") == .asSet)
    s.flip("a", "a2")
    #expect(s.state.marks.decision("a") == nil && s.state.pendingCount == 0)
  }

  @Test func whatIsDecidedFollowsItsSelection() async {
    let a = series("a")
    let s = await open([a])
    s.decide("a")
    s.pick("a", .instead)
    #expect(s.state.marks.decision("a") == .stack && s.state.willKeep(a, "a1"))
    s.set("a1", keep: true)
    #expect(s.state.marks.decision("a") == .asSet && s.state.willKeep(a, "a1"))
    s.skip("a")
    s.flip("a", "a1")
    #expect(s.state.marks.decision("a") == .skip)
  }

  @Test func skipsAndDecisionsGoBackOneSeriesAtATime() async {
    let s = await open([series("a"), series("b"), series("c")])
    s.decide("a")
    s.skip("b")
    s.skip("gone")
    #expect(s.state.undecided.map(\.id) == ["c"] && s.state.decided == 2 && s.state.pendingCount == 1)
    s.undo()
    #expect(s.state.undecided.map(\.id) == ["b", "c"])
    s.flip("a", "a1")
    s.undo()
    #expect(s.state.undecided.count == 3 && s.state.isKept(s.state.series[0], "a1") && !s.state.marks.canUndo)
    s.undo()
    s.discard()
    #expect(s.state.marks.isEmpty)
  }

  @Test func aStackSwipeGivesTheSelectionBack() async {
    let a = series("a")
    let s = await open([a])
    s.flip("a", "a1")
    #expect(s.stack("a") && s.state.isInstead(a) && s.state.marks.decision("a") == .stack)
    s.undo()
    #expect(!s.state.isInstead(a) && s.state.isKept(a, "a1") && s.state.marks.decision("a") == nil)
    s.pick("a", .instead)
    s.stack("a")
    s.undo()
    #expect(s.state.isInstead(a))
    #expect(!s.stack("gone"))
  }

  @Test func theSuggestionForAllIsOneStepAndLeavesWhatIsDecided() async {
    let all = [series("a"), series("b"), series("c")]
    let s = await open(all)
    s.pick("a", .all)
    s.decide("a")
    s.flip("b", "b1")
    s.pick("c", .instead)
    s.skip("c")
    s.keepSuggestedForAll()
    #expect(
      s.state.outcome(all[0]).kind == .keepAll && !s.state.isKept(all[1], "b1") && !s.state.isInstead(all[2])
        && s.state.pendingCount == 3)
    s.undo()
    #expect(
      s.state.isKept(all[1], "b1") && s.state.isInstead(all[2]) && s.state.marks.decision("c") == .skip
        && s.state.marks.decision("b") == nil)
    s.keepSuggestedForAll()
    s.keepSuggestedForAll()
    let steps = s.state.marks.history.count
    s.undo()
    #expect(s.state.marks.history.count == steps - 1 && s.state.marks.decision("b") == nil)
  }

  // MARK: Applying

  @Test func burstsCommitOnceAndStackTheirOwn() async throws {
    let all = [series("a"), series("b", 2, suggested: [2]), series("c"), series("d")]
    let s = await open(all)
    s.decide("a")
    s.stack("b")
    s.flip("c", "c1")
    s.decide("c")
    s.skip("d")
    let r = await s.apply()
    let commit = server.log.commits
    #expect(
      commit.count == 1 && commit[0].queue == .bursts && commit[0].keep == ["a2", "c1", "c2"]
        && commit[0].trash == ["a1", "a3", "c3"] && commit[0].favorite == [])
    #expect(
      server.log.stacks == [["b2", "b1"]] && r.status == .applied && r.progress == CleanupProgress(done: 2, total: 2)
        && r.kept == 5)
    #expect(
      s.state.series.map(\.id) == ["d"] && s.state.marks.decision("d") == .skip && !s.state.marks.canUndo && r.ids.count == 8)
    #expect(try await s.restore(r) == ["a1", "a3", "c3"])
    // a has two again, with its first in the suggestion's place; c has one, which is no series.
    #expect(
      s.state.series.map(\.id) == ["a", "d"] && s.state.series[0].assets.map(\.id) == ["a1", "a3"]
        && s.state.series[0].suggested == ["a1"])
  }

  @Test func aSeriesThatComesBackWholeKeepsItsSuggestion() async throws {
    let a = series("a")
    let s = await open([a])
    for id in ["a1", "a2", "a3"] { s.set(id, keep: false) }
    s.decide("a")
    let r = await s.apply()
    try await s.restore(r)
    #expect(s.state.series == [a] && a.only(["a1"]) == nil && a.bytes == 0)
    // Its marks were applied, so it follows the suggestion again.
    #expect(s.state.isKept(a, "a2") && !s.state.isKept(a, "a1") && s.state.marks.photos.isEmpty)
  }

  @Test func aSeriesSpreadOverTwoRequestsIsDoneWithTheSecond() async {
    server.change { $0.failCommit = 1 }
    // 1002 to trash.
    let big = await open((0..<501).map { series("t\($0)-", 3) }, pageSize: 600)
    big.keepSuggestedForAll()
    let r = await big.apply()
    #expect(r.status == .failed && r.progress == CleanupProgress(done: 1, total: 2))
    #expect(big.state.series.map(\.id) == ["t500-"] && big.state.pendingCount == 1)
    server.change { $0.failCommit = -1 }
    #expect(await big.apply().status == .applied)
    #expect(big.state.series.isEmpty)
  }

  @Test func duplicatesResolveInBatchesAndDismiss() async {
    let all = (0..<52).map { series("g\($0)-", 2, suggested: [1], source: .duplicates) }
    let s = await open(.duplicates, all)
    for a in all.dropLast() { s.decide(a.id) }
    s.pick("g51-", .instead)
    s.decide("g51-")
    let r = await s.apply()
    #expect(
      server.log.resolves.map(\.count) == [10, 10, 10, 10, 10, 1]
        && server.log.resolves[0][0] == CleanupResolve(group: "g0-", keep: ["g0-1"], trash: ["g0-2"]))
    #expect(
      server.log.calls.contains("dismiss g51-") && server.log.commits.isEmpty && r.progress == CleanupProgress(done: 7, total: 7))
    #expect(r.trashed.count == 51 && r.kept == 53 && s.state.series.isEmpty)
  }

  @Test func aGroupTheServerDidNotResolveStays() async {
    let all = ["a", "b", "c"].map { series($0, source: .duplicates) }
    server.change { $0.refusesGroups = ["b"] }
    let s = await open(.duplicates, all)
    s.decide("a")
    s.decide("b")
    s.pick("c", .instead)
    s.decide("c")
    let r = await s.apply()
    #expect(
      r.status == .failed && r.trashed == ["a1", "a3"] && s.state.series.map(\.id) == ["b", "c"] && s.state.pendingCount == 2)
    #expect(!server.log.calls.contains { $0.hasPrefix("dismiss") } && r.progress == CleanupProgress(done: 1, total: 2))
  }

  @Test func duplicatesWhoseAnswerWasLostLeaveAsFarAsTheServerGot() async {
    let all = (0..<15).map { series("g\($0)-", 2, suggested: [1], source: .duplicates) }
    let s = await open(.duplicates, all)
    s.keepSuggestedForAll()
    server.change {
      $0.losesFirstAnswer = true
      $0.finished = ["g0-", "g1-", "g2-", "g3-"]
    }
    let lost = await s.apply()
    // Only what the server said it trashed can be undone.
    #expect(lost.status == .failed && lost.trashed.isEmpty)
    guard case .unreachable = lost.error else { return #expect(Bool(false), "not \(String(describing: lost.error))") }
    #expect(s.state.series.map(\.id) == all.dropFirst(4).map(\.id) && s.state.pendingCount == 11)
    let again = await s.apply()
    #expect(again.status == .applied && again.trashed.count == 11 && s.state.series.isEmpty)
  }

  @Test func duplicatesResolvedElsewhereDoNotHoldUpTheRest() async {
    let all = (0..<12).map { series("g\($0)-", 2, suggested: [1], source: .duplicates) }
    let s = await open(.duplicates, all)
    s.keepSuggestedForAll()
    server.change { $0.finished = ["g0-", "g1-", "g2-"] }
    let r = await s.apply()
    #expect(r.status == .applied && r.trashed.count == 9 && s.state.series.isEmpty)
    #expect(server.log.resolves.map(\.count) == [10, 7, 2])
  }

  @Test func aRefusedRequestIsNotSentAgainWhenTheListCannotBeRead() async {
    let all = (0..<3).map { series("g\($0)-", 2, suggested: [1], source: .duplicates) }
    let s = await open(.duplicates, all)
    s.keepSuggestedForAll()
    server.change {
      $0.finished = ["g0-"]
      $0.failRelist = true
    }
    let r = await s.apply()
    #expect(r.status == .failed && server.log.resolves.count == 1 && s.state.pendingCount == 3)
  }

  @Test func duplicatesComeBackOnlyFromTheServer() async throws {
    let s = await open(.duplicates, [series("a", source: .duplicates)])
    s.decide("a")
    let r = await s.apply()
    #expect(try await s.restore(r) == ["a1", "a3"])
    #expect(s.state.series.isEmpty)
  }

  @Test func theSameSeriesTwiceIsOneCard() async {
    let s = await open([series("a"), series("b"), series("a"), series("c")], pageSize: 2)
    await s.loadMore()
    #expect(s.state.series.map(\.id) == ["a", "b", "c"])
  }

  @Test func aFailedStackLeavesWhatWasCommitted() async {
    server.change { $0.failStack = true }
    let s = await open([series("a"), series("b")])
    s.decide("a")
    s.stack("b")
    let r = await s.apply()
    #expect(r.status == .failed && s.state.series.map(\.id) == ["b"] && s.state.marks.decision("b") == .stack)
  }

  @Test func confirmingIsTheSame() async throws {
    server.change { $0.inSpaces = ["a1"] }
    let s = await open([series("a")])
    s.decide("a")
    #expect(await s.apply().status == .cancelled && server.log.commits.isEmpty && s.state.pendingCount == 1)
    server.change { $0.lookupFails = true }
    #expect(await s.apply { _ in true }.status == .lookupFailed)
    server.change { $0.lookupFails = false }
    var inner: CleanupApplied?
    let r = await s.apply { check in
      inner = await s.apply { _ in true }
      return check.trashCount == 2 && check.inSpaces == 1
    }
    #expect(r.status == .applied && inner?.status == .cancelled && s.state.applying == nil)
    let off = await open(.bursts, [series("z")], trash: false)
    off.decide("z")
    let gone = await off.apply { _ in true }
    #expect(!gone.canUndoTrash)
    #expect(try await off.restore(gone) == [])
    let stackOnly = await open(.bursts, [series("y")], trash: false)
    stackOnly.stack("y")
    #expect(await stackOnly.apply().status == .applied)
  }

  // MARK: Saved, paged, refused

  @Test func marksComeBackWithoutSkips() async {
    let all = ["a", "b", "c"].map { series($0) }
    let first = await open(all)
    first.flip("a", "a1")
    first.decide("a")
    first.skip("b")
    first.decide("b")
    first.skip("c")
    await first.settled()
    let second = await open(all)
    #expect(
      second.state.restoredMarks && second.state.pendingCount == 2 && second.state.undecided.map(\.id) == ["c"]
        && second.state.isKept(all[0], "a1"))
    #expect(!first.state.restoredMarks)
    // c's step is gone. b's two steps both lead back to undecided, as in the Flutter app.
    second.undo()
    #expect(second.state.undecided.map(\.id) == ["b", "c"] && second.state.marks.history.count == 2)
    second.undo()
    second.undo()
    #expect(second.state.undecided.count == 3 && !second.state.marks.canUndo)
    let third = await open(.bursts, [])
    #expect(third.state.marks.isEmpty && !third.state.restoredMarks && !third.state.marks.canUndo)
  }

  @Test func whatIsOnlySkippedLeavesNothing() async {
    let s = await open([series("a"), series("b")])
    s.skip("a")
    await s.settled()
    #expect(await store.files.isEmpty)
    s.pick("b", .instead)
    await s.settled()
    #expect(await store.files.count == 1)
    let gone = await open([series("a")])
    #expect(gone.state.marks.instead.isEmpty && !gone.state.restoredMarks)
    await gone.settled()
    #expect(await store.files.isEmpty)
  }

  @Test func theLastOfTwoWritesWins() async {
    server.change { $0.groups = [series("a"), series("b")] }
    let slow = SlowStore()
    let s = CleanupSeriesSession(.bursts, user: "u1", server: server, store: slow) { true }
    await s.load()
    s.decide("a")
    s.decide("b")
    await s.settled()
    try? await Task.sleep(for: .milliseconds(80))
    #expect(await slow.files["bursts-u1"].map { CleanupSeriesMarks(saved: $0).decidedIds } == ["a", "b"])
  }

  @Test func insteadAndStepsAreSavedToo() async throws {
    let a = series("a"), b = series("b")
    let first = await open([a, b])
    first.pick("b", .instead)
    first.stack("a")
    first.keepSuggestedForAll()
    await first.settled()
    let second = await open([a, b])
    #expect(second.state.marks == first.state.marks && second.state.marks.history.count == 2)
    second.undo()
    #expect(second.state.isInstead(b) && second.state.marks.decision("b") == nil)
    second.undo()
    #expect(!second.state.isInstead(a))
  }

  @Test func damageCostsOnlyWhatIsDamaged() {
    let text = """
    {"photos": [["p", true], ["q", 1], ["r"], 4], "instead": ["s", 5], "decisions": [["a", "asSet"], ["b", "skip"], ["c", "odd"], "x"],
     "history": [7, {"decisions": []}, {"decisions": [["a", null], ["b", "stack"]], "photos": [["p", null], ["q", false]], "instead": [["s", true], ["t", 3]]}]}
    """
    let m = CleanupSeriesMarks(saved: Data(text.utf8))
    #expect(m.photos == ["p": true] && m.instead == ["s"] && m.decidedIds == ["a"] && m.history.count == 1)
    let step = m.history[0]
    #expect(step.decisions.map(\.0) == ["a", "b"] && step.decisions[1].1 == .stack && step.instead.map(\.0) == ["s"])
    #expect(step.photos.map(\.0) == ["p", "q"] && step.photos.map(\.1) == [nil, false])
    for bad in ["", "[]", "{}"] { #expect(CleanupSeriesMarks(saved: Data(bad.utf8)).isEmpty) }
  }

  @Test func burstsPageOnAndSavedOnesAreLookedFor() async {
    let all = (0..<30).map { series("s\($0)-") }
    let first = await open(all, pageSize: 12)
    #expect(first.state.series.count == 12 && first.state.hasMore)
    first.skip("s0-")
    first.decide("s1-")
    await first.settled()
    #expect(first.state.series.count == 24)
    await first.loadMore()
    first.decide("s29-")
    await first.settled()
    let calls = server.log.calls.count
    let second = await open(all, pageSize: 12)
    #expect(second.state.pendingCount == 2 && Array(server.log.calls.dropFirst(calls)) == ["page -", "page 12", "page 24"])
    server.change { $0.groups.removeLast() }
    let third = CleanupSeriesSession(.bursts, user: "u1", server: server, store: store, pageSize: 12) { true }
    await third.load()
    #expect(third.state.pendingCount == 1)
  }

  @Test func refusedDuplicatesAreNotAskedForAgain() async {
    server.change { $0.failLoad = .forbidden }
    let s = await open(.duplicates, [])
    #expect(s.state.isForbidden)
    let bursts = await open(.bursts, [])
    #expect(!bursts.state.isForbidden)
    server.change { $0.failLoad = .offline }
    let offline = await open(.duplicates, [])
    #expect(!offline.state.isForbidden && !offline.state.load.isReady)
    server.change { $0.failLoad = nil }
    await offline.load()
    #expect(offline.state.load.isReady)
  }
}
