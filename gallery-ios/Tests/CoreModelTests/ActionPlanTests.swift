import Testing
@testable import CoreModel

/// What an action does to a mixed selection. The recorded matrix only says that it is offered. Names in parentheses are the
/// Dart tests these follow (mobile/test/unit/presentation/actions).
struct ActionPlanTests {
  private func ref(_ n: Int, device: Bool = false, remote: Bool = true) -> AssetRef {
    AssetRef(
      row: RowKey(low: Int64(n)), remote: remote ? RemoteId(high: 9, low: UInt64(n)) : nil,
      device: device ? DeviceKey("d\(n)") : nil
    )!
  }

  private func mine(_ n: Int, _ change: (inout ActionPhoto) -> Void = { _ in }) -> ActionPhoto {
    var photo = ActionPhoto(ref(n), isOwned: true)
    change(&photo)
    return photo
  }

  private func others(_ n: Int, favorite: Bool = false) -> ActionPhoto { ActionPhoto(ref(n), isFavorite: favorite) }
  private func local(_ n: Int) -> ActionPhoto { ActionPhoto(ref(n, device: true, remote: false)) }
  private func rows(_ refs: [AssetRef]) -> [Int64] { refs.map(\.row.low) }
  private func merged(_ n: Int) -> ActionPhoto { ActionPhoto(ref(n, device: true), isOwned: true) }

  @Test func favoriteTakesEveryServerPhotoThatIsNotOneYet() throws {
    let plan = try #require(
      FavoritePlan([mine(1) { $0.isFavorite = true }, others(2), others(3, favorite: true), local(4), mine(5)]))
    #expect(plan.favorite && rows(plan.photos) == [2, 5])
    let undo = try #require(FavoritePlan([mine(1) { $0.isFavorite = true }, others(3, favorite: true), local(4)]))
    #expect(!undo.favorite && rows(undo.photos) == [1, 3])
    #expect(FavoritePlan([local(4)]) == nil && FavoritePlan([]) == nil)
  }

  @Test func archiveTakesOnlyMineFromTheTimeline() throws {
    let mixed = [
      mine(1), mine(2) { $0.visibility = .archive }, mine(3) { $0.visibility = .locked }, mine(4) { $0.visibility = .hidden },
      others(5),
      mine(6),
    ]
    let plan = try #require(ArchivePlan(mixed, on: .photos))
    #expect(plan.archive && rows(plan.photos) == [1, 6])
    let back = try #require(ArchivePlan([mine(2) { $0.visibility = .archive }, others(5), local(7)], on: .archive))
    #expect(!back.archive && rows(back.photos) == [2])
    // Archived and locked: the locked one is not archived, so archiving is the direction, and there is nothing to archive.
    #expect(ArchivePlan([mine(2) { $0.visibility = .archive }, mine(3) { $0.visibility = .locked }], on: .photos) == nil)
    #expect(ArchivePlan([mine(1)], on: .locked) == nil)
  }

  @Test func lockTakesMineAndNamesTheDeviceCopies() throws {
    var lockedMerged = merged(3)
    lockedMerged.visibility = .locked
    let plan = try #require(LockPlan([merged(1), mine(2), lockedMerged, others(4), local(5)]))
    #expect(plan.lock && rows(plan.photos) == [1, 2] && plan.deviceCopies == [DeviceKey("d1")])
    let unlock = try #require(LockPlan([lockedMerged, others(4)]))
    #expect(!unlock.lock && rows(unlock.photos) == [3] && unlock.deviceCopies.isEmpty)
    #expect(LockPlan([others(4), local(5)]) == nil)
  }

  @Test func stackTakesTwoOfMineAndUnstackOneStack() throws {
    #expect(StackPlan([mine(1)]) == nil && StackPlan([mine(1), others(2), local(3)]) == nil && StackPlan([]) == nil)
    let plan = try #require(StackPlan([mine(1), others(2), mine(3) { $0.stack = "s" }]))
    #expect(plan.stack && rows(plan.photos) == [1, 3] && plan.stacks == ["s"])
    let unstack = try #require(StackPlan([mine(3) { $0.stack = "s" }, mine(4) { $0.stack = "t" }, others(5)]))
    #expect(!unstack.stack && rows(unstack.photos) == [3, 4] && unstack.stacks == ["s", "t"])
    #expect(StackPlan([mine(3) { $0.stack = "s" }])?.stack == false)
  }

  @Test func deleteNamesWhatGoesWhere() throws {
    let plan = try #require(DeletePlan([merged(1), mine(2), others(3), local(4)], trashEnabled: true))
    #expect(plan.kind == .trash && plan.remote.map(\.low) == [1, 2] && plan.device == [DeviceKey("d1"), DeviceKey("d4")])
    #expect(plan.hasDeviceOnly && !DeletePlan([merged(1)], trashEnabled: true)!.hasDeviceOnly)
    #expect(DeletePlan([others(3)], trashEnabled: true) == nil)
    // Someone else's photo with a copy on this device: only the copy is mine to delete.
    let copy = try #require(DeletePlan([ActionPhoto(ref(6, device: true))], trashEnabled: false))
    #expect(copy.kind == .trash && copy.remote.isEmpty && copy.device == [DeviceKey("d6")])
    let locked = mine(7) { $0.visibility = .locked }, trashed = mine(8) { $0.isTrashed = true }
    #expect(DeletePlan([locked, trashed, others(3), local(4)], trashEnabled: true)?.kind == .forGood)
    #expect(DeletePlan([locked, mine(2)], trashEnabled: true)?.kind == .trash)
    #expect(DeletePlan([mine(2)], trashEnabled: false)?.kind == .forGood)
  }

  @Test func restoreTakesMyTrashedOnes() {
    var other = others(3)
    other.isTrashed = true
    #expect(rows(restorable([mine(1) { $0.isTrashed = true }, mine(2), other])) == [1])
  }

  /// A device album lists this device's photos, so the server's copies are not touched from there (LocalAsset in Dart).
  @Test func aDeviceRowIsNoServerPhoto() throws {
    var row = merged(1)
    row.isDeviceRow = true
    let plan = try #require(DeletePlan([row], trashEnabled: true))
    #expect(plan.remote.isEmpty && plan.device == [DeviceKey("d1")] && !plan.hasDeviceOnly)
    let policy = ActionPolicy(tagsEnabled: true, trashEnabled: true)
    #expect(offeredActions([row], on: .deviceAlbum, policy).actions == [.share, .delete, .removeDeviceCopy])
    // Its server copy still opens the favorites picker, as MultiSelectState.hasRemote does.
    #expect(offeredActions([row], on: .favorites, policy).picker == .albumsAndSpaces)
    #expect(offeredActions([row], on: .space, policy).actions == [.share])
    #expect(offeredActions([row], on: .photos, policy).actions == [.share, .delete, .removeDeviceCopy])
  }

  @Test func aCoverIsOneServerPhoto() {
    let policy = ActionPolicy(tagsEnabled: true, trashEnabled: true)
    func offersCover(_ s: [ActionPhoto]) -> Bool { offeredActions(s, on: .ownAlbum, policy).actions.contains(.setAlbumCover) }
    #expect(offersCover([mine(1)]) && offersCover([others(1)]) && offersCover([mine(1), local(2)]))
    #expect(!offersCover([mine(1), mine(2)]) && !offersCover([local(1)]))
  }

  /// selection_targets_test.dart
  @Test func aSpaceTakesOnlyWhatIsMine() {
    #expect(
      SpaceTarget([mine(1), local(2)]) == .allowed && SpaceTarget([]) == .allowed
        && SpaceTarget([mine(1), others(2)]) == .notAllMine)
    #expect(
      SpaceTarget([mine(1) { $0.visibility = .locked }, mine(2)]) == .hasLocked
        && SpaceTarget([mine(1) { $0.visibility = .archive }]) == .allowed)
    let many = Array(repeating: local(1), count: 50_000)
    #expect(SpaceTarget(many) == .allowed && SpaceTarget(many + [local(2)]) == .tooMany)
  }

  @Test func theWebHasPagesOfItsOwn() {
    let id = RemoteId(high: 9, low: 1)
    let pages: [ActionSurface: String] = [.favorites: "/favorites", .trash: "/trash", .archive: "/archive"]
    for surface in ActionSurface.allCases { #expect(webPath(of: id, on: surface) == "\(pages[surface] ?? "")/photos/\(id)") }
  }

  @Test func theLockedFolderArchivesNothing() {
    let policy = ActionPolicy(tagsEnabled: true, trashEnabled: true)
    #expect(offeredActions([mine(1)], on: .locked, policy).actions == [.share, .download, .delete, .lock])
  }
}
