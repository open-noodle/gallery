import Foundation

// Who may do what with the albums of a space. Pure: the server decides, this says what is offered. The rules are the server's
// (`shared-space.service.ts`, `access-grants.ts`), which are wider than the Flutter app's: it asks only the space role.

public enum SpaceAlbumOperation: CaseIterable, Sendable {
  /// The list, its folders and an album's page: what was synced is there without the server.
  case view
  /// An album of the viewer's into the space, or a new one made there.
  case link, createAlbum
  case unlink
  /// Whether the album shows in the space's own photos, for everyone.
  case showInSpace
  /// Whether the album shows in the viewer's own timeline, for nobody but them (#1461).
  case showInMyTimeline
  /// Create, rename, move and delete folders.
  case manageFolders
  case moveAlbum
  case addPhotos, removePhotos
  /// A link of the album as the space shows it (#1018), what the web offers space writers (#1387).
  case shareLink
}

/// What is offered to `role` in the space, `album` being the viewer's role in the album itself, nil where they have none. Somebody
/// outside the space is offered nothing here: the album's owner unlinks from the album's own page.
public func spaceAlbumAccess(
  _ operation: SpaceAlbumOperation, _ role: SpaceRole?, album: AlbumRole? = nil, _ context: SpaceContext
) -> AlbumAccess {
  guard let role, context.hasSpaces, context.hasSpaceAlbums else { return .hidden }
  let isEditor = role == .owner || role == .editor
  let offered = switch operation {
  case .view: true
  case .link, .createAlbum, .showInSpace: isEditor
  // Any member's own choice (`updateAlbumTimelineForMember`).
  case .showInMyTimeline: context.hasAlbumHiding
  // The server asks for the space role only (`requireSpaceEditor`), whatever the viewer is in the album.
  case .shareLink: isEditor
  // The album's owner may always take it back out (`unlinkAlbum`, rbac-6).
  case .unlink: isEditor || album == .owner
  case .manageFolders, .moveAlbum: isEditor && context.hasAlbumFolders
  // Editors of the space write to its albums; the album's own owner and editors do anyway (`AlbumAssetCreate`, `AlbumAssetDelete`).
  case .addPhotos, .removePhotos: isEditor || album == .owner || album == .editor
  }
  if !offered || context.readOnly { return .hidden }
  if operation == .view { return .allowed }
  return context.isOnline ? .allowed : .offline
}

/// An album the viewer may link: theirs, or one they edit (`space_link_album_candidates.dart`, `AlbumUpdate` on the server).
public func mayLinkAlbum(_ role: AlbumRole?) -> Bool { role == .owner || role == .editor }

/// The server's limits on folders (`SHARED_SPACE_ALBUM_FOLDER_*`).
public enum SpaceFolderLimits {
  public static let depth = 10
  /// In UTF-16 units, as JavaScript counts.
  public static let name = 128
}

/// A name as the server keeps it, or nil for one it refuses: blank, or too long. Nothing is sent for those.
public func spaceFolderName(_ typed: String) -> String? {
  let name = dartTrim(typed)
  return name.isEmpty || name.utf16.count > SpaceFolderLimits.name ? nil : name
}

/// The refusals of a folder change the app names. The server says them only in English words, so these fragments are a contract
/// with `shared-space.service.ts` (`space_album_folder_errors.dart`).
public enum SpaceFolderProblem: Hashable, Sendable {
  case tooDeep, tooMany, nameTaken

  /// The text key that says it.
  public var key: String {
    switch self {
    case .tooDeep: "space_album_folder_depth_exceeded"
    case .tooMany: "space_album_folder_limit_reached"
    case .nameTaken: "space_album_folder_name_taken"
    }
  }

  /// `message` is the server's, plain or as its JSON envelope. Depth is asked first: "is limited to" is in both limits' words.
  public init?(message: String?) {
    var text = message ?? ""
    if let data = text.data(using: .utf8), let json = parsedJSON(data) as? [String: Any], let inner = json["message"] as? String {
      text = inner
    }
    if text.contains("nesting is limited to") {
      self = .tooDeep
    } else if text.contains("is limited to"), text.contains("folders") {
      self = .tooMany
    } else if text.contains("already exists here") {
      self = .nameTaken
    } else {
      return nil
    }
  }
}
