import CoreAPI
import CoreModel
import Foundation
import GalleryStrings

/// Something in the bar of a selection or in its menu.
public enum SelectionItem: Hashable, Sendable {
  case action(PhotoAction)
  case addTo

  /// What it does needs the server. Sharing and uploading know themselves what they need.
  var needsServer: Bool {
    switch self {
    case .action(.share), .action(.upload), .action(.removeDeviceCopy), .action(.troubleshoot): false
    default: true
    }
  }
}

/// What a selection offers now. Worked out away from the screen, because a selection may be a whole library.
public struct SelectionOffer: Hashable, Sendable {
  public var bar: [SelectionItem] = []
  public var menu: [SelectionItem] = []
  public var picker = AddToPicker.none
  /// All of what can be a favorite is one, and so on: the action takes back.
  public var favorite = true
  public var archive = true
  public var lock = true
  public var stack = true
  public var deletes = DeletePlan.Kind.trash

  public init() {}

  /// Before anything is known of the photos.
  public init(usual place: ActionPlace, _ can: (SelectionItem) -> Bool) { bar = Self.bar(on: place.surface).filter(can) }

  /// `can` says what somebody does: an action without anybody is not shown.
  public init(
    _ photos: [ActionPhoto], in place: ActionPlace, _ policy: ActionPolicy, deletesDevicePhotos: Bool = DeviceDeletionSwitch.isOn,
    can: (SelectionItem) -> Bool
  ) {
    let offered = offeredActions(photos, on: place.surface, policy)
    picker = offered.picker
    favorite = FavoritePlan(photos)?.favorite ?? true
    archive = ArchivePlan(photos, on: place.surface)?.archive ?? true
    lock = LockPlan(photos)?.lock ?? (place.surface != .locked)
    stack = StackPlan(photos)?.stack ?? true
    deletes = DeletePlan(photos, trashEnabled: policy.trashEnabled)?.kind ?? (policy.trashEnabled ? .trash : .forGood)
    let here = offered.actions.filter { action in
      guard can(.action(action)) else { return false }
      switch action {
      // Offered where a plan says what it does: a photo of this device only while deleting them is on.
      case .delete, .removeDeviceCopy:
        return PlannedAction(action, photos, in: place, trashEnabled: policy.trashEnabled, deletesDevicePhotos: deletesDevicePhotos) != nil
      default: return true
      }
    }
    var items = here.map { SelectionItem.action($0) }
    if picker != .none, can(.addTo) { items.append(.addTo) }
    bar = Self.bar(on: place.surface).filter { items.contains($0) }
    menu = items.filter { !bar.contains($0) }
  }

  /// The prototype's. Everything else is under More.
  static func bar(on surface: ActionSurface) -> [SelectionItem] {
    switch surface {
    case .deviceAlbum: [.action(.share), .action(.upload), .action(.delete)]
    case .trash: [.action(.restore), .action(.delete)]
    case .locked: [.action(.share), .action(.lock), .action(.delete)]
    default: [.action(.share), .action(.favorite), .addTo, .action(.archive), .action(.delete)]
    }
  }

  public func title(_ item: SelectionItem) -> StringKey {
    switch item {
    case .addTo: S.add_to
    case let .action(action):
      switch action {
      case .troubleshoot: S.troubleshoot
      case .share: S.share
      case .shareLink: S.share_link
      case .download: S.download
      case .delete: deletes == .trash ? S.trash : S.delete
      case .favorite: favorite ? S.favorite : S.unfavorite
      case .archive: archive ? S.archive : S.unarchive
      case .removeFromSpaces, .removeFromSpace: S.remove_from_space
      case .tag: S.tag
      case .editDateTime: S.control_bottom_app_bar_edit_time
      case .editLocation: S.control_bottom_app_bar_edit_location
      case .lock: lock ? S.move_to_locked_folder : S.remove_from_locked_folder
      case .stack: stack ? S.stack : S.unstack
      case .removeDeviceCopy: S.control_bottom_app_bar_delete_from_local
      case .upload: S.upload
      case .removeFromAlbum: S.remove_from_album
      case .setAlbumCover: S.set_as_album_cover
      case .restore: S.restore
      }
    }
  }

  public func symbol(_ item: SelectionItem) -> String {
    switch item {
    case .addTo: "plus.rectangle.on.rectangle"
    case let .action(action):
      switch action {
      case .troubleshoot: "stethoscope"
      case .share: "square.and.arrow.up"
      case .shareLink: "link"
      case .download: "arrow.down.circle"
      case .delete: deletes == .trash ? "trash" : "trash.slash"
      case .favorite: favorite ? "heart" : "heart.fill"
      case .archive: archive ? "archivebox" : "tray.and.arrow.up"
      case .removeFromSpaces, .removeFromSpace: "person.2.slash"
      case .tag: "tag"
      case .editDateTime: "calendar"
      case .editLocation: "mappin.and.ellipse"
      case .lock: lock ? "lock" : "lock.open"
      case .stack: stack ? "square.stack" : "square.stack.3d.up.slash"
      case .removeDeviceCopy: "iphone.slash"
      case .upload: "icloud.and.arrow.up"
      case .removeFromAlbum: "rectangle.stack.badge.minus"
      case .setAlbumCover: "photo.badge.checkmark"
      case .restore: "arrow.uturn.backward"
      }
    }
  }

  public func isDestructive(_ item: SelectionItem) -> Bool {
    switch item {
    case .action(.delete), .action(.removeDeviceCopy): true
    default: false
    }
  }
}
