import CoreModel
import Foundation

// Spaces. What was synced is the space, so it is all there without the server; what only the server says (news, what
// editors may do) comes on top while it is known. Times are epoch milliseconds.

public struct SpaceMember: Hashable, Sendable, Identifiable {
  public var user: AlbumUser
  /// Nil for a role this version does not know.
  public var role: SpaceRole?
  public var joinedAt: Int64
  public var showsInTimeline: Bool
  public var id: RemoteId { user.id }

  public init(_ user: AlbumUser, _ role: SpaceRole?, joinedAt: Int64 = 0, showsInTimeline: Bool = true) {
    self.user = user
    self.role = role
    self.joinedAt = joinedAt
    self.showsInTimeline = showsInTimeline
  }
}

/// What a member chooses for themselves in a space, by the name the server gives it.
public enum MemberPreference: String, Hashable, Sendable, CaseIterable {
  /// Names and birthdays the member gave to people may name the same people in the space.
  case sharePersonNames = "sharePersonMetadata"
  /// The other members see the member's favorites on the space's photos (specs/2026-12-05-shared-favorites-design.md).
  case shareFavorites
}

public struct Space: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var description = ""
  public var color: SpaceColor?
  public var createdBy: RemoteId
  public var createdAt: Int64
  public var updatedAt: Int64
  public var lastActivityAt: Int64?
  /// The chosen one where it may be shown, or else the newest photo.
  public var cover: RowKey?
  /// What `cover` looks like before it is there, 0xRRGGBB.
  public var coverColor: UInt32 = 0
  /// Through all three ways in: added, in an album it shows, in a library.
  public var photos = 0
  /// Linked to it.
  public var albums = 0
  /// Owners first, then by name.
  public var members: [SpaceMember] = []
  /// False only where face recognition was turned off for it.
  public var hasPeople = true
  /// The viewer's, the creator's being owner. Nil for one this version does not know.
  public var role: SpaceRole?
  /// The viewer's own choice.
  public var showsInTimeline = true
  /// The viewer's own choices that only the server says; nil where it did not, or an older one does not have them.
  public var preferences: [MemberPreference: Bool] = [:]
  /// What the server said of it last; nil where it did not, or older ones do not.
  public var newPhotos: Int?
  public var lastContributor: String?
  public var management: MemberManagement?
  /// Only the server knows of it yet: it has not been synced.
  public var isSynced = true

  public init(id: RemoteId, name: String, createdBy: RemoteId, createdAt: Int64 = 0, updatedAt: Int64 = 0) {
    self.id = id
    self.name = name
    self.createdBy = createdBy
    self.createdAt = createdAt
    self.updatedAt = updatedAt
  }

  public var item: SpaceItem {
    func date(_ ms: Int64) -> Date { Date(timeIntervalSince1970: Double(ms) / 1000) }
    return SpaceItem(
      id: "\(id)", name: name, createdAt: date(createdAt), updatedAt: updatedAt == 0 ? nil : date(updatedAt),
      lastActivityAt: lastActivityAt.map(date), memberCount: members.count, assetCount: photos
    )
  }
}

/// An album of a space, for the shelf on its page.
public struct SpaceAlbumCard: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var cover: RowKey?
  public var coverColor: UInt32
  public var photos: Int
  /// It shows in the space's own photos.
  public var showsInSpace: Bool
  public var linkedAt: Int64

  public init(id: RemoteId, name: String, cover: RowKey? = nil, coverColor: UInt32 = 0, photos: Int = 0, showsInSpace: Bool = true, linkedAt: Int64 = 0) {
    self.id = id
    self.name = name
    self.cover = cover
    self.coverColor = coverColor
    self.photos = photos
    self.showsInSpace = showsInSpace
    self.linkedAt = linkedAt
  }
}

public enum SpacesState: Hashable, Sendable {
  case loading
  case ready([Space])
  case failed
}

/// Nil leaves a thing as it is; an empty description clears it.
public struct SpaceEdit: Hashable, Sendable {
  public var name: String?
  public var description: String?
  public var color: SpaceColor?
  /// The photo of the space that stands for it. The server puts the crop back to the middle with it, as it does for the web.
  public var cover: RemoteId?

  public init(name: String? = nil, description: String? = nil, color: SpaceColor? = nil, cover: RemoteId? = nil) {
    self.name = name
    self.description = description
    self.color = color
    self.cover = cover
  }
}

/// What the user changes about spaces.
public enum SpaceChange: Hashable, Sendable {
  /// `color`: nil leaves it to the server, which makes it the primary one.
  case create(name: String, description: String = "", color: SpaceColor? = nil)
  case edit(RemoteId, SpaceEdit)
  case delete(RemoteId)
  case leave(RemoteId)
  case showInTimeline(RemoteId, Bool)
  /// The viewer's own, never somebody else's.
  case prefer(RemoteId, MemberPreference, Bool)
  /// Its news have been seen.
  case viewed(RemoteId)
  /// As viewers, as the Flutter app adds them.
  case addMembers(RemoteId, [RemoteId])
  case removeMember(RemoteId, RemoteId)
  case setRole(RemoteId, user: RemoteId, SpaceRole)
  /// Nil: the server's default.
  case permit(RemoteId, MemberPermission, Bool?)

  /// For the log.
  public var name: String { String(describing: self).prefix { $0 != "(" }.description }

  public var space: RemoteId? {
    switch self {
    case .create: nil
    case let .edit(id, _), let .delete(id), let .leave(id), let .showInTimeline(id, _), let .prefer(id, _, _), let .viewed(id),
         let .addMembers(id, _), let .removeMember(id, _), let .setRole(id, _, _), let .permit(id, _, _): id
    }
  }
}

public struct SpaceResult: Sendable {
  public var error: AppError?
  /// The space that was made. Nil when the server's answer could not be read.
  public var created: RemoteId?
  /// Of several members added, those the server took.
  public var done: [RemoteId]

  public init(error: AppError? = nil, created: RemoteId? = nil, done: [RemoteId] = []) {
    self.error = error
    self.created = created
    self.done = done
  }
}

/// What removing photos from a space did (`space_removal.dart`).
public struct SpaceRemoval: Sendable {
  public var removed: [RemoteId]
  /// Asked for and still in it, through an album or a library of the space.
  public var kept: Int
  /// The albums of the space that hold those: none for a library, nil when that could not be found out.
  public var albums: [String]?
  /// The request itself failed: nothing was removed.
  public var error: AppError?

  public init(removed: [RemoteId] = [], kept: Int = 0, albums: [String]? = [], error: AppError? = nil) {
    self.removed = removed
    self.kept = kept
    self.albums = albums
    self.error = error
  }
}

public protocol SpacesPort: Sendable {
  /// Every space the viewer is in, now and after everything that changes it.
  func spaces() -> AsyncStream<SpacesState>

  /// Nil when it is not here: not synced yet, or gone.
  func space(_ id: RemoteId) -> AsyncStream<Space?>

  /// Its linked albums, newest link first.
  func albums(of space: RemoteId) -> AsyncStream<[SpaceAlbumCard]>

  /// The photos of a space, which a photo picker locks.
  func rows(of space: RemoteId) async throws -> Set<RowKey>

  /// Who can be invited: every account that was synced but the viewer's, by name.
  func users() async throws -> [AlbumUser]

  /// What photos of a timeline are, in the order they were given. One that is not here any more is left out.
  func refs(_ rows: [RowKey]) async throws -> [AssetRef]

  /// Asks the server what only it knows of every space, or of one. Nil when it answered.
  func refresh(_ space: RemoteId?) async -> AppError?

  /// Begins at once and goes on whatever becomes of the caller; what the server confirmed shows at once. Without the server it
  /// fails at once, and nothing is kept for later. Those about one space run in the order they came.
  func start(_ change: SpaceChange) -> Task<SpaceResult, Never>

  /// Those only on this device are handed to the uploader with it.
  func add(_ photos: [AssetRef], to space: RemoteId) -> Task<AddResult, Never>

  func remove(_ assets: [RemoteId], from space: RemoteId) -> Task<SpaceRemoval, Never>
}

/// The spaces a picker offers, by name, without the one it was opened from (`collection_picker.widget.dart`).
public func spacesToAddTo(_ spaces: [Space], _ context: SpaceContext, query: String = "", except: RemoteId? = nil) -> [Space] {
  let words = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
  return spaces.filter {
    $0.id != except && spaceAccess(.addPhotos, $0.role, context) != .hidden && (words.isEmpty || $0.name.lowercased().contains(words))
  }
  .sorted {
    let order = utf16Order($0.name.lowercased(), $1.name.lowercased())
    return order != 0 ? order < 0 : utf16Order("\($0.id)", "\($1.id)") < 0
  }
}

// MARK: List search

/// The Spaces list's filter row while searching: All · My spaces · Shared with me.
public enum SpaceFilter: String, CaseIterable, Sendable { case all, mine, sharedWithMe }

/// The list's search: by name, by fuzzy matching, with every member chosen with "@", and whose `filter` says, in the list's
/// own order. A role that has not arrived is not the viewer's own.
public func searchSpaces(_ spaces: [Space], _ query: ListQuery, _ filter: SpaceFilter = .all) -> [Space] {
  let with = Set(query.tokens.map(\.id))
  let kept = spaces.filter { space in
    let isWanted = switch filter {
    case .all: true
    case .mine: space.role == .owner
    case .sharedWithMe: space.role != .owner
    }
    return isWanted && with.isSubset(of: space.members.map { "\($0.user.id)" })
  }
  return ListMatch.kept(kept, query.words) { [$0.name] }
}

/// The members "@" offers, the viewer not among them, each once with how many spaces they are in.
public func spaceMembers(_ spaces: [Space], except viewer: RemoteId?) -> [ListPerson] {
  ListMatch.people(spaces) { space in
    space.members.filter { $0.user.id != viewer }.map { ListToken(id: "\($0.user.id)", name: $0.user.name) }
  }
}
