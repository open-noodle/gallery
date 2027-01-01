import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
@testable import FeatureSpaces
@testable import UITimeline

private func id(_ n: UInt64) -> RemoteId { RemoteId(high: 2, low: n) }
private let me = id(100), anna = id(101), ben = id(102)

private func person(_ user: RemoteId, _ name: String) -> AlbumUser { AlbumUser(id: user, name: name) }

private func makeSpace(
  _ n: UInt64, _ name: String, role: SpaceRole? = .owner, photos: Int = 1, members: [SpaceMember] = [], activity: Int64? = nil, news: Int? = nil,
  contributor: String? = nil, management: MemberManagement? = nil, createdBy: RemoteId = anna
) -> Space {
  var space = Space(id: id(n), name: name, createdBy: createdBy, createdAt: Int64(n), updatedAt: Int64(n))
  space.role = role
  space.photos = photos
  space.members = members
  space.lastActivityAt = activity
  space.newPhotos = news
  space.lastContributor = contributor
  space.management = management
  return space
}

private func photo(_ n: Int64, device: Bool = false) -> AssetRef {
  AssetRef(row: RowKey(low: n), remote: device ? nil : id(UInt64(n)), device: device ? DeviceKey("\(n)") : nil)!
}

/// Spaces, timelines and uploads a test says; what was asked is kept. `holds` keeps the server from answering.
private final class Desk: SpacesPort, TimelinePort, CollectionUploads {
  struct State {
    var asked: [SpaceChange] = []
    var added: [(RemoteId, [AssetRef])] = []
    var removed: [(RemoteId, [RemoteId])] = []
    var refreshed: [RemoteId?] = []
    var holdsRefresh = false
    var error: AppError?
    var done: [RemoteId] = []
    var created: RemoteId?
    var add = AddResult()
    var removal = SpaceRemoval()
    var users: [AlbumUser] = []
    var facts: [RowKey: PhotoFacts] = [:]
    var held: [CheckedContinuation<Void, Never>] = []
    var holds = false
  }

  let s = Mutex(State())
  let list = LiveValue(SpacesState.loading)
  let one = LiveValue<Space?>(nil)
  let shelf = LiveValue<[SpaceAlbumCard]>([])
  let waiting = LiveValue<[PendingUpload]>([])
  let status = LiveValue(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces, .spaceAlbums], loaded: true)), hasSynced: true))
  let snapshots = Feed()
  let hasTimelineSpace = LiveValue<Bool?>(false)
  let settings = AppSettingsPort(Memory())
  let viewer = Mutex<RemoteId?>(me)

  final class Memory: SettingsStore {
    private let text = Mutex<String?>(nil)
    func read() -> String? { text.withLock { $0 } }
    func write(_ new: String) { text.withLock { $0 = new } }
  }

  var ports: SpacesPorts {
    SpacesPorts(
      spaces: self, timelines: self, uploads: self, settings: settings, viewer: { [self] in self.viewer.withLock { $0 } },
      status: { [status] in status.values() }, sync: {}
    )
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

  func spaces() -> AsyncStream<SpacesState> { list.values() }
  func space(_: RemoteId) -> AsyncStream<Space?> { one.values() }
  func albums(of _: RemoteId) -> AsyncStream<[SpaceAlbumCard]> { shelf.values() }
  func rows(of _: RemoteId) async throws -> Set<RowKey> { [RowKey(low: 7)] }
  func users() async throws -> [AlbumUser] { s.withLock { $0.users } }
  func refs(_ rows: [RowKey]) async throws -> [AssetRef] { rows.map { photo($0.low, device: $0.low >= 1000) } }

  func refresh(_ space: RemoteId?) async -> AppError? {
    let waits = s.withLock {
      $0.refreshed.append(space)
      return $0.holdsRefresh
    }
    if waits { await withCheckedContinuation { c in s.withLock { $0.held.append(c) } } }
    return nil
  }

  func start(_ change: SpaceChange) -> Task<SpaceResult, Never> {
    Task {
      s.withLock { $0.asked.append(change) }
      await answer()
      return s.withLock { SpaceResult(error: $0.error, created: $0.created, done: $0.done) }
    }
  }

  func add(_ photos: [AssetRef], to space: RemoteId) -> Task<AddResult, Never> {
    Task {
      s.withLock { $0.added.append((space, photos)) }
      await answer()
      return s.withLock { $0.add }
    }
  }

  func remove(_ assets: [RemoteId], from space: RemoteId) -> Task<SpaceRemoval, Never> {
    Task {
      s.withLock { $0.removed.append((space, assets)) }
      return s.withLock { $0.removal }
    }
  }

  func request(_ files: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> { Set(files) }
  func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> { waiting.values() }
  func cancel(into _: CollectionTarget) async {}
  func clearFailed(into _: CollectionTarget) async {}

  func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope: scope, feed: snapshots) }
  func facts(_ rows: [RowKey]) async throws -> [RowKey: PhotoFacts] { s.withLock { s in s.facts.filter { rows.contains($0.key) } } }
  func factChanges() -> AsyncStream<Void> { AsyncStream { $0.finish() } }
  func row(of _: RemoteId) async throws -> RowKey? { nil }

  final class Feed: Sendable {
    private let s = Mutex<(last: TimelineState?, all: [AsyncStream<TimelineState>.Continuation])>((nil, []))

    func put(_ state: TimelineState) {
      s.withLock { s in
        s.last = state
        s.all.forEach { $0.yield(state) }
      }
    }

    func put(count: Int) {
      put(.ready(IndexSnapshot(
        version: Int64(count), keysLow: (0..<count).map { Int64($0) }, days: (0..<count).map { _ in 1 }, colors: (0..<count).map { _ in 0 },
        flags: (0..<count).map { _ in TileFlags.onServer.rawValue }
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

/// Runs `work` beside `body`, until that is done.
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

private let strings = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

/// The list of spaces: `spaces_page_test.dart`, `space_card_test.dart`.
@MainActor
struct SpacesModelTests {
  private func list(_ desk: Desk, _ body: @MainActor (SpacesModel) async throws -> Void) async throws {
    let model = SpacesModel(desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  /// The name comes and the way to the people goes at one place; the button comes back a little further, so that a finger
  /// resting there does not make it blink.
  @Test func aFingerRestingWhereTheCoverEndsChangesTheBarOnce() {
    var was = false, changes = 0
    func scroll(_ y: Double) {
      let now = CoverEdge.isPast(y, was: was)
      if now != was { changes += 1 }
      was = now
    }
    for y in [0, 189.9, 190, 188, 191, 180, 190, 167] { scroll(y) }
    #expect(was && changes == 1, "gone once")
    for y in [165, 189, 170, 189.9] { scroll(y) }
    #expect(!was && changes == 2, "back once, and it takes the whole way to go again")
    #expect(!CoverEdge.isPast(189.9) && CoverEdge.isPast(190), "the name itself has one edge")
  }

  @Test func whatIsShownIsSearchedSortedAndTheSortIsRemembered() async throws {
    let desk = Desk()
    desk.list.set(.ready([
      makeSpace(1, "Family", photos: 30, activity: 5), makeSpace(2, "Alps", photos: 10, activity: 9), makeSpace(3, "Friends", photos: 20, activity: 1),
    ]))
    try await list(desk) { model in
      try await eventually { model.shown.count == 3 }
      #expect(model.sort == .recentActivity && model.shown.map(\.name) == ["Alps", "Family", "Friends"], "recent activity first, as Flutter starts")
      model.choose(.photos)
      #expect(model.shown.map(\.name) == ["Family", "Friends", "Alps"])
      model.choose(.photos)
      #expect(model.shown.map(\.name) == ["Alps", "Friends", "Family"], "chosen again, it turns round")
      #expect(desk.settings.value.spaceSort == .photos && desk.settings.value.spaceSortReverse)
      model.query = " fa "
      #expect(model.shown.map(\.name) == ["Family"])
      model.query = "zzz"
      #expect(model.content == .empty(.noMatch))
    }
  }

  @Test func nothingIsSaidToBeEmptyWhileItMayOnlyNotHaveArrived() async throws {
    let desk = Desk()
    desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true)), isSyncing: true))
    desk.list.set(.ready([]))
    try await list(desk) { model in
      try await eventually { model.content == .empty(.arriving) }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true), isOnline: false)))
      try await eventually { model.content == .empty(.unreachable) }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true)), hasSynced: true))
      try await eventually { model.content == .empty(.none) }
    }
  }

  @Test func aSpaceThatIsDeletedGoesAtOnceAndComesBackWhenTheServerRefuses() async throws {
    let desk = Desk()
    let family = makeSpace(1, "Family")
    desk.list.set(.ready([family]))
    desk.set {
      $0.holds = true
      $0.error = .forbidden
    }
    try await list(desk) { model in
      try await eventually { model.shown.count == 1 }
      let deleting = Task { await model.delete(family) }
      try await eventually("gone at once") { model.shown.isEmpty }
      desk.release()
      #expect(await deleting.value == false)
      #expect(model.shown.map(\.name) == ["Family"], "back with the refusal")
    }
  }

  @Test func onlyThoseSignedInToAServerWithSpacesMayCreateAndOnlyOnlineTheyCan() async throws {
    let desk = Desk()
    desk.list.set(.ready([]))
    try await list(desk) { model in
      try await eventually { model.canCreate == .allowed }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true), isOnline: false)))
      try await eventually { model.canCreate == .offline }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([], loaded: true))))
      try await eventually("stock Immich") { model.canCreate == .hidden }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true), readOnly: true)))
      try await eventually("read-only") { model.canCreate == .hidden }
      desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true))))
      desk.viewer.withLock { $0 = nil }
      #expect(model.canCreate == .hidden, "nobody signed in")
    }
  }

  @Test func theCardSaysWhatIsNewAndWhoBroughtItAndViewersGetNoMenu() async throws {
    let desk = Desk()
    let model = SpacesModel(desk.ports)
    #expect(model.news(makeSpace(1, "A", news: 12, contributor: "Anna"), strings) == "Anna added 12 new")
    #expect(model.news(makeSpace(1, "A", news: 120), strings) == "99+ new photos")
    #expect(model.news(makeSpace(1, "A", news: 0, contributor: "Anna"), strings) == nil)
    #expect(model.news(makeSpace(1, "A"), strings) == nil, "an older server says nothing of it")
    try await list(desk) { model in
      try await eventually { model.status.context.hasSpaces }
      #expect(model.cardActions(makeSpace(1, "A", role: .viewer)).isEmpty)
      #expect(model.cardActions(makeSpace(1, "A", role: .editor)) == [.edit])
      #expect(model.cardActions(makeSpace(1, "A", role: .owner)) == [.edit, .delete])
    }
  }

  @Test func pullingAsksTheServerForItsWordsAndForASync() async throws {
    let desk = Desk()
    try await list(desk) { model in
      await model.refresh()
      #expect(desk.s.withLock { $0.refreshed.count } == 1)
    }
  }
}

/// A space's page: `space_detail_page`, `space_detail_kebab_test.dart`, `sync_status_banner`.
@MainActor
struct SpacePageModelTests {
  private func page(_ desk: Desk, _ body: @MainActor (SpacePageModel) async throws -> Void) async throws {
    let model = SpacePageModel(id(1), desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  @Test func aPageSaysWhatItIsWaitingForAndWhatIsNotThere() async throws {
    let desk = Desk()
    desk.status.set(SpacesStatus(SpaceContext(Capabilities([.sharedSpaces], loaded: true)), isSyncing: true))
    try await page(desk) { model in
      try await eventually { model.content == .arriving }
      desk.one.set(makeSpace(1, "Family"))
      desk.snapshots.put(count: 0)
      try await eventually { model.content == .empty }
      #expect(model.isFirstLoad, "a banner, not an empty space")
      desk.snapshots.put(count: 3)
      try await eventually { model.content == .photos && model.count == 3 }
      desk.one.set(nil)
      try await eventually("taken away elsewhere") { model.content == .gone }
    }
  }

  @Test func aVisitAsksTheServerAgainAndSaysTheNewsWereSeenOnlyWhenThereWereAny() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", news: 3))
    try await page(desk) { model in
      try await eventually { desk.s.withLock { $0.asked.count } == 1 }
      #expect(desk.s.withLock { $0.refreshed } == [id(1)])
      #expect(desk.s.withLock { $0.asked } == [.viewed(id(1))])
    }
    let quiet = Desk()
    quiet.one.set(makeSpace(1, "Family", news: 0))
    try await page(quiet) { _ in
      try await eventually { quiet.s.withLock { $0.refreshed.count } == 1 }
      try await Task.sleep(for: .milliseconds(50))
      #expect(quiet.s.withLock { $0.asked }.isEmpty)
    }
  }

  @Test func leavingClosesThePageWithoutAskingForItAgain() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", role: .editor))
    try await page(desk) { model in
      try await eventually { model.space != nil }
      #expect(await model.leave() == nil)
      #expect(model.content == .gone && model.isLeft)
      #expect(desk.s.withLock { $0.refreshed.count } == 1, "nothing is read again")
    }
  }

  @Test func whatIsOfferedFollowsTheRoleOnceItIsKnown() async throws {
    let desk = Desk()
    try await page(desk) { model in
      #expect(SpaceOperation.allCases.allSatisfy { model.access($0) == .hidden }, "nothing while not known")
      desk.one.set(makeSpace(1, "Family", role: .viewer))
      try await eventually { model.space != nil }
      #expect(model.access(.addPhotos) == .hidden && model.access(.viewMembers) == .allowed && model.access(.leave) == .allowed)
      var noFaces = makeSpace(1, "Family", role: .editor)
      noFaces.hasPeople = false
      desk.one.set(noFaces)
      try await eventually { model.space?.role == .editor }
      #expect(model.access(.addPhotos) == .allowed && model.access(.viewPeople) == .hidden)
    }
  }

  /// "Set as space cover" in the viewer over the page, "Change cover" in its menu and one selected photo: to owners and editors,
  /// as the server and the web let them, disabled without the server, never for a locked photo or one only on this device. The
  /// request is the web's: the cover alone.
  @Test func theCoverIsOfferedToOwnersAndEditorsForAPhotoTheServerHas() async throws {
    let desk = Desk()
    let caps = Capabilities([.sharedSpaces, .spaceAlbums], loaded: true)
    let server = ViewerRow(ref: photo(7), createdAt: 0)
    var locked = server
    locked.visibility = .locked
    let device = ViewerRow(ref: photo(1007, device: true), createdAt: 0)
    try await page(desk) { model in
      #expect(model.coverOffer(server) == .hidden, "while the role is not known")
      for (role, want) in [(SpaceRole.viewer, AlbumAccess.hidden), (.editor, .allowed), (.owner, .allowed)] {
        desk.one.set(makeSpace(1, "Family", role: role))
        try await eventually { model.space?.role == role }
        #expect(model.coverOffer(server) == want, "\(role)")
        #expect(model.access(.setCover) == want, "the menu: \(role)")
      }
      #expect(model.coverOffer(locked) == .hidden && model.coverOffer(device) == .hidden && model.coverOffer(nil) == .hidden)
      desk.status.set(SpacesStatus(SpaceContext(caps, isOnline: false), hasSynced: true))
      try await eventually { model.coverOffer(server) == .offline }
      desk.status.set(SpacesStatus(SpaceContext(caps, readOnly: true), hasSynced: true))
      try await eventually { model.coverOffer(server) == .hidden }
      #expect(await model.setCover(asset: id(7)) == nil)
      #expect(await model.setCover(RowKey(low: 8)) == nil)
      #expect(await model.setCover(RowKey(low: 1008)) != nil, "only on this device: nothing is asked")
      #expect(desk.s.withLock { $0.asked } == [.edit(id(1), SpaceEdit(cover: id(7))), .edit(id(1), SpaceEdit(cover: id(8)))])
      desk.set { $0.error = .validation("Thumbnail asset must belong to the space") }
      #expect(await model.setCover(asset: id(9)) != nil)
      #expect(!model.isBusy)
    }
  }

  @Test func photosOfOthersOrLockedOnesAreNotAddedAndSaySo() async throws {
    let desk = Desk()
    let mine = PhotoFacts(ref: photo(1), owner: me, kind: .image, name: "a", createdAt: 0)
    let theirs = PhotoFacts(ref: photo(2), owner: anna, kind: .image, name: "b", createdAt: 0)
    desk.set { $0.facts = [RowKey(low: 1): mine, RowKey(low: 2): theirs] }
    let ports = desk.ports
    #expect(await pickProblem([photo(1)], ports) == nil)
    #expect(await pickProblem([photo(1), photo(2)], ports) == .notYours)
    #expect(await pickProblem([photo(1), photo(3)], ports) == .locked, "what the timeline gives no facts of is locked or gone")
    #expect(await pickProblem([photo(1001, device: true)], ports) == nil, "only on this device: uploaded as theirs")
  }
}

/// Members: `space_members_page_test.dart`, `space_member_permissions_test.dart`, `space_member_selection`.
@MainActor
struct MembersModelTests {
  private let members = [SpaceMember(person(anna, "Anna"), .owner), SpaceMember(person(me, "Me"), .editor), SpaceMember(person(ben, "Ben"), .viewer)]

  private func members(_ desk: Desk, _ body: @MainActor (MembersModel) async throws -> Void) async throws {
    let model = MembersModel(id(1), desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  @Test func aRoleShowsAtOnceAndGoesBackWhenRefused() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", role: .owner, members: members, createdBy: me))
    desk.set {
      $0.holds = true
      $0.error = .forbidden
    }
    try await members(desk) { model in
      try await eventually { model.space != nil }
      let ben = model.members[2]
      #expect(model.actions(ben) == [.makeEditor, .makeViewer, .remove])
      let changing = Task { await model.setRole(ben, .editor) }
      try await eventually { model.members[2].role == .editor }
      #expect(model.actions(model.members[2]).isEmpty, "nothing more while it is asked")
      desk.release()
      if case .forbidden = await changing.value {} else { Issue.record("the refusal") }
      #expect(model.members[2].role == .viewer)
    }
  }

  @Test func aRemovedMemberGoesAtOnceAndComesBackWhenRefused() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", role: .owner, members: members, createdBy: me))
    desk.set {
      $0.holds = true
      $0.error = .forbidden
    }
    try await members(desk) { model in
      try await eventually { model.space != nil }
      let removing = Task { await model.remove(model.members[2]) }
      try await eventually { model.members.count == 2 }
      desk.release()
      _ = await removing.value
      #expect(model.members.count == 3)
    }
  }

  @Test func anEditorMayManageMembersOnlyAsTheServerSays() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", role: .editor, members: members, management: MemberManagement(canAddMembers: true, canChangeRoles: false)))
    try await members(desk) { model in
      try await eventually { model.space != nil }
      #expect(model.access(.addMembers) == .allowed && model.access(.changeRoles) == .hidden)
      #expect(model.actions(model.members[2]).isEmpty)
      #expect(model.actions(model.members[1]) == [.leave], "themselves")
      #expect(model.role(of: model.members[0]) == .owner)
    }
  }

  @Test func theOwnersSettingShowsWhatWasAskedForUntilAnswered() async throws {
    let desk = Desk()
    desk.one.set(makeSpace(1, "Family", role: .owner, members: members, management: MemberManagement(editorsCanAddMembers: true), createdBy: me))
    desk.set { $0.holds = true }
    try await members(desk) { model in
      try await eventually { model.space != nil }
      #expect(model.setting(.editorsAddMembers) == true)
      let asking = Task { await model.permit(.editorsAddMembers, nil) }
      try await eventually { model.setting(.editorsAddMembers) == nil }
      desk.release()
      _ = await asking.value
      #expect(model.setting(.editorsAddMembers) == true, "what was synced says it from now on")
      #expect(desk.s.withLock { $0.asked } == [.permit(id(1), .editorsAddMembers, nil)])
    }
  }

  @Test func whoIsInItIsNotInvitedAgainAndThoseTakenAreNoLongerChosen() async throws {
    let desk = Desk()
    desk.set {
      $0.users = [person(anna, "Anna"), person(ben, "Ben"), person(id(103), "Carl")]
      $0.done = [id(103)]
      $0.error = .validation("User is already a member of this space")
    }
    let model = InviteModel(id(1), members: [anna, me], desk.ports)
    await model.load()
    #expect(model.users?.map(\.name) == ["Ben", "Carl"])
    #expect(!model.canAdd)
    model.toggle(model.users![1])
    model.toggle(model.users![0])
    let result = await model.add()
    #expect(desk.s.withLock { $0.asked } == [.addMembers(id(1), [ben, id(103)])], "in the order of the list")
    #expect(result.error != nil && model.chosen == [ben])
  }
}

/// Forms and what is said: `space_edit_sheet_test.dart`, `space_removal_test.dart`, `space_collection_section_test.dart`.
@MainActor
struct SpaceFormsTests {
  @Test func onlyWhatWasChangedIsSent() async throws {
    var space = makeSpace(1, "Family")
    space.description = ""
    space.color = .green
    var sent: [SpaceEdit] = []
    let model = EditSpaceModel(space) {
      sent.append($0)
      return nil
    }
    #expect(!model.canSave, "nothing changed")
    model.name = "Family "
    #expect(!model.canSave, "spaces round it are not a change")
    model.description = "Us"
    model.color = .amber
    #expect(await model.commit() == nil)
    #expect(sent == [SpaceEdit(description: "Us", color: .amber)])
    model.name = " "
    #expect(!model.canSave, "a space needs a name")
    model.name = String(repeating: "x", count: EditSpaceModel.mostName + 1)
    #expect(!model.canSave)
  }

  @Test func aSpaceIsMadeOnceWithItsNameAndColor() async throws {
    let desk = Desk()
    let model = CreateSpaceModel(desk.ports)
    #expect(await model.create() == nil, "without a name")
    model.name = " Trip "
    model.description = "June"
    #expect(model.color == .primary, "as the server would make it")
    model.color = .green
    desk.set { $0.holds = true }
    let first = Task { await model.create() }
    try await eventually { model.isCreating }
    #expect(await model.create() == nil, "not twice")
    desk.release()
    _ = await first.value
    #expect(desk.s.withLock { $0.asked } == [.create(name: " Trip ", description: "June", color: .green)])
  }

  /// As a new album has: the photos chosen on the create sheet go into the space once it is made, each once.
  @Test func aNewSpaceGetsThePhotosChosenForIt() async throws {
    let desk = Desk()
    let model = CreateSpaceModel(desk.ports)
    model.name = "Trip"
    model.add([photo(1), photo(2)])
    model.add([photo(2), photo(3)])
    model.remove(photo(1))
    #expect(model.photos.map(\.row) == [photo(2).row, photo(3).row])
    desk.set { $0.created = id(7); $0.add = AddResult(added: [id(2), id(3)]) }
    _ = await model.create()
    let added = desk.s.withLock { $0.added }
    #expect(added.count == 1 && added.first?.0 == id(7) && added.first?.1.map(\.row) == [photo(2).row, photo(3).row])
    #expect(model.added.map { SpaceAddMessage($0) } == .added(2))
  }

  @Test func aSpaceThatCouldNotBeMadeGetsNoPhotos() async throws {
    let desk = Desk()
    let model = CreateSpaceModel(desk.ports)
    model.name = "Trip"
    model.add([photo(1)])
    desk.set { $0.error = .unreachable }
    _ = await model.create()
    #expect(desk.s.withLock { $0.added }.isEmpty && model.added == nil)
  }

  @Test func whatIsSaidAfterAddingIsWhatHappened() {
    #expect(SpaceAddMessage(AddResult(added: [id(1), id(2)])) == .added(2))
    #expect(SpaceAddMessage(AddResult(added: [id(1)], uploading: [DeviceKey("a")])) == .uploading(1))
    #expect(SpaceAddMessage(AddResult(added: [id(1)], failed: [id(2): .forbidden], left: [photo(2)], error: .forbidden)) == .partly(1, of: 2))
    #expect(SpaceAddMessage(AddResult(failed: [id(1): .forbidden], left: [photo(1)], error: .forbidden)) == .failed)
    #expect(SpaceAddMessage(AddResult(left: [photo(1001, device: true)], error: .gone)) == .notUploaded)
    for (message, done) in [(SpaceAddMessage.added(1), true), (.uploading(1), true), (.partly(1, of: 2), false), (.notUploaded, false), (.failed, false)] {
      #expect(message.isDone == done, "\(message)")
    }
    #expect(SpaceAddMessage.added(2).text(strings) == "Added 2 assets to space")
    #expect(SpaceAddMessage.partly(1, of: 3).text(strings) == "Added 1 out of 3 assets to the space", "the space, not the album")
    #expect(SpaceAddMessage.notUploaded.text(strings) == "Some local assets could not be added to the space")
    #expect(SpaceAddMessage.failed.text(strings) == strings(S.errors_error_adding_assets_to_space))
    // Each of the three says something else, in every language the app keeps.
    for tag in ["en", "de", "fr", "it", "nl", "pl", "es", "ru", "zh-Hans", "zh-Hant"] {
      let tr = StringCatalog.shared.strings(AppLocale(tag))
      let said = [SpaceAddMessage.partly(2, of: 5), .notUploaded, .failed].map { $0.text(tr) }
      #expect(Set(said).count == 3 && said.allSatisfy { !$0.contains("{") && !$0.isEmpty }, "\(tag)")
      #expect(said[0].contains("2") && said[0].contains("5"), "\(tag)")
    }
  }

  @Test func aRemovalSaysWhyWhatStayedStayed() {
    #expect(removalText(SpaceRemoval(removed: [id(1), id(2)]), strings) == "Removed 2 assets")
    #expect(removalText(SpaceRemoval(removed: [], kept: 1, albums: ["Alps", "Sea"]), strings).contains("\"Alps, Sea\""))
    #expect(removalText(SpaceRemoval(removed: [], kept: 2, albums: []), strings).hasPrefix("These photos are in a library"))
    #expect(removalText(SpaceRemoval(removed: [], kept: 1, albums: nil), strings) == strings(S.no_assets_removed_from_space))
    #expect(removalText(SpaceRemoval(error: .unreachable), strings) == strings(S.errors_error_removing_assets_from_space))
  }
}

/// The spaces of the add-to picker: `space_collection_section_test.dart`, `selection_targets_test.dart`.
@MainActor
struct SpaceTargetsTests {
  @Test func onlySpacesTheViewerMayAddToAreOfferedAndNotTheOneTheyAreIn() async throws {
    let desk = Desk()
    desk.list.set(.ready([
      makeSpace(1, "Zoo", role: .editor), makeSpace(2, "Alps", role: .viewer), makeSpace(3, "Family", role: .owner), makeSpace(4, "Odd", role: nil),
    ]))
    desk.set { $0.facts = [RowKey(low: 1): PhotoFacts(ref: photo(1), owner: me, kind: .image, name: "a", createdAt: 0)] }
    let model = SpaceTargetsModel([photo(1)], except: id(3), desk.ports)
    try await running { await model.run() } _: {
      try await eventually { model.shown.count == 1 && model.isChecked }
      #expect(model.shown.map(\.name) == ["Zoo"])
      #expect(model.canAdd)
      model.query = "alp"
      #expect(model.shown.isEmpty, "whatever is typed")
      model.query = ""
      desk.set { $0.add = AddResult(added: [id(1)]) }
      #expect(await model.add(to: model.shown[0]) == .added(1))
      #expect(await model.add(to: makeSpace(2, "Alps", role: .viewer)) == nil, "not by any way round")
    }
  }

  @Test func aSelectionWithAnotherMembersPhotoCannotGoAnywhere() async throws {
    let desk = Desk()
    desk.list.set(.ready([makeSpace(1, "Zoo", role: .editor)]))
    desk.set { $0.facts = [RowKey(low: 2): PhotoFacts(ref: photo(2), owner: anna, kind: .image, name: "b", createdAt: 0)] }
    let model = SpaceTargetsModel([photo(2)], desk.ports)
    try await running { await model.run() } _: {
      try await eventually { model.isChecked }
      #expect(model.problem == .notYours && !model.canAdd)
      #expect(await model.add(to: makeSpace(1, "Zoo", role: .editor)) == nil)
      #expect(desk.s.withLock { $0.added }.isEmpty)
    }
  }
}

/// The Spaces list's search: fuzzy matching in the list's sort, a filter row (All · My spaces · Shared with
/// me) while searching, member tokens from "@", and ending the search gives the list back as it was.
@MainActor
struct SpacesListSearchTests {
  private func list(_ desk: Desk, _ body: @MainActor (SpacesModel) async throws -> Void) async throws {
    let model = SpacesModel(desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  private var spaces: [Space] {
    let members = [SpaceMember(person(me, "Me"), .owner), SpaceMember(person(anna, "Anna"), .viewer)]
    return [
      makeSpace(1, "Grandma's garden", role: .owner, members: members, activity: 9), makeSpace(2, "Climbing club", role: .viewer, activity: 5),
      makeSpace(3, "Gardening", role: .editor, members: members, activity: 1),
    ]
  }

  /// Given the list by recent activity, when "garden" is typed with a typo, then the gardens stay in that order, and a sort
  /// chosen while filtering applies to them.
  @Test func typingFiltersInTheListsSort() async throws {
    let desk = Desk()
    desk.list.set(.ready(spaces))
    try await list(desk) { model in
      try await eventually { model.shown.count == 3 }
      model.startSearch()
      model.listQuery = ListQuery(text: "gardn")
      #expect(model.shown.map(\.name) == ["Grandma's garden", "Gardening"])
      model.choose(.name)
      #expect(model.shown.map(\.name) == ["Gardening", "Grandma's garden"], "the sort kept while filtering")
    }
  }

  /// Given the filter row and a member token, then Mine keeps the viewer's own spaces and "with Anna" the spaces she is in;
  /// "@" offers the members other than the viewer.
  @Test func theFilterRowAndMemberTokens() async throws {
    let desk = Desk()
    desk.list.set(.ready(spaces))
    try await list(desk) { model in
      try await eventually { model.shown.count == 3 }
      model.startSearch()
      model.filter = .mine
      #expect(model.shown.map(\.name) == ["Grandma's garden"])
      model.filter = .sharedWithMe
      #expect(model.shown.map(\.name) == ["Climbing club", "Gardening"])
      model.filter = .all
      model.listQuery = ListQuery(text: "@")
      #expect(model.people.map(\.name) == ["Anna"])
      guard let anna = model.people.first else { return }
      var q = model.listQuery
      q.add(anna)
      model.listQuery = q
      #expect(model.shown.map(\.name) == ["Grandma's garden", "Gardening"])
    }
  }

  /// Given the list's count line, when a member token or the filter row narrows the list, then it says how many of all are
  /// shown, as it does for typed text; with nothing narrowing it, just how many.
  @Test func theCountLineCountsWhatIsShown() async throws {
    let desk = Desk()
    desk.list.set(.ready(spaces))
    try await list(desk) { model in
      try await eventually { model.shown.count == 3 }
      #expect(model.countLine == SpacesCountLine(shown: 3, total: nil, query: ""))
      model.startSearch()
      #expect(model.countLine == SpacesCountLine(shown: 3, total: nil, query: ""), "searching, nothing set yet")
      guard let anna = model.people.first else { return }
      var q = model.listQuery
      q.add(anna)
      model.listQuery = q
      #expect(model.countLine == SpacesCountLine(shown: 2, total: 3, query: ""), "with Anna: 2 of 3")
      q.text = " gardn "
      model.listQuery = q
      #expect(model.countLine == SpacesCountLine(shown: 2, total: 3, query: "gardn"))
      model.listQuery = ListQuery()
      model.filter = .mine
      #expect(model.countLine == SpacesCountLine(shown: 1, total: 3, query: ""), "My spaces: 1 of 3")
    }
  }

  /// Given a search with a filter and a token, when it ends, then the list is the one before it, and the filter row is gone
  /// with its choice.
  @Test func endingGivesTheListBack() async throws {
    let desk = Desk()
    desk.list.set(.ready(spaces))
    try await list(desk) { model in
      try await eventually { model.shown.count == 3 }
      let before = model.shown
      model.startSearch()
      model.filter = .mine
      model.listQuery = ListQuery(text: "zzz")
      #expect(model.content == .empty(.noMatch))
      model.endSearch()
      #expect(!model.isSearching && model.filter == .all && model.listQuery == ListQuery() && model.shown == before)
    }
  }
}

/// "Your preferences": what a member chooses for themselves in a space.
@MainActor struct SpacePreferencesTests {
  private func preferences(_ desk: Desk, _ body: @MainActor (PreferencesModel) async throws -> Void) async throws {
    let model = PreferencesModel(id(1), desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  private func family(role: SpaceRole? = .viewer, on: Bool = false) -> Space {
    var space = makeSpace(1, "Family", role: role)
    space.showsInTimeline = on
    space.preferences = [.sharePersonNames: on, .shareFavorites: on]
    return space
  }

  @Test(arguments: PreferencesModel.Choice.allCases, [true, false])
  func aChoiceTurnsAtOnceAndIsSentAlone(_ choice: PreferencesModel.Choice, _ on: Bool) async throws {
    let desk = Desk()
    desk.one.set(family(on: !on))
    desk.set { $0.holds = true }
    try await preferences(desk) { model in
      try await eventually { model.space != nil }
      #expect(model.choices == [.timeline, .personNames, .favorites] && model.isOn(choice) == !on)
      let turning = Task { await model.set(choice, on) }
      try await eventually("at once") { model.isOn(choice) == on && model.isBusy }
      for other in model.choices where other != choice { #expect(model.isOn(other) == !on, "\(other) as it was") }
      // The switches wait for the answer.
      #expect(await model.set(.timeline, on) == nil)
      try await eventually { desk.s.withLock { !$0.held.isEmpty } }
      desk.release()
      #expect(await turning.value == nil)
      let change: SpaceChange = switch choice {
      case .timeline: .showInTimeline(id(1), on)
      case .personNames: .prefer(id(1), .sharePersonNames, on)
      case .favorites: .prefer(id(1), .shareFavorites, on)
      }
      #expect(desk.s.withLock { $0.asked } == [change] && !model.isBusy)
      #expect(model.isOn(choice) == on, "before the space says so")
      // The space says it, and then something newer from another device: that is what shows.
      var said = family(on: !on)
      if choice == .timeline { said.showsInTimeline = on } else { said.preferences[choice == .favorites ? .shareFavorites : .sharePersonNames] = on }
      desk.one.set(said)
      try await eventually { model.asked.isEmpty && model.isOn(choice) == on }
      desk.one.set(family(on: !on))
      try await eventually("elsewhere") { model.isOn(choice) == !on }
    }
  }

  @Test(arguments: PreferencesModel.Choice.allCases) func aRefusedChoiceIsAsItWas(_ choice: PreferencesModel.Choice) async throws {
    let desk = Desk()
    desk.one.set(family())
    desk.set {
      $0.holds = true
      $0.error = .unreachable
    }
    try await preferences(desk) { model in
      try await eventually { model.space != nil }
      let turning = Task { await model.set(choice, true) }
      try await eventually("at once") { model.isOn(choice) }
      try await eventually { desk.s.withLock { !$0.held.isEmpty } }
      desk.release()
      #expect(await turning.value != nil)
      #expect(!model.isOn(choice) && !model.isBusy && model.asked.isEmpty, "back")
    }
  }

  /// What another device chose since the space's page was opened is known only to the server.
  @Test func openingReadsThemAnew() async throws {
    let desk = Desk()
    desk.one.set(family())
    try await preferences(desk) { model in
      try await eventually { desk.s.withLock { $0.refreshed } == [id(1)] }
      desk.one.set(family(on: true))
      try await eventually { model.isOn(.favorites) }
    }
  }

  /// A choice made while they are still read shows at once but is sent after: the older answer would be written over it.
  @Test func aChoiceWaitsForWhatIsBeingRead() async throws {
    let desk = Desk()
    desk.one.set(family())
    desk.set { $0.holdsRefresh = true }
    try await preferences(desk) { model in
      try await eventually { model.space != nil && desk.s.withLock { !$0.held.isEmpty } }
      let turning = Task { await model.set(.favorites, true) }
      try await eventually("at once") { model.isOn(.favorites) && model.isBusy }
      try await Task.sleep(for: .milliseconds(50))
      #expect(desk.s.withLock { $0.asked }.isEmpty, "not sent yet")
      desk.release()
      #expect(await turning.value == nil)
      #expect(desk.s.withLock { $0.asked } == [.prefer(id(1), .shareFavorites, true)] && model.isOn(.favorites))
    }
  }

  /// A server that does not say a choice does not have it: it is not offered, rather than shown as off.
  @Test func anOlderServersChoicesAreThoseItHas() async throws {
    let desk = Desk()
    var space = family()
    space.preferences = [.sharePersonNames: true]
    desk.one.set(space)
    try await preferences(desk) { model in
      try await eventually { model.space != nil }
      #expect(model.choices == [.timeline, .personNames])
      space.preferences = [:]
      desk.one.set(space)
      try await eventually { model.choices == [.timeline] }
    }
  }

  @Test func everyMemberHasThemAndNobodyElse() async throws {
    for (role, access) in [(SpaceRole.owner, AlbumAccess.allowed), (.editor, .allowed), (.viewer, .allowed), (nil, .hidden)] as [(SpaceRole?, AlbumAccess)] {
      let desk = Desk()
      desk.one.set(family(role: role))
      try await preferences(desk) { model in
        try await eventually { model.space != nil && model.access == access }
      }
    }
  }
}
