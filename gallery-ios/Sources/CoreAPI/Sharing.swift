import CoreModel
import Foundation

// Shared links, partners, likes and comments (26 to 28). Every change waits for the server; nothing is queued while it cannot be
// asked (4.12).

/// Somebody with an account on the server, as sharing pages show them.
public struct SharingUser: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public var name: String
  public var email: String
  /// The server's name for a color, `primary` where it said none.
  public var avatarColor: String
  public var hasPicture: Bool
  /// Changes with the picture, so a cached one is known to be old.
  public var pictureChangedAt: Int64

  public init(
    id: RemoteId, name: String, email: String = "", avatarColor: String = "primary", hasPicture: Bool = false,
    pictureChangedAt: Int64 = 0
  ) {
    self.id = id
    self.name = name
    self.email = email
    self.avatarColor = avatarColor
    self.hasPicture = hasPicture
    self.pictureChangedAt = pictureChangedAt
  }
}

/// The viewer's own links (26). Only the server has them.
public protocol SharedLinksServer: Sendable {
  func links() async throws -> [SharedLink]
  /// The link as the server made it.
  func create(_ draft: LinkDraft) async throws -> SharedLink
  /// Sends what differs between `from` and `to`. The answer names no album and no photos, so those stay as they were.
  func edit(_ link: SharedLink, from: LinkOptions, to: LinkOptions) async throws -> SharedLink
  /// One that is gone already is deleted.
  func delete(_ link: RemoteId) async throws
}

/// Who the viewer shares with, and who shares with them (27).
public struct Partner: Hashable, Sendable, Identifiable {
  public var user: SharingUser
  /// Theirs show in the viewer's timeline. Only of those who share with the viewer.
  public var inTimeline: Bool
  public var id: RemoteId { user.id }

  public init(_ user: SharingUser, inTimeline: Bool = false) {
    self.user = user
    self.inTimeline = inTimeline
  }
}

public struct Partners: Hashable, Sendable {
  /// The viewer shares theirs with these.
  public var sharedWith: [Partner]
  /// These share theirs with the viewer.
  public var sharedBy: [Partner]

  public init(sharedWith: [Partner] = [], sharedBy: [Partner] = []) {
    self.sharedWith = sharedWith
    self.sharedBy = sharedBy
  }
}

/// Changes of partners, on the server. The synced rows follow with the next sync.
public protocol PartnersServer: Sendable {
  /// Everybody on the server, to choose from.
  func users() async throws -> [SharingUser]
  /// The viewer begins to share with `user`.
  func add(_ user: RemoteId) async throws
  /// And stops. One that is gone already is removed.
  func remove(_ user: RemoteId) async throws
  /// Whether `user`'s photos, who shares with the viewer, are in the viewer's timeline.
  func show(_ user: RemoteId, inTimeline: Bool) async throws
}

/// Partners as they were synced (`partner` and `user` tables): there without the server.
public protocol SyncedPartners: Sendable {
  func partners(of viewer: RemoteId) async throws -> Partners
}

public enum ActivityKind: String, Hashable, Sendable, Codable { case comment, like }

/// What somebody said or liked: of a photo in `album` where there is an `asset`, else of the album.
public struct Activity: Hashable, Sendable, Identifiable {
  public let id: RemoteId
  public let album: RemoteId
  public var asset: RemoteId?
  public var kind: ActivityKind
  public var text: String
  public var createdAt: Int64
  /// Nil for an account that is not said.
  public var user: SharingUser?

  public init(
    id: RemoteId, album: RemoteId, asset: RemoteId? = nil, kind: ActivityKind, text: String = "", createdAt: Int64 = 0,
    user: SharingUser? = nil
  ) {
    self.id = id
    self.album = album
    self.asset = asset
    self.kind = kind
    self.text = text
    self.createdAt = createdAt
    self.user = user
  }
}

extension [Activity] {
  /// The viewer's like of exactly this, and not of something in it.
  public func like(by viewer: RemoteId?, of asset: RemoteId?) -> Activity? {
    guard let viewer else { return nil }
    return first { $0.kind == .like && $0.user?.id == viewer && $0.asset == asset }
  }
}

/// Likes and comments of albums (28). Every server has them.
public protocol ActivitiesServer: Sendable {
  /// Oldest first. With `asset` only that photo's; without, the album's and its photos'.
  func activities(of album: RemoteId, asset: RemoteId?) async throws -> [Activity]
  /// What the server made. A second like is answered with the first.
  func comment(_ album: RemoteId, asset: RemoteId?, text: String) async throws -> Activity?
  func like(_ album: RemoteId, asset: RemoteId?) async throws -> Activity?
  /// One that is gone already is removed.
  func removeActivity(_ id: RemoteId) async throws
}
