public enum AlbumRole: String, CaseIterable, Sendable {
  case viewer, editor, owner

  /// Nil, which no policy grants anything to, for a role this version does not know.
  public init?(wire: String?) {
    guard let wire else { return nil }
    self.init(rawValue: wire)
  }
}

public enum AlbumOperation: CaseIterable, Sendable {
  case edit, addPhotos, removePhotos, setCover, changeOrder, setActivity, addUsers, removeUsers, leave, shareLink, linkToSpace
  case unlinkFromSpace, delete
  /// Pin or unpin it (`remote_album.page.dart` `canPin`).
  case pin
}

public enum AlbumAccess: Hashable, Sendable {
  case hidden
  /// Offered, and not possible without the server.
  case offline
  case allowed
}

/// Everything but the role that albums depend on.
public struct AlbumContext: Hashable, Sendable {
  public var canEditorsEdit: Bool
  public var hasSpaceAlbums: Bool
  public var canPin: Bool
  public var readOnly: Bool
  public var isOnline: Bool

  public init(_ capabilities: Capabilities = .unknown, readOnly: Bool = false, isOnline: Bool = true) {
    canEditorsEdit = capabilities.contains(.albumEditors)
    hasSpaceAlbums = capabilities.contains(.spaceAlbums)
    canPin = capabilities.contains(.albumPinning)
    self.readOnly = readOnly
    self.isOnline = isOnline
  }
}

/// What is offered; the server decides in the end. A role that is not known grants nothing (`remote_album.page.dart`,
/// `album_options.page.dart`).
public func albumAccess(_ operation: AlbumOperation, _ role: AlbumRole?, _ context: AlbumContext) -> AlbumAccess {
  let isOwner = role == .owner
  let offered = switch operation {
  case .edit: isOwner || role == .editor && context.canEditorsEdit
  case .addPhotos: isOwner || role == .editor
  case .leave: role == .editor || role == .viewer
  case .linkToSpace, .unlinkFromSpace: isOwner && context.hasSpaceAlbums
  case .pin: isOwner && context.canPin
  case .removePhotos, .setCover, .changeOrder, .setActivity, .addUsers, .removeUsers, .shareLink, .delete: isOwner
  }
  if !offered || context.readOnly { return .hidden }
  return context.isOnline ? .allowed : .offline
}

/// Whether a picker offers an album as a place for photos. The server refuses a viewer's whole request, so such an album is a dead
/// end; one whose role has not arrived may be a good one, and stays (`album_permissions.dart`).
public func mayReceivePhotos(_ role: AlbumRole?) -> Bool { role != .viewer }
