// Who may make, change and delete shared links, share with partners, like and comment (26 to 28). Pure: the server decides in
// the end, and this only says what is offered. What is not known grants nothing.

/// Everything 26 to 28 offer that somebody may or may not do.
public enum SharingOperation: String, CaseIterable, Sendable {
  /// A link of photos, from a selection or the viewer.
  case linkPhotos
  /// A link of a whole album, from its page.
  case linkAlbum
  /// A link of photos of a space, covering other members' (Gallery 5.5).
  case linkSpace
  case editLink, deleteLink
  case addPartner, removePartner, partnerInTimeline
  case like, comment
  /// One's own like or comment.
  case removeOwnActivity
  /// Somebody else's.
  case removeOthersActivity
}

/// How the viewer belongs to an album: its owner or one it is shared with. Nil for anyone else, a space's members included.
public enum AlbumRelation: String, CaseIterable, Sendable {
  case owner, editor, viewer
}

public enum SharingBlock: Hashable, Sendable {
  case offline
  /// The album's owner has turned likes and comments off: what was said stays to read.
  case turnedOff
}

public enum SharingAccess: Hashable, Sendable {
  case hidden
  case disabled(SharingBlock)
  case allowed

  public var isOffered: Bool { self != .hidden }
}

/// What the answer depends on.
public struct SharingFacts: Hashable, Sendable {
  /// Nil while nobody is signed in.
  public var viewer: RemoteId?
  /// Somebody who opened a shared link: no account of theirs is known here.
  public var isLinkVisitor: Bool
  public var isOnline: Bool
  /// 12.5.
  public var isReadOnly: Bool
  public var album: AlbumRelation?
  public var isActivityEnabled: Bool
  public var spaceRole: SpaceRole?

  public init(
    viewer: RemoteId?, isLinkVisitor: Bool = false, isOnline: Bool = true, isReadOnly: Bool = false, album: AlbumRelation? = nil,
    isActivityEnabled: Bool = true, spaceRole: SpaceRole? = nil
  ) {
    self.viewer = viewer
    self.isLinkVisitor = isLinkVisitor
    self.isOnline = isOnline
    self.isReadOnly = isReadOnly
    self.album = album
    self.isActivityEnabled = isActivityEnabled
    self.spaceRole = spaceRole
  }
}

/// A link of an album is its owner's to make, as Flutter offers it (`remote_album.page.dart`), although the server lets editors
/// too. A link of a space is for its owners and editors (`shared-link.service.ts` `requireSpaceEditor`). Likes and comments are
/// for those an album is shared with, not for a space's members who see it through the space (`checkCreateAccess`), and one's
/// own goes, and in one's own album everybody's (`ActivityDelete`).
public func sharingAccess(_ operation: SharingOperation, _ f: SharingFacts) -> SharingAccess {
  guard f.viewer != nil, !f.isLinkVisitor, !f.isReadOnly else { return .hidden }
  let offered: Bool
  var turnedOff = false
  switch operation {
  case .linkPhotos, .editLink, .deleteLink, .addPartner, .removePartner, .partnerInTimeline: offered = true
  case .linkAlbum: offered = f.album == .owner
  case .linkSpace: offered = f.spaceRole == .owner || f.spaceRole == .editor
  case .like, .comment:
    offered = f.album != nil
    turnedOff = !f.isActivityEnabled
  case .removeOwnActivity: offered = f.album != nil
  case .removeOthersActivity: offered = f.album == .owner
  }
  if !offered { return .hidden }
  if turnedOff { return .disabled(.turnedOff) }
  return f.isOnline ? .allowed : .disabled(.offline)
}

/// Likes and comments show for albums that are shared and whose owner wants them (`ViewerActionContext.Album`).
public func hasActivity(isShared: Bool, isActivityEnabled: Bool) -> Bool { isShared && isActivityEnabled }

/// What a server says, as a screen may show it: no control characters and nothing that turns the direction of what follows.
/// `lines` keeps line breaks, for comments and descriptions.
public func serverLine(_ text: String?, lines: Bool = false) -> String {
  guard let text else { return "" }
  var out = String.UnicodeScalarView()
  for c in text.unicodeScalars {
    switch c.value {
    case 0x0A where lines: out.append(c)
    case 0x00...0x1F, 0x7F...0x9F, 0x200E, 0x200F, 0x202A...0x202E, 0x2066...0x2069: continue
    default: out.append(c)
    }
  }
  return String(out)
}
