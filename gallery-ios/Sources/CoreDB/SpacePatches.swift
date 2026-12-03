import CoreModel
import Foundation

// What the user changed about spaces, written when the server has confirmed it, so that it shows before the sync brings it. A
// stream that was under way may still bring what was before; the sync that every change asks for settles it.

/// As the server answered.
public struct NewSpace: Sendable {
  public var id: RemoteId
  public var name: String
  public var description: String?
  public var color: String?
  public var hasPeople: Bool
  public var hasPets: Bool
  public var createdAt: Int64
  public var updatedAt: Int64

  public init(
    id: RemoteId, name: String, description: String?, color: String?, hasPeople: Bool, hasPets: Bool, createdAt: Int64, updatedAt: Int64
  ) {
    self.id = id
    self.name = name
    self.description = description
    self.color = color
    self.hasPeople = hasPeople
    self.hasPets = hasPets
    self.createdAt = createdAt
    self.updatedAt = updatedAt
  }
}

extension Transaction {
  public func patchSpaceCreated(_ space: NewSpace, owner: RemoteId, joinedAt: Int64) throws {
    try upsert(
      .sharedSpace, space.id, space.name, space.description, space.color, owner, nil, nil, space.hasPeople, space.hasPets, nil, space.createdAt,
      space.updatedAt
    )
    try upsert(.sharedSpaceMember, space.id, owner, "owner", joinedAt, true)
  }

  /// Nil leaves a thing as it is. A new cover is shown from the middle, as the server then has it, and the card the list opens
  /// with (`space_summary`) shows it too where this device has the photo; elsewhere the next count does.
  public func patchSpace(
    _ space: RemoteId, name: String? = nil, description: String? = nil, color: String? = nil, cover: RemoteId? = nil
  ) throws {
    let fields: [(String, (any Bindable)?)] = [("name", name), ("description", description), ("color", color)]
    for case let (field, value?) in fields { try execute("UPDATE shared_space SET \(field) = ?2 WHERE id = ?1", space, value) }
    guard let cover else { return }
    try execute("UPDATE shared_space SET thumbnail_asset_id = ?2, thumbnail_crop_y = NULL WHERE id = ?1", space, cover)
    try execute(
      """
      UPDATE space_summary SET (cover, cover_color) = (SELECT r.row_key, r.color & 0xFFFFFF FROM \(shownCover))
      WHERE space_id = ?1 AND EXISTS (SELECT 1 FROM \(shownCover))
      """, space, cover
    )
  }

  /// Deleted, or left: either way it is not the viewer's any more. Its photos stay until nothing else reaches them.
  public func patchSpaceGone(_ space: RemoteId) throws { try deleteSpace(space) }

  public func patchShownInTimeline(_ space: RemoteId, viewer: RemoteId, _ show: Bool) throws {
    try execute("UPDATE shared_space_member SET show_in_timeline = ?3 WHERE space_id = ?1 AND user_id = ?2", space, viewer, show)
  }

  /// One who is in it already keeps what the sync said.
  public func patchMemberAdded(_ space: RemoteId, _ user: RemoteId, role: String, joinedAt: Int64) throws {
    let known = try long("SELECT count(*) FROM shared_space_member WHERE space_id = ?1 AND user_id = ?2", space, user)
    if known == 0 { try upsert(.sharedSpaceMember, space, user, role, joinedAt, true) }
  }

  public func patchMemberRemoved(_ space: RemoteId, _ user: RemoteId) throws { try delete(.sharedSpaceMember, space, user) }

  public func patchMemberRole(_ space: RemoteId, _ user: RemoteId, role: String) throws {
    try execute("UPDATE shared_space_member SET role = ?3 WHERE space_id = ?1 AND user_id = ?2", space, user, role)
  }

  public func patchAddedToSpace(_ space: RemoteId, _ assets: [RemoteId]) throws {
    for asset in assets { try upsert(.sharedSpaceAsset, space, asset) }
  }

  /// What the server removed. What stays through an album or a library of the space stays here too.
  public func patchRemovedFromSpace(_ space: RemoteId, _ assets: [RemoteId]) throws {
    for asset in assets { try delete(.sharedSpaceAsset, space, asset) }
  }
}

/// The photo `?2` where a space's page may show it: archived photos belong to it, locked ones are never displayed.
private let shownCover = "remote_asset r WHERE r.id = ?2 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')"
