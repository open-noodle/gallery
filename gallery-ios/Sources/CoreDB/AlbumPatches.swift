import CoreModel
import Foundation

// What the user changed about albums, written when the server has confirmed it. A stream that was under way may still bring what
// was before, for as long as it takes: the sync that every change asks for settles it.

/// As the server answered. Without a `thumbnail` the first photo is it.
public struct NewAlbum: Sendable {
  public var id: RemoteId
  public var name: String
  public var description: String
  public var createdAt: Int64
  public var updatedAt: Int64
  public var thumbnail: RemoteId?
  public var isActivityEnabled: Bool
  public var order: String

  public init(
    id: RemoteId, name: String, description: String, createdAt: Int64, updatedAt: Int64, thumbnail: RemoteId?, isActivityEnabled: Bool,
    order: String
  ) {
    self.id = id
    self.name = name
    self.description = description
    self.createdAt = createdAt
    self.updatedAt = updatedAt
    self.thumbnail = thumbnail
    self.isActivityEnabled = isActivityEnabled
    self.order = order
  }
}

extension Transaction {
  /// Whether the remote tables are `account`'s.
  public func holdsAlbums(of account: AccountKey) throws -> Bool { try read { try $0.holds(account) } }

  public func patchAlbumCreated(_ album: NewAlbum, owner: RemoteId, _ assets: [RemoteId]) throws {
    try upsert(
      .remoteAlbum, album.id, album.name, album.description, album.createdAt, album.updatedAt, album.thumbnail ?? assets.first,
      album.isActivityEnabled, false, album.order
    )
    try upsert(.remoteAlbumUser, album.id, owner, "owner")
    for asset in assets { try upsert(.remoteAlbumAsset, album.id, asset) }
  }

  /// Also where it is an album of a space. Nil leaves a thing as it is.
  public func patchAlbum(
    _ album: RemoteId, name: String? = nil, description: String? = nil, createdAt: Int64? = nil, order: String? = nil,
    isActivityEnabled: Bool? = nil, cover: RemoteId? = nil, isPinned: Bool? = nil
  ) throws {
    let fields: [(String, (any Bindable)?)] = [
      ("name", name), ("description", description), ("created_at", createdAt.map(clampTime)), ("asset_order", order),
      ("is_activity_enabled", isActivityEnabled), ("thumbnail_asset_id", cover),
    ]
    for table in ["remote_album", "shared_space_album"] {
      for case let (field, value?) in fields { try execute("UPDATE \(table) SET \(field) = ?2 WHERE id = ?1", album, value) }
    }
    // The viewer's own albums only: an album of a space is not pinned there.
    if let isPinned { try execute("UPDATE remote_album SET is_pinned = ?2 WHERE id = ?1", album, isPinned) }
  }

  /// Out of every space too.
  public func patchAlbumDeleted(_ album: RemoteId) throws {
    try execute("DELETE FROM shared_space_album_link WHERE album_id = ?1", album)
    try deleteSpaceAlbum(album)
    try deleteAlbum(album)
  }

  /// It stays in the spaces it is in.
  public func patchAlbumLeft(_ album: RemoteId) throws { try deleteAlbum(album) }

  public func patchAlbumUsersAdded(_ album: RemoteId, _ users: [RemoteId], role: String) throws {
    for user in users {
      let known = try long("SELECT count(*) FROM remote_album_user WHERE album_id = ?1 AND user_id = ?2", album, user)
      if known == 0 { try upsert(.remoteAlbumUser, album, user, role) }
    }
  }

  public func patchAlbumUserRemoved(_ album: RemoteId, _ user: RemoteId) throws { try delete(.remoteAlbumUser, album, user) }

  /// Where the album is here: as the viewer's, a space's, or both. One without a cover takes the first.
  public func patchAddedToAlbum(_ album: RemoteId, _ assets: [RemoteId]) throws {
    let places: [(String, RemoteTable)] = [("remote_album", .remoteAlbumAsset), ("shared_space_album", .sharedSpaceAlbumAsset)]
    for (table, links) in places where try long("SELECT count(*) FROM \(table) WHERE id = ?1", album) == 1 {
      for asset in assets { try upsert(links, album, asset) }
      if let first = assets.first {
        try execute("UPDATE \(table) SET thumbnail_asset_id = ?2 WHERE id = ?1 AND thumbnail_asset_id IS NULL", album, first)
      }
    }
  }

  public func patchRemovedFromAlbum(_ album: RemoteId, _ assets: [RemoteId]) throws {
    for asset in assets {
      try delete(.remoteAlbumAsset, album, asset)
      try delete(.sharedSpaceAlbumAsset, album, asset)
    }
  }

  public func patchAlbumUnlinked(space: RemoteId, album: RemoteId) throws { try delete(.sharedSpaceAlbumLink, space, album) }
}
