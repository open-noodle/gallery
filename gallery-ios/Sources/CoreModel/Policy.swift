/// What a server can do. Later slices add theirs; a name the server does not declare is simply not here.
public enum Capability: CaseIterable, Sendable {
  case sharedSpaces, spaceAlbums, trash, smartSearch, map, memories, declaredSyncTypes
  /// A favorite is the viewer's own, for anyone's photo.
  case viewerFavorites
  /// Editors of an album may change its name, description and date.
  case albumEditors
  /// Folders for the albums of a space. Declared only: an older Gallery takes a link into a folder and puts it at the top.
  case spaceAlbumFolders
  /// A member hides one album of a space from their own timeline.
  case spaceAlbumHiding
  /// Photos that only a PIN shows, from Immich 1.133 on.
  case lockedFolder
  /// An album's owner pins it, and pinned albums are listed first: Immich 4's feature level 4 (`ServerFeatureLevel.albumPinning`).
  case albumPinning
  /// A model's picks have a star of their own (`specs/2026-12-27-ai-stars-design.md`).
  case aiStars
}

/// Absent means "no" and "not known yet" alike, so a control is hidden until the server says otherwise. `loaded` tells the
/// two apart for screens that must not call a feature unsupported while it is still being read.
public struct Capabilities: Sendable {
  private let available: Set<Capability>
  public let loaded: Bool
  public init(_ available: Set<Capability> = [], loaded: Bool = false) {
    self.available = available
    self.loaded = loaded
  }

  public func contains(_ capability: Capability) -> Bool { available.contains(capability) }
  public static let unknown = Capabilities()
}

public enum SpaceRole: String, CaseIterable, Sendable {
  case viewer, editor, owner

  /// Nil, which no policy grants anything to, for a role this version does not know.
  public init?(wire: String?) {
    guard let wire else { return nil }
    self.init(rawValue: wire)
  }
}

/// What this viewer may do in one scope. The rules per action arrive with their slices (appendix B).
public struct Policy: Hashable, Sendable {
  public let spaceRole: SpaceRole?
  public let readOnly: Bool
  public init(_ spaceRole: SpaceRole? = nil, readOnly: Bool = false) {
    self.spaceRole = spaceRole
    self.readOnly = readOnly
  }

  public var canEditSpace: Bool { !readOnly && (spaceRole == .editor || spaceRole == .owner) }
  public static let denied = Policy()
}
