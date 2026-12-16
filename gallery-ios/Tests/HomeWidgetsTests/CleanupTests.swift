import CoreModel
import Foundation
import Synchronization
import Testing
@testable import HomeWidgets

/// The Cleanup widget (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"): the overview's figures as the app fetches them,
/// what it writes for the widget, its pictures, and when it is drawn again. What each size shows is the shared cases'
/// (`fixtures/widgets/cleanup.json`).
@Suite(.timeLimit(.minutes(1)))
struct CleanupTests {
  /// 2026-12-15 10:00 in Berlin.
  private let now: Int64 = 1_797_325_200_000
  private let day: Int64 = 86_400_000
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }

  private func photo(_ n: Int, visibility: ShelfCandidate.Visibility? = .timeline, isImage: Bool = true, isOwn: Bool = true) -> ShelfCandidate {
    ShelfCandidate(id: id(n), isImage: isImage, visibility: visibility, isOwn: isOwn)
  }

  private func queue(_ name: String, _ count: Int, _ bytes: Int64, cover: Int? = nil, analysing: Bool = false) -> ShelfCleanupFound.Queue {
    ShelfCleanupFound.Queue(id: name, count: count, bytes: bytes, analysing: analysing, cover: cover.map { id($0) })
  }

  private func makeLibrary(_ found: ShelfCleanupFound?, photos: [ShelfCandidate] = []) -> FakeLibrary {
    let library = FakeLibrary()
    library.state.withLock { state in
      state.cleanup = found
      for one in photos { state.now[one.id] = one }
    }
    return library
  }

  // MARK: What the app writes

  /// Given a Cleanup widget placed, when the app writes, then the overview's figures are on the shelf as it fetched them, with the
  /// pictures of the queues the widget shows, and the medium widget draws the three largest with their pictures.
  @Test func theOverviewsFiguresAreWrittenWithThePicturesOfTheQueuesShown() async throws {
    try await withFolder { folder in
      let found = ShelfCleanupFound(queues: [
        queue("space_hogs", 6, 1_288_490_189, cover: 1), queue("bursts", 14, 157_286_400), queue("screenshots", 52, 83_886_080, cover: 3),
        queue("duplicates", 12, 314_572_800), queue("blurry", 38, 104_857_600, cover: 5),
      ])
      let library = makeLibrary(found, photos: [photo(1), photo(3), photo(5)])
      try folder.wish(.cleanup, now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let cleanup = try #require(folder.shelf()?.cleanup)
      #expect(cleanup.fetchedAt == now)
      #expect(cleanup.bytes == 1_288_490_189 + 157_286_400 + 83_886_080 + 314_572_800 + 104_857_600)
      // In the order the widget shows them.
      #expect(cleanup.queues.map(\.id) == ["space_hogs", "duplicates", "bursts", "blurry", "screenshots"])
      // Shown: space hogs, duplicates, bursts. Of those only space hogs has a cover.
      #expect(library.fetched == [id(1)])
      let picture = try #require(cleanup.queues.first?.picture)
      #expect(folder.has(picture) && !picture.contains("/"))
      #expect(cleanup.queues.dropFirst().allSatisfy { $0.picture == nil })
      let plan = WidgetPlanner.cleanup(family: "systemMedium", shelf: folder.contents(), now: date)
      #expect(plan.rows.map(\.queue) == ["space_hogs", "duplicates", "bursts"])
      #expect(plan.rows.first?.picture == picture)
    }
  }

  /// Without a Cleanup widget placed (the library asks nothing), nothing is written and no picture fetched.
  @Test func withoutACleanupWidgetNothingIsWritten() async throws {
    try await withFolder { folder in
      let library = makeLibrary(nil, photos: [photo(1)])
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf() != nil)
      #expect(folder.shelf()?.cleanup == nil)
      #expect(library.fetched.isEmpty)
      #expect(library.state.withLock { $0.cleanupAsked } == 1)
    }
  }

  /// A cover that may not be on a home screen (locked, hidden, trashed, a video, someone else's, or not on this phone) gets no
  /// picture: the widget draws the queue's symbol.
  @Test func aCoverThatMayNotBeShownHasNoPicture() async throws {
    try await withFolder { folder in
      let found = ShelfCleanupFound(queues: [
        queue("space_hogs", 1, 900, cover: 1), queue("screenshots", 1, 800, cover: 2), queue("blurry", 1, 700, cover: 3),
      ])
      let library = makeLibrary(found, photos: [photo(1, visibility: .locked), photo(2, isImage: false), photo(3, isOwn: false)])
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let cleanup = try #require(folder.shelf()?.cleanup)
      #expect(cleanup.queues.allSatisfy { $0.picture == nil })
      #expect(library.fetched.isEmpty)
      let hidden = makeLibrary(ShelfCleanupFound(queues: [queue("blurry", 1, 1, cover: 4)]), photos: [photo(4, visibility: .hidden)])
      try await keeper.commit(keeper.prepare(hidden))
      #expect(folder.shelf()?.cleanup?.queues.first?.picture == nil)
      let gone = makeLibrary(ShelfCleanupFound(queues: [queue("blurry", 1, 1, cover: 9)]))
      try await keeper.commit(keeper.prepare(gone))
      #expect(folder.shelf()?.cleanup?.queues.first?.picture == nil)
    }
  }

  /// At most `cleanupPictures` pictures and `cleanupQueues` queues, whatever the library hands over.
  @Test func queuesAndPicturesAreBounded() async throws {
    try await withFolder { folder in
      var bounds = ShelfBounds()
      bounds.cleanupQueues = 4
      bounds.cleanupPictures = 2
      let names = CleanupQueue.quickWins.map(\.rawValue)
      let found = ShelfCleanupFound(queues: names.enumerated().map { at, name in queue(name, 1, Int64(100 - at), cover: at) })
      let library = makeLibrary(found, photos: (0..<names.count).map { photo($0) })
      let keeper = ShelfKeeper(folder, bounds: bounds) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let cleanup = try #require(folder.shelf()?.cleanup)
      #expect(cleanup.queues.map(\.id) == Array(names.prefix(4)))
      #expect(library.fetched == [id(0), id(1)])
    }
  }

  /// A fetch that failed keeps what there was, with its time: the widget then says how old its numbers are.
  @Test func aFailedFetchKeepsTheFiguresAndTheirAge() async throws {
    try await withFolder { folder in
      let library = makeLibrary(ShelfCleanupFound(queues: [queue("space_hogs", 6, 1_000, cover: 1)]), photos: [photo(1)])
      var at = now
      let clock = Mutex(at)
      let keeper = ShelfKeeper(folder) { clock.withLock { $0 } }
      try await keeper.commit(keeper.prepare(library))
      let before = try #require(folder.shelf()?.cleanup)
      at = now + 2 * day
      clock.withLock { $0 = at }
      library.state.withLock { $0.cleanupFails = true }
      try await keeper.commit(keeper.prepare(library))
      let after = try #require(folder.shelf()?.cleanup)
      #expect(after == before)
      #expect(after.queues.first?.picture.map(folder.has) == true)
      let plan = WidgetPlanner.cleanup(family: "systemSmall", shelf: folder.contents(), now: Date(timeIntervalSince1970: Double(at) / 1000))
      #expect(plan.stale?.key == "widget_cleanup_as_of")
    }
  }

  /// A server without cleanup is written as such: the widget says so rather than waiting for ever.
  @Test func aServerWithoutCleanupIsWrittenAsSuch() async throws {
    try await withFolder { folder in
      let library = makeLibrary(.unsupported)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let cleanup = try #require(folder.shelf()?.cleanup)
      #expect(cleanup.supported == false && cleanup.queues.isEmpty)
      #expect(WidgetPlanner.cleanup(family: "systemSmall", shelf: folder.contents(), now: date).message == .cleanupUnavailable)
    }
  }

  /// The widget asks for Cleanup like a source, so a widget placed while the app's photos are fresh still gets its figures.
  @Test func aCleanupWidgetWithoutFiguresIsWaitedFor() async throws {
    try await withFolder { folder in
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(makeLibrary(nil)))
      #expect(await !keeper.isWaiting())
      try folder.wish(.cleanup, now: now)
      #expect(folder.wishes().keys.contains(.cleanup))
      #expect(await keeper.isWaiting())
      try await keeper.commit(keeper.prepare(makeLibrary(ShelfCleanupFound(queues: []))))
      #expect(await !keeper.isWaiting())
    }
  }

  /// A cover locked, hidden or trashed on another device leaves the widget as any other photo does: the server's check and the
  /// sweep take its picture off, and the queue stays with its symbol.
  @Test func aCoverGoneElsewhereIsTakenOff() async throws {
    try await withFolder { folder in
      let found = ShelfCleanupFound(queues: [queue("space_hogs", 6, 900, cover: 1), queue("blurry", 3, 800, cover: 2)])
      let library = makeLibrary(found, photos: [photo(1), photo(2)])
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.cleanup?.queues.map(\.photo) == [id(1), id(2)])
      let server = FakeServer()
      server.state.withLock { $0.gone = [id(1)] }
      #expect(try await keeper.check(server))
      #expect(Set(server.state.withLock { $0.asked }) == [id(1), id(2)])
      var queues = try #require(folder.shelf()?.cleanup?.queues)
      #expect(queues[0].picture == nil && queues[0].photo == nil && queues[0].count == 6)
      #expect(queues[1].picture.map(folder.has) == true)
      library.change(photo(2, visibility: .locked))
      #expect(try await keeper.sweep(library))
      queues = try #require(folder.shelf()?.cleanup?.queues)
      #expect(queues.allSatisfy { $0.picture == nil })
      #expect(try FileManager.default.contentsOfDirectory(atPath: folder.url.path).allSatisfy { !$0.hasSuffix(".jpg") })
    }
  }

  // MARK: Drawn again

  /// Drawn again when the figures change, or when the ones drawn were a day old; a new fetch of the same figures within a day
  /// costs no reload, since the widget turns stale on its own timeline.
  @Test func theCleanupWidgetReloadsWhenItsFiguresChange() {
    var before = Shelf(writtenAt: 1, account: "a")
    before.cleanup = ShelfCleanup(fetchedAt: now, bytes: 10, queues: [ShelfCleanupQueue(id: "blurry", count: 1, bytes: 10)])
    var same = before
    same.cleanup?.fetchedAt = now + day / 2
    #expect(!WidgetKinds.changed(before, same).contains(WidgetKinds.cleanup))
    var later = before
    later.cleanup?.fetchedAt = now + day + 1
    #expect(WidgetKinds.changed(before, later).contains(WidgetKinds.cleanup))
    var more = before
    more.cleanup?.queues[0].count = 2
    #expect(WidgetKinds.changed(before, more).contains(WidgetKinds.cleanup))
    var none = before
    none.cleanup = nil
    #expect(WidgetKinds.changed(before, none).contains(WidgetKinds.cleanup))
    var photos = before
    photos[.all] = ShelfSet([ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))])
    #expect(!WidgetKinds.changed(before, photos).contains(WidgetKinds.cleanup))
  }

  // MARK: The overview's calls

  /// The overview's calls: every quick win counted, a refused queue left out, and covers only for the queues the widget shows
  /// that have one (not bursts, not duplicates, nothing empty).
  @Test func theFetchAsksWhatTheOverviewAsks() async throws {
    let asked = Mutex<[String]>([])
    let counts: [CleanupQueue: CleanupCount] = [
      .spaceHogs: CleanupCount(count: 6, bytes: 1_288_490_189), .bursts: CleanupCount(count: 14, bytes: 157_286_400),
      .screenshots: CleanupCount(count: 0, bytes: 0), .duplicates: CleanupCount(count: 12, bytes: 314_572_800),
      .blurry: CleanupCount(count: 38, bytes: 104_857_600, analysedPercent: 40),
    ]
    let found = try await ShelfCleanupFetch.fetch(
      kind: .gallery,
      count: { queue in
        asked.withLock { $0.append("count \(queue.rawValue)") }
        if queue == .bursts { throw AppError.forbidden }
        return counts[queue]!
      },
      cover: { queue in
        asked.withLock { $0.append("cover \(queue.rawValue)") }
        return CleanupAsset(id: "\(id(Int(queue.rawValue.count)))")
      }
    )
    #expect(found.supported)
    #expect(found.queues.map(\.id) == ["space_hogs", "screenshots", "duplicates", "blurry"])
    #expect(found.queues.first { $0.id == "blurry" }?.analysing == true)
    let covers = asked.withLock { $0 }.filter { $0.hasPrefix("cover") }
    #expect(Set(covers) == ["cover space_hogs", "cover blurry"])
    #expect(found.queues.first { $0.id == "space_hogs" }?.cover == id("space_hogs".count))
    #expect(found.queues.first { $0.id == "duplicates" }?.cover == nil)
    #expect(asked.withLock { $0 }.filter { $0.hasPrefix("count") }.count == CleanupQueue.quickWins.count)
  }

  /// A stock Immich server is not asked anything; one not known yet, or that answers nothing, keeps what there was.
  @Test func theFetchAsksNothingOfAStockServerAndFailsWhenNothingAnswers() async throws {
    let asked = Mutex(0)
    let stock = try await ShelfCleanupFetch.fetch(
      kind: .stock, count: { _ in asked.withLock { $0 += 1 }; return CleanupCount(count: 1, bytes: 1) }, cover: { _ in nil }
    )
    #expect(!stock.supported && asked.withLock { $0 } == 0)
    await #expect(throws: (any Error).self) {
      try await ShelfCleanupFetch.fetch(kind: .unknown, count: { _ in CleanupCount(count: 1, bytes: 1) }, cover: { _ in nil })
    }
    await #expect(throws: (any Error).self) {
      try await ShelfCleanupFetch.fetch(kind: .gallery, count: { _ in throw AppError.unreachable }, cover: { _ in nil })
    }
    let gone = try await ShelfCleanupFetch.fetch(kind: .gallery, count: { _ in throw AppError.gone }, cover: { _ in nil })
    #expect(!gone.supported)
  }
}
