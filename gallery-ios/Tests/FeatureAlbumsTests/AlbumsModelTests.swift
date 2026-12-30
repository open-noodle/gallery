import CoreAPI
import CoreModel
import CoreREST
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureAlbums
@testable import UITimeline

func id(_ n: UInt64) -> RemoteId { RemoteId(high: 1, low: n) }

func makeAlbum(
  _ n: UInt64, _ name: String, role: AlbumRole? = .owner, photos: Int = 1, last: Int64? = nil, description: String = "", order: AlbumOrder = .newestFirst
) -> Album {
  var album = Album(id: id(n), name: name, createdAt: Int64(n), updatedAt: Int64(n))
  album.role = role
  album.photos = photos
  album.lastAt = last
  album.description = description
  album.order = order
  return album
}

func photo(_ n: Int64, device: Bool = false) -> AssetRef {
  AssetRef(row: RowKey(low: n), remote: device ? nil : id(UInt64(n)), device: device ? DeviceKey("\(n)") : nil)!
}

/// Albums, timelines and uploads a test says; what was asked is kept. A `hold` keeps the server from answering.
final class Desk: AlbumsPort, TimelinePort, CollectionUploads {
  struct State {
    var asked: [AlbumChange] = []
    var added: [(RemoteId, [AssetRef])] = []
    var removed: [(RemoteId, [RemoteId])] = []
    var error: AppError?
    var created: RemoteId?
    var notUploading = 0
    var add = AddResult()
    var links: [AlbumSpaceLink] = []
    var linksAsked = 0
    var users: [AlbumUser] = []
    var rows: Set<RowKey> = []
    var isLinksFailing = false
    var held: [CheckedContinuation<Void, Never>] = []
    var holds = false
  }

  let s = Mutex(State())
  let list = LiveValue(AlbumsState.loading)
  let one = LiveValue<AlbumDetails?>(nil)
  let waiting = LiveValue<[PendingUpload]>([])
  let status = LiveValue(AlbumsStatus(AlbumContext(Capabilities([.albumEditors, .spaceAlbums], loaded: true)), hasSynced: true))
  let snapshots = Feed()
  let hasTimelineSpace = LiveValue<Bool?>(false)
  let settings = AppSettingsPort(Memory())
  let tags = TagDesk()

  final class Memory: SettingsStore {
    private let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  var ports: AlbumsPorts {
    AlbumsPorts(albums: self, timelines: self, uploads: self, settings: settings, tags: tags, status: { [status] in status.values() }, refresh: {})
  }

  func set(_ body: (inout State) -> Void) { s.withLock { body(&$0) } }

  private func answer() async {
    if s.withLock({ $0.holds }) { await withCheckedContinuation { c in s.withLock { $0.held.append(c) } } }
  }

  func release() {
    let held = s.withLock { s in
      defer { s.held = [] }
      s.holds = false
      return s.held
    }
    held.forEach { $0.resume() }
  }

  func albums() -> AsyncStream<AlbumsState> { list.values() }
  func album(_: RemoteId) -> AsyncStream<AlbumDetails?> { one.values() }
  func rows(of _: RemoteId) async throws -> Set<RowKey> { s.withLock { $0.rows } }
  func albums(with _: RemoteId) async throws -> [Album] { [] }
  func users() async throws -> [AlbumUser] { s.withLock { $0.users } }
  func refs(_ rows: [RowKey]) async throws -> [AssetRef] { rows.map { photo($0.low, device: $0.low >= 1000) } }

  func start(_ change: AlbumChange) -> Task<AlbumResult, Never> {
    Task {
      s.withLock { $0.asked.append(change) }
      await answer()
      return s.withLock { AlbumResult(error: $0.error, created: $0.error == nil ? $0.created : nil, notUploading: $0.notUploading) }
    }
  }

  func add(_ photos: [AssetRef], to album: RemoteId) -> Task<AddResult, Never> {
    Task {
      s.withLock { $0.added.append((album, photos)) }
      await answer()
      return s.withLock { $0.add }
    }
  }

  func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never> {
    Task {
      s.withLock { $0.removed.append((album, assets)) }
      return RemoveResult(removed: assets)
    }
  }

  func spaceLinks(of _: RemoteId) async throws -> [AlbumSpaceLink] {
    s.withLock { $0.linksAsked += 1 }
    if s.withLock({ $0.isLinksFailing }) { throw AppError.unreachable }
    return s.withLock { $0.links }
  }

  func request(_ files: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> { Set(files) }
  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { waiting.values() }
  func cancel(into _: CollectionTarget) async { waiting.update { $0.removeAll { !$0.isFailed } } }
  func clearFailed(into _: CollectionTarget) async { waiting.update { $0.removeAll(where: \.isFailed) } }

  func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope: scope, feed: snapshots) }
  func facts(_: [RowKey]) async throws -> [RowKey: PhotoFacts] { [:] }
  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of _: RemoteId) async throws -> RowKey? { nil }

  /// The states of every timeline, the last one first for who comes later.
  final class Feed: Sendable {
    private let s = Mutex<(last: TimelineState?, all: [AsyncStream<TimelineState>.Continuation])>((nil, []))

    func put(_ state: TimelineState) {
      s.withLock { s in
        s.last = state
        s.all.forEach { $0.yield(state) }
      }
    }

    func put(days: [Int32]) {
      put(.ready(IndexSnapshot(
        version: 1, keysLow: days.indices.map { Int64($0) }, days: days, colors: days.map { _ in 0 }, flags: days.map { _ in TileFlags.onServer.rawValue }
      )))
    }

    func states() -> AsyncStream<TimelineState> {
      AsyncStream { put in
        s.withLock { s in
          if let last = s.last { put.yield(last) }
          s.all.append(put)
        }
      }
    }
  }

  private struct Source: TimelineSource {
    let scope: TimelineScope
    let feed: Feed
    func states() -> AsyncStream<TimelineState> { feed.states() }
    func refresh() {}
  }
}

/// The user's tags on albums as a test says; a refusal changes nothing.
final class TagDesk: AlbumTagsPort {
  let answer = LiveValue<AlbumTags?>(nil)
  let refuses = LiveValue(false)
  func kept() async -> AlbumTags? { nil }
  func read() async throws -> AlbumTags? { answer.value }
  func change(_ now: AlbumTags, _ album: RemoteId, add: [PhotoTag], new _: [String], remove: [RemoteId]) async throws -> AlbumTags {
    if refuses.value { throw AppError.unreachable }
    return now.changing(album, add: add, remove: remove)
  }
}

/// Runs `work` beside `body`, until that is done.
@MainActor
func running(_ work: @escaping @MainActor () async -> Void, _ body: @MainActor () async throws -> Void) async throws {
  let task = Task { await work() }
  defer { task.cancel() }
  try await body()
}

struct TookTooLong: Error {}

@MainActor
func eventually(_ what: String = "", _ fits: @MainActor () -> Bool) async throws {
  let end = ContinuousClock.now + .seconds(20)
  while !fits() {
    if ContinuousClock.now > end {
      Issue.record("never: \(what)")
      throw TookTooLong()
    }
    try await Task.sleep(for: .milliseconds(1))
  }
}

@MainActor
struct AlbumsModelTests {
  private func list(_ desk: Desk, _ body: @MainActor (AlbumsModel) async throws -> Void) async throws {
    let model = AlbumsModel(desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  /// Switching tabs ends the read and starts another, which opens with `.loading`: the albums stay until it answers. A
  /// `.loading` later in a read (signed out) still empties the page.
  @Test func comingBackKeepsTheAlbumsUntilTheNewReadAnswers() async throws {
    let desk = Desk()
    let model = AlbumsModel(desk.ports)
    desk.list.set(.ready([makeAlbum(1, "Alps", photos: 3, last: 10)]))
    // The first read has ended before the second begins, as when the tab is left; one still listening would take the
    // `.loading` below as signed out.
    let first = Task { await model.run() }
    try await eventually { model.content == .albums }
    first.cancel()
    await first.value
    desk.list.set(.loading)
    try await running { await model.run() } _: {
      try await Task.sleep(for: .milliseconds(50))
      #expect(model.content == .albums && model.shown.map(\.name) == ["Alps"], "no blank page while it reads again")
      desk.list.set(.ready([makeAlbum(1, "Alps", photos: 3, last: 10), makeAlbum(2, "Sea", photos: 1, last: 30)]))
      try await eventually { model.shown.count == 2 }
      desk.list.set(.loading)
      try await eventually("signed out, it empties") { model.content == .loading && model.shown.isEmpty }
    }
  }

  @Test func whatIsShownIsFilteredSortedAndRemembered() async throws {
    let desk = Desk()
    desk.list.set(.ready([
      makeAlbum(1, "Alps", photos: 3, last: 10), makeAlbum(2, "Sea", role: .editor, photos: 9, last: 30), makeAlbum(3, "City", photos: 5, last: 20),
    ]))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      #expect(model.shown.map(\.name) == ["Sea", "City", "Alps"], "the newest photo first")
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Alps", "City", "Sea"])
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Sea", "City", "Alps"] && model.sort.reverse)
      model.filter = .mine
      #expect(model.shown.map(\.name) == ["City", "Alps"])
      model.query = "alp"
      #expect(model.shown.map(\.name) == ["Alps"])
      model.filter = .sharedWithMe
      #expect(model.content == .empty(.noMatch))
      model.clearSearch()
      #expect(model.shown.count == 3)
      model.showGrid(false)
      #expect(!model.isGrid)
    }
    let again = AlbumsModel(desk.ports)
    #expect(again.sort == AlbumSort(.title, reverse: true) && !again.isGrid)
  }

  @Test func aTagNarrowsTheListToItsAlbumsAndThoseOfTheTagsBelowIt() async throws {
    let desk = Desk()
    let trips = PhotoTag(id: id(10), value: "Trips"), ski = PhotoTag(id: id(11), value: "Trips/Ski"), home = PhotoTag(id: id(12), value: "Home")
    desk.tags.answer.set(AlbumTags([trips, ski, home, PhotoTag(id: id(13), value: "Photos only")], [trips.id: [id(2)], ski.id: [id(1)], home.id: [id(3)]]))
    desk.list.set(.ready([makeAlbum(1, "Alps", last: 10), makeAlbum(2, "Lisbon", last: 20), makeAlbum(3, "Garden", role: .editor, last: 30)]))
    try await list(desk) { model in
      try await eventually { model.tagChoices == [home, trips, ski] }
      model.query = "ski"
      #expect(model.shown.map(\.name) == ["Alps"], "the search finds by tag")
      model.query = ""
      model.tag = trips.id
      #expect(model.shown.map(\.name) == ["Lisbon", "Alps"])
      #expect(model.ordered.count == 3, "the Library's shelf shows all")
      model.query = "lisb"
      #expect(model.shown.map(\.name) == ["Lisbon"], "with the search")
      model.show(home.id)
      #expect(model.query.isEmpty && model.shown.map(\.name) == ["Garden"], "led here by a tag, nothing else narrows")
      desk.tags.refuses.set(true)
      #expect(await model.tags.change(id(3), remove: [home.id]) == false)
      #expect(model.tags.on(id(3)) == [home], "a refusal changes nothing")
      desk.tags.refuses.set(false)
      #expect(await model.tags.change(id(3), remove: [home.id]))
      #expect(model.shown.count == 3, "on no album any more, it narrows nothing")
    }
  }

  /// Pinned albums lead under every filter, in the list's search and in grid and list alike, and an album pinned elsewhere moves
  /// up when the list reads it again (`remote_album_service_test.dart`, the design's order).
  @Test func pinnedAlbumsLeadUnderEveryFilterAndInTheSearch() async throws {
    let desk = Desk()
    func pinned(_ album: Album) -> Album {
      var album = album
      album.isPinned = true
      return album
    }
    let alps = pinned(makeAlbum(1, "Alps", role: .editor, last: 10)), sea = makeAlbum(2, "Sea", last: 40)
    let lake = pinned(makeAlbum(3, "Alpine lake", last: 20)), alpaca = makeAlbum(4, "Alpaca", role: .viewer, last: 30)
    desk.list.set(.ready([alps, sea, lake, alpaca]))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      #expect(model.shown.map(\.name) == ["Alpine lake", "Alps", "Sea", "Alpaca"], "the newest photo first, pinned ones before")
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Alpine lake", "Alps", "Alpaca", "Sea"])
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Alps", "Alpine lake", "Sea", "Alpaca"], "turned around, still first")
      model.filter = .mine
      #expect(model.shown.map(\.name) == ["Alpine lake", "Sea"])
      model.filter = .sharedWithMe
      #expect(model.shown.map(\.name) == ["Alps", "Alpaca"])
      model.filter = .all
      model.startSearch()
      model.query = "alp"
      #expect(model.shown.map(\.name) == ["Alps", "Alpine lake", "Alpaca"])
      model.showGrid(!model.isGrid)
      #expect(model.shown.map(\.name) == ["Alps", "Alpine lake", "Alpaca"], "the other view, the same order")
      model.endSearch()
      desk.list.set(.ready([alps, pinned(sea), lake, alpaca]))
      try await eventually("pinned elsewhere, it moves up") { model.shown.map(\.name) == ["Sea", "Alps", "Alpine lake", "Alpaca"] }
    }
  }

  @Test func nothingIsSaidToBeEmptyWhileItMayOnlyNotHaveArrived() async throws {
    let desk = Desk()
    func say(synced: Bool, syncing: Bool = false, online: Bool = true) {
      desk.status.set(AlbumsStatus(AlbumContext(isOnline: online), isSyncing: syncing, hasSynced: synced))
    }
    try await list(desk) { model in
      #expect(model.content == .loading)
      say(synced: false)
      desk.list.set(.ready([]))
      try await eventually { model.content == .empty(.arriving) }
      say(synced: false, online: false)
      try await eventually { model.content == .empty(.unreachable) }
      say(synced: true, syncing: true)
      try await eventually { model.content == .empty(.arriving) }
      say(synced: true)
      try await eventually { model.content == .empty(.none) }
      desk.list.set(.failed)
      try await eventually { model.content == .failed }
      desk.list.set(.ready([makeAlbum(1, "a")]))
      try await eventually { model.content == .albums }
      desk.list.set(.failed)
      try await Task.sleep(for: .milliseconds(20))
      #expect(model.content == .albums, "what was read stays")
      desk.list.set(.loading)
      try await eventually("another account's albums go at once") { model.shown.isEmpty && model.content == .loading }
    }
  }

  @Test func anAlbumThatIsDeletedGoesAtOnceAndComesBackWhenTheServerRefuses() async throws {
    let desk = Desk(), album = makeAlbum(1, "a")
    desk.list.set(.ready([album, makeAlbum(2, "b")]))
    try await list(desk) { model in
      try await eventually { model.shown.count == 2 }
      desk.set {
        $0.error = .forbidden
        $0.holds = true
      }
      let refused = Task { await model.delete(album) }
      try await eventually { model.shown.map(\.name) == ["b"] }
      desk.release()
      #expect(await refused.value == false)
      #expect(Set(model.shown.map(\.name)) == ["a", "b"])
      desk.set { $0.error = nil }
      #expect(await model.delete(album))
      #expect(model.shown.map(\.name) == ["b"])
      #expect(desk.s.withLock { $0.asked } == [.delete(id(1)), .delete(id(1))])
    }
  }

  @Test func withoutTheServerWhatChangesAlbumsIsDisabledAndLookingGoesOn() async throws {
    let desk = Desk()
    desk.list.set(.ready([makeAlbum(1, "a")]))
    try await list(desk) { model in
      try await eventually { model.canCreate == .allowed && !model.shown.isEmpty }
      #expect(model.access(.delete, model.shown[0]) == .allowed)
      #expect(model.access(.delete, makeAlbum(2, "b", role: .editor)) == .hidden)
      desk.status.set(AlbumsStatus(AlbumContext(isOnline: false), hasSynced: true))
      try await eventually { model.canCreate == .offline }
      #expect(model.access(.delete, model.shown[0]) == .offline && model.content == .albums)
      desk.status.set(AlbumsStatus(AlbumContext(readOnly: true), hasSynced: true))
      try await eventually { model.canCreate == .hidden }
    }
  }

  @Test func theStatusIsPutTogetherFromWhatTheAppKnows() async throws {
    let link = LiveValue<ServerLink?>(nil), facts = LiveValue(ServerFacts()), settings = LiveValue(AppSettings()), sync = LiveValue(SyncStatus())
    let seen = Mutex<AlbumsStatus?>(nil)
    let task = Task { for await now in AlbumsPorts.status(link, facts, settings, sync) { seen.withLock { $0 = now } } }
    defer { task.cancel() }
    try await eventually { seen.withLock { $0 } == AlbumsStatus(AlbumContext(isOnline: false)) }
    link.set(ServerLink(address: "x", state: .reachable))
    try await eventually("online") { seen.withLock { $0?.context.isOnline } == true }
    link.set(ServerLink(address: "x", state: .reachable, notThisServer: true))
    try await eventually("another server") { seen.withLock { $0?.context.isOnline } == false }
    settings.update { $0.readOnly = true }
    try await eventually("read only") { seen.withLock { $0?.context.readOnly } == true }
    sync.update {
      $0.isRunning = true
      $0.completedAt = 5
    }
    try await eventually("sync") { seen.withLock { $0.map { $0.isSyncing && $0.hasSynced } } == true }
    facts.set(ServerFacts(version: ServerVersion(5, 12, 0), features: ServerFeatures(syncRequestTypes: ["SharedSpaceAlbumsV1"])))
    try await eventually("facts") { seen.withLock { $0.map { $0.context.canEditorsEdit && $0.context.hasSpaceAlbums } } == true }
  }
}

/// `drift_remote_album_page_test.dart`, `drift_album_options_page_test.dart`, `album_action_test.dart`.
@MainActor
struct AlbumPageModelTests {
  private func page(_ desk: Desk, _ body: @MainActor (AlbumPageModel) async throws -> Void) async throws {
    let model = AlbumPageModel(id(1), desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  @Test func aPageSaysWhatItIsWaitingForAndWhatIsNotThere() async throws {
    let desk = Desk()
    desk.status.set(AlbumsStatus(AlbumContext(), hasSynced: false))
    try await page(desk) { model in
      try await eventually { model.content == .arriving }
      desk.one.set(AlbumDetails(makeAlbum(1, "a")))
      try await eventually { model.content == .loading }
      desk.snapshots.put(days: [])
      try await eventually { model.content == .empty }
      desk.snapshots.put(days: [5, 4])
      try await eventually { model.content == .photos && model.count == 2 }
      desk.snapshots.put(.failed)
      try await Task.sleep(for: .milliseconds(20))
      #expect(model.content == .photos, "what is shown stays")
      desk.one.set(nil)
      try await eventually("deleted elsewhere") { model.content == .gone }
    }
  }

  /// A big album opens with its cover at once: while its photos load, the page has the album and the count
  /// its list had; once they come, it counts its own.
  @Test func whileItsPhotosLoadThePageShowsWhatItsListKnew() async throws {
    let desk = Desk()
    let model = AlbumPageModel(id(1), desk.ports)
    model.known = makeAlbum(1, "Alps", photos: 64_000, last: 10)
    #expect(model.content == .loading)
    #expect(model.album?.name == "Alps" && model.shownCount == 64_000, "the list's album and count, before any read")
    try await running { await model.run() } _: {
      desk.one.set(AlbumDetails(makeAlbum(1, "Alps", photos: 64_000, last: 10)))
      desk.snapshots.put(days: [5, 4])
      try await eventually { model.content == .photos }
      #expect(model.shownCount == 2, "its own photos counted, once they came")
    }
  }

  /// The design's truth table: "Pin album" is offered to the album's owner, and only where the server's feature level is 4 or more,
  /// read the way the app reads it (`AlbumsPorts.status` over the server's facts). Without the server it is disabled; to look at,
  /// it is not there.
  @Test func pinningIsTheOwnersOnAServerOfFeatureLevelFour() async throws {
    let truth: [AlbumRole?: [Int: AlbumAccess]] = [
      .owner: [3: .hidden, 4: .allowed], .editor: [3: .hidden, 4: .hidden], .viewer: [3: .hidden, 4: .hidden], nil: [3: .hidden, 4: .hidden],
    ]
    for (role, byLevel) in truth {
      for (level, expected) in byLevel {
        let desk = Desk()
        let link = LiveValue<ServerLink?>(ServerLink(address: "x", state: .reachable)), settings = LiveValue(AppSettings())
        let facts = LiveValue(ServerFacts(version: ServerVersion(5, 12, 0), features: ServerFeatures(), featureLevel: level))
        let sync = LiveValue(SyncStatus())
        let ports = AlbumsPorts(
          albums: desk, timelines: desk, uploads: desk, settings: desk.settings, status: { AlbumsPorts.status(link, facts, settings, sync) },
          refresh: {})
        desk.one.set(AlbumDetails(makeAlbum(1, "a", role: role)))
        let model = AlbumPageModel(id(1), ports)
        try await running { await model.run() } _: {
          try await eventually("\(String(describing: role)) \(level)") { model.album != nil && model.status.context.isOnline }
          #expect(model.access(.pin) == expected, "\(String(describing: role)) at level \(level)")
          link.set(ServerLink(address: "x", state: .reachable, notThisServer: true))
          try await eventually { !model.status.context.isOnline }
          #expect(model.access(.pin) == (expected == .allowed ? .offline : .hidden), "offline")
          settings.update { $0.readOnly = true }
          try await eventually { model.status.context.readOnly }
          #expect(model.access(.pin) == .hidden, "to look at")
        }
      }
    }
  }

  /// Pinning asks the server for the other state of the album as it is now; a refusal leaves it as it was.
  @Test func pinningAsksForTheOtherStateAndARefusalChangesNothing() async throws {
    let desk = Desk()
    desk.one.set(AlbumDetails(makeAlbum(1, "a")))
    try await page(desk) { model in
      try await eventually { model.album != nil }
      #expect(await model.togglePin() == nil)
      var pinned = makeAlbum(1, "a")
      pinned.isPinned = true
      desk.one.set(AlbumDetails(pinned))
      try await eventually { model.album?.isPinned == true }
      desk.set { $0.error = .validation("No") }
      #expect(await model.togglePin() != nil)
      #expect(model.album?.isPinned == true && !model.isBusy)
      #expect(desk.s.withLock { $0.asked } == [.edit(id(1), AlbumEdit(isPinned: true)), .edit(id(1), AlbumEdit(isPinned: false))])
    }
  }

  @Test func anAlbumThatNeverCameIsGoneOnceEverythingHasArrived() async throws {
    let desk = Desk()
    try await page(desk) { model in try await eventually { model.content == .gone } }
  }

  @Test func turnedAroundAPageBeginsAtItsTopAndOtherwiseItStaysWhereItIs() async throws {
    let desk = Desk()
    desk.one.set(AlbumDetails(makeAlbum(1, "a")))
    var heard: [(Int, Bool)] = []
    try await page(desk) { model in
      model.onIndex = { heard.append(($0.size, $1)) }
      desk.snapshots.put(days: [9, 8, 7])
      try await eventually { heard.contains { $0.0 == 3 } }
      #expect(heard.last?.1 == true, "the first")
      desk.snapshots.put(days: [9, 8, 7, 6])
      try await eventually { heard.last?.0 == 4 }
      #expect(heard.last?.1 == false, "one more")
      #expect(await model.turnAround() == nil)
      #expect(desk.s.withLock { $0.asked } == [.edit(id(1), AlbumEdit(order: .oldestFirst))])
      desk.snapshots.put(days: [5, 6, 7, 8, 9])
      try await eventually { heard.last?.0 == 5 }
      #expect(heard.last?.1 == true, "turned around")
      desk.snapshots.put(days: [5])
      try await eventually { heard.last?.0 == 1 }
      desk.snapshots.put(days: [5, 6])
      try await eventually { heard.last?.0 == 2 }
      #expect(heard.last?.1 == false, "one photo has no direction")
    }
  }

  @Test func aRefusalLeavesThePageAsItWas() async throws {
    let desk = Desk()
    desk.one.set(AlbumDetails(makeAlbum(1, "a")))
    desk.snapshots.put(days: [5])
    desk.set { $0.error = .validation("No") }
    try await page(desk) { model in
      try await eventually { model.content == .photos }
      #expect(await model.delete() != nil)
      #expect(model.content == .photos)
      #expect(await model.leave() != nil)
      #expect(model.content == .photos)
      #expect(await model.turnAround() != nil)
      #expect(model.album?.order == .newestFirst)
      #expect(await model.setCover(RowKey(low: 5)) != nil)
      #expect(!model.isBusy)
    }
  }

  @Test func removingAndTheCoverAreOfWhatTheServerHas() async throws {
    let desk = Desk()
    try await page(desk) { model in
      let removed = await model.remove([RowKey(low: 3), RowKey(low: 1003), RowKey(low: 4)])
      #expect(removed.removed == [id(3), id(4)])
      #expect(desk.s.withLock { $0.removed.map(\.1) } == [[id(3), id(4)]])
      #expect(await model.remove([RowKey(low: 1003)]).removed.isEmpty)
      #expect(desk.s.withLock { $0.removed.count } == 1, "nothing is asked for a photo that is on this device alone")
      #expect(await model.setCover(RowKey(low: 7)) == nil)
      #expect(desk.s.withLock { $0.asked } == [.edit(id(1), AlbumEdit(cover: id(7)))])
      #expect(await model.setCover(RowKey(low: 1007)) != nil)
      #expect(desk.s.withLock { $0.asked.count } == 1)
    }
  }

  @Test func whatIsOfferedFollowsTheRoleOnceItIsKnown() async throws {
    let desk = Desk()
    try await page(desk) { model in
      #expect(model.access(.edit) == .hidden, "while it is not known")
      desk.one.set(AlbumDetails(makeAlbum(1, "a", role: .viewer)))
      try await eventually { model.album?.role == .viewer && model.status.context.isOnline }
      #expect(model.access(.edit) == .hidden && model.access(.addPhotos) == .hidden && model.access(.leave) == .allowed)
      desk.one.set(AlbumDetails(makeAlbum(1, "a", role: .editor)))
      try await eventually { model.access(.edit) == .allowed && model.access(.addPhotos) == .allowed && model.access(.delete) == .hidden }
      desk.one.set(AlbumDetails(makeAlbum(1, "a")))
      try await eventually { model.access(.delete) == .allowed && model.access(.leave) == .hidden }
    }
  }

  /// "Set as album cover" in the viewer over the page and "Change cover" in its menu: to the owner alone, disabled without the
  /// server, hidden in read-only mode, never for a locked photo or one only on this device (`album_action_test.dart`).
  @Test func theCoverIsOfferedToTheOwnerForAPhotoTheServerHas() async throws {
    let desk = Desk()
    let caps = Capabilities([.albumEditors, .spaceAlbums], loaded: true)
    let server = ViewerRow(ref: photo(7), createdAt: 0)
    var locked = server
    locked.visibility = .locked
    let device = ViewerRow(ref: photo(1007, device: true), createdAt: 0)
    try await page(desk) { model in
      #expect(model.coverOffer(server) == .hidden, "while the role is not known")
      for (role, want) in [(AlbumRole.viewer, AlbumAccess.hidden), (.editor, .hidden), (.owner, .allowed)] {
        desk.one.set(AlbumDetails(makeAlbum(1, "a", role: role)))
        try await eventually("\(role)") { model.album?.role == role }
        #expect(model.coverOffer(server) == want, "\(role)")
        #expect(model.access(.setCover) == want, "the menu: \(role)")
      }
      #expect(model.coverOffer(locked) == .hidden && model.coverOffer(device) == .hidden && model.coverOffer(nil) == .hidden)
      desk.status.set(AlbumsStatus(AlbumContext(caps, isOnline: false), hasSynced: true))
      try await eventually("offline") { model.coverOffer(server) == .offline }
      desk.status.set(AlbumsStatus(AlbumContext(caps, readOnly: true), hasSynced: true))
      try await eventually("read-only") { model.coverOffer(server) == .hidden }
      #expect(await model.setCover(asset: id(7)) == nil)
      #expect(desk.s.withLock { $0.asked } == [.edit(id(1), AlbumEdit(cover: id(7)))])
    }
  }

  @Test func uploadsIntoItAreShownCancelledAndCleared() async throws {
    let desk = Desk()
    try await page(desk) { model in
      desk.waiting.set([
        PendingUpload(DeviceKey("a"), name: "a", fraction: 0.5), PendingUpload(DeviceKey("b"), name: "b", isFailed: true, reason: "Too large"),
        PendingUpload(DeviceKey("c"), name: "c", fraction: 2),
      ])
      try await eventually { model.pending.count == 3 }
      let summary = try #require(PendingSummary(model.pending))
      #expect(summary.count == 3 && summary.failed == 1 && summary.fraction == 0.5 && summary.canCancel, "what is more than all counts as all")
      await model.cancelUploads()
      try await eventually { model.pending.map(\.name) == ["b"] }
      #expect(PendingSummary(model.pending)?.canCancel == false)
      await model.clearFailedUploads()
      try await eventually { model.pending.isEmpty }
      #expect(PendingSummary(model.pending) == nil)
    }
  }
}

@MainActor
struct AlbumFormsTests {
  @Test func anAlbumIsMadeOnceWithWhatWasChosen() async throws {
    let desk = Desk(), model = CreateAlbumModel(desk.ports)
    try await running { await model.run() } _: {
      try await eventually { !model.isOffline }
      model.name = "  "
      #expect(!model.canCreate)
      #expect(await model.create() == nil)
      model.name = " Alps "
      model.description = " of snow "
      model.add([photo(1), photo(1001, device: true)])
      model.add([photo(1), photo(2)])
      model.remove(photo(2))
      model.add([photo(3)])
      desk.set {
        $0.created = id(9)
        $0.holds = true
      }
      let first = Task { await model.create() }
      try await eventually { model.isCreating }
      #expect(await model.create() == nil, "a second tap makes no second album")
      desk.release()
      #expect(await first.value?.created == id(9))
      #expect(
        desk.s.withLock { $0.asked }
          == [.create(name: "Alps", description: "of snow", assets: [id(1), id(3)], device: [DeviceKey("1001")])])
    }
  }

  @Test func whatTheServerRefusedStaysTyped() async throws {
    let desk = Desk(), model = CreateAlbumModel(desk.ports, photos: [photo(1)])
    desk.set { $0.error = .unreachable }
    try await running { await model.run() } _: {
      try await eventually { !model.isOffline }
      model.name = "Alps"
      let result = await model.create()
      #expect(result?.error != nil && result?.created == nil)
      #expect(model.name == "Alps" && model.photos == [photo(1)] && model.canCreate)
      desk.status.set(AlbumsStatus(AlbumContext(isOnline: false)))
      try await eventually { !model.canCreate && model.isOffline }
    }
  }

  @Test func onlyWhatWasChangedIsSent() async throws {
    var album = makeAlbum(1, "Alps", description: "snow")
    album.createdAt = 1_700_000_000_123
    var sent: [AlbumEdit] = []
    var error: AppError?
    let model = EditAlbumModel(album) {
      sent.append($0)
      return error
    }
    #expect(!model.hasChanged && model.date == Date(timeIntervalSince1970: 1_700_000_000.123))
    #expect(await model.commit() == nil && sent.isEmpty, "nothing to say")
    model.name = " Alps "
    #expect(!model.hasChanged)
    model.name = ""
    #expect(!model.isNamed)
    let nameless = await model.commit()
    #expect(nameless != nil && sent.isEmpty)
    model.name = "Alps"
    model.description = ""
    error = .forbidden
    #expect(await model.commit() != nil && model.description == "")
    #expect(sent == [AlbumEdit(description: "")], "an empty description clears it")
    error = nil
    model.description = "snow"
    model.date = Date(timeIntervalSince1970: 1_600_000_000)
    #expect(await model.commit() == nil)
    #expect(sent.last == AlbumEdit(createdAt: 1_600_000_000_000))
  }

  @Test func likesAndCommentsShowWhatWasAskedForAndGoBackWhenRefused() async throws {
    let desk = Desk(), model = AlbumOptionsModel(id(1), desk.ports)
    desk.one.set(AlbumDetails(makeAlbum(1, "a")))
    try await running { await model.run() } _: {
      try await eventually { model.details != nil }
      #expect(model.isActivityOn)
      desk.set {
        $0.error = .forbidden
        $0.holds = true
      }
      let task = Task { await model.setActivity(false) }
      try await eventually { !model.isActivityOn }
      desk.release()
      #expect(await task.value != nil)
      #expect(model.isActivityOn)
    }
  }

  @Test func theSpacesAreAskedForByTheOwnerAloneAndLeaveTheListWhenUnlinked() async throws {
    let desk = Desk(), model = AlbumOptionsModel(id(1), desk.ports)
    let one = AlbumSpaceLink(space: id(8), name: "Family", showsInTimeline: true), two = AlbumSpaceLink(space: id(9), name: "Alps", showsInTimeline: false)
    desk.set { $0.links = [one, two] }
    desk.one.set(AlbumDetails(makeAlbum(1, "a", role: .editor)))
    try await running { await model.run() } _: {
      try await eventually { model.details != nil }
      try await Task.sleep(for: .milliseconds(20))
      #expect(desk.s.withLock { $0.linksAsked } == 0 && model.links == nil, "nobody else is told")
      desk.one.set(AlbumDetails(makeAlbum(1, "a")))
      try await eventually { model.links == [one, two] }
      desk.set { $0.error = .forbidden }
      #expect(await model.unlink(one) != nil && model.links == [one, two])
      desk.set { $0.error = nil }
      #expect(await model.unlink(one) == nil && model.links == [two])
      #expect(desk.s.withLock { $0.asked.last } == .unlink(space: id(8), album: id(1)))
      #expect(model.busy.isEmpty)
    }
  }

  @Test func spacesThatCannotBeReadAreLeftOut() async throws {
    let desk = Desk(), model = AlbumOptionsModel(id(1), desk.ports)
    desk.set { $0.isLinksFailing = true }
    desk.one.set(AlbumDetails(makeAlbum(1, "a")))
    try await running { await model.run() } _: {
      try await eventually { desk.s.withLock { $0.linksAsked } > 0 }
      #expect(model.links == nil)
    }
  }

  @Test func whoIsInTheAlbumIsNotInvitedAgain() async throws {
    let desk = Desk(), model = InviteModel(id(1), desk.ports)
    let anna = AlbumUser(id: id(11), name: "Anna", email: "a@x.org"), ben = AlbumUser(id: id(12), name: "Ben", email: "ben@x.org"), zoe = AlbumUser(id: id(13), name: "Zoe")
    desk.set { $0.users = [anna, ben, zoe] }
    var album = makeAlbum(1, "a", role: .editor)
    album.owner = zoe
    desk.one.set(AlbumDetails(album, members: [AlbumMember(anna, .viewer)]))
    await model.read()
    #expect(model.users == [ben], "not the owner either")
    model.query = "BEN@"
    #expect(model.shown == [ben])
    model.query = "q"
    #expect(model.shown.isEmpty)
    let nobody = await model.send()
    #expect(nobody != nil && desk.s.withLock { $0.asked.isEmpty })
    model.toggle(ben)
    model.toggle(anna)
    model.toggle(anna)
    desk.set { $0.error = .validation("Invalid user") }
    #expect(await model.send() != nil && model.chosen == [ben], "who was chosen stays")
    desk.set { $0.error = nil }
    #expect(await model.send() == nil)
    #expect(desk.s.withLock { $0.asked.last } == .addUsers(id(1), [ben.id]))
  }
}

/// `collection_picker_test.dart`, as far as it is about albums.
@MainActor
struct AddToTests {
  private let strings = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

  private func sheet(_ desk: Desk, _ request: AddToRequest, _ body: @MainActor (AddToModel) async throws -> Void) async throws {
    let model = AddToModel(request, desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  @Test func albumsTheUserCannotAddToAreNotOfferedWhateverIsTyped() async throws {
    let desk = Desk()
    desk.list.set(.ready([
      makeAlbum(1, "Mine"), makeAlbum(2, "Edited", role: .editor), makeAlbum(3, "Looked at", role: .viewer), makeAlbum(4, "Unknown", role: nil),
      makeAlbum(5, "Here"),
    ]))
    desk.settings.change { $0.albumSort = .title }
    try await sheet(desk, AddToRequest([photo(1)], inAlbum: id(5))) { model in
      try await eventually { model.albums != nil }
      #expect(model.shown.map(\.name) == ["Edited", "Mine", "Unknown"])
      model.query = "looked"
      #expect(model.shown.isEmpty)
      model.query = "MI"
      #expect(model.shown.map(\.name) == ["Mine"])
    }
  }

  @Test func oneAddAtATimeAndNoneWithoutTheServer() async throws {
    let desk = Desk()
    let album = makeAlbum(1, "a")
    desk.list.set(.ready([album]))
    desk.set { $0.add = AddResult(added: [id(1)]) }
    try await sheet(desk, AddToRequest([photo(1)])) { model in
      try await eventually { model.canAdd }
      desk.set { $0.holds = true }
      let first = Task { await model.add(to: album) }
      try await eventually { model.adding == album.id }
      #expect(await model.add(to: album) == nil)
      desk.release()
      #expect(await first.value == .added(1) && model.adding == nil)
      desk.status.set(AlbumsStatus(AlbumContext(isOnline: false)))
      try await eventually { !model.canAdd }
      #expect(await model.add(to: album) == nil && desk.s.withLock { $0.added.count } == 1)
    }
  }

  @Test func whatIsSaidIsWhatHappened() {
    func message(_ result: AddResult) -> AddMessage { AddMessage(result) }
    #expect(message(AddResult(added: [id(1), id(2)])) == .added(2))
    #expect(message(AddResult(already: [id(1)])) == .already)
    #expect(message(AddResult(added: [id(1)], already: [id(2)])) == .added(1))
    #expect(message(AddResult(uploading: [DeviceKey("a")])) == .uploading(1))
    #expect(message(AddResult(added: [id(1)], uploading: [DeviceKey("a"), DeviceKey("b")])) == .uploading(2))
    #expect(message(AddResult(failed: [id(1): .forbidden, id(2): .gone], left: [photo(1), photo(2)], error: .forbidden)) == .refused(2))
    #expect(message(AddResult(failed: [id(1): .unreachable], left: [photo(1)], error: .unreachable)) == .failed)
    #expect(message(AddResult(added: [id(1)], failed: [id(2): .forbidden], left: [photo(2)], error: .forbidden)) == .partly(1, of: 2))
    #expect(message(AddResult(left: [photo(1001, device: true)], error: .gone)) == .notUploaded)
    #expect(message(AddResult(added: [id(1)], left: [photo(1001, device: true)], error: .gone)) == .notUploaded)
    // Nothing that failed lets the selection go, and nothing that failed sounds like success.
    for (message, done) in [
      (AddMessage.added(1), true), (.already, true), (.uploading(1), true), (.partly(1, of: 2), false), (.refused(1), false), (.notUploaded, false),
      (.failed, false),
    ] { #expect(message.isDone == done, "\(message)") }
  }

  @Test func theWordsNameTheAlbumWhereThePageDoesNot() {
    #expect(AddMessage.added(2).text(strings, album: "Alps") == "Added to Alps")
    #expect(AddMessage.added(2).text(strings, album: nil) == "Added 2 assets to the album")
    #expect(AddMessage.already.text(strings, album: "Alps") == "Already in Alps")
    #expect(AddMessage.partly(1, of: 3).text(strings, album: nil) == "Added 1 out of 3 assets to the album")
    #expect(AddMessage.refused(1).text(strings, album: "Alps") == "Asset cannot be added to the album")
    #expect(AddMessage.uploading(1).text(strings, album: "Alps") == "1 photo is uploaded first and then added")
  }
}

@MainActor
struct PhotoPickerTests {
  @Test func whatIsThereIsLockedBeforeAnyPhotoCanBeTapped() async throws {
    let desk = Desk()
    desk.set { $0.rows = [RowKey(low: 1)] }
    desk.snapshots.put(days: [9, 8, 7])
    let model = PhotoPickerModel(desk.ports) { (try? await desk.rows(of: id(1))) ?? [] }
    var lockedAtFirst: Set<RowKey>?
    model.onIndex = { index, _ in if index.size > 0, lockedAtFirst == nil { lockedAtFirst = model.locked } }
    try await running { await model.run() } _: {
      try await eventually { model.content == .photos }
      #expect(lockedAtFirst == [RowKey(low: 1)])
      let refs = await model.refs([RowKey(low: 2), RowKey(low: 0), RowKey(low: 1), RowKey(low: 77)])
      #expect(refs.map(\.row.low) == [0, 2], "in the order of the timeline, without what is locked or gone")
      desk.snapshots.put(days: [])
      try await eventually { model.content == .empty }
    }
  }
}

/// What a grid does with locked photos: they carry a check and are never taken in.
struct LockedSelectionTests {
  private let index = TimelineIndex(IndexSnapshot(version: 1, keysLow: (0..<20).map { Int64($0) }, days: (0..<20).map { Int32(100 - $0 / 5) }, colors: .init(repeating: 0, count: 20), flags: .init(repeating: 0, count: 20)))
  private func key(_ n: Int64) -> RowKey { RowKey(low: n) }

  @Test func noWayTakesOneIn() {
    var s = GridSelection()
    s.locked = [key(2), key(3)]
    #expect(s.toggle(key(2)).isEmpty && s.set(key(3), true).isEmpty && s.chosen.isEmpty)
    #expect(Set(s.toggle(0..<5, index)) == [key(0), key(1), key(4)])
    #expect(s.toggle(0..<5, index).count == 3 && s.chosen.isEmpty, "a day is whole without those")
    s.all(index)
    #expect(s.chosen.count == 18 && s.chosen.isDisjoint(with: s.locked))
    _ = s.clear()
    _ = s.begin(0, on: true, index)
    _ = s.sweep(to: 4, index)
    s.end()
    #expect(s.chosen == [key(0), key(1), key(4)])
  }

  @Test func whatBecomesLockedIsNotSelectedAnyMore() {
    var s = GridSelection()
    _ = s.toggle(0..<3, index)
    s.locked = [key(1)]
    #expect(s.chosen == [key(0), key(2)])
  }
}
