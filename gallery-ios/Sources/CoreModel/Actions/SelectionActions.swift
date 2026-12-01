// What a selection may be offered, per surface (16.2). The same answers as the Flutter app's bottom sheets, which
// `fixtures/actions/appendix-b.json` records; where a table elsewhere differs, the recording is right. Pure: nothing here
// knows how an action is drawn or run.

/// One selected photo, as far as actions care.
public struct ActionPhoto: Hashable, Sendable {
  public enum Visibility: String, CaseIterable, Sendable { case timeline, archive, hidden, locked }

  public let ref: AssetRef
  /// Mine on the server. Meaningless for a photo that is only on this device.
  public var isOwned: Bool
  public var visibility: Visibility
  public var isTrashed: Bool
  public var isFavorite: Bool
  /// The server's stack, if any.
  public var stack: String?
  /// Listed as a photo of this device (a device album): the server's copy, if there is one, is not acted on from there.
  public var isDeviceRow: Bool

  public init(
    _ ref: AssetRef, isOwned: Bool = false, visibility: Visibility = .timeline, isTrashed: Bool = false, isFavorite: Bool = false,
    stack: String? = nil, isDeviceRow: Bool = false
  ) {
    self.ref = ref
    self.isOwned = isOwned
    self.visibility = visibility
    self.isTrashed = isTrashed
    self.isFavorite = isFavorite
    self.stack = stack
    self.isDeviceRow = isDeviceRow
  }

  var isRemote: Bool { ref.remote != nil && !isDeviceRow }
  var isMine: Bool { isRemote && isOwned }
}

public enum PhotoAction: String, CaseIterable, Sendable {
  case troubleshoot, share, shareLink, download, delete, favorite, archive, removeFromSpaces, tag, editDateTime, editLocation
  case lock, stack, removeDeviceCopy, upload, removeFromAlbum, setAlbumCover, removeFromSpace, restore
}

/// Where the selection was made. Person, place, map, search, videos and the two recent lists offer what Photos offers,
/// except removing from spaces (16.9).
public enum ActionSurface: Hashable, CaseIterable, Sendable {
  case photos, person, place, map, search, videos, recentlyAdded, recentlyTaken
  case favorites, archive
  case ownAlbum, otherAlbum
  case space, spaceAlbum
  case partner, deviceAlbum, trash, locked
}

/// Where the photos can be added to from this selection.
public enum AddToPicker: Hashable, Sendable {
  case none
  /// A partner's photos go to albums, not to spaces.
  case albumsOnly
  case albumsAndSpaces
  /// A space is no destination for its own photos.
  case albumsAndOtherSpaces
}

/// What the answer depends on beyond the photos and the surface.
public struct ActionPolicy: Hashable, Sendable {
  /// The viewer's rights in the space of a space surface, and read-only mode.
  public var policy: Policy
  public var tagsEnabled: Bool
  /// The server's trash is on.
  public var trashEnabled: Bool
  public var troubleshooting: Bool
  /// How many spaces the selection could be taken out of.
  public var removableSpaces: Int

  public init(
    _ policy: Policy = Policy(), tagsEnabled: Bool, trashEnabled: Bool, troubleshooting: Bool = false, removableSpaces: Int = 0
  ) {
    self.policy = policy
    self.tagsEnabled = tagsEnabled
    self.trashEnabled = trashEnabled
    self.troubleshooting = troubleshooting
    self.removableSpaces = removableSpaces
  }
}

public struct OfferedActions: Hashable, Sendable {
  /// In the order the surface lists them.
  public let actions: [PhotoAction]
  public let picker: AddToPicker
}

/// Everything a selection offers. Read-only mode offers nothing (12.5).
public func offeredActions(_ selection: [ActionPhoto], on surface: ActionSurface, _ policy: ActionPolicy) -> OfferedActions {
  guard !policy.policy.readOnly else { return OfferedActions(actions: [], picker: .none) }
  // A device photo that is also on the server counts here, although no remote action would touch it.
  let hasRemote = selection.contains { $0.ref.remote != nil }
  let canEditSpace = policy.policy.canEditSpace
  let listed: [PhotoAction] = switch surface {
  case .photos, .person, .place, .map, .search, .videos, .recentlyAdded, .recentlyTaken:
    [.share, .shareLink, .download, .delete, .favorite, .archive]
      + (surface == .photos && policy.removableSpaces > 0 ? [.removeFromSpaces] : [])
      + [.tag, .editDateTime, .editLocation, .lock, .stack, .removeDeviceCopy, .upload]
  case .favorites:
    [.share, .shareLink, .favorite, .archive, .download, .delete, .editDateTime, .editLocation, .lock, .stack, .removeDeviceCopy]
  case .archive:
    [.share, .shareLink, .archive, .favorite, .download, .delete, .editDateTime, .editLocation, .lock, .stack, .removeDeviceCopy]
  case .ownAlbum:
    [.share, .shareLink, .archive, .favorite, .download, .delete, .editDateTime, .editLocation, .lock, .stack, .removeDeviceCopy]
      + [.removeFromAlbum, .setAlbumCover]
  case .otherAlbum: [.share, .shareLink, .download, .removeDeviceCopy]
  case .space: [.share, .download, .favorite] + (canEditSpace ? [.shareLink, .removeFromSpace] : [])
  case .spaceAlbum: [.share, .download] + (canEditSpace ? [.removeFromAlbum] : [])
  case .partner: [.share, .download]
  case .deviceAlbum: [.share, .delete, .removeDeviceCopy, .upload]
  case .trash: [.delete, .restore]
  case .locked: [.share, .download, .delete, .lock]
  }
  let picker: AddToPicker = switch surface {
  case .trash, .locked: .none
  case .partner: .albumsOnly
  case .space: .albumsAndOtherSpaces
  case .favorites: hasRemote ? .albumsAndSpaces : .none
  default: .albumsAndSpaces
  }
  let applicable = listed.filter { applies($0, selection, on: surface, policy) }
  return OfferedActions(
    actions: (policy.troubleshooting && selection.count == 1 ? [.troubleshoot] : []) + applicable, picker: picker
  )
}

private func applies(_ action: PhotoAction, _ selection: [ActionPhoto], on surface: ActionSurface, _ policy: ActionPolicy) -> Bool
{
  switch action {
  case .troubleshoot: selection.count == 1
  case .share: !selection.isEmpty
  // The space album's own remove button is there for any selection of an editor.
  case .removeFromAlbum where surface == .spaceAlbum: true
  case .shareLink, .download, .removeFromAlbum, .removeFromSpace, .removeFromSpaces: selection.contains(where: \.isRemote)
  case .delete: DeletePlan(selection, trashEnabled: policy.trashEnabled) != nil
  case .favorite: FavoritePlan(selection) != nil
  case .archive: ArchivePlan(selection, on: surface) != nil
  case .tag: policy.tagsEnabled && selection.contains(where: \.isMine)
  case .editDateTime, .editLocation: selection.contains(where: \.isMine)
  case .lock: LockPlan(selection) != nil
  case .stack: StackPlan(selection) != nil
  case .removeDeviceCopy: selection.contains { $0.ref.isMerged }
  case .upload: selection.contains { $0.ref.remote == nil }
  case .setAlbumCover: selection.count(where: \.isRemote) == 1
  case .restore: !restorable(selection).isEmpty
  }
}

// MARK: What each action does to a mixed selection: only what is not yet so (16.3).

/// Anyone who sees a photo may have it as a favorite, so every server photo counts, not only one's own.
public struct FavoritePlan: Hashable, Sendable {
  /// False when all of them already are favorites: then they stop being so.
  public let favorite: Bool
  public let photos: [AssetRef]

  public init?(_ selection: [ActionPhoto]) {
    let remote = selection.filter(\.isRemote)
    guard !remote.isEmpty else { return nil }
    let favorite = remote.contains { !$0.isFavorite }
    self.favorite = favorite
    photos = remote.filter { $0.isFavorite != favorite }.map(\.ref)
  }
}

public struct ArchivePlan: Hashable, Sendable {
  public let archive: Bool
  public let photos: [AssetRef]

  /// Locked photos are neither archived nor unarchived, so a selection of only those has nothing to do.
  public init?(_ selection: [ActionPhoto], on surface: ActionSurface) {
    guard surface != .locked else { return nil }
    let mine = selection.filter(\.isMine)
    let archive = mine.contains { $0.visibility != .archive }
    let targets = mine.filter { $0.visibility == (archive ? .timeline : .archive) }
    guard !targets.isEmpty else { return nil }
    self.archive = archive
    photos = targets.map(\.ref)
  }
}

public struct LockPlan: Hashable, Sendable {
  public let lock: Bool
  public let photos: [AssetRef]
  /// A locked photo still sits in this device's library, so removing its copy is offered. Unlocking leaves the device alone.
  public let deviceCopies: [DeviceKey]

  public init?(_ selection: [ActionPhoto]) {
    let mine = selection.filter(\.isMine)
    guard !mine.isEmpty else { return nil }
    let lock = mine.contains { $0.visibility != .locked }
    let targets = mine.filter { ($0.visibility == .locked) != lock }
    self.lock = lock
    photos = targets.map(\.ref)
    deviceCopies = lock ? targets.compactMap(\.ref.device) : []
  }
}

public struct StackPlan: Hashable, Sendable {
  public let stack: Bool
  /// All of mine, in selection order: a new stack takes in photos of older ones.
  public let photos: [AssetRef]
  public let stacks: [String]

  /// Stacking takes two photos, unstacking one stack.
  public init?(_ selection: [ActionPhoto]) {
    let mine = selection.filter(\.isMine)
    let stack = mine.contains { $0.stack == nil }
    guard mine.count >= (stack ? 2 : 1) else { return nil }
    self.stack = stack
    photos = mine.map(\.ref)
    stacks = mine.compactMap(\.stack)
  }
}

public struct DeletePlan: Hashable, Sendable {
  public enum Kind: Hashable, Sendable {
    /// To the server's trash, or nothing of mine is on the server at all.
    case trash
    /// Nothing brings them back. The action is called Delete then (16.10).
    case forGood
  }

  public let kind: Kind
  public let remote: [RemoteId]
  public let device: [DeviceKey]
  /// Some are only on this device: deleting them there deletes the only copy.
  public let hasDeviceOnly: Bool

  /// What is already in the trash or locked is deleted for good, whatever the server's trash says; one photo that is
  /// neither makes the whole selection go to the trash.
  public init?(_ selection: [ActionPhoto], trashEnabled: Bool) {
    device = selection.compactMap(\.ref.device)
    let mine = selection.filter(\.isMine)
    guard !device.isEmpty || !mine.isEmpty else { return nil }
    remote = mine.compactMap(\.ref.remote)
    let canTrash = mine.isEmpty || (trashEnabled && !mine.allSatisfy { $0.isTrashed || $0.visibility == .locked })
    kind = canTrash ? .trash : .forGood
    hasDeviceOnly = selection.contains { $0.ref.remote == nil }
  }
}

public func restorable(_ selection: [ActionPhoto]) -> [AssetRef] { selection.filter { $0.isMine && $0.isTrashed }.map(\.ref) }

/// Whether a selection may go to a space (18). A space takes all of a request or none, so one photo of someone else's is
/// enough to refuse; a photo that is only on this device is uploaded as one's own.
public enum SpaceTarget: Hashable, Sendable {
  case allowed, notAllMine
  /// Defensive: the locked folder has a sheet of its own.
  case hasLocked
  case tooMany

  public static let limit = 50_000

  public init(_ selection: [ActionPhoto]) {
    if selection.contains(where: { $0.isRemote && !$0.isOwned }) {
      self = .notAllMine
    } else if selection.contains(where: { $0.isRemote && $0.visibility == .locked }) {
      self = .hasLocked
    } else {
      self = selection.count > Self.limit ? .tooMany : .allowed
    }
  }
}

/// Off on the server, there is no trash to show (16.10).
public func showsTrash(_ capabilities: Capabilities) -> Bool { capabilities.contains(.trash) }
