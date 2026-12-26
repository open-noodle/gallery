import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import FeatureBackup

final class FakeCatalog: DeviceCatalog {
  let index = LiveValue(IndexStatus(access: .full))
  let hashing = LiveValue(HashStatus(phase: .upToDate))
  let stored: LiveValue<[DeviceAlbum]>
  let calls = Mutex<[[String: AlbumSelection]]>([])
  let failure = Mutex<(any Error)?>(nil)
  let isBroken = Mutex(false)

  init(_ albums: [DeviceAlbum]) { stored = LiveValue(albums) }

  func requestAccess() async -> PhotoAccess { .full }
  func pickMore() async {}

  func albums(_: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> {
    if isBroken.withLock({ $0 }) { return AsyncThrowingStream { $0.finish(throwing: CocoaError(.fileReadCorruptFile)) } }
    let values = stored.values()
    return AsyncThrowingStream { continuation in
      let task = Task {
        for await albums in values { continuation.yield(albums) }
        continuation.finish()
      }
      continuation.onTermination = { _ in task.cancel() }
    }
  }

  func choose(_: AccountKey, _ choices: [String: AlbumSelection]) async throws {
    if let failure = failure.withLock({ $0 }) { throw failure }
    calls.withLock { $0.append(choices) }
    stored.update { albums in
      for i in albums.indices { if let selection = choices[albums[i].id] { albums[i].selection = selection } }
    }
  }

  func refresh() async {}
  func retryFailed() async throws {}
  func storeChecksum(_: DeviceKey, _: DeviceVersion, sha1 _: Data, paired _: Data?) async throws -> Bool { false }
  func rememberUploaded(_: DeviceKey, sha1 _: Data) async throws {}
}

/// 7.5, what the album page does.
@MainActor struct AlbumSelectionTests {
  private static func album(_ name: String, _ kind: DeviceAlbumKind = .user, _ selection: AlbumSelection = .none) -> DeviceAlbum {
    DeviceAlbum(id: "id \(name)", name: name, kind: kind, count: 1, selection: selection)
  }

  private func following(_ albums: [DeviceAlbum], _ body: (AlbumSelectionModel, FakeCatalog) async throws -> Void) async throws {
    let catalog = FakeCatalog(albums)
    let model = AlbumSelectionModel(catalog, AccountKey(userId: RemoteId(high: 1, low: 1), local: "here"))
    let task = Task { await model.follow() }
    try await until { model.albums != nil }
    try await body(model, catalog)
    task.cancel()
    await task.value
  }

  private func until(_ condition: () -> Bool) async throws {
    let end = ContinuousClock.now + .seconds(30)
    while !condition() {
      try #require(ContinuousClock.now < end)
      try await Task.sleep(for: .milliseconds(1))
    }
  }

  private let recents = album("Recents", .library)

  @Test func anEmptyListDuringTheFirstReadIsNotNoAlbums() async throws {
    try await following([]) { model, catalog in
      #expect(model.listing == .reading(seen: 0, total: 0))
      catalog.index.update { $0.phase = .scanning(seen: 200, total: 900) }
      try await until { model.listing == .reading(seen: 200, total: 900) }
      catalog.index.update { $0.phase = .upToDate; $0.completedAt = 1 }
      try await until { model.listing == .albums([]) }
    }
  }

  /// Right after access was given the phase is still the one without it.
  @Test func accessJustGivenIsReading() async throws {
    try await following([]) { model, catalog in
      catalog.index.update { $0.access = .limited; $0.phase = .noAccess }
      try await until { model.access == .limited }
      #expect(model.listing == .reading(seen: 0, total: 0))
    }
  }

  @Test func aLibraryThatCouldNotBeReadSaysSo() async throws {
    try await following([]) { model, catalog in
      catalog.index.update { $0.phase = .failed("no") }
      try await until { model.listing == .unreadable }
    }
  }

  @Test func storedAlbumsShowWhileTheLibraryIsReadAgain() async throws {
    try await following([recents]) { model, catalog in
      catalog.index.update { $0.phase = .scanning(seen: 0, total: 10) }
      try await until { model.index.phase == .scanning(seen: 0, total: 10) }
      #expect(model.listing == .albums([recents]))
    }
  }

  @Test func aTapIncludesAndTakesOffAgainAlsoFromExcluded() async throws {
    try await following([recents, Self.album("trip", .user, .excluded)]) { model, catalog in
      model.toggle(model.shown[1])
      #expect(model.selected.map(\.name) == ["trip"])
      try await until { catalog.stored.value[1].selection == .selected }
      model.toggle(model.shown[1])
      try await until { catalog.stored.value[1].selection == .none }
      model.toggle(model.shown[0])
      try await until { catalog.stored.value[0].selection == .selected }
    }
  }

  @Test func excludingWorksForAllButRecents() async throws {
    try await following([recents, Self.album("trip", .user, .selected), Self.album("Favorites", .smart), Self.album("family", .shared)]) { model, catalog in
      for i in 1...3 { model.toggleExcluded(model.shown[i]) }
      // Stored first, then told to the model by the catalog's stream.
      try await until { catalog.stored.value.dropFirst().allSatisfy { $0.selection == .excluded } && model.excluded.count == 3 }
      #expect(model.message == nil)
      model.toggleExcluded(model.shown[0])
      #expect(model.message == .recentsStay)
      model.message = nil
      model.toggleExcluded(model.shown[1])
      try await until { catalog.stored.value[1].selection == .none }
      #expect(catalog.stored.value[0].selection == .none)
      #expect(catalog.calls.withLock { $0.count } == 4)
    }
  }

  @Test func chipsTakeOffAChoice() async throws {
    try await following([Self.album("a", .user, .selected), Self.album("b", .user, .excluded)]) { model, catalog in
      #expect(model.selected.map(\.name) == ["a"] && model.excluded.map(\.name) == ["b"])
      model.remove(model.selected[0])
      model.remove(model.excluded[0])
      try await until { catalog.stored.value.allSatisfy { $0.selection == .none } }
      #expect(model.selected.isEmpty && model.excluded.isEmpty)
    }
  }

  @Test func selectAllAndDeselectAllMeanWhatTheSearchShows() async throws {
    try await following([recents, Self.album("Trip to Rome"), Self.album("trip 2", .user, .excluded), Self.album("Work", .user, .selected)]) { model, catalog in
      model.query = "  TRIP "
      #expect(model.shown.map(\.name) == ["Trip to Rome", "trip 2"])
      #expect(model.canSelectAll && !model.canDeselectAll)
      model.selectAll()
      try await until { catalog.stored.value.map(\.selection) == [.none, .selected, .selected, .selected] }
      #expect(!model.canSelectAll && model.canDeselectAll)
      model.deselectAll()
      try await until { catalog.stored.value.map(\.selection) == [.none, .none, .none, .selected] }
      model.query = "nothing"
      #expect(model.shown.isEmpty && !model.canSelectAll)
      let calls = catalog.calls.withLock { $0.count }
      model.selectAll()
      #expect(catalog.calls.withLock { $0.count } == calls)
    }
  }

  /// Select all's mark says how much of what is shown is chosen: ticked only when all of it is.
  @Test func selectAllsMarkFollowsTheSelection() async throws {
    try await following([recents, Self.album("a"), Self.album("b", .user, .excluded)]) { model, _ in
      #expect(model.shownSelection == .none, "nothing chosen is not all chosen")
      model.toggle(model.shown[1])
      try await until { model.shownSelection == .some }
      model.selectAll()
      try await until { model.shownSelection == .all }
      model.query = "nothing"
      #expect(model.shownSelection == .none)
    }
  }

  @Test func quickTapsAreKeptInTheirOrder() async throws {
    try await following([recents, Self.album("trip")]) { model, catalog in
      for _ in 0..<21 { model.toggle(model.shown[1]) }
      try await until { catalog.calls.withLock { $0.count } == 21 }
      #expect(catalog.stored.value[1].selection == .selected)
      #expect(catalog.calls.withLock { $0.compactMap { $0["id trip"] } } == (0..<21).map { $0 % 2 == 0 ? AlbumSelection.selected : AlbumSelection.none })
    }
  }

  @Test func whatCannotBeKeptIsTakenBackAndSaid() async throws {
    try await following([recents, Self.album("trip")]) { model, catalog in
      catalog.failure.withLock { $0 = CocoaError(.fileWriteOutOfSpace) }
      model.toggle(model.shown[1])
      try await until { model.message == .notSaved }
      #expect(model.selected.isEmpty)
      catalog.failure.withLock { $0 = DeviceCatalogError.recentsCannotBeExcluded }
      model.toggle(model.shown[1])
      try await until { model.message == .recentsStay }
    }
  }

  @Test func accessAndAlbumsAreFollowedAndAFailureIsTold() async throws {
    try await following([recents]) { model, catalog in
      catalog.index.update { $0.access = .limited }
      try await until { model.access == .limited }
      catalog.stored.set([recents, Self.album("new")])
      try await until { model.albums?.count == 2 }
    }
    let catalog = FakeCatalog([])
    catalog.isBroken.withLock { $0 = true }
    let model = AlbumSelectionModel(catalog, AccountKey(userId: RemoteId(high: 1, low: 1), local: "here"))
    let task = Task { await model.follow() }
    try await until { model.hasFailed }
    #expect(model.albums == nil)
    task.cancel()
    await task.value
  }
}
