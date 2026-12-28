import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureMemories

private final class Source: Memories {
  let isOn = LiveValue(true)
  let lane = LiveValue<[Memory]?>(nil)
  let refreshed = Mutex(0)
  let pages = Mutex<[String]>([])
  let answer = Mutex<@Sendable (Bool, MemoryCursor?) throws -> MemoryPage>({ _, _ in MemoryPage([]) })
  let here = Mutex<[Memory]>([])
  let space = Mutex<RemoteId?>(nil)
  let gate = Mutex<CheckedContinuation<Void, Never>?>(nil)
  let holds = Mutex(false)
  let changed = Mutex<[String]>([])
  let takesChanges = Mutex(true)

  func refresh() { refreshed.withLock { $0 += 1 } }

  func page(saved: Bool, after cursor: MemoryCursor?) async throws -> MemoryPage {
    pages.withLock { $0.append("\(saved) \(cursor?.page ?? 1)") }
    let answer = answer.withLock { $0 }
    if holds.withLock({ $0 }) { await withCheckedContinuation { waiting in gate.withLock { $0 = waiting } } }
    return try answer(saved, cursor)
  }

  func synced(saved: Bool) async -> [Memory] { here.withLock { $0.filter { !saved || $0.isSaved } } }
  func one(_ id: RemoteId) async -> Memory? { here.withLock { $0.first { $0.id == id } } }
  func space(of _: MemoryPhoto) async -> RemoteId? { space.withLock { $0 } }
  func markSeen(_ id: RemoteId) async { changed.withLock { $0.append("\(id.low) seen") } }
  func setSaved(_ id: RemoteId, _ on: Bool) async -> Bool {
    changed.withLock { $0.append("\(id.low) saved \(on)") }
    return takesChanges.withLock { $0 }
  }
}

private struct NoRecaps: Recaps {
  func recap(_: Int) async throws -> Recap { throw AppError.unreachable }
}

@MainActor private final class Places: MemoryPlaces {
  func rect(_: RemoteId) -> CGRect? { nil }
  func hide(_: RemoteId?) {}
}

@MainActor private func until(_ done: () -> Bool) async { for _ in 0..<3_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct MemoriesModelTests {
  private let source = Source()

  private func make(recaps: Bool = false) -> (MemoriesModel, said: () -> [String]) {
    final class Said { var all: [String] = [] }
    let said = Said()
    var ports = MemoryPorts(source, MemoryPictures { _, _, _ in throw ImageError.missing }, strings: StringCatalog.shared.strings(.english))
    ports.say = { said.all.append($0) }
    if recaps { ports.recaps = RecapPorts(NoRecaps()) { _, _ in throw ImageError.missing } }
    return (MemoriesModel(ports), { said.all })
  }

  /// `main_timeline_memory_lane_test.dart`, `photos_memory_lane_test.dart`: the lane is there when there is something in it.
  @Test func theLaneIsToldToComeAndToGoAndNotInBetween() async {
    let (model, _) = make()
    var told: [Bool] = []
    model.onLane = { told.append($0) }
    let run = Task { await model.run() }
    defer { run.cancel() }
    source.lane.set([])
    await until { model.lane.isEmpty }
    #expect(told.isEmpty, "an empty lane takes no place")
    source.lane.set([memory(1)])
    await until { model.lane.count == 1 }
    source.lane.set([memory(1), memory(2)])
    await until { model.lane.count == 2 }
    #expect(told == [false])
    source.lane.set(nil)
    await until { model.lane.isEmpty }
    #expect(told == [false, true], "another account's is gone")
  }

  @Test func oneMemoryIsOpenAtATime() {
    let (model, _) = make(), places = Places()
    model.open([memory(1), memory(2)], at: 1, from: places)
    let first = model.open
    #expect(first?.play.memory == 1 && first?.places === places)
    model.open([memory(3)], at: 0)
    #expect(model.open === first)
    model.closed()
    model.open([memory(1)], at: 5)
    #expect(model.open == nil)
  }

  @Test func aLinkOpensWhatIsHereAndSaysSoWhenItIsNot() async {
    let (model, said) = make()
    source.here.withLock { $0 = [memory(4)] }
    await model.follow(memory(9).id)
    #expect(model.open == nil && said() == ["This memory is not on your device"])
    await model.follow(memory(4).id)
    #expect(model.open?.play.memories.map(\.id) == [memory(4).id])
    model.closed()
    await model.follow(nil)
    #expect(model.open == nil && said().last == "No memories yet.")
    source.lane.set([memory(1), memory(2)])
    let run = Task { await model.run() }
    defer { run.cancel() }
    await until { model.lane.count == 2 }
    await model.follow(nil)
    #expect(model.open?.play.memories.count == 2)
  }

  @Test func aYearRecapOpensItsPagesAndIsNotPlayed() async {
    let (model, _) = make(recaps: true), all = [yearRecap(1), memory(2), memory(3)]
    model.open(all, at: 0)
    #expect(model.recap?.id == all[0].id && model.open == nil)
    model.open(all, at: 1)
    #expect(model.open == nil, "one thing is open at a time")
    model.closeRecap()
    model.open(all, at: 2, photo: 1)
    #expect(model.open?.play.memories.map(\.id.low) == [2, 3] && model.open?.play.memory == 1 && model.open?.play.photo == 1)
  }

  @Test func withoutPagesAYearRecapPlaysItsPhotos() {
    let (model, _) = make()
    model.open([yearRecap(1), memory(2)], at: 0)
    #expect(model.recap == nil && model.open?.play.memories.count == 2)
  }

  @Test func aLinkToTodaysMemoriesPassesOverTheRecapAndOneToItOpensIt() async {
    let (model, _) = make(recaps: true)
    source.here.withLock { $0 = [yearRecap(1)] }
    await model.follow(yearRecap(1).id)
    #expect(model.recap != nil)
    model.closeRecap()
    source.lane.set([yearRecap(1), memory(2)])
    let run = Task { await model.run() }
    defer { run.cancel() }
    await until { model.lane.count == 2 }
    await model.follow(nil)
    #expect(model.recap == nil && model.open?.play.current?.id == memory(2).id)
  }

  @Test func aRecapIsSaidToBeSeenOnceAndIsSaved() async {
    let (model, said) = make(recaps: true)
    model.open([yearRecap(1)], at: 0)
    await model.sawRecap()
    #expect(await model.saveRecap(true))
    model.closeRecap()
    model.open([yearRecap(2, seen: true)], at: 0)
    await model.sawRecap()
    #expect(source.changed.withLock { $0 } == ["1 seen", "1 saved true"] && said().isEmpty)
    source.takesChanges.withLock { $0 = false }
    #expect(await !model.saveRecap(true))
    #expect(said().count == 1)
  }

  /// The same cases as the web's and the server's.
  @Test func aNewRecapIsFirstForAWeekOrUntilItIsOpened() {
    func order(_ recap: Memory, _ month: Int, _ day: Int, year: Int = 2026) -> [UInt64] {
      [memory(5), recap, memory(6)].newRecapFirst(on: CalendarDay(year: year, month: month, day: day)).map(\.id.low)
    }
    #expect(order(yearRecap(1), 1, 1) == [1, 5, 6] && order(yearRecap(1), 1, 7) == [1, 5, 6])
    #expect(order(yearRecap(1), 1, 8) == [5, 1, 6] && order(yearRecap(1), 12, 31, year: 2025) == [5, 1, 6])
    #expect(order(yearRecap(1, seen: true), 1, 1) == [5, 1, 6])
    #expect(order(memory(1), 1, 1) == [5, 1, 6])
  }

  /// #1047: `view_in_timeline_destination.dart`.
  @Test func aPhotoStandsInTheSpaceItIsReachedThroughOrOnTheTimelineOrNowhere() async {
    let (model, _) = make()
    let mine = photo(5), space = RemoteId(high: 1, low: 1)
    #expect(await model.destination(of: mine) == .photos(RowKey(low: 5)))
    source.space.withLock { $0 = space }
    #expect(await model.destination(of: mine) == .space(space, RowKey(low: 5)))
    var elsewhere = mine
    elsewhere.facts.ref = AssetRef(row: RowKey(high: 3, low: 5), remote: RemoteId(high: 3, low: 5))!
    #expect(await model.destination(of: elsewhere) == nil, "only the server knows it")
  }

  @Test func whatWasOpenOpensAgainOnceTheLaneIsKnown() async throws {
    let (model, _) = make()
    model.open([memory(1), memory(2)], at: 1, photo: 2)
    let saved = try #require(model.saved)
    let again = try JSONDecoder().decode(MemoriesModel.Saved.self, from: JSONEncoder().encode(saved))
    let (next, _) = make()
    let run = Task { await next.run() }
    defer { run.cancel() }
    next.restore(again)
    #expect(next.open == nil)
    source.lane.set([memory(2), memory(3)])
    await until { next.open != nil }
    #expect(next.open?.play.memory == 0 && next.open?.play.photo == 2 && next.open?.play.current?.id == memory(2).id)
  }

  @Test func whatIsNoLongerThereOpensNothing() async {
    let (model, _) = make()
    let run = Task { await model.run() }
    defer { run.cancel() }
    model.restore(.init(memories: [memory(7).id], memory: 0, photo: 0))
    model.restore(.init(memories: [], memory: 3, photo: 0))
    source.lane.set([memory(2)])
    await until { model.lane.count == 1 }
    try? await Task.sleep(for: .milliseconds(50))
    #expect(model.open == nil)
  }

  @Test func theAppInFrontAsksAgain() {
    let (model, _) = make()
    model.refresh()
    #expect(source.refreshed.withLock { $0 } == 1)
  }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct MemoryListTests {
  private let source = Source()

  private func answers(_ answer: @escaping @Sendable (Bool, MemoryCursor?) throws -> MemoryPage) { source.answer.withLock { $0 = answer } }
  private func ids(_ list: MemoryListModel) -> [UInt64] { list.memories.map(\.id.low) }

  @Test func theServersListAndThenMoreOfIt() async {
    answers { _, cursor in
      cursor == nil ? MemoryPage([memory(1), memory(2)], next: MemoryCursor(page: 2, total: 200, seen: [])) : MemoryPage([memory(2), memory(3)])
    }
    let list = MemoryListModel(source)
    #expect(list.content == .loading)
    await list.load()
    #expect(list.content == .memories && ids(list) == [1, 2] && list.hasMore && !list.isLocal)
    await list.more()
    #expect(ids(list) == [1, 2, 3] && !list.hasMore, "none twice")
    await list.more()
    #expect(source.pages.withLock { $0 } == ["false 1", "false 2"])
  }

  /// A search looks through all of them: every page left is read, and it stops at one that fails.
  @Test func aSearchReadsEveryPageThatIsLeft() async {
    answers { _, cursor in
      let page = cursor?.page ?? 1
      return MemoryPage([memory(UInt64(page))], next: page < 4 ? MemoryCursor(page: page + 1, total: 4, seen: []) : nil)
    }
    let list = MemoryListModel(source)
    await list.load()
    await list.all()
    #expect(ids(list) == [1, 2, 3, 4] && !list.hasMore)
    answers { _, cursor in
      if cursor != nil { throw AppError.unreachable }
      return MemoryPage([memory(1)], next: MemoryCursor(page: 2, total: 200, seen: []))
    }
    await list.load()
    await list.all()
    #expect(list.moreFailed && ids(list) == [1])
  }

  @Test func savedOnesAreTheVisitsChoiceAndAskedOfBoth() async {
    answers { saved, _ in saved ? MemoryPage([memory(5, saved: true)]) : MemoryPage([memory(1)]) }
    let list = MemoryListModel(source)
    await list.load()
    await list.showSaved(true)
    #expect(ids(list) == [5] && list.isSaved)
    answers { _, _ in throw AppError.unreachable }
    source.here.withLock { $0 = [memory(1), memory(6, saved: true)] }
    await list.load()
    #expect(ids(list) == [6] && list.isLocal)
    #expect(!MemoryListModel(source).isSaved, "the next visit begins with all")
  }

  @Test func withoutTheServerItIsWhatWasSyncedAndSaysSo() async {
    answers { _, _ in throw AppError.unreachable }
    source.here.withLock { $0 = [memory(8)] }
    let list = MemoryListModel(source)
    await list.load()
    #expect(list.content == .memories && ids(list) == [8] && list.isLocal && !list.hasMore)
    source.here.withLock { $0 = [] }
    await list.load()
    #expect(list.content == .failed && !list.isLocal)
    answers { _, _ in MemoryPage([]) }
    await list.load()
    #expect(list.content == .empty, "the server's word that there are none is no failure")
  }

  @Test func aPageThatFailsKeepsWhatIsThereAndCanBeAskedForAgain() async {
    answers { _, cursor in
      if cursor != nil { throw AppError.unreachable }
      return MemoryPage([memory(1)], next: MemoryCursor(page: 2, total: 200, seen: []))
    }
    let list = MemoryListModel(source)
    await list.load()
    await list.more()
    #expect(list.moreFailed && ids(list) == [1] && list.hasMore)
    answers { _, _ in MemoryPage([memory(2)]) }
    await list.more()
    #expect(!list.moreFailed && ids(list) == [1, 2])
  }

  @Test func aPageOfWhichNothingMayBeSeenIsNotTheEnd() async {
    answers { _, cursor in cursor == nil ? MemoryPage([], next: MemoryCursor(page: 2, total: 200, seen: [])) : MemoryPage([memory(2)]) }
    let list = MemoryListModel(source)
    await list.load()
    #expect(list.content == .memories && ids(list) == [2])
  }

  @Test func anAnswerToTheChoiceBeforeIsDropped() async {
    answers { saved, _ in MemoryPage([memory(saved ? 2 : 1)]) }
    source.holds.withLock { $0 = true }
    let list = MemoryListModel(source)
    let first = Task { await list.load() }
    await until { source.gate.withLock { $0 != nil } }
    let held = source.gate.withLock { $0 }
    source.holds.withLock { $0 = false }
    await list.showSaved(true)
    #expect(ids(list) == [2])
    held?.resume()
    await first.value
    #expect(ids(list) == [2])
  }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct MemoryPicturesTests {
  private static func image(_ side: Int) -> CGImage { Bitmap.context(side, side)!.makeImage()! }

  @Test func whoeverWantsTheSamePictureWaitsForTheSame() async {
    let asked = Mutex<[String]>([])
    let pictures = MemoryPictures { facts, purpose, side in
      asked.withLock { $0.append("\(facts.ref.row.low) \(purpose) \(side)") }
      try await Task.sleep(for: .milliseconds(20))
      return await MainActor.run { Self.image(8) }
    }
    async let a = pictures.get(photo(1), .card, side: 600), b = pictures.get(photo(1), .card, side: 600)
    let found = await [a, b]
    #expect(found[0] === found[1] && found[0] != nil && pictures.has(photo(1), .card))
    _ = await pictures.get(photo(1), .screen, side: 1200)
    #expect(asked.withLock { $0 } == ["1 card 600", "1 preview 1200"])
    #expect(pictures.peek(photo(1), .screen) !== pictures.peek(photo(1), .card))
    #expect(pictures.peek(photo(2), .screen) == nil)
  }

  @Test func theCardStandsInForTheScreen() async {
    let pictures = MemoryPictures { _, _, _ in await MainActor.run { Self.image(8) } }
    let card = await pictures.get(photo(1), .card, side: 600)
    #expect(pictures.peek(photo(1), .screen) === card)
  }

  @Test func whatCannotBeHadIsAskedForAgainTheNextTime() async {
    let count = Mutex(0)
    let pictures = MemoryPictures { _, _, _ in
      if count.withLock({ $0 += 1; return $0 }) == 1 { throw ImageError.unavailable }
      return await MainActor.run { Self.image(8) }
    }
    #expect(await pictures.get(photo(1), .card, side: 1) == nil)
    #expect(await pictures.get(photo(1), .card, side: 1) != nil)
  }

  @Test func noMoreIsKeptThanFits() async {
    let pictures = MemoryPictures { _, _, _ in await MainActor.run { Self.image(2_600) } }
    for n in 1...6 { _ = await pictures.get(photo(Int64(n)), .screen, side: 1) }
    let kept = (1...6).filter { pictures.has(photo(Int64($0)), .screen) }
    #expect(kept.count * 2_600 * 2_600 * 4 <= MemoryPictures.budget && kept.last == 6 && !kept.contains(1))
  }

  @Test func inTheBackgroundNothingIsKeptAndWhatComesLateIsNot() async {
    let gate = Mutex<CheckedContinuation<Void, Never>?>(nil)
    let pictures = MemoryPictures { _, _, _ in
      await withCheckedContinuation { waiting in gate.withLock { $0 = waiting } }
      return await MainActor.run { Self.image(8) }
    }
    let late = Task { await pictures.get(photo(1), .card, side: 1) }
    await until { gate.withLock { $0 != nil } }
    pictures.dropAll()
    gate.withLock { $0 }?.resume()
    _ = await late.value
    #expect(!pictures.has(photo(1), .card))
  }
}
