import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureSpaces
@testable import UITimeline

private func id(_ n: UInt64) -> RemoteId { RemoteId(high: 3, low: n) }
private let me = id(100), space = id(1)
private let trips = id(50), year = id(51), empty = id(52)

private func album(_ n: UInt64, _ name: String, folder: RemoteId? = nil, linked: Int64 = 0, shown: Bool = true, role: AlbumRole? = nil) -> SpaceAlbum {
  var album = SpaceAlbum(id: id(n), name: name)
  album.folder = folder
  album.linkedAt = linked
  album.showsInSpace = shown
  album.role = role
  return album
}

private let folders = [
  SpaceAlbumFolder(id: trips, name: "Trips"), SpaceAlbumFolder(id: year, name: "2024", parent: trips), SpaceAlbumFolder(id: empty, name: "Archive"),
]

/// A space, its albums and its folders as a test says; what was asked is kept. `holds` keeps the server from answering.
private final class Desk: SpacesPort, SpaceAlbumsPort, TimelinePort, CollectionUploads {
  struct State {
    var asked: [String] = []
    var error: AppError?
    var holds = false
    var held: [CheckedContinuation<Void, Never>] = []
    var linkable: [Album] = []
    var created: RemoteId?
    var wasMade = false
  }

  let s = Mutex(State())
  let one = LiveValue<Space?>(nil)
  let list = LiveValue(SpacesState.loading)
  let content = LiveValue(SpaceAlbumsState.loading)
  let status: LiveValue<SpacesStatus>
  let settings = AppSettingsPort(Memory())
  let hasTimelineSpace = LiveValue<Bool?>(false)

  init(_ capabilities: Set<Capability> = [.sharedSpaces, .spaceAlbums, .spaceAlbumFolders, .spaceAlbumHiding], online: Bool = true) {
    status = LiveValue(SpacesStatus(SpaceContext(Capabilities(capabilities, loaded: true), isOnline: online), hasSynced: true))
  }

  final class Memory: SettingsStore {
    private let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  func ports(albums: Bool = true) -> SpacesPorts {
    SpacesPorts(
      spaces: self, timelines: self, uploads: self, settings: settings, viewer: { me }, status: { [status] in status.values() }, sync: {},
      spaceAlbums: albums ? self : nil
    )
  }

  func role(_ role: SpaceRole?) {
    var value = Space(id: id(1), name: "Family", createdBy: id(99))
    value.role = role
    one.set(role == nil ? nil : value)
  }

  var asked: [String] { s.withLock { $0.asked } }

  private func answer(_ what: String) async -> AppError? {
    s.withLock { $0.asked.append(what) }
    if s.withLock({ $0.holds }) { await withCheckedContinuation { c in s.withLock { $0.held.append(c) } } }
    return s.withLock { $0.error }
  }

  func release() {
    let held = s.withLock { s in
      defer { s.held = [] }
      s.holds = false
      return s.held
    }
    held.forEach { $0.resume() }
  }

  // SpacesPort
  func spaces() -> AsyncStream<SpacesState> { list.values() }
  func space(_: RemoteId) -> AsyncStream<Space?> { one.values() }
  func albums(of _: RemoteId) -> AsyncStream<[SpaceAlbumCard]> { AsyncStream { $0.finish() } }
  func rows(of _: RemoteId) async throws -> Set<RowKey> { [] }
  func users() async throws -> [AlbumUser] { [] }
  func refs(_ rows: [RowKey]) async throws -> [AssetRef] { rows.map { AssetRef(row: $0, remote: id(UInt64($0.low)))! } }
  func refresh(_: RemoteId?) async -> AppError? { nil }
  func start(_: SpaceChange) -> Task<SpaceResult, Never> { Task { SpaceResult() } }
  func add(_: [AssetRef], to _: RemoteId) -> Task<AddResult, Never> { Task { AddResult() } }
  func remove(_: [RemoteId], from _: RemoteId) -> Task<SpaceRemoval, Never> { Task { SpaceRemoval() } }

  // SpaceAlbumsPort
  func albums(of _: RemoteId) -> AsyncStream<SpaceAlbumsState> { content.values() }
  func linkable(into _: RemoteId) async throws -> [Album] { s.withLock { $0.linkable } }
  func rows(inAlbum _: RemoteId) async throws -> Set<RowKey> { [] }

  func start(_ change: SpaceAlbumChange) -> Task<SpaceAlbumResult, Never> {
    Task {
      let error = await answer(change.name)
      return s.withLock { SpaceAlbumResult(error: error, linked: error == nil ? [id(9)] : [], created: $0.created, wasMade: $0.wasMade) }
    }
  }

  func add(_ photos: [AssetRef], to _: RemoteId, in _: RemoteId) -> Task<AddResult, Never> {
    Task {
      let error = await answer("add")
      return error == nil ? AddResult(added: photos.compactMap(\.remote)) : AddResult(left: photos, error: error)
    }
  }

  func remove(_ assets: [RemoteId], from _: RemoteId) -> Task<RemoveResult, Never> {
    Task {
      let error = await answer("remove")
      return error == nil ? RemoveResult(removed: assets) : RemoveResult(error: error)
    }
  }

  // TimelinePort, CollectionUploads
  func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope: scope) }
  func facts(_: [RowKey]) async throws -> [RowKey: PhotoFacts] { [:] }
  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of _: RemoteId) async throws -> RowKey? { nil }
  func request(_ files: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> { Set(files) }
  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { AsyncStream { $0.finish() } }
  func cancel(into _: CollectionTarget) async {}
  func clearFailed(into _: CollectionTarget) async {}

  /// An album with no photos.
  private struct Source: TimelineSource {
    let scope: TimelineScope
    func states() -> AsyncStream<TimelineState> {
      AsyncStream { $0.yield(.ready(IndexSnapshot(version: 1, keysLow: [], days: [], colors: [], flags: []))) }
    }

    func refresh() {}
  }
}

@MainActor
private func running(_ work: @escaping @MainActor () async -> Void, _ body: @MainActor () async throws -> Void) async throws {
  let task = Task { await work() }
  defer { task.cancel() }
  try await body()
}

private struct TookTooLong: Error {}

@MainActor
private func eventually(_ what: String = "", _ fits: @MainActor () -> Bool) async throws {
  let end = ContinuousClock.now + .seconds(20)
  while !fits() {
    if ContinuousClock.now > end {
      Issue.record("never: \(what)")
      throw TookTooLong()
    }
    try await Task.sleep(for: .milliseconds(1))
  }
}

/// AppError is not Equatable: it may carry any error.
private func same(_ a: AppError?, _ b: AppError?) -> Bool { String(describing: a) == String(describing: b) }

private let strings = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

/// A space's albums and their folders: `space_albums_page_test.dart`, `space_album_folder_card_test.dart`,
/// `space_album_empty_state_test.dart`, `space_albums_shelf_test.dart`.
@MainActor
struct SpaceAlbumsModelTests {
  private func level(_ desk: Desk, folder: RemoteId? = nil, _ body: @MainActor (SpaceAlbumsModel) async throws -> Void) async throws {
    let model = SpaceAlbumsModel(space, folder: folder, desk.ports())
    try await running { await model.run() } _: { try await body(model) }
  }

  private let three = SpaceAlbumsContent(
    albums: [album(1, "Summer", linked: 3), album(2, "Birthdays", linked: 5), album(3, "Hikes", folder: trips, linked: 1),
             album(4, "Alps", folder: year, linked: 2)],
    folders: folders
  )

  @Test func aLevelShowsItsFoldersAboveItsAlbumsInTheChosenOrderWhichStays() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.shown == .level }
      #expect(model.level.folders.map(\.name) == ["Archive", "Trips"], "folders by name, the top ones only")
      #expect(model.level.albums.map(\.name) == ["Birthdays", "Summer"], "recently linked first, as the Flutter app starts")
      model.choose(.name)
      #expect(model.level.albums.map(\.name) == ["Birthdays", "Summer"])
      model.choose(.name)
      #expect(model.level.albums.map(\.name) == ["Summer", "Birthdays"] && model.level.folders.map(\.name) == ["Trips", "Archive"], "turned around")
      #expect(desk.settings.value.spaceAlbumSort == .name && desk.settings.value.spaceAlbumSortReverse, "kept")
      #expect(model.summaries[trips]?.count == 2, "a folder counts what is below it at any depth")
      #expect(model.countLine(strings) == "2 albums")
    }
    try await level(desk, folder: trips) { model in
      try await eventually { model.shown == .level }
      #expect(model.title == "Trips" && model.level.folders.map(\.name) == ["2024"] && model.level.albums.map(\.name) == ["Hikes"])
    }
  }

  @Test func searchLooksThroughTheWholeSpaceAndSaysWhereEachAlbumIs() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(three))
    try await level(desk, folder: empty) { model in
      try await eventually { model.content != nil }
      model.query = " alp "
      #expect(model.shown == .hits && model.hits.map(\.album.name) == ["Alps"] && model.hits.first?.path == ["Trips", "2024"])
      #expect(model.countLine(strings) == "1 of 4 · matches \"alp\"")
      model.query = "zzz"
      #expect(model.shown == .noMatch)
      model.query = ""
      #expect(model.shown == .folderEmpty, "this folder is empty, not the space")
    }
  }

  @Test func anEmptySpaceOffersALinkToEditorsOnly() async throws {
    for (role, canLink) in [(SpaceRole.owner, true), (.editor, true), (.viewer, false)] {
      let desk = Desk()
      desk.role(role)
      desk.content.set(.ready(SpaceAlbumsContent()))
      try await level(desk) { model in
        try await eventually { model.shown == .spaceEmpty && model.role == role }
        model.query = "x"
        #expect(model.shown == .spaceEmpty, "nothing to search is not a search that found nothing")
        #expect((model.access(.link) == .allowed) == canLink, "\(role)")
      }
    }
  }

  @Test func showingInTheSpaceTurnsAtOnceAndBackWhenTheServerRefuses() async throws {
    let desk = Desk()
    desk.role(.editor)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.content != nil && model.role == .editor }
      let summer = try #require(model.level.albums.first { $0.name == "Summer" })
      desk.s.withLock {
        $0.holds = true
        $0.error = .forbidden
      }
      let task = Task { await model.toggleShown(summer) }
      try await eventually { !desk.asked.isEmpty }
      #expect(!model.showsInSpace(summer) && model.busy.contains(summer.id), "at once, and its controls wait")
      desk.release()
      #expect(same(await task.value, .forbidden))
      #expect(model.showsInSpace(summer) && model.busy.isEmpty, "put back")
      desk.s.withLock { $0.error = nil }
      #expect(await model.toggleShown(summer) == nil)
      #expect(!model.showsInSpace(summer), "kept until the sync says so")
      var now = three
      now.albums[0].showsInSpace = false
      desk.content.set(.ready(now))
      try await eventually { model.level.albums.first { $0.name == "Summer" }?.showsInSpace == false }
      #expect(model.level.albums.first { $0.name == "Summer" }.map(model.showsInSpace) == false, "the override is gone, the sync says it")
    }
  }

  /// #1461: any member's own choice, and nothing of the space's photos turns with it.
  @Test func hidingFromTheViewersTimelineTurnsAtOnceAndBackWhenTheServerRefuses() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.content != nil && model.role == .viewer }
      let summer = try #require(model.level.albums.first { $0.name == "Summer" })
      desk.s.withLock {
        $0.holds = true
        $0.error = .forbidden
      }
      let task = Task { await model.toggleMine(summer) }
      try await eventually { !desk.asked.isEmpty }
      #expect(model.isHiddenFromMyTimeline(summer) && model.busy.contains(summer.id), "at once, and its controls wait")
      #expect(model.showsInSpace(summer), "for the viewer alone")
      desk.release()
      #expect(same(await task.value, .forbidden))
      #expect(!model.isHiddenFromMyTimeline(summer) && model.busy.isEmpty, "put back")
      desk.s.withLock { $0.error = nil }
      #expect(await model.toggleMine(summer) == nil)
      #expect(model.isHiddenFromMyTimeline(summer), "kept until the sync says so")
      var now = three
      for i in now.albums.indices where now.albums[i].name == "Summer" { now.albums[i].isHiddenFromMyTimeline = true }
      desk.content.set(.ready(now))
      try await eventually { model.level.albums.first { $0.name == "Summer" }?.isHiddenFromMyTimeline == true }
      let synced = try #require(model.level.albums.first { $0.name == "Summer" })
      #expect(await model.toggleMine(synced) == nil && !model.isHiddenFromMyTimeline(synced), "and shown again")
    }
  }

  @Test func aServerThatCannotHideOneAlbumOffersNothingOfIt() async throws {
    let desk = Desk([.sharedSpaces, .spaceAlbums, .spaceAlbumFolders])
    desk.role(.owner)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.content != nil && model.role == .owner }
      let first = try #require(model.content?.albums.first)
      #expect(model.access(.showInMyTimeline, first) == .hidden && model.access(.showInSpace, first) == .allowed)
      #expect(same(await model.toggleMine(first), .forbidden) && desk.asked.isEmpty)
    }
  }

  /// Every control of the page for every role, online and not: the model asks the server only for what is offered.
  @Test func nothingIsAskedThatIsNotOffered() async throws {
    // Owner, editor, viewer, viewer who owns the album: `a` asked of the server.
    let table: [(String, String)] = [
      ("createFolder", "aa--"), ("renameFolder", "aa--"), ("moveFolder", "aa--"), ("deleteFolder", "aa--"), ("moveAlbum", "aa--"),
      ("createAlbum", "aa--"), ("link", "aa--"), ("unlink", "aa-a"), ("showInSpace", "aa--"), ("showInMyTimeline", "aaaa"),
    ]
    let roles: [(SpaceRole, AlbumRole?)] = [(.owner, nil), (.editor, nil), (.viewer, nil), (.viewer, .owner)]
    for online in [true, false] {
      for (column, (role, albumRole)) in roles.enumerated() {
        let desk = Desk(online: online)
        desk.role(role)
        var content = three
        content.albums[0].role = albumRole
        desk.content.set(.ready(content))
        try await level(desk) { model in
          try await eventually { model.content != nil && model.role == role }
          let mine = try #require(model.content?.albums.first)
          let folder = folders[0]
          var errors: [String: AppError?] = [:]
          errors["createFolder"] = await model.createFolder("New").error
          errors["renameFolder"] = await model.renameFolder(folder, to: "New").error
          errors["moveFolder"] = await model.moveFolder(folder, to: nil).error
          errors["deleteFolder"] = await model.deleteFolder(folder).error
          errors["moveAlbum"] = await model.moveAlbum(mine, to: trips).error
          errors["createAlbum"] = await model.createAlbum("New").error
          errors["link"] = await model.link([id(9)]).error
          errors.updateValue(await model.unlink(mine), forKey: "unlink")
          errors.updateValue(await model.toggleShown(mine), forKey: "showInSpace")
          errors.updateValue(await model.toggleMine(mine), forKey: "showInMyTimeline")
          for (call, row) in table {
            let offered = Array(row)[column] == "a"
            let asked = desk.asked.contains(call)
            #expect(asked == (offered && online), "\(call) as \(role) / \(String(describing: albumRole)), online \(online)")
            if !asked, case .some(.some(let error)) = errors[call] {
              let expected: AppError = offered ? .offline : .forbidden
              #expect(same(error, expected), "\(call): disabled offline, refused here otherwise")
            }
          }
        }
      }
    }
  }

  @Test func aServerWithoutFoldersShowsEveryAlbumAtTheTopAndOffersNoFolder() async throws {
    let desk = Desk([.sharedSpaces, .spaceAlbums])
    desk.role(.owner)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.content != nil && model.role == .owner }
      #expect(model.level.folders.isEmpty && model.level.albums.count == 4, "what an older sync left in folders is at the top")
      #expect(model.access(.manageFolders) == .hidden && model.access(.moveAlbum) == .hidden && model.access(.link) == .allowed)
      #expect(model.destinations(moving: nil).count == 1)
    }
  }

  @Test func anOlderServerWithoutAlbumsInSpacesOffersNothingAndFailsNothing() async throws {
    let desk = Desk([.sharedSpaces])
    desk.role(.owner)
    try await level(desk) { model in
      try await eventually { model.role == .owner }
      for operation in SpaceAlbumOperation.allCases { #expect(model.access(operation) == .hidden) }
    }
    let without = SpaceAlbumsModel(space, desk.ports(albums: false))
    await without.run()
    #expect(without.state == .loading && !without.isGone, "without the port nothing is read and nothing goes wrong")
  }

  @Test func aFolderThatGoesClosesItsPageButNotOnTheFirstAnswer() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(SpaceAlbumsContent(albums: three.albums, folders: [])))
    try await level(desk, folder: trips) { model in
      try await eventually { model.content != nil }
      #expect(!model.isGone, "the sync may not have brought it yet")
      desk.content.set(.ready(three))
      try await eventually { model.title == "Trips" }
      desk.content.set(.ready(SpaceAlbumsContent(albums: three.albums, folders: [folders[2]])))
      try await eventually("gone") { model.isGone }
    }
  }

  /// U-11: a page under others closes when it is in front again, never while it is covered.
  @Test func aPageUnderOthersClosesWhenItIsInFrontAgain() {
    var front = CloseWhenGone()
    let first = front.appeared()
    #expect(!first)
    let now = front.gone()
    #expect(now, "in front: at once")
    var buried = CloseWhenGone()
    _ = buried.appeared()
    buried.disappeared()
    let covered = buried.gone()
    #expect(!covered, "covered: not now")
    let again = buried.appeared()
    #expect(again, "in front again: now")
  }

  @Test func destinationsAreTheTopAndEveryFolderButTheOneMovedAndWhatIsBelowIt() async throws {
    let desk = Desk()
    desk.role(.editor)
    desk.content.set(.ready(three))
    try await level(desk) { model in
      try await eventually { model.content != nil }
      #expect(model.destinations(moving: nil).map { "\($0.depth) \($0.folder?.name ?? "top")" } == ["0 top", "1 Archive", "1 Trips", "2 2024"])
      #expect(model.destinations(moving: trips).map { $0.folder?.name ?? "top" } == ["top", "Archive"], "not into itself or below")
    }
  }
}

/// An album of a space reached from it: `space_album_detail_page_test.dart`, `space_album_kebab_test.dart`,
/// `space_album_bottom_sheet_test.dart`.
@MainActor
struct SpaceAlbumPageModelTests {
  private func page(_ desk: Desk, _ body: @MainActor (SpaceAlbumPageModel) async throws -> Void) async throws {
    let model = SpaceAlbumPageModel(space, album: id(1), desk.ports())
    try await running { await model.run() } _: { try await body(model) }
  }

  @Test func theKebabFollowsTheSpaceRoleAndTheAlbumsOwner() async throws {
    // Space owner, editor, viewer; viewer who owns the album; viewer who edits it. Add, show in space, unlink.
    let cases: [(SpaceRole, AlbumRole?, add: Bool, show: Bool, unlink: Bool)] = [
      (.owner, nil, true, true, true), (.editor, nil, true, true, true), (.viewer, nil, false, false, false), (.viewer, .owner, true, false, true),
      (.viewer, .editor, true, false, false),
    ]
    for (role, albumRole, add, show, unlink) in cases {
      let desk = Desk()
      desk.role(role)
      desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer", role: albumRole)])))
      try await page(desk) { model in
        try await eventually { model.current != nil && model.spaceValue?.role == role }
        #expect((model.access(.addPhotos) == .allowed) == add, "add as \(role) \(String(describing: albumRole))")
        #expect((model.access(.removePhotos) == .allowed) == add)
        #expect((model.access(.showInSpace) == .allowed) == show, "show as \(role) \(String(describing: albumRole))")
        #expect(model.access(.showInMyTimeline) == .allowed, "any member's own timeline, as \(role)")
        #expect((model.access(.unlink) == .allowed) == unlink, "unlink as \(role) \(String(describing: albumRole))")
        if !add {
          #expect(same(await model.add([AssetRef(row: RowKey(low: 1), remote: id(5))!]).error, .forbidden))
          #expect(same(await model.remove([RowKey(low: 1)]).error, .forbidden))
          #expect(desk.asked.isEmpty, "a viewer's add or remove is never sent")
        }
      }
    }
  }

  @Test func unlinkingClosesThePageOnlyWhenTheServerHasDoneIt() async throws {
    let desk = Desk()
    desk.role(.editor)
    desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer")])))
    try await page(desk) { model in
      try await eventually { model.current != nil && model.spaceValue != nil }
      desk.s.withLock { $0.error = .unreachable }
      #expect(same(await model.unlink(), .unreachable))
      #expect(!model.isGone && model.content != .gone, "it stays when the server says no")
      desk.s.withLock { $0.error = nil }
      #expect(await model.unlink() == nil)
      #expect(model.isGone && model.content == .gone)
    }
  }

  @Test func itClosesWhenTheAlbumLeavesTheSpaceElsewhere() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer")])))
    try await page(desk) { model in
      try await eventually { model.current != nil }
      desk.content.set(.ready(SpaceAlbumsContent()))
      try await eventually { model.isGone }
    }
  }

  @Test func hidingInTheSpaceTurnsAtOnceAndBack() async throws {
    let desk = Desk()
    desk.role(.owner)
    desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer")])))
    try await page(desk) { model in
      try await eventually { model.current != nil && model.spaceValue != nil }
      desk.s.withLock {
        $0.holds = true
        $0.error = .forbidden
      }
      let task = Task { await model.toggleShown() }
      try await eventually { !desk.asked.isEmpty }
      #expect(!model.showsInSpace)
      desk.release()
      _ = await task.value
      #expect(model.showsInSpace)
    }
  }

  @Test func hidingFromTheViewersTimelineTurnsAtOnceAndBack() async throws {
    let desk = Desk()
    desk.role(.viewer)
    desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer")])))
    try await page(desk) { model in
      try await eventually { model.current != nil && model.spaceValue != nil }
      desk.s.withLock {
        $0.holds = true
        $0.error = .forbidden
      }
      let task = Task { await model.toggleMine() }
      try await eventually { !desk.asked.isEmpty }
      #expect(model.isHiddenFromMyTimeline && model.showsInSpace)
      desk.release()
      _ = await task.value
      #expect(!model.isHiddenFromMyTimeline)
      #expect(desk.asked == ["showInMyTimeline"])
    }
  }

  @Test func offlineTheControlsAreThereAndDisabled() async throws {
    let desk = Desk(online: false)
    desk.role(.editor)
    desk.content.set(.ready(SpaceAlbumsContent(albums: [album(1, "Summer")])))
    try await page(desk) { model in
      try await eventually { model.current != nil && model.spaceValue != nil }
      for operation in [SpaceAlbumOperation.addPhotos, .showInSpace, .showInMyTimeline, .unlink] { #expect(model.access(operation) == .offline) }
      #expect(same(await model.toggleShown(), .offline) && model.showsInSpace, "nothing turns without the server")
      #expect(desk.asked.isEmpty)
    }
  }
}

/// Linking from the space and from the album: `space_link_album_page_test.dart`, `space_albums_link_wiring_test.dart`.
@MainActor
struct SpaceAlbumLinkingTests {
  @Test func thePickerOffersWhatThePortSaysAndKeepsTheOrderOfChoosing() async {
    let desk = Desk()
    var a = Album(id: id(7), name: "Dolomites"), b = Album(id: id(8), name: "Lisbon")
    a.role = .owner
    b.role = .editor
    desk.s.withLock { $0.linkable = [a, b] }
    let model = LinkAlbumsModel(space, folder: trips, desk.ports())
    await model.load()
    #expect(model.shown.map(\.name) == ["Dolomites", "Lisbon"])
    model.query = "LIS"
    #expect(model.shown.map(\.name) == ["Lisbon"])
    model.toggle(id(8))
    model.toggle(id(7))
    model.toggle(id(9))
    model.toggle(id(9))
    #expect(model.chosen == [id(8), id(7)])
  }

  @Test func fromAnAlbumOnlySpacesTheViewerEditsAreOfferedAndARefusalIsSaid() async throws {
    let desk = Desk()
    var family = Space(id: space, name: "Family", createdBy: id(99)), club = Space(id: id(2), name: "Club", createdBy: id(99))
    family.role = .editor
    club.role = .viewer
    desk.list.set(.ready([club, family]))
    let model = LinkToSpaceModel(id(7), desk.ports())
    try await running { await model.run() } _: {
      try await eventually { !model.spaces.isEmpty }
      #expect(model.spaces.map(\.name) == ["Family"])
      #expect(same(await model.link(to: club), .forbidden) && desk.asked.isEmpty, "never sent")
      desk.s.withLock { $0.error = .validation("Not found or no album.update access") }
      #expect(await model.link(to: family) != nil)
      #expect(desk.asked == ["link"])
    }
  }

  @Test func whatIsSaidAfterAChangeIsWhatTheServerSaid() {
    func key(_ act: SpaceAlbumWords.Act, _ result: SpaceAlbumResult, shown: Bool = true) -> String? {
      SpaceAlbumWords.key(act, result, shown: shown).map { strings($0, ["count": .number(1), "query": .text("")]) }
    }
    #expect(key(.createFolder, SpaceAlbumResult()) == nil, "it shows by itself")
    #expect(key(.createFolder, SpaceAlbumResult(error: .validation("A folder with that name already exists here")))
      == "A folder with that name already exists here")
    #expect(key(.renameFolder, SpaceAlbumResult(error: .validation("Folder nesting is limited to 10 levels (this would be 11)")))
      == "Folders can only be nested 10 levels deep")
    #expect(key(.createFolder, SpaceAlbumResult(error: .validation("A space is limited to 500 folders"))) == "This space has reached its folder limit")
    #expect(key(.deleteFolder, SpaceAlbumResult(error: .unreachable)) == "Unable to delete folder")
    #expect(key(.createAlbum, SpaceAlbumResult(error: .unreachable)) == "Unable to create album")
    #expect(key(.createAlbum, SpaceAlbumResult(error: .unreachable, wasMade: true)) == "Album created, but could not be linked to this space")
    #expect(key(.toggle, SpaceAlbumResult(), shown: false) == "Album hidden from timeline")
    #expect(key(.unlink, SpaceAlbumResult(error: .offline)) == "Changes need the server")
    #expect(key(.link, SpaceAlbumResult()) == "Album linked")
  }
}
