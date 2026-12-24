import CoreAPI
import CoreModel
import Foundation

/// Partners as they were synced: there without the server. A partner whose user row has not arrived is left out; the next
/// sync brings it.
public struct DatabasePartners: SyncedPartners {
  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  public func partners(of viewer: RemoteId) async throws -> Partners {
    try await db.read { sql in
      Partners(
        sharedWith: try sql.query(Self.sharedWith, viewer, row: Self.partner),
        sharedBy: try sql.query(Self.sharedBy, viewer, row: Self.partner))
    }
  }

  static func partner(_ r: Row) -> Partner {
    Partner(
      SharingUser(
        id: r.id(0), name: serverLine(r.text(1)), email: serverLine(r.text(2)), avatarColor: r.text(3), hasPicture: r.bool(4),
        pictureChangedAt: r.long(5)),
      inTimeline: r.bool(6))
  }

  private static let columns = "u.id, u.name, u.email, u.avatar_color, u.has_profile_image, u.profile_changed_at, p.in_timeline"

  /// The viewer (?1) shares with them.
  static let sharedWith = """
    SELECT \(columns) FROM partner p CROSS JOIN user u ON u.id = p.shared_with_id
    WHERE p.shared_by_id = ?1 ORDER BY lower(u.name), u.id
    """

  /// They share with the viewer (?1).
  static let sharedBy = """
    SELECT \(columns) FROM partner p CROSS JOIN user u ON u.id = p.shared_by_id
    WHERE p.shared_with_id = ?1 ORDER BY lower(u.name), u.id
    """
}

/// The photos of one who shares theirs with the viewer, as Flutter's partner page shows them (`remoteAssets` of the
/// owner): in their timeline, one per stack. Whether they are in the viewer's own timeline does not matter here.
public struct PartnerTimeline: DatabaseTimeline {
  private let partner: RemoteId

  public init(partner: RemoteId) { self.partner = partner }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    var out = IndexBuilder(expected: 0)
    try sql.each(Self.photos, [partner]) {
      out.add($0.long(0), Tile($0.long(1)), more: $0.bool(2) ? TileFlags.onDevice.rawValue : 0)
    }
    return out.build(version: version)
  }

  static let photos = """
    SELECT r.row_key, r.tile, EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)
    FROM remote_asset r
    LEFT JOIN stack s ON s.id = r.stack_id
    WHERE r.deleted_at IS NULL AND r.visibility = 'timeline' AND r.owner_id = ?1
    AND \(coverOrFlat)
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// A list whose photos are the server's alone, for a grid that search fills: a space's person.
public struct NoPhotos: DatabaseTimeline {
  public init() {}

  public var statements: [String] { ["SELECT row_key FROM remote_asset WHERE 0"] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot { IndexBuilder(expected: 0).build(version: version) }
}

/// The photos one of the viewer's own people is in, from the faces synced with them (`asset_face`, the owner's only): as
/// Flutter's person page reads them locally, in the timeline, once each however many faces they have in a photo. A space's
/// people have no faces here (`NoPhotos`).
public struct PersonTimeline: DatabaseTimeline {
  private let person: RemoteId

  public init(person: RemoteId) { self.person = person }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    var out = IndexBuilder(expected: 0)
    try sql.each(Self.photos, [person]) {
      out.add($0.long(0), Tile($0.long(1)), more: $0.bool(2) ? TileFlags.onDevice.rawValue : 0)
    }
    return out.build(version: version)
  }

  static let photos = """
    SELECT r.row_key, r.tile, EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)
    FROM remote_asset r
    WHERE r.id IN (
      SELECT f.asset_id FROM asset_face f INDEXED BY asset_face_person
      WHERE f.person_id = ?1 AND f.is_visible = 1 AND f.deleted_at IS NULL
    )
    AND r.deleted_at IS NULL AND r.visibility = 'timeline'
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}
