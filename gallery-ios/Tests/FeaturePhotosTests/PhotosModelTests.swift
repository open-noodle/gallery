@testable import CoreAPI
@testable import FeaturePhotos
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages
import Synchronization
import Testing
import UITimeline

private final class FakeTimelines: TimelinePort {
  final class Source: TimelineSource {
    let scope: TimelineScope
    let state = Mutex<(now: TimelineState?, put: AsyncStream<TimelineState>.Continuation?, readers: Int, refreshed: Int)>((nil, nil, 0, 0))
    init(_ scope: TimelineScope) { self.scope = scope }

    func states() -> AsyncStream<TimelineState> {
      let (stream, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
      state.withLock { state in
        state.put = put
        state.readers += 1
        if let now = state.now { put.yield(now) }
      }
      put.onTermination = { _ in Task.detached { self.state.withLock { $0.readers -= 1 } } }
      return stream
    }

    func send(_ now: TimelineState) {
      state.withLock { state in
        state.now = now
        state.put?.yield(now)
      }
    }

    func refresh() { state.withLock { $0.refreshed += 1 } }
    var readers: Int { state.withLock { $0.readers } }
  }

  let hasTimelineSpace = LiveValue<Bool?>(nil)
  private let opened = Mutex<[Source]>([])
  var all: [Source] { opened.withLock { $0 } }
  func source(_ view: LibraryView) -> Source? { all.last { $0.scope == .main(view) } }

  func open(_ scope: TimelineScope) -> any TimelineSource {
    let source = Source(scope)
    opened.withLock { $0.append(source) }
    return source
  }

  func facts(_: [RowKey]) async throws -> [RowKey: PhotoFacts] { [:] }
  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of _: RemoteId) async throws -> RowKey? { nil }
}

private final class FakeDevice: DeviceCatalog {
  let index = LiveValue(IndexStatus(access: .full))
  let hashing = LiveValue(HashStatus(phase: .signedOut))
  func requestAccess() async -> PhotoAccess {
    index.update { $0.access = .limited }
    return .limited
  }
  func pickMore() async {}
  func albums(_: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { AsyncThrowingStream { $0.finish() } }
  func choose(_: AccountKey, _: [String: AlbumSelection]) async throws {}
  func refresh() async {}
  func retryFailed() async throws {}
  func storeChecksum(_: DeviceKey, _: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool { false }
  func rememberUploaded(_: DeviceKey, sha1: Data) async throws {}
}

private final class Memory: SettingsStore {
  private let text = Mutex<String?>(nil)
  func read() -> String? { text.withLock { $0 } }
  func write(_ new: String) { text.withLock { $0 = new } }
}

private func snapshot(_ keys: Int64..., version: Int64 = 1) -> IndexSnapshot {
  IndexSnapshot(
    version: version, keysLow: keys, days: keys.map { _ in 20_000 }, colors: keys.map { _ in 0 }, flags: keys.map { _ in 0 }, sectionStarts: keys.isEmpty ? [] : [0]
  )
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct PhotosModelTests {
  private let timelines = FakeTimelines()
  private let settings = AppSettingsPort(Memory())
  private let sync = LiveValue(SyncStatus())
  private let link = LiveValue<ServerLink?>(ServerLink(address: "x", state: .reachable))
  private let device = FakeDevice()

  private func model() -> PhotosModel { PhotosModel(PhotosPorts(timelines, settings: settings, sync: sync, link: link, device: device)) }

  private func until(_ done: () -> Bool) async { for _ in 0..<3_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

  private func status(_ change: (inout SyncStatus) -> Void) { sync.update(change) }

  /// Runs the model while `body` does.
  private func running(_ m: PhotosModel, _ body: () async throws -> Void) async rethrows {
    let task = Task { await m.run() }
    try await body()
    task.cancel()
    await task.value
  }

  @Test func photosShowAsSoonAsTheyAreRead() async {
    let m = model()
    #expect(m.content == .loading)
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.loading)
      timelines.source(.both)?.send(.ready(snapshot(1, 2)))
      await until { m.content == .photos }
      #expect(m.content == .photos && m.index.size == 2)
    }
  }

  @Test func thereIsALineForEachReasonThereAreNone() async {
    let m = model()
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.ready(snapshot()))
      await until { m.content == .empty(.arriving) }
      #expect(m.content == .empty(.arriving), "the first sync has not begun")
      status {
        $0.isRunning = true
        $0.received = 700
      }
      await until { m.content == .empty(.arriving, received: 700) }
      #expect(m.content == .empty(.arriving, received: 700))
      status { $0.isRunning = false }
      link.set(ServerLink(address: "x", state: .unreachable))
      await until { m.content == .empty(.unreachable) }
      #expect(m.content == .empty(.unreachable))
      status { $0.completedAt = 5 }
      await until { m.content == .empty(.nothingHere) }
      #expect(m.content == .empty(.nothingHere))
      device.index.update { $0.access = .denied }
      await until { m.content == .empty(.noAccess) }
      #expect(m.content == .empty(.noAccess) && m.access == .denied)
      timelines.source(.both)?.send(.failed)
      await until { m.content == .failed }
      m.retry()
      #expect(m.content == .failed && timelines.source(.both)?.state.withLock { $0.refreshed } == 1)
      timelines.source(.both)?.send(.ready(snapshot(1)))
      await until { m.content == .photos }
      #expect(m.content == .photos)
    }
  }

  @Test func aSyncThatRunsWhilePhotosShowChangesNothingOnScreen() async {
    let m = model()
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.ready(snapshot(1)))
      await until { m.content == .photos }
      for n in 1...50 { status { $0.isRunning = true; $0.received = n } }
      try? await Task.sleep(for: .milliseconds(20))
      #expect(m.content == .photos)
    }
  }

  @Test func theViewIsTheUsersOnceASpaceIsOnTheTimeline() async {
    settings.change { $0.libraryView = .spaces }
    let m = model()
    #expect(m.view == .spaces && !m.canChooseView, "a remembered view is not loaded twice")
    await running(m) {
      await until { timelines.source(.spaces) != nil }
      #expect(timelines.all.count == 1)
      timelines.source(.spaces)?.send(.ready(snapshot(1)))
      timelines.hasTimelineSpace.set(true)
      await until { m.canChooseView }
      #expect(m.canChooseView && timelines.all.count == 1 && m.view == .spaces)
      timelines.hasTimelineSpace.set(false)
      await until { m.view == .both }
      #expect(m.view == .both && !m.canChooseView, "what it would leave out cannot be told apart any more")
      #expect(settings.value.libraryView == .spaces, "and it is remembered")
      timelines.hasTimelineSpace.set(true)
      await until { m.view == .spaces }
      #expect(m.view == .spaces)
    }
  }

  @Test func anotherViewIsAnotherListAndTheOldOneIsNotReadOn() async {
    let m = model()
    var lists: [(Int, Bool)] = []
    m.onIndex = { lists.append(($0.size, $1)) }
    timelines.hasTimelineSpace.set(true)
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.ready(snapshot(1, 2, 3)))
      await until { lists.count == 1 }
      timelines.source(.both)?.send(.ready(snapshot(1, 2, 3, 4, version: 2)))
      await until { lists.count == 2 }
      m.choose(.personal)
      await until { timelines.source(.personal) != nil }
      #expect(m.content == .loading, "somebody else's list is not shown under the new name")
      timelines.source(.personal)?.send(.ready(snapshot(3)))
      await until { lists.count == 3 }
      #expect(lists.map(\.0) == [3, 4, 1] && lists.map(\.1) == [true, false, true])
      await until { timelines.source(.both)?.readers == 0 }
      #expect(timelines.source(.both)?.readers == 0 && timelines.source(.personal)?.readers == 1)
      timelines.source(.personal)?.send(.ready(snapshot()))
      await until { m.content == .empty(.nothingInView) }
      #expect(m.content == .empty(.nothingInView))
    }
  }

  @Test func nothingIsReadWhileNobodyLooksAndWhatWasShownIsStillThere() async {
    let m = model()
    var lists = 0
    m.onIndex = { _, _ in lists += 1 }
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.ready(snapshot(1)))
      await until { m.content == .photos }
    }
    await until { timelines.source(.both)?.readers == 0 }
    #expect(timelines.source(.both)?.readers == 0 && m.content == .photos)
    await running(m) {
      await until { timelines.source(.both)?.readers == 1 }
      try? await Task.sleep(for: .milliseconds(30))
      #expect(timelines.all.count == 1 && lists == 1 && m.content == .photos)
    }
  }

  @Test func anotherAccountsPhotosGoBeforeAnythingElseComes() async {
    let m = model()
    var lists: [(Int, Bool)] = []
    m.onIndex = { lists.append(($0.size, $1)) }
    await running(m) {
      await until { timelines.source(.both) != nil }
      timelines.source(.both)?.send(.ready(snapshot(1, 2)))
      await until { lists.count == 1 }
      timelines.source(.both)?.send(.loading)
      await until { m.content == .loading }
      #expect(m.index.size == 0 && lists.last?.0 == 0)
      timelines.source(.both)?.send(.ready(snapshot(9)))
      await until { m.content == .photos }
      #expect(lists.last?.0 == 1 && lists.last?.1 == true, "from its top")
    }
  }

  @Test func allowingAccessIsHeardAtOnce() async {
    device.index.update { $0.access = .notAsked }
    let m = model()
    await m.requestAccess()
    #expect(m.access == .limited)
  }

  @Test func whatIsChosenIsKept() {
    let m = model()
    m.choose(.personal)
    m.showHeadings(true)
    m.keep(density: 4)
    m.showMemories(false)
    #expect(settings.value.libraryView == .personal && settings.value.dayHeadings && settings.value.density == 4)
    #expect(!settings.value.memoryLane)
  }

  /// #1434: the view narrows the photos, never the memories (`specs/2026-10-26-library-view-design.md`), as on Android.
  @Test(arguments: [LibraryView.both, .personal, .spaces])
  func memoriesShowWhateverTheView(_ view: LibraryView) {
    settings.change { $0.libraryView = view }
    let m = model()
    #expect(m.view == view)
    #expect(m.showsMemories, "the lane is shown with \(view)")
    m.showMemories(false)
    #expect(!model().showsMemories, "and hidden only by its own switch")
  }
}

@MainActor
@Suite(.timeLimit(.minutes(1)))
struct GridPicturesTests {
  private final class Nothing: DevicePictures {
    func picture(_: DevicePicture, side _: Int, isSquare _: Bool, network _: Bool, progress _: @escaping @Sendable (Double) -> Void) async throws -> CGImage {
      throw ImageError.missing
    }
  }

  private final class Rows: Sendable {
    let all = Mutex<[RowKey: PhotoFacts]>([:])
  }

  private let rows = Rows()
  private let folder = FileManager.default.temporaryDirectory.appendingPathComponent("grid-\(UUID().uuidString)")

  private func make() -> (GridPictures, PhotoCatalog) {
    let rows = rows
    let catalog = PhotoCatalog { keys in rows.all.withLock { $0.filter { keys.contains($0.key) } } }
    let loader = ImageLoader(folder: folder, server: { _ in throw AppError.unreachable }, device: Nothing(), preferRemote: { false })
    return (GridPictures(catalog, LibraryPictures(catalog, loader, folder: folder) { false }), catalog)
  }

  private func until(_ done: () -> Bool) async { for _ in 0..<3_000 where !done() { try? await Task.sleep(for: .milliseconds(1)) } }

  private func key(_ n: Int64) -> RowKey { RowKey(low: n) }

  private func facts(_ n: Int64) throws -> PhotoFacts {
    PhotoFacts(ref: try #require(AssetRef(row: key(n), remote: RemoteId(high: 1, low: UInt64(n)))))
  }

  @Test func whatTilesShowComesInABatchAndIsToldOnce() async throws {
    var video = try facts(1), photo = try facts(2)
    video.kind = .video
    video.milliseconds = 61_400
    photo.stack = 3
    photo.city = "Berlin"
    photo.width = 4_000
    photo.height = 3_000
    rows.all.withLock { [video, photo] in $0 = [key(1): video, key(2): photo] }
    let (grid, _) = make()
    var told = 0
    grid.listen(rows) { told += 1 }
    for n in 1...3 { #expect(grid.detail(key(Int64(n))) == nil) }
    await until { told > 0 && grid.detail(key(3)) != nil }
    #expect(grid.detail(key(1))?.seconds == 61 && grid.detail(key(2))?.seconds == nil)
    #expect(grid.detail(key(2))?.stack == 3 && grid.detail(key(2))?.place == "Berlin" && grid.detail(key(2))?.wide == true)
    #expect(grid.detail(key(3)) == TileDetail(), "one that is gone has nothing, and is not asked for again")
    #expect(told <= 2)
    grid.thumbs.close()
  }

  @Test func aVideoShorterThanASecondIsOneSecondAndAnUnknownLengthIsNone() async throws {
    let lengths: [Int64?] = [1, 499, 999, 7_400, 0, -5, nil]
    let videos = try lengths.enumerated().map { n, length in
      var video = try facts(Int64(n))
      video.kind = .video
      video.milliseconds = length
      return video
    }
    rows.all.withLock { [videos] in for (n, video) in videos.enumerated() { $0[key(Int64(n))] = video } }
    let (grid, _) = make()
    for n in videos.indices { _ = grid.detail(key(Int64(n))) }
    await until { videos.indices.allSatisfy { grid.detail(key(Int64($0))) != nil } }
    #expect(videos.indices.map { grid.detail(key(Int64($0)))?.seconds } == [1, 1, 1, 7, nil, nil, nil])
    grid.thumbs.close()
  }

  @Test func anUploadIsShownOnItsTile() async throws {
    let (grid, _) = make()
    let uploads = TileUploads([:])
    var told = 0
    grid.listen(rows) { told += 1 }
    let following = Task { await grid.follow(uploads) }
    _ = grid.detail(key(1))
    await until { grid.detail(key(1)) != nil }
    uploads.set([key(1): .running(since: 1, seconds: 2)])
    await until { grid.detail(key(1))?.upload == .running(since: 1, seconds: 2) }
    #expect(grid.detail(key(1))?.upload == .running(since: 1, seconds: 2) && told > 0)
    uploads.set([key(1): .failed])
    await until { grid.detail(key(1))?.upload == .failed }
    uploads.set([:])
    await until { grid.detail(key(1))?.upload == TileDetail.Upload.none }
    #expect(grid.detail(key(1))?.upload == TileDetail.Upload.none)
    following.cancel()
    grid.thumbs.close()
  }

  @Test func whoIsGoneIsNotTold() async throws {
    let (grid, catalog) = make()
    var told = 0
    do {
      let listener = Rows()
      grid.listen(listener) { told += 1 }
      _ = listener
    }
    _ = catalog.facts(key(1))
    try? await Task.sleep(for: .milliseconds(100))
    #expect(told == 0)
    grid.thumbs.close()
  }
}
