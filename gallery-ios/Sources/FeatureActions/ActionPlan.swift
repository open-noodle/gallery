import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// Where photos were selected, and what the viewer may do there.
public struct ActionPlace: Hashable, Sendable {
  public var surface: ActionSurface
  /// In the space of a space surface. Read-only mode is the app's, see `ActionPorts`.
  public var role: SpaceRole?
  /// How many spaces the selection could be taken out of.
  public var removableSpaces: Int

  public init(_ surface: ActionSurface, role: SpaceRole? = nil, removableSpaces: Int = 0) {
    self.surface = surface
    self.role = role
    self.removableSpaces = removableSpaces
  }
}

/// What is done to photos, as the words for it go.
public enum ActionVerb: String, CaseIterable, Sendable {
  case favorite, unfavorite, archive, unarchive, trash, deleteForGood, restore, lock, unlock, stack, unstack, putOnTop, removeCopies, deleteDevice

  /// Photos that were here are gone afterwards, so they fly. An album keeps what is archived, as it keeps what is not.
  func leaves(_ surface: ActionSurface) -> Bool {
    switch self {
    case .favorite, .unfavorite, .stack, .unstack, .putOnTop, .removeCopies: false
    case .trash, .deleteForGood, .lock, .unlock, .restore, .deleteDevice: true
    case .archive:
      switch surface {
      case .photos, .person, .place, .map, .search, .videos, .recentlyAdded, .recentlyTaken: true
      default: false
      }
    case .unarchive: surface == .archive
    }
  }
}

/// What the user is asked before.
public struct ActionQuestion: Hashable, Sendable {
  public let title: StringKey
  public let text: [StringKey]
  public let button: StringKey
  public let isDestructive: Bool
}

/// One action on these photos, decided and not begun.
public struct PlannedAction: Hashable, Sendable {
  public let verb: ActionVerb
  public let mutation: Mutation
  /// Of the photos it acts on, which may be fewer than were selected.
  public let rows: Set<RowKey>
  public let question: ActionQuestion?
  public let leaves: Bool
  /// Copies on this device that stay, and are said to.
  public let copiesStay: Int
  /// Which row a photo of the server is.
  public let keys: [RemoteId: RowKey]
}

extension PlannedAction {
  /// Nil when there is nothing to do: for actions that are no mutation, and for photos it does not apply to. While
  /// `deletesDevicePhotos` is off no plan names a photo of this device.
  public init?(
    _ action: PhotoAction, _ photos: [ActionPhoto], in place: ActionPlace, trashEnabled: Bool,
    deletesDevicePhotos: Bool = DeviceDeletionSwitch.isOn
  ) {
    func ids(_ refs: [AssetRef]) -> [RemoteId] { refs.compactMap(\.remote) }
    func rows(_ refs: [AssetRef]) -> Set<RowKey> { Set(refs.map(\.row)) }
    func make(
      _ verb: ActionVerb, _ mutation: Mutation, _ rows: Set<RowKey>, question: ActionQuestion? = nil, copiesStay: Int = 0
    ) -> PlannedAction {
      let keys = photos.compactMap { photo in photo.ref.remote.map { ($0, photo.ref.row) } }.filter { rows.contains($0.1) }
      return PlannedAction(
        verb: verb, mutation: mutation, rows: rows, question: question, leaves: verb.leaves(place.surface), copiesStay: copiesStay,
        keys: Dictionary(keys) { a, _ in a })
    }
    let made: PlannedAction?
    switch action {
    case .favorite:
      made = FavoritePlan(photos).map {
        make($0.favorite ? .favorite : .unfavorite, .favorite(ids($0.photos), $0.favorite), rows($0.photos))
      }
    case .archive:
      made = ArchivePlan(photos, on: place.surface).map {
        make($0.archive ? .archive : .unarchive, $0.archive ? .archive(ids($0.photos)) : .unarchive(ids($0.photos)), rows($0.photos))
      }
    case .lock:
      made = LockPlan(photos).map { plan in
        guard plan.lock else { return make(.unlock, .unlock(ids(plan.photos)), rows(plan.photos)) }
        let copies = deletesDevicePhotos ? plan.deviceCopies : []
        let text: StringKey? = plan.deviceCopies.isEmpty ? nil : deletesDevicePhotos ? S.action_remove_copies_alert : S.action_lock_copies_stay
        let question = text.map { ActionQuestion(title: S.move_to_locked_folder, text: [$0], button: S.confirm, isDestructive: false) }
        return make(.lock, .lock(ids(plan.photos), copies: copies), rows(plan.photos), question: question)
      }
    case .stack:
      made = StackPlan(photos).map { plan in
        plan.stack
          ? make(.stack, .stack(ids(plan.photos)), rows(plan.photos))
          : make(.unstack, .unstack(ids(plan.photos), stacks: plan.stacks.compactMap { RemoteId($0) }), rows(plan.photos))
      }
    case .restore:
      let refs = restorable(photos)
      made = refs.isEmpty ? nil : make(.restore, .restore(ids(refs)), rows(refs))
    case .delete:
      made = DeletePlan(photos, trashEnabled: trashEnabled).flatMap { plan in
        Self.delete(plan, photos, deletesDevicePhotos, make)
      }
    case .removeDeviceCopy:
      let copies = photos.filter(\.ref.isMerged)
      guard deletesDevicePhotos, !copies.isEmpty else { return nil }
      let question = ActionQuestion(
        title: S.control_bottom_app_bar_delete_from_local, text: [S.action_remove_copies_alert], button: S.delete, isDestructive: true)
      made = make(.removeCopies, .removeCopies(copies.compactMap(\.ref.device)), Set(copies.map(\.ref.row)), question: question)
    case .troubleshoot, .share, .shareLink, .download, .removeFromSpaces, .tag, .editDateTime, .editLocation, .upload, .removeFromAlbum,
         .setAlbumCover, .removeFromSpace:
      made = nil
    }
    guard let made else { return nil }
    self = made
  }

  /// Another photo of a stack becomes the one it is shown by. Nil for the one that is.
  static func putOnTop(_ row: ViewerRow) -> PlannedAction? {
    guard let id = row.ref.remote, let stack = row.stack, !row.isStackTop else { return nil }
    return PlannedAction(
      verb: .putOnTop, mutation: .setStackCover(id, stack: stack), rows: [row.ref.row], question: nil, leaves: false, copiesStay: 0,
      keys: [id: row.ref.row])
  }

  /// Three ways: the server's trash, for good, or photos that are only on this device.
  private static func delete(
    _ plan: DeletePlan, _ photos: [ActionPhoto], _ deletesDevicePhotos: Bool,
    _ make: (ActionVerb, Mutation, Set<RowKey>, ActionQuestion?, Int) -> PlannedAction
  ) -> PlannedAction? {
    let mine = Set(plan.remote)
    let onServer = Set(photos.filter { $0.ref.remote.map { mine.contains($0) } ?? false }.map(\.ref.row))
    let copies = deletesDevicePhotos ? plan.device : []
    let withCopies = photos.filter { onServer.contains($0.ref.row) && $0.ref.device != nil }.count
    let all = deletesDevicePhotos ? onServer.union(photos.filter { $0.ref.device != nil }.map(\.ref.row)) : onServer
    if plan.remote.isEmpty {
      // Nothing of mine is on the server: off, there is nothing left to do.
      guard !copies.isEmpty else { return nil }
      let text = plan.hasDeviceOnly
        ? S.action_delete_device_only_alert : plan.hasOthers ? S.action_delete_others_copies_alert : S.action_remove_copies_alert
      let question = ActionQuestion(title: S.delete, text: [text], button: S.delete, isDestructive: true)
      return make(.deleteDevice, .deleteDevicePhotos(copies), all, question, 0)
    }
    let stay = deletesDevicePhotos ? 0 : withCopies
    switch plan.kind {
    case .trash:
      let question = copies.isEmpty
        ? nil : ActionQuestion(title: S.trash, text: [S.action_trash_everywhere_alert], button: S.trash, isDestructive: true)
      return make(.trash, .trash(plan.remote, copies: copies), all, question, stay)
    case .forGood:
      let text = copies.isEmpty ? [S.action_delete_server_alert] : [S.action_delete_everywhere_alert]
      let question = ActionQuestion(
        title: S.delete_dialog_title, text: text + (stay > 0 ? [S.action_copies_stay] : []), button: S.delete_permanently,
        isDestructive: true)
      return make(.deleteForGood, .deleteForGood(plan.remote, copies: copies), all, question, stay)
    }
  }
}

/// What is said afterwards.
enum ActionText {
  /// Nil when nothing was done: then there is nothing to claim.
  static func done(_ plan: PlannedAction, _ result: MutationResult, _ tr: Strings) -> String? {
    let count = plan.mutation.assets.isEmpty ? result.copiesDeleted : result.done.count
    // Every copy stayed: the check found none of them on the server as they are here.
    if count == 0, plan.verb == .removeCopies, !result.declined, result.copiesKept > 0 {
      return tr(S.action_copies_kept, ["count": .number(result.copiesKept)])
    }
    guard count > 0 else { return nil }
    let n: KeyValuePairs<String, Argument> = ["count": .number(count)]
    let text = switch plan.verb {
    case .favorite: tr(S.favorite_action_prompt, n)
    case .unfavorite: tr(S.unfavorite_action_prompt, n)
    case .archive: tr(S.archive_action_prompt, n)
    case .unarchive: tr(S.unarchive_action_prompt, n)
    case .trash: tr(S.trash_action_prompt, n)
    case .deleteForGood: tr(S.delete_permanently_action_prompt, n)
    case .restore: tr(S.assets_restored_count, n)
    case .lock: tr(S.move_to_lock_folder_action_prompt, n)
    case .unlock: tr(S.remove_from_lock_folder_action_prompt, n)
    case .stack: tr(S.stacked_assets_count, n)
    case .unstack: tr(S.unstacked_assets_count, n)
    case .putOnTop: tr(S.stack_top_photo_updated)
    case .removeCopies, .deleteDevice: tr(S.cleanup_deleted_assets, n)
    }
    var parts = [text]
    if plan.copiesStay > 0, plan.verb == .trash { parts.append(tr(S.action_copies_stay, ["count": .number(plan.copiesStay)])) }
    if result.copiesKept > 0, plan.verb == .removeCopies { parts.append(tr(S.action_copies_kept, ["count": .number(result.copiesKept)])) }
    // Deleted everywhere: the copies here are in Photos' Recently Deleted, which Undo (the server's trash) does not reach.
    if result.copiesDeleted > 0, plan.verb == .trash || plan.verb == .deleteForGood {
      parts.append(tr(S.action_copies_in_recently_deleted, ["count": .number(result.copiesDeleted)]))
    }
    // The system was asked after the server locked them, and declined: locked there, still in Photos here.
    if result.copiesKept > 0, plan.verb == .lock, !plan.mutation.copies.isEmpty {
      parts.append(tr(S.action_lock_copies_kept, ["count": .number(result.copiesKept)]))
    }
    return parts.joined(separator: plan.verb == .removeCopies ? ", " : ". ")
  }

  /// Nil when nothing failed.
  static func failed(_ result: MutationResult, _ tr: Strings) -> String? {
    guard let error = result.error else { return nil }
    if result.done.isEmpty, result.copiesDeleted == 0 {
      switch error {
      case .offline, .unreachable, .unverifiedNetwork, .localNetworkNotAllowed: return tr(S.action_offline)
      default: break
      }
    }
    let count = max(result.failed.count, 1)
    var text = tr(S.action_failed, ["count": .number(count)])
    if case let .validation(message?) = error, !message.isEmpty, !message.hasPrefix("Not found or no ") { text += ". \(message)" }
    return text
  }
}
