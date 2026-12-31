import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureActions

func id(_ n: UInt64) -> RemoteId { RemoteId(high: 0, low: n) }

/// A photo of the server, `device` also here; `mine` unless it says so.
func photo(
  _ n: UInt64, mine: Bool = true, device: Bool = false, remote: Bool = true, visibility: ActionPhoto.Visibility = .timeline,
  trashed: Bool = false, favorite: Bool = false, stack: UInt64? = nil, deviceRow: Bool = false
) -> ActionPhoto {
  let ref = AssetRef(row: RowKey(low: Int64(n)), remote: remote ? id(n) : nil, device: device || !remote ? DeviceKey("d\(n)") : nil)
  // Never nil: it is on the server or here.
  return ActionPhoto(
    ref ?? AssetRef(row: RowKey(low: 0), remote: id(0))!, isOwned: mine, visibility: visibility, isTrashed: trashed, isFavorite: favorite,
    stack: stack.map { id($0).description }, isDeviceRow: deviceRow)
}

let english = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))

/// What is asked of whom, and what is said about it.
struct PlannedActionTests {
  private func plan(
    _ action: PhotoAction, _ photos: [ActionPhoto], _ surface: ActionSurface = .photos, trash: Bool = true, deletes: Bool = false
  ) -> PlannedAction? {
    PlannedAction(action, photos, in: ActionPlace(surface), trashEnabled: trash, deletesDevicePhotos: deletes)
  }

  private func rows(_ n: Int64...) -> Set<RowKey> { Set(n.map { RowKey(low: $0) }) }

  @Test func mixedSelectionsActOnlyOnWhatIsNotYetSo() throws {
    let favorite = try #require(plan(.favorite, [photo(1), photo(2, favorite: true), photo(3, mine: false)]))
    #expect(favorite.mutation == .favorite([id(1), id(3)], true) && favorite.verb == .favorite && favorite.rows == rows(1, 3))
    let unfavorite = try #require(plan(.favorite, [photo(2, favorite: true)]))
    #expect(unfavorite.mutation == .favorite([id(2)], false) && unfavorite.verb == .unfavorite)
    let archive = try #require(plan(.archive, [photo(1), photo(2, visibility: .archive), photo(3, mine: false)]))
    #expect(archive.mutation == .archive([id(1)]) && archive.rows == rows(1))
    #expect(try #require(plan(.archive, [photo(2, visibility: .archive)], .archive)).mutation == .unarchive([id(2)]))
    let lock = try #require(plan(.lock, [photo(1), photo(2, visibility: .locked)]))
    #expect(lock.mutation == .lock([id(1)]) && lock.question == nil)
    #expect(try #require(plan(.lock, [photo(2, visibility: .locked)], .locked)).mutation == .unlock([id(2)]))
    #expect(try #require(plan(.stack, [photo(1), photo(2)])).mutation == .stack([id(1), id(2)]))
    let unstack = try #require(plan(.stack, [photo(1, stack: 9), photo(2, stack: 8)]))
    #expect(unstack.mutation == .unstack([id(1), id(2)], stacks: [id(9), id(8)]))
    #expect(try #require(plan(.restore, [photo(1, trashed: true), photo(2)], .trash)).mutation == .restore([id(1)]))
    #expect(plan(.restore, [photo(1)], .trash) == nil && plan(.stack, [photo(1)]) == nil && plan(.favorite, [photo(1, remote: false)]) == nil)
  }

  /// The switch is on and is what every plan follows; off, no plan names a photo of this device, whatever is
  /// selected where.
  @Test(arguments: ActionSurface.allCases) func theSwitchDecidesWhetherAPlanNamesAPhotoOfThisDevice(_ surface: ActionSurface) {
    #expect(DeviceDeletionSwitch.isOn)
    let kinds = [
      photo(1), photo(2, device: true), photo(3, remote: false), photo(4, device: true, deviceRow: true), photo(5, mine: false, device: true),
      photo(6, device: true, visibility: .locked), photo(7, device: true, trashed: true),
    ]
    var named = false
    for mask in 1..<(1 << kinds.count) {
      let chosen = kinds.indices.filter { mask & (1 << $0) != 0 }.map { kinds[$0] }
      for action in PhotoAction.allCases {
        for trash in [true, false] {
          let off = PlannedAction(action, chosen, in: ActionPlace(surface), trashEnabled: trash, deletesDevicePhotos: false)
          #expect(off?.mutation.copies.isEmpty != false, "\(action)")
          #expect(off.map { $0.verb != .removeCopies && $0.verb != .deleteDevice } != false)
          let usual = PlannedAction(action, chosen, in: ActionPlace(surface), trashEnabled: trash)
          #expect(usual == PlannedAction(action, chosen, in: ActionPlace(surface), trashEnabled: trash, deletesDevicePhotos: true))
          named = named || usual?.mutation.copies.isEmpty == false
        }
      }
    }
    #expect(named)
  }

  @Test func trashIsTheServersAndSaysThatTheCopyStays() throws {
    let trash = try #require(plan(.delete, [photo(1), photo(2, device: true), photo(3, remote: false), photo(4, mine: false, device: true)]))
    #expect(trash.mutation == .trash([id(1), id(2)]) && trash.question == nil && trash.leaves)
    #expect(trash.copiesStay == 1 && trash.rows == rows(1, 2), "what is only here, and someone else's, is left alone")
    let text = ActionText.done(trash, MutationResult(done: [id(1), id(2)]), english)
    #expect(text == "2 moved to trash. The copy on this device stays.")
    #expect(ActionText.done(try #require(plan(.delete, [photo(1)])), MutationResult(done: [id(1)]), english) == "1 moved to trash")
    #expect(plan(.delete, [photo(3, remote: false)]) == nil, "nothing may delete it")
    #expect(plan(.removeDeviceCopy, [photo(2, device: true)]) == nil)
  }

  @Test func withoutATrashOrOfTrashedOrLockedPhotosItIsForGoodAndAsked() throws {
    for (photos, trash) in [([photo(1)], false), ([photo(1, trashed: true)], true), ([photo(1, visibility: .locked)], true)] {
      let made = try #require(plan(.delete, photos, trash: trash))
      #expect(made.mutation == .deleteForGood([id(1)]) && made.verb == .deleteForGood)
      #expect(made.question?.text == [S.action_delete_server_alert] && made.question?.isDestructive == true)
    }
    let copied = try #require(plan(.delete, [photo(1, device: true, trashed: true)], .trash))
    #expect(copied.question?.text == [S.action_delete_server_alert, S.action_copies_stay] && copied.copiesStay == 1)
    #expect(try #require(plan(.delete, [photo(1, trashed: true), photo(2)])).verb == .trash, "one that is neither")
  }

  @Test func lockingAPhotoWithACopySaysThatItStays() throws {
    let made = try #require(plan(.lock, [photo(1, device: true)]))
    #expect(made.mutation == .lock([id(1)]) && made.question?.text == [S.action_lock_copies_stay])
  }

  // What the switch would do.

  @Test func onThereAreThreeWaysAndEachNamesICloud() throws {
    let trash = try #require(plan(.delete, [photo(1, device: true), photo(2), photo(3, remote: false)], deletes: true))
    #expect(trash.mutation == .trash([id(1), id(2)], copies: [DeviceKey("d1"), DeviceKey("d3")]) && trash.rows == rows(1, 2, 3))
    #expect(trash.question?.text == [S.action_trash_everywhere_alert] && trash.copiesStay == 0)
    let gone = try #require(plan(.delete, [photo(1, device: true, trashed: true)], deletes: true))
    #expect(gone.mutation == .deleteForGood([id(1)], copies: [DeviceKey("d1")]) && gone.question?.text == [S.action_delete_everywhere_alert])
    let only = try #require(plan(.delete, [photo(3, remote: false)], deletes: true))
    #expect(only.mutation == .deleteDevicePhotos([DeviceKey("d3")]) && only.question?.text == [S.action_delete_device_only_alert])
    let copy = try #require(plan(.removeDeviceCopy, [photo(1, device: true), photo(3, remote: false)], deletes: true))
    #expect(copy.mutation == .removeCopies([DeviceKey("d1")]) && copy.question?.text == [S.action_remove_copies_alert] && !copy.leaves)
    let lock = try #require(plan(.lock, [photo(1, device: true)], deletes: true))
    #expect(lock.mutation == .lock([id(1)], copies: [DeviceKey("d1")]) && lock.question?.text == [S.action_remove_copies_alert])
    // Mixed with someone else's photo: only mine goes on the server; of theirs only the copy here, which is the user's.
    let mixed = try #require(plan(.delete, [photo(1, device: true), photo(5, mine: false, device: true), photo(3, remote: false)], deletes: true))
    #expect(mixed.mutation == .trash([id(1)], copies: [DeviceKey("d1"), DeviceKey("d5"), DeviceKey("d3")]))
    #expect(mixed.rows == rows(1, 5, 3) && mixed.keys == [id(1): RowKey(low: 1), id(5): RowKey(low: 5)])
    let others = try #require(plan(.delete, [photo(5, mine: false, device: true)], deletes: true))
    #expect(others.mutation == .deleteDevicePhotos([DeviceKey("d5")]))
    // Nothing is asked of the server, whose photo is not the user's: no word that it stays there (#1455).
    #expect(others.question?.text == [S.action_delete_others_copies_alert])
    let othersAndHere = try #require(plan(.delete, [photo(5, mine: false, device: true), photo(3, remote: false)], deletes: true))
    #expect(othersAndHere.question?.text == [S.action_delete_device_only_alert])
    #expect(plan(.delete, [photo(5, mine: false)], deletes: true) == nil, "nothing of it is mine or here")
    let listed = try #require(plan(.delete, [photo(5, mine: false, device: true, deviceRow: true)], .deviceAlbum, deletes: true))
    #expect(listed.mutation == .deleteDevicePhotos([DeviceKey("d5")]) && listed.question?.text == [S.action_remove_copies_alert])
    // Trashed or locked, mine go for good, with their copies here.
    let forGood = try #require(plan(.delete, [photo(1, device: true, trashed: true), photo(6, device: true, visibility: .locked)], deletes: true))
    #expect(forGood.mutation == .deleteForGood([id(1), id(6)], copies: [DeviceKey("d1"), DeviceKey("d6")]))
    for locale in StringCatalog.shared.locales {
      let tr = StringCatalog.shared.strings(locale)
      for key in [
        S.action_trash_everywhere_alert, S.action_delete_everywhere_alert, S.action_delete_device_only_alert, S.action_remove_copies_alert,
        S.action_delete_others_copies_alert,
      ] { #expect(tr(key).contains("iCloud"), "\(locale.tag)") }
    }
  }

  /// Only photos that were here and are not any more fly.
  @Test func whatLeavesWhere() {
    #expect(ActionVerb.archive.leaves(.photos) && !ActionVerb.archive.leaves(.ownAlbum) && !ActionVerb.archive.leaves(.favorites))
    #expect(ActionVerb.unarchive.leaves(.archive) && !ActionVerb.unarchive.leaves(.photos))
    for surface in ActionSurface.allCases {
      #expect(ActionVerb.trash.leaves(surface) && ActionVerb.lock.leaves(surface) && !ActionVerb.favorite.leaves(surface))
    }
  }

  /// Another photo of a stack, not the one that is on top, nor one that is in none or only on this device.
  @Test func whatCanGoOnTopOfItsStack() throws {
    var row = ViewerRow(ref: try #require(AssetRef(row: RowKey(low: 1), remote: id(1))), createdAt: 0)
    #expect(PlannedAction.putOnTop(row) == nil)
    row.stack = id(9)
    let plan = try #require(PlannedAction.putOnTop(row))
    #expect(plan.mutation == .setStackCover(id(1), stack: id(9)) && !plan.leaves && plan.question == nil)
    #expect(ActionText.done(plan, MutationResult(done: [id(1)]), english) == "This photo is now on top")
    row.isStackTop = true
    #expect(PlannedAction.putOnTop(row) == nil)
  }

  // MARK: What is said

  @Test func everyVerbHasWordsOfItsOwnAndClaimsNothingThatWasNotDone() throws {
    let mutations: [ActionVerb: Mutation] = [
      .favorite: .favorite([id(1)], true), .unfavorite: .favorite([id(1)], false), .archive: .archive([id(1)]), .unarchive: .unarchive([id(1)]),
      .trash: .trash([id(1)]), .deleteForGood: .deleteForGood([id(1)]), .restore: .restore([id(1)]), .lock: .lock([id(1)]),
      .unlock: .unlock([id(1)]), .stack: .stack([id(1)]), .unstack: .unstack([id(1)], stacks: []),
      .putOnTop: .setStackCover(id(1), stack: id(9)),
    ]
    var said = Set<String>()
    for verb in ActionVerb.allCases where verb != .removeCopies && verb != .deleteDevice {
      let mutation = try #require(mutations[verb])
      let plan = PlannedAction(
        verb: verb, mutation: mutation, rows: [], question: nil, leaves: false, copiesStay: 0, keys: [:])
      let text = try #require(ActionText.done(plan, MutationResult(done: [id(1), id(2)]), english))
      // One photo, and never more.
      #expect(text.contains("2") || verb == .putOnTop, "\(text)")
      said.insert(text)
      #expect(ActionText.done(plan, MutationResult(failed: [id(1): .forbidden], error: .forbidden), english) == nil)
    }
    #expect(said.count == ActionVerb.allCases.count - 2)
  }

  /// What went from this device and what stayed, also when the check kept every copy; a declined question says nothing.
  @Test func removingCopiesSaysWhatWentAndWhatStayed() throws {
    let copies = try #require(plan(.removeDeviceCopy, [photo(1, device: true), photo(2, device: true)], deletes: true))
    #expect(ActionText.done(copies, MutationResult(copiesDeleted: 2), english) == "Moved 2 assets to device trash")
    #expect(ActionText.done(copies, MutationResult(copiesDeleted: 1, copiesKept: 1), english)
      == "Moved 1 assets to device trash, 1 copy on this device was kept")
    #expect(ActionText.done(copies, MutationResult(copiesKept: 2), english) == "2 copies on this device were kept")
    #expect(ActionText.done(copies, MutationResult(declined: true, copiesKept: 2), english) == nil)
    let only = try #require(plan(.delete, [photo(3, remote: false)], deletes: true))
    #expect(ActionText.done(only, MutationResult(copiesDeleted: 1), english) == "Moved 1 assets to device trash")
  }

  /// Deleting everywhere: the toast says the copy on this device went to Recently Deleted in Photos, which Undo (the server's
  /// trash only) does not bring back.
  @Test func deletingEverywhereSaysWhereTheCopyOnThisDeviceWent() throws {
    let trash = try #require(plan(.delete, [photo(1, device: true)], deletes: true))
    #expect(trash.verb == .trash)
    #expect(ActionText.done(trash, MutationResult(done: [id(1)], copiesDeleted: 1), english)
      == "1 moved to trash. The copy on this device is in Recently Deleted in Photos.")
    #expect(ActionText.done(trash, MutationResult(done: [id(1)]), english) == "1 moved to trash", "no copy went")
    let forGood = try #require(plan(.delete, [photo(2, device: true, trashed: true)], deletes: true))
    #expect(forGood.verb == .deleteForGood)
    #expect(ActionText.done(forGood, MutationResult(done: [id(2)], copiesDeleted: 2), english)
      == "1 deleted permanently. The 2 copies on this device are in Recently Deleted in Photos.")
  }

  /// Locking: when the system was declined the photo is locked on the server and still in Photos here, and the toast says so.
  @Test func lockingSaysAPhotoStillInPhotosIsLockedOnlyOnTheServer() throws {
    let lock = try #require(plan(.lock, [photo(1, device: true)], deletes: true))
    #expect(ActionText.done(lock, MutationResult(done: [id(1)], copiesDeleted: 1), english) == "1 added to the locked folder")
    #expect(ActionText.done(lock, MutationResult(done: [id(1)], copiesKept: 1), english)
      == "1 added to the locked folder. It is locked on the server but still in Photos on this device.")
    #expect(ActionText.done(lock, MutationResult(done: [id(1), id(2)], copiesKept: 2), english)
      == "2 added to the locked folder. 2 are locked on the server but still in Photos on this device.")
  }

  @Test func whatFailedIsCountedAndTheServersWordsAreItsOwn() {
    let some = MutationResult(done: [id(1)], failed: [id(2): .forbidden, id(3): .forbidden], error: .forbidden)
    #expect(ActionText.failed(some, english) == "2 photos could not be changed")
    let words = MutationResult(failed: [id(2): .validation("Photo is busy")], error: .validation("Photo is busy"))
    #expect(ActionText.failed(words, english) == "1 photo could not be changed. Photo is busy")
    let rights = MutationResult(failed: [id(2): .validation("Not found or no asset.update access")], error: .validation("Not found or no asset.update access"))
    #expect(ActionText.failed(rights, english) == "1 photo could not be changed")
    for error in [AppError.offline, .unreachable, .unverifiedNetwork, .localNetworkNotAllowed] {
      #expect(ActionText.failed(MutationResult(failed: [id(2): error], error: error), english) == "The server cannot be reached. Nothing was changed.")
    }
    let half = MutationResult(done: [id(1)], failed: [id(2): .unreachable], error: .unreachable)
    #expect(ActionText.failed(half, english) == "1 photo could not be changed", "something was")
    #expect(ActionText.failed(MutationResult(done: [id(1)]), english) == nil)
  }
}

/// What sits in the bar and what under More.
struct SelectionOfferTests {
  private static func everything(_: SelectionItem) -> Bool { true }

  private func offer(
    _ photos: [ActionPhoto], _ surface: ActionSurface = .photos, role: SpaceRole? = nil, readOnly: Bool = false, trash: Bool = true,
    spaces: Int = 0, can: (SelectionItem) -> Bool = everything
  ) -> SelectionOffer {
    let place = ActionPlace(surface, role: role, removableSpaces: spaces)
    let policy = ActionPolicy(Policy(role, readOnly: readOnly), tagsEnabled: true, trashEnabled: trash, removableSpaces: spaces)
    return SelectionOffer(photos, in: place, policy, can: can)
  }

  @Test func theBarIsThePrototypesAndEverythingElseIsUnderMore() {
    let all = offer([photo(1, device: true), photo(2, remote: false)], spaces: 1)
    #expect(all.bar == [.action(.share), .action(.favorite), .addTo, .action(.archive), .action(.delete)])
    #expect(all.menu == [
      .action(.shareLink), .action(.download), .action(.removeFromSpaces), .action(.tag), .action(.editDateTime), .action(.editLocation),
      .action(.lock), .action(.removeDeviceCopy), .action(.upload),
    ])
    #expect(Set(all.bar).isDisjoint(with: all.menu))
  }

  @Test func theTrashAndTheLockedFolderHaveBarsOfTheirOwn() {
    #expect(offer([photo(1, trashed: true)], .trash).bar == [.action(.restore), .action(.delete)])
    #expect(offer([photo(1, trashed: true)], .trash).menu.isEmpty)
    let locked = offer([photo(1, visibility: .locked)], .locked)
    #expect(locked.bar == [.action(.share), .action(.lock), .action(.delete)] && locked.menu == [.action(.download)])
    #expect(locked.title(.action(.lock)) == S.remove_from_locked_folder && locked.title(.action(.delete)) == S.delete)
  }

  @Test func aViewerOfASpaceMaySaveAndLike() {
    let viewer = offer([photo(1, mine: false)], .space, role: .viewer)
    #expect(viewer.bar == [.action(.share), .action(.favorite), .addTo] && viewer.menu == [.action(.download)])
    let editor = offer([photo(1, mine: false)], .space, role: .editor)
    #expect(editor.menu == [.action(.download), .action(.shareLink), .action(.removeFromSpace)])
  }

  /// With the switch on: a photo only here is deleted here, the copy of one on the server can be removed.
  @Test func photosOfThisDeviceCanBeDeletedHere() {
    let only = offer([photo(1, remote: false)])
    #expect(only.bar == [.action(.share), .addTo, .action(.delete)] && only.menu == [.action(.upload)])
    #expect(offer([photo(1, device: true)]).menu.contains(.action(.removeDeviceCopy)))
    #expect(!offer([photo(1)]).menu.contains(.action(.removeDeviceCopy)), "nothing of it is here")
  }

  @Test func inViewOnlyModeNothingIsOffered() {
    let nothing = offer([photo(1)], readOnly: true)
    #expect(nothing.bar.isEmpty && nothing.menu.isEmpty && nothing.picker == .none)
  }

  @Test func whatNobodyDoesIsNotShown() {
    let some = offer([photo(1)]) { $0 == .action(.share) || $0 == .action(.archive) }
    #expect(some.bar == [.action(.share), .action(.archive)] && some.menu.isEmpty)
    #expect(!offer([photo(1)]) { $0 != .addTo }.bar.contains(.addTo))
  }

  @Test func aNameSaysWhatTheTapDoes() {
    let on = offer([photo(1, visibility: .archive, favorite: true, stack: 9)], .archive)
    #expect(on.title(.action(.favorite)) == S.unfavorite && on.symbol(.action(.favorite)) == "heart.fill")
    #expect(on.title(.action(.archive)) == S.unarchive && on.title(.action(.stack)) == S.unstack)
    let off = offer([photo(1), photo(2)])
    #expect(off.title(.action(.favorite)) == S.favorite && off.title(.action(.archive)) == S.archive && off.title(.action(.stack)) == S.stack)
    #expect(off.title(.action(.delete)) == S.trash && off.symbol(.action(.delete)) == "trash")
    // Without a trash on the server it is called Delete.
    #expect(offer([photo(1)], trash: false).title(.action(.delete)) == S.delete)
    let items = PhotoAction.allCases.map { SelectionItem.action($0) } + [.addTo]
    #expect(Set(items.map { off.symbol($0) }).count == items.count - 1, "removing from one space or from some looks the same")
  }

  /// Without the server only what does not need it works.
  @Test func whatNeedsTheServer() {
    let without = (PhotoAction.allCases.map { SelectionItem.action($0) } + [.addTo]).filter { !$0.needsServer }
    #expect(without == [.action(.troubleshoot), .action(.share), .action(.removeDeviceCopy), .action(.upload)])
  }

  /// The whole table of Flutter's sheets: what the bar and the menu show together is what it offers, as far as it may.
  @Test(arguments: ActionSurface.allCases) func nothingThatIsOfferedIsLost(_ surface: ActionSurface) {
    for photos in [[photo(1)], [photo(1, device: true), photo(2, mine: false)], [photo(1, remote: false)], [photo(1, trashed: true), photo(2)]] {
      for role in [nil, SpaceRole.viewer, .editor, .owner] {
        let policy = ActionPolicy(Policy(role), tagsEnabled: true, trashEnabled: true, removableSpaces: 1)
        let offered = offeredActions(photos, on: surface, policy).actions.map { SelectionItem.action($0) }
        let shown = offer(photos, surface, role: role, spaces: 1)
        let lost = Set(offered).subtracting(shown.bar + shown.menu)
        #expect(lost.isSubset(of: [.action(.delete), .action(.removeDeviceCopy)]), "\(lost)")
        #expect((shown.bar + shown.menu).filter { $0 != .addTo }.allSatisfy(offered.contains))
      }
    }
  }
}
