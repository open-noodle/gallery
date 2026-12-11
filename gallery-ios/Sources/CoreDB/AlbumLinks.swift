import CoreAPI
import CoreModel
import Foundation

// Device albums to server albums (32), as `sync_linked_album.service.dart` and `getLinkedAssetIds` have them.

/// A selected device album, and the server album it is linked to.
public struct ChosenDeviceAlbum: Hashable, Sendable {
  public let id: String
  public let name: String
  public let linked: RemoteId?
}

extension Sql {
  /// Selected for backup and still in the library, in the order of their names. Recents too: Flutter makes an album of it.
  public func chosenDeviceAlbums(_ account: AccountKey) throws -> [ChosenDeviceAlbum] {
    guard let id = try accountId(account) else { return [] }
    return try query("""
      SELECT a.id, a.name, l.remote_album_id FROM device_album_choice c JOIN device_album a ON a.id = c.album_id
      LEFT JOIN device_album_link l ON l.account = c.account AND l.album_id = c.album_id
      WHERE c.account = ?1 AND c.selection = 'selected' AND a.gone = 0
      """, id) { ChosenDeviceAlbum(id: $0.text(0), name: $0.text(1), linked: $0.idOrNil(2)) }
      .sorted { a, b in
        let order = utf16Order(a.name, b.name)
        return order != 0 ? order < 0 : utf16Order(a.id, b.id) < 0
      }
  }

  /// The user's photos of the device album that the server has, neither in the trash nor locked, and that its server album lacks
  /// as far as the last complete sync knows. Nil before one.
  public func missing(_ session: Session, from album: String, in remote: RemoteId) throws -> [RemoteId]? {
    guard try isComplete(session), let account = try accountId(session.account) else { return nil }
    return try query(missingStatement, session.account.userId, account, album, remote) { $0.id(0) }
  }

  /// Of each photo: the server albums of the selected device albums it is in. A link whose album no complete sync has brought
  /// yet counts, because it was made after the sync began; one that a sync proved gone was deleted with it.
  public func linkedAlbums(_ session: Session, of keys: [DeviceKey]) throws -> [[RemoteId]]? {
    guard try isComplete(session) else { return nil }
    guard let account = try accountId(session.account) else { return keys.map { _ in [] } }
    return try keys.map { try query(linkedStatement, account, $0.localIdentifier) { $0.id(0) } }
  }
}

private let inAlbum = """
  (a.kind = 'library' AND d.is_shared = 0
    OR EXISTS (SELECT 1 FROM device_album_asset m WHERE m.album_key = a.album_key AND m.row_key = d.row_key))
  """

private let missingStatement = """
  SELECT DISTINCT r.id FROM device_album_choice c JOIN device_album a ON a.id = c.album_id
  JOIN device_asset d ON \(inAlbum)
  JOIN remote_asset r ON r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = \(mark)
  WHERE c.account = ?2 AND c.album_id = ?3 AND c.selection = 'selected' AND a.gone = 0 AND d.available = 1
    AND r.deleted_at IS NULL AND r.visibility <> 'locked'
    AND NOT EXISTS (SELECT 1 FROM remote_album_asset x WHERE x.album_id = ?4 AND x.asset_id = r.id)
  ORDER BY r.id
  """

private let linkedStatement = """
  SELECT DISTINCT l.remote_album_id FROM device_asset d CROSS JOIN device_album_choice c
  JOIN device_album a ON a.id = c.album_id
  JOIN device_album_link l ON l.account = c.account AND l.album_id = c.album_id
  WHERE d.id = ?2 AND c.account = ?1 AND c.selection = 'selected' AND a.gone = 0 AND \(inAlbum)
    AND (l.seen = 0 OR EXISTS (SELECT 1 FROM remote_album x WHERE x.id = l.remote_album_id))
  ORDER BY l.remote_album_id
  """
