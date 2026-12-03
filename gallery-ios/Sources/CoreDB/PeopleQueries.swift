import CoreAPI
import CoreModel
import Foundation

/// The viewer's own people and the text of photos, as they were synced (22, 23), and what the troubleshooting page lists.
public struct DatabasePeople: OwnPeople, RecognizedTexts, TroubleshootSource {
  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  /// Those on enough photos, or named (`person.dart` `_allPeopleQuery`). Space people and pets are not here.
  public func people(of user: RemoteId, minimumFaces: Int) async throws -> [Person] {
    try await db.read { try $0.query(ownPeople, user, minimumFaces, row: Person.init(own:)) }
  }

  public func people(on asset: RemoteId) async throws -> [Person] {
    try await db.read { try $0.query(peopleOnAsset, asset, row: Person.init(own:)) }
  }

  public func text(in asset: RemoteId) async throws -> [RecognizedText] {
    try await db.read {
      try $0.query(textOf, asset) { r in
        RecognizedText(
          r.text(8),
          corners: [
            .init(r.real(0), r.real(1)), .init(r.real(2), r.real(3)), .init(r.real(4), r.real(5)), .init(r.real(6), r.real(7)),
          ])
      }
    }
  }

  public func facts(_ ref: AssetRef) async throws -> TroubleshootFacts {
    try await db.read { sql in
      var f = TroubleshootFacts()
      f.deviceId = ref.device?.localIdentifier
      if let id = ref.remote {
        _ = try sql.single(troubleRemote, id) { r in
          f.remoteId = id.description
          f.ownerId = r.idOrNil(0)?.description
          f.checksum = r.blobOrNil(1)?.base64EncodedString()
          f.name = r.text(2)
          f.type = r.text(3)
          f.createdAt = r.longOrNil(4).map(Self.time)
          f.updatedAt = r.longOrNil(5).map(Self.time)
          f.width = r.longOrNil(6).map(Int.init)
          f.height = r.longOrNil(7).map(Int.init)
          f.durationMs = r.longOrNil(8)
          f.isFavorite = r.bool(9)
          f.isEdited = r.bool(10)
          f.cloudId = r.textOrNil(11)
          f.adjustmentTime = r.longOrNil(12).map(Self.time)
          f.latitude = r.realOrNil(13)
          f.longitude = r.realOrNil(14)
        }
      }
      if let device = ref.device {
        _ = try sql.single(troubleDevice, device.localIdentifier) { r in
          f.name = f.name ?? r.text(0)
          f.checksum = f.checksum ?? r.blobOrNil(1)?.base64EncodedString()
          // The device's own answers are the ones that decide what is uploaded.
          f.cloudId = r.textOrNil(2) ?? f.cloudId
          f.adjustmentTime = r.longOrNil(3).map(Self.time) ?? f.adjustmentTime
          f.latitude = f.latitude ?? r.realOrNil(4)
          f.longitude = f.longitude ?? r.realOrNil(5)
          f.isFavorite = f.isFavorite ?? r.bool(6)
          f.width = f.width ?? r.longOrNil(7).map(Int.init)
          f.height = f.height ?? r.longOrNil(8).map(Int.init)
          f.createdAt = f.createdAt ?? r.longOrNil(9).map(Self.time)
        }
        f.albums = try sql.query(troubleAlbums, device.localIdentifier) { $0.text(0) }
      }
      return f
    }
  }

  /// ISO 8601 in UTC, to the millisecond.
  private static func time(_ millis: Int64) -> String {
    Date(timeIntervalSince1970: Double(millis) / 1000).formatted(.iso8601.year().month().day().time(includingFractionalSeconds: true))
  }
}

extension Person {
  fileprivate init(own r: Row) {
    self.init(
      PersonRef(r.id(0)), name: r.text(1), birthDate: r.longOrNil(2).map(BirthDay.init(utcMillis:)),
      updatedAt: r.longOrNil(3).map(String.init), photos: r.longOrNil(4).map(Int.init), isFavorite: r.bool(5))
  }
}

private let ownPeople = """
  SELECT p.id, p.name, p.birth_date, p.updated_at, count(DISTINCT f.asset_id), p.is_favorite
  FROM person p
  JOIN asset_face f ON f.person_id = p.id AND f.is_visible = 1 AND f.deleted_at IS NULL
  JOIN remote_asset r ON r.id = f.asset_id AND r.deleted_at IS NULL AND r.visibility = 'timeline'
  WHERE p.owner_id = ?1 AND p.is_hidden = 0
  GROUP BY p.id
  HAVING count(f.id) >= ?2 OR trim(p.name) <> ''
  """

private let peopleOnAsset = """
  SELECT DISTINCT p.id, p.name, p.birth_date, p.updated_at, NULL, p.is_favorite
  FROM asset_face f JOIN person p ON p.id = f.person_id
  WHERE f.asset_id = ?1 AND f.is_visible = 1 AND f.deleted_at IS NULL AND p.is_hidden = 0
  ORDER BY p.name = '', p.name, p.id
  """

private let textOf = """
  SELECT x1, y1, x2, y2, x3, y3, x4, y4, recognized_text FROM asset_ocr
  WHERE asset_id = ?1 AND is_visible = 1 ORDER BY id
  """

private let troubleRemote = """
  SELECT r.owner_id, r.checksum, r.name, r.type, r.created_at, r.updated_at, r.width, r.height, r.duration_ms, r.is_favorite,
    r.is_edited, c.cloud_id, c.adjustment_time, e.latitude, e.longitude
  FROM remote_asset r
  LEFT JOIN remote_asset_cloud_id c ON c.asset_id = r.id
  LEFT JOIN remote_exif e ON e.asset_id = r.id
  WHERE r.id = ?1
  """

private let troubleDevice = """
  SELECT name, checksum, cloud_id, adjusted_at, latitude, longitude, is_favorite, width, height, created_at
  FROM device_asset WHERE id = ?1
  """

private let troubleAlbums = """
  SELECT a.name FROM device_album_asset aa JOIN device_album a ON a.album_key = aa.album_key
  JOIN device_asset d ON d.row_key = aa.row_key WHERE d.id = ?1 AND a.kind <> 'library' ORDER BY a.name
  """
