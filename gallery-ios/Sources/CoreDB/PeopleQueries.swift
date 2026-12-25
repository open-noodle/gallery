import CoreAPI
import CoreModel
import Foundation

/// The viewer's own people and the text of photos, as they were synced, and what the troubleshooting page lists.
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

  /// By the rules of `getPersonsBySpaceId` and `getSpacePeople`: not hidden, pets where the space has them, on a shown face of a
  /// photo that is in the space as its timeline has it, and named or on `minimumFaces` photos by the server's stored count. Named
  /// as the viewer named them; a favorite by the identity rule.
  public func people(in space: RemoteId, of user: RemoteId, minimumFaces: Int) async throws -> [Person]? {
    try await db.read { sql in
      guard try sql.long(spacePeopleSynced, user) == 1 else { return nil }
      return try sql.query(spacePeople, user, space, minimumFaces) { r in
        Person(
          PersonRef(r.id(0), space: space), name: r.text(1), birthDate: r.longOrNil(2).map(BirthDay.init(utcMillis:)),
          updatedAt: wireTime(r.long(3)), photos: r.int(4), isFavorite: r.bool(5), isPet: r.bool(6))
      }
    }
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
      updatedAt: r.longOrNil(3).map(wireTime), photos: r.longOrNil(4).map(Int.init), isFavorite: r.bool(5))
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

/// Who the viewer's person `p` is in the spaces on their timeline, by the identity both are of (`hydrateAccessiblePeople`): nobody
/// hidden there, and nobody without a face that is shown.
private let spaceProfiles = """
  FROM person_identity pi CROSS JOIN shared_space_member m ON m.user_id = p.owner_id AND m.show_in_timeline = 1
  CROSS JOIN shared_space_person sp ON sp.space_id = m.space_id AND sp.identity_id = pi.identity_id AND sp.is_hidden = 0
  LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = m.user_id
  WHERE pi.person_id = p.id AND EXISTS (
    SELECT 1 FROM shared_space_person_face l CROSS JOIN asset_face lf ON lf.id = l.asset_face_id
    WHERE l.person_id = sp.id AND lf.is_visible = 1 AND lf.deleted_at IS NULL
  )
  """

// A name or a birthday given in a space stays there, so a person without one of their own takes it from the space, as the server
// answers (#1444). The viewer's own comes first, then their alias, then the space's name.
private let peopleOnAsset = """
  SELECT id, name, birth_date, updated_at, NULL, is_favorite FROM (
    SELECT p.id AS id,
      CASE WHEN trim(p.name) <> '' THEN p.name ELSE coalesce((
        SELECT CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END AS given \(spaceProfiles)
        AND (trim(a.alias) <> '' OR trim(sp.name) <> '')
        ORDER BY coalesce(trim(a.alias), '') = '', lower(given), sp.updated_at DESC, sp.id LIMIT 1
      ), p.name) END AS name,
      coalesce(p.birth_date, (
        SELECT sp.birth_date \(spaceProfiles) AND sp.birth_date IS NOT NULL ORDER BY sp.updated_at DESC, sp.id LIMIT 1
      )) AS birth_date,
      p.updated_at AS updated_at, p.is_favorite AS is_favorite
    FROM person p WHERE p.is_hidden = 0
    AND p.id IN (SELECT f.person_id FROM asset_face f WHERE f.asset_id = ?1 AND f.is_visible = 1 AND f.deleted_at IS NULL)
  ) ORDER BY name = '', name, id
  """

/// As the server writes a time: in UTC, to the millisecond. The picture of a face is asked for with it, so the same face read
/// from either list is the same picture.
private func wireTime(_ millis: Int64) -> String {
  // The milliseconds by hand: a Date's double does not keep them all.
  let (seconds, rest) = (millis.floorDiv(1000), millis - millis.floorDiv(1000) * 1000)
  let whole = Date(timeIntervalSince1970: Double(seconds)).formatted(.iso8601)
  let digits = String(rest)
  return whole.dropLast() + "." + String(repeating: "0", count: 3 - digits.count) + digits + "Z"
}

extension Int64 {
  fileprivate func floorDiv(_ by: Int64) -> Int64 { self >= 0 ? self / by : -((-self + by - 1) / by) }
}

/// The last complete stream brought the people of spaces in full, into this account's database.
let spacePeopleSynced = """
  SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND s.space_people = 1
  """

/// The photo `r` is in the space ?2, by any of the three ways its timeline has (`SpaceTimeline`).
let isInSpace = """
  (
    EXISTS (SELECT 1 FROM shared_space_asset sa WHERE sa.space_id = ?2 AND sa.asset_id = r.id)
    OR EXISTS (SELECT 1 FROM shared_space_library sl WHERE sl.space_id = ?2 AND sl.library_id = r.library_id)
    OR EXISTS (
      SELECT 1 FROM shared_space_album_asset aa CROSS JOIN shared_space_album_link k ON k.album_id = aa.album_id
      WHERE aa.asset_id = r.id AND k.space_id = ?2 AND k.show_in_timeline = 1
    )
  )
  """

// The viewer's favorite of an identity: their own person linked to it says so, else a favorite of the identity itself
// (`identity-favorite.ts`). Their photos are those in the space's timeline or archive and not in the
// trash. Ordered as `getPersonsBySpaceId`, favorites first as `getSpacePeople`.
private let spacePeople = """
  SELECT sp.id, CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END, sp.birth_date, sp.updated_at, sp.asset_count,
    coalesce(
      (SELECT max(p.is_favorite) FROM person_identity pi CROSS JOIN person p ON p.id = pi.person_id
        WHERE pi.identity_id = sp.identity_id AND p.owner_id = ?1),
      EXISTS (SELECT 1 FROM face_identity_favorite fav WHERE fav.identity_id = sp.identity_id)
    ) AS favorite,
    sp.type = 'pet'
  FROM shared_space_person sp LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = ?1
  WHERE sp.space_id = ?2 AND sp.is_hidden = 0
  AND (sp.type <> 'pet' OR (SELECT s.pets_enabled FROM shared_space s WHERE s.id = ?2) = 1)
  AND (sp.name <> '' OR sp.asset_count >= ?3)
  AND EXISTS (
    SELECT 1 FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id
    CROSS JOIN remote_asset r ON r.id = f.asset_id
    WHERE l.person_id = sp.id AND f.is_visible = 1 AND f.deleted_at IS NULL
    AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive') AND \(isInSpace)
  )
  ORDER BY favorite DESC, trim(sp.name) = '', trim(sp.name), CASE WHEN trim(sp.name) = '' THEN sp.asset_count END DESC, sp.id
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
