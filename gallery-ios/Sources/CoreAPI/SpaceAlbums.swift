import CoreModel
import Foundation

// The albums of a space and their folders. What was synced is all there without the server; every change asks it first.
// Times are epoch milliseconds.

public struct SpaceAlbum: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var description = ""
  /// The chosen one where it may be shown, or else the newest photo.
  public var cover: RowKey?
  public var coverColor: UInt32 = 0
  /// Those its page shows.
  public var photos = 0
  /// In the space's own photos, for everyone.
  public var showsInSpace = true
  /// The viewer took it out of their own timeline.
  public var isHiddenFromMyTimeline = false
  public var folder: RemoteId?
  public var linkedAt: Int64 = 0
  public var createdAt: Int64 = 0
  public var updatedAt: Int64 = 0
  /// The UTC days of its oldest and newest photo, nil without one.
  public var firstDay: Int64?
  public var lastDay: Int64?
  /// The viewer's role in the album itself; nil where they have none, which is the usual case.
  public var role: AlbumRole?

  public init(id: RemoteId, name: String) {
    self.id = id
    self.name = name
  }

  public var item: SpaceAlbumItem {
    func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
    return SpaceAlbumItem(
      id: "\(id)", name: name, description: description, assetCount: photos, linkedAt: date(linkedAt), updatedAt: date(updatedAt),
      createdAt: date(createdAt), startDate: firstDay.map(date), endDate: lastDay.map(date)
    )
  }
}

public struct SpaceAlbumFolder: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var parent: RemoteId?

  public init(id: RemoteId, name: String, parent: RemoteId? = nil) {
    self.id = id
    self.name = name
    self.parent = parent
  }
}

public struct SpaceAlbumsContent: Hashable, Sendable {
  public var albums: [SpaceAlbum]
  public var folders: [SpaceAlbumFolder]

  public init(albums: [SpaceAlbum] = [], folders: [SpaceAlbumFolder] = []) {
    self.albums = albums
    self.folders = folders
  }
}

public enum SpaceAlbumsState: Hashable, Sendable {
  case loading
  case ready(SpaceAlbumsContent)
  case failed
}

/// What the user changes about the albums of a space.
public enum SpaceAlbumChange: Hashable, Sendable {
  /// Into `folder`, nil being the top. Several go one after the other and stop at the first refusal.
  case link(RemoteId, albums: [RemoteId], folder: RemoteId? = nil)
  /// A new album of the viewer's, linked at once.
  case createAlbum(RemoteId, name: String, folder: RemoteId? = nil)
  case unlink(RemoteId, album: RemoteId)
  case showInSpace(RemoteId, album: RemoteId, Bool)
  /// For the viewer alone.
  case showInMyTimeline(RemoteId, album: RemoteId, Bool)
  case createFolder(RemoteId, name: String, parent: RemoteId? = nil)
  case renameFolder(RemoteId, folder: RemoteId, name: String)
  /// Nil is the top.
  case moveFolder(RemoteId, folder: RemoteId, parent: RemoteId?)
  /// What was in it goes up one level; nothing is unlinked.
  case deleteFolder(RemoteId, folder: RemoteId)
  case moveAlbum(RemoteId, album: RemoteId, folder: RemoteId?)

  public var space: RemoteId {
    switch self {
    case let .link(id, _, _), let .createAlbum(id, _, _), let .unlink(id, _), let .showInSpace(id, _, _),
         let .showInMyTimeline(id, _, _), let .createFolder(id, _, _),
         let .renameFolder(id, _, _), let .moveFolder(id, _, _), let .deleteFolder(id, _), let .moveAlbum(id, _, _): id
    }
  }

  /// For the log.
  public var name: String { String(describing: self).prefix { $0 != "(" }.description }
}

public struct SpaceAlbumResult: Sendable {
  public var error: AppError?
  /// Of the albums to link, those the server took.
  public var linked: [RemoteId]
  /// The album or folder that was made, also when what was to follow failed.
  public var created: RemoteId?
  /// A new album was made, whatever came after: a failed link must not say it was not.
  public var wasMade: Bool

  public init(error: AppError? = nil, linked: [RemoteId] = [], created: RemoteId? = nil, wasMade: Bool = false) {
    self.error = error
    self.linked = linked
    self.created = created
    self.wasMade = wasMade
  }

  /// A refusal of a folder change the app can name.
  public var problem: SpaceFolderProblem? {
    if case let .validation(text) = error { SpaceFolderProblem(message: text) } else { nil }
  }
}

public protocol SpaceAlbumsPort: Sendable {
  /// A space's albums and folders, now and after everything that changes them.
  func albums(of space: RemoteId) -> AsyncStream<SpaceAlbumsState>

  /// The viewer's albums they may link to the space and that are not in it yet, by name.
  func linkable(into space: RemoteId) async throws -> [Album]

  /// The photos of an album, which a photo picker locks.
  func rows(inAlbum album: RemoteId) async throws -> Set<RowKey>

  /// What photos of a timeline are, in the order they were given.
  func refs(_ rows: [RowKey]) async throws -> [AssetRef]

  /// Begins at once and goes on whatever becomes of the caller; what the server confirmed shows at once. Without the server it fails
  /// at once, and nothing is kept for later. Those about one space run in the order they came.
  func start(_ change: SpaceAlbumChange) -> Task<SpaceAlbumResult, Never>

  /// Those only on this device are handed to the uploader with it.
  func add(_ photos: [AssetRef], to album: RemoteId, in space: RemoteId) -> Task<AddResult, Never>

  func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never>
}

/// The albums the link picker offers: the viewer's or those they edit, not in the space yet, by name
/// (`space_link_album_candidates.dart`).
public func linkableAlbums(_ albums: [Album], linked: Set<RemoteId>, query: String = "") -> [Album] {
  let words = query.lowercased()
  return albums.filter {
    mayLinkAlbum($0.role) && !linked.contains($0.id) && (words.isEmpty || $0.name.lowercased().contains(words))
  }
}
