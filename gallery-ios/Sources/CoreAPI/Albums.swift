import CoreModel
import Foundation

// Albums. What is read here is what was synced, so it is all there without the server. Times are epoch milliseconds.

public struct AlbumUser: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var email: String
  /// As the server names it.
  public var color: String
  public var hasPicture: Bool
  public var pictureChangedAt: Int64

  public init(id: RemoteId, name: String, email: String = "", color: String = "primary", hasPicture: Bool = false, pictureChangedAt: Int64 = 0) {
    self.id = id
    self.name = name
    self.email = email
    self.color = color
    self.hasPicture = hasPicture
    self.pictureChangedAt = pictureChangedAt
  }
}

public enum AlbumOrder: String, CaseIterable, Sendable {
  case newestFirst = "desc"
  case oldestFirst = "asc"
  public var other: AlbumOrder { self == .newestFirst ? .oldestFirst : .newestFirst }
}

public struct Album: Hashable, Sendable, Identifiable {
  public var id: RemoteId
  public var name: String
  public var description = ""
  public var createdAt: Int64
  public var updatedAt: Int64
  /// The chosen one, or else the newest photo. Never one that may not be shown.
  public var cover: RowKey?
  /// What `cover` looks like before it is there, 0xRRGGBB.
  public var coverColor: UInt32 = 0
  public var isActivityEnabled = true
  public var order = AlbumOrder.newestFirst
  /// As many as its page shows, stacks unfolded.
  public var photos = 0
  /// Wall clock of the first and the last of them, as if it were UTC.
  public var firstAt: Int64?
  public var lastAt: Int64?
  /// Nil when their account has not been synced.
  public var owner: AlbumUser?
  /// The viewer's.
  public var role: AlbumRole?
  /// With anybody besides its owner.
  public var isShared = false
  /// Its owner pinned it: it is listed first.
  public var isPinned = false

  public init(id: RemoteId, name: String, createdAt: Int64 = 0, updatedAt: Int64 = 0) {
    self.id = id
    self.name = name
    self.createdAt = createdAt
    self.updatedAt = updatedAt
  }

  public var isOwned: Bool { role == .owner }
}

public struct AlbumMember: Hashable, Sendable, Identifiable {
  public var user: AlbumUser
  public var role: AlbumRole?
  public var id: RemoteId { user.id }

  public init(_ user: AlbumUser, _ role: AlbumRole?) {
    self.user = user
    self.role = role
  }
}

/// `members` begin with the owner.
public struct AlbumDetails: Hashable, Sendable {
  public var album: Album
  public var members: [AlbumMember]

  public init(_ album: Album, members: [AlbumMember] = []) {
    self.album = album
    self.members = members
  }
}

/// A space an album is linked to. Only the server knows, and it tells the album's owner alone.
public struct AlbumSpaceLink: Hashable, Sendable, Identifiable {
  public var space: RemoteId
  public var name: String
  public var showsInTimeline: Bool
  public var id: RemoteId { space }

  public init(space: RemoteId, name: String, showsInTimeline: Bool) {
    self.space = space
    self.name = name
    self.showsInTimeline = showsInTimeline
  }
}

/// What the user changes about albums.
public enum AlbumChange: Hashable, Sendable {
  /// `device` are uploaded first and added after.
  case create(name: String, description: String = "", assets: [RemoteId] = [], device: [DeviceKey] = [])
  case edit(RemoteId, AlbumEdit)
  case delete(RemoteId)
  case leave(RemoteId)
  /// As editors, which is what the server makes of them.
  case addUsers(RemoteId, [RemoteId])
  case removeUser(RemoteId, RemoteId)
  case unlink(space: RemoteId, album: RemoteId)

  /// For the log.
  public var name: String { String(describing: self).prefix { $0 != "(" }.description }
}

/// Nil leaves a thing as it is; an empty description clears it.
public struct AlbumEdit: Hashable, Sendable {
  public var name: String?
  public var description: String?
  public var createdAt: Int64?
  public var order: AlbumOrder?
  public var isActivityEnabled: Bool?
  public var cover: RemoteId?
  public var isPinned: Bool?

  public init(
    name: String? = nil, description: String? = nil, createdAt: Int64? = nil, order: AlbumOrder? = nil, isActivityEnabled: Bool? = nil,
    cover: RemoteId? = nil, isPinned: Bool? = nil
  ) {
    self.name = name
    self.description = description
    self.createdAt = createdAt
    self.order = order
    self.isActivityEnabled = isActivityEnabled
    self.cover = cover
    self.isPinned = isPinned
  }
}

public struct AlbumResult: Sendable {
  public var error: AppError?
  /// The album that was made, also when what was to follow failed. Nil when the server's answer could not be read.
  public var created: RemoteId?
  /// Photos that could not be handed to the uploader.
  public var notUploading: Int

  public init(error: AppError? = nil, created: RemoteId? = nil, notUploading: Int = 0) {
    self.error = error
    self.created = created
    self.notUploading = notUploading
  }
}

/// Where photos can be put.
public enum CollectionTarget: Hashable, Sendable {
  case album(RemoteId)
  /// Not through any album of it.
  case space(RemoteId)
  case spaceAlbum(space: RemoteId, album: RemoteId)
}

/// What came of adding photos. Nothing of it was done twice: asking again for `left` is enough.
public struct AddResult: Sendable {
  /// New there.
  public var added: [RemoteId]
  /// There before.
  public var already: [RemoteId]
  /// Uploaded first, and then added, whether or not the app stays open.
  public var uploading: [DeviceKey]
  public var failed: [RemoteId: AppError]
  /// What is neither there nor on its way: it stays selected.
  public var left: [AssetRef]
  /// The first failure.
  public var error: AppError?

  public init(
    added: [RemoteId] = [], already: [RemoteId] = [], uploading: [DeviceKey] = [], failed: [RemoteId: AppError] = [:], left: [AssetRef] = [],
    error: AppError? = nil
  ) {
    self.added = added
    self.already = already
    self.uploading = uploading
    self.failed = failed
    self.left = left
    self.error = error
  }

  public var isSuccess: Bool { error == nil && left.isEmpty }
}

public struct RemoveResult: Sendable {
  public var removed: [RemoteId]
  public var failed: [RemoteId: AppError]
  public var error: AppError?

  public init(removed: [RemoteId] = [], failed: [RemoteId: AppError] = [:], error: AppError? = nil) {
    self.removed = removed
    self.failed = failed
    self.error = error
  }
}

public enum AlbumsState: Hashable, Sendable {
  case loading
  case ready([Album])
  case failed
}

public protocol AlbumsPort: Sendable {
  /// Every album the viewer owns or is a member of, now and after everything that changes it.
  func albums() -> AsyncStream<AlbumsState>

  /// Nil when it is not here: not synced yet, or gone.
  func album(_ id: RemoteId) -> AsyncStream<AlbumDetails?>

  /// The photos of an album, which a photo picker locks.
  func rows(of album: RemoteId) async throws -> Set<RowKey>

  /// The viewer's albums that hold a photo.
  func albums(with asset: RemoteId) async throws -> [Album]

  /// Who can be invited: every account that was synced but the viewer's, by name.
  func users() async throws -> [AlbumUser]

  /// What photos of a timeline are, in the order they were given. One that is not here any more is left out.
  func refs(_ rows: [RowKey]) async throws -> [AssetRef]

  /// Begins at once and goes on whatever becomes of the caller; what the server confirmed shows at once. Without the server it
  /// fails at once, and nothing is kept for later. Those about one album run in the order they came.
  func start(_ change: AlbumChange) -> Task<AlbumResult, Never>

  /// Those only on this device are handed to the uploader with it.
  func add(_ photos: [AssetRef], to album: RemoteId) -> Task<AddResult, Never>

  func remove(_ assets: [RemoteId], from album: RemoteId) -> Task<RemoveResult, Never>

  /// The spaces an album of the viewer's own is linked to. Throws an `AppError`.
  func spaceLinks(of album: RemoteId) async throws -> [AlbumSpaceLink]
}

/// `fraction` of the bytes.
public struct PendingUpload: Hashable, Sendable, Identifiable {
  public var file: DeviceKey
  public var name: String
  public var fraction: Double
  public var isFailed: Bool
  /// Why, in the server's words.
  public var reason: String?
  public var id: DeviceKey { file }

  public init(_ file: DeviceKey, name: String, fraction: Double = 0, isFailed: Bool = false, reason: String? = nil) {
    self.file = file
    self.name = name
    self.fraction = fraction
    self.isFailed = isFailed
    self.reason = reason
  }
}

/// The uploader, as far as albums and spaces need it. What it accepted is uploaded and added though the app is closed.
public protocol CollectionUploads: Sendable {
  /// Returns those it took; a file that is gone is not among them.
  func request(_ files: [DeviceKey], into target: CollectionTarget) async -> Set<DeviceKey>
  /// Now and after every change.
  func pending(into target: CollectionTarget) -> AsyncStream<[PendingUpload]>
  /// Those that have not failed.
  func cancel(into target: CollectionTarget) async
  /// Forgets those that failed.
  func clearFailed(into target: CollectionTarget) async
}

/// No uploader yet: what is only on this device stays selected.
public struct NoCollectionUploads: CollectionUploads {
  public init() {}
  public func request(_: [DeviceKey], into _: CollectionTarget) async -> Set<DeviceKey> { [] }

  public func pending(into _: CollectionTarget) -> AsyncStream<[PendingUpload]> {
    AsyncStream { put in
      put.yield([])
      put.finish()
    }
  }

  public func cancel(into _: CollectionTarget) async {}
  public func clearFailed(into _: CollectionTarget) async {}
}
