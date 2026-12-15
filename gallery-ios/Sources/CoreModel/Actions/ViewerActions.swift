// What the viewer may offer for the photo on screen. The same answers as the Flutter app's
// `ActionButtonType.shouldShow`, of which `fixtures/actions/viewer-eligibility.json` is the whole truth table. Where an
// action sits, in the bar, under Add or in the menu, is the viewer's business.

public enum ViewerAction: String, CaseIterable, Sendable {
  case openInfo, likeActivity, share, shareLink, cast, setAlbumCover, similarPhotos, setProfilePicture, viewInTimeline, slideshow
  case download, upload, openInBrowser, unstack, archive, unarchive, moveToLockFolder, removeFromLockFolder, removeFromAlbum
  case restoreTrash, deleteLocal, delete, advancedInfo
}

public struct ViewerActionContext: Hashable, Sendable {
  public enum Photo: CaseIterable, Sendable {
    case remoteOnly, remoteWithDeviceCopy
    /// Listed as a photo of this device (a device album) whose server copy is known.
    case deviceWithServerCopy
    case deviceOnly
  }

  public struct Album: Hashable, Sendable {
    public var isShared: Bool
    public var isActivityEnabled: Bool
    public init(isShared: Bool, isActivityEnabled: Bool) {
      self.isShared = isShared
      self.isActivityEnabled = isActivityEnabled
    }
  }

  /// Where the viewer was opened from. `other` is every place not named: an album, a space, favorites, search and so on.
  public enum Origin: CaseIterable, Sendable { case main, deepLink, trash, locked, archive, deviceAlbum, other }

  public var photo: Photo
  public var isOwner = false
  public var isArchived = false
  public var isInLockedView = false
  public var isStacked = false
  public var album: Album?
  public var troubleshooting = false
  public var isCasting = false
  public var origin = Origin.main
  public var selectedCount = 1

  public init(_ photo: Photo) { self.photo = photo }

  private var hasRemote: Bool { photo != .deviceOnly }
  private var isServerRow: Bool { photo == .remoteOnly || photo == .remoteWithDeviceCopy }
  private var isMine: Bool { isOwner && !isInLockedView && hasRemote }

  public func shows(_ action: ViewerAction) -> Bool {
    switch action {
    case .openInfo, .share, .delete, .slideshow: true
    case .advancedInfo: troubleshooting
    case .shareLink, .openInBrowser: !isInLockedView && hasRemote
    case .archive: isMine && !isArchived
    case .unarchive: isMine && isArchived
    case .moveToLockFolder: isMine
    case .removeFromLockFolder: isOwner && isInLockedView && hasRemote
    case .download: !isInLockedView && photo == .remoteOnly
    case .upload: !isInLockedView && photo == .deviceOnly
    case .deleteLocal: !isInLockedView && (photo == .remoteWithDeviceCopy || photo == .deviceWithServerCopy)
    case .restoreTrash: isMine && origin == .trash
    case .removeFromAlbum: isOwner && !isInLockedView && album != nil
    case .setAlbumCover: !isInLockedView && album != nil && selectedCount == 1
    case .unstack: isOwner && !isInLockedView && isStacked && origin != .trash
    case .likeActivity: !isInLockedView && album.map { $0.isShared && $0.isActivityEnabled } ?? false
    // Both need the server's own row, which a photo listed by this device does not have at hand.
    case .similarPhotos: !isInLockedView && isServerRow
    case .setProfilePicture: !isInLockedView && isServerRow && isOwner
    case .viewInTimeline: isOwner && (origin == .other || origin == .deepLink)
    case .cast: isCasting || hasRemote
    }
  }

  public var offered: [ViewerAction] { ViewerAction.allCases.filter(shows) }
}
