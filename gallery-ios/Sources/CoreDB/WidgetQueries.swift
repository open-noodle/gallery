import CoreAPI
import CoreModel
import Foundation

/// A photo for the home-screen widgets, with what decides whether one may show it.
public struct WidgetPhotoRow: Hashable, Sendable {
  public let facts: PhotoFacts
  public let visibility: String
  public let isTrashed: Bool
  public let isFavorite: Bool
  /// The day it was taken, where it was taken: `yyyy-MM-dd`.
  public var takenAt: String? = nil
  public var city: String? = nil
  public var country: String? = nil
  /// Its owner's name, as the server lists users; nil for the viewer's own.
  public var ownerName: String? = nil
}

/// A Space a widget can be set to.
public struct WidgetSpace: Hashable, Sendable {
  public let id: RemoteId
  public let name: String
  public let color: String?
}

/// A Space as Space pulse shows it: what the server said of it (`GET /shared-spaces`) over what was synced.
public struct WidgetPulseSpace: Hashable, Sendable {
  public struct Contributor: Hashable, Sendable {
    public let id: RemoteId
    public let name: String
    /// Their colour among the members, if they are one.
    public let color: String?
  }

  public let id: RemoteId
  public let name: String
  public let color: String?
  /// What the Space shows here.
  public let photos: Int
  /// Since the viewer last opened it; nil from a server that does not count them.
  public let newPhotos: Int?
  public let lastActivityAt: Int64?
  /// Who added last, while there is something new.
  public let contributor: Contributor?
  /// All of it is new and nobody is named: the viewer never opened it.
  public let neverOpened: Bool
  public let cover: WidgetPhotoRow?
  /// The newest, in the server's order, as far as they are still in the Space.
  public let recent: [WidgetPhotoRow]
}

/// Somebody a widget can be set to: the viewer's own (`space` nil) or somebody of a Space.
public struct WidgetPerson: Hashable, Sendable {
  public let id: RemoteId
  public let name: String
  public let space: RemoteId?
  public let spaceName: String?
}

/// Somebody as the person widget shows them.
public struct WidgetPersonFacts: Hashable, Sendable {
  /// As the viewer named them (a Space person's alias wins).
  public let name: String
  /// `yyyy-MM-dd`.
  public let birthDate: String?
  /// Changes with their face's picture.
  public let updatedAt: Int64
  /// What the People page counts of them: the viewer's own from their faces, a Space person's the server's.
  public let count: Int
  /// Of their photos, those uploaded since the time asked.
  public let addedThisWeek: Int
  /// Their newest still images by date taken, up to four.
  public let recent: [WidgetPhotoRow]
}

/// What the widgets' shelf is made of: random photos of the viewer's own timeline, of its favorites or of an album, and the albums
/// a widget can be set to. Locked photos have no facts here at all (`photoFacts`).
public struct DatabaseWidgetPhotos: Sendable {
  public enum Pick: Hashable, Sendable {
    case all, favorites
    case album(RemoteId)
    case space(RemoteId)
    case person(RemoteId)
    case spacePerson(space: RemoteId, person: RemoteId)
  }

  private let db: CoreDatabase

  public init(_ db: CoreDatabase) { self.db = db }

  /// Still images in random order: the owner's own in their timeline, or what an album shows, archived ones too.
  public func random(_ pick: Pick, owner: RemoteId, count: Int) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      let keys: [Int64] = switch pick {
      case .all: try sql.query(Self.own, owner, false, count) { $0.long(0) }
      case .favorites: try sql.query(Self.own, owner, true, count) { $0.long(0) }
      case let .album(album): try sql.query(Self.album, album, count) { $0.long(0) }
      case let .space(space): try sql.query(Self.space, space, owner, count) { $0.long(0) }
      case let .person(person): try sql.query(Self.person, person, owner, count) { $0.long(0) }
      case let .spacePerson(space, person): try sql.query(Self.spacePerson, space, person, owner, count) { $0.long(0) }
      }
      return try Self.rows(sql, keys)
    }
  }

  /// A mosaic's: an album's or a Space's still images that may be shown, the newest by upload time first.
  public func newest(_ pick: Pick, owner: RemoteId, count: Int) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      let keys: [Int64] = switch pick {
      case let .album(album): try sql.query(Self.newestInAlbum, album, count) { $0.long(0) }
      case let .space(space): try sql.query(Self.newestInSpace, space, owner, count) { $0.long(0) }
      default: []
      }
      return try Self.rows(sql, keys)
    }
  }

  /// The person widget's: somebody's name, birth date, count, photos uploaded since `since` and newest four by date taken. Nil for
  /// a hidden person, another viewer's, or somebody of a Space the viewer is not in. A Space person's photos are `listed` (as the
  /// server listed them) where given, else their faces in the Space.
  public func personFacts(_ pick: Pick, viewer: RemoteId, since: Int64, listed: [RemoteId]? = nil) async throws -> WidgetPersonFacts? {
    try await db.read { sql in
      typealias Head = (name: String, birthDate: Int64?, updatedAt: Int64, count: Int64?)
      let head: Head?, shown: String, args: [(any Bindable)?]
      switch pick {
      case let .person(person):
        head = try sql.single(Self.personHead, person, viewer) { ($0.text(0), $0.longOrNil(1), $0.long(2), nil) }
        (shown, args) = (Self.personShown, [person])
      case let .spacePerson(space, person):
        head = try sql.single(Self.spacePersonHead, space, person, viewer) { ($0.text(0), $0.longOrNil(1), $0.long(2), $0.long(3)) }
        if let listed {
          (shown, args) = (Self.listedShown, [space, person, viewer, Self.hex(listed)])
        } else {
          (shown, args) = (Self.spacePersonShown, [space, person, viewer])
        }
      default: return nil
      }
      guard let head else { return nil }
      // Newest taken first.
      let all = try sql.query(shown + " ORDER BY taken DESC, row_key DESC", args) { (key: $0.long(0), isImage: $0.text(1) == "image", up: $0.long(2)) }
      let keys = all.filter(\.isImage).prefix(4).map(\.key)
      return WidgetPersonFacts(
        name: head.name, birthDate: head.birthDate.map { Self.date(Int64(floor(Double($0) / 86_400_000))) }, updatedAt: head.updatedAt,
        count: Int(head.count ?? Int64(all.count)), addedThisWeek: all.filter { $0.up >= since }.count, recent: try Self.rows(sql, keys)
      )
    }
  }

  /// What an album's page counts: its photos and videos, archived ones too, not those trashed, locked or hidden.
  public func albumCount(_ album: RemoteId) async throws -> Int {
    try await db.read { sql in Int(try sql.long(Self.albumCount, album)) }
  }

  /// Those of `ids` there are, whatever they are now; with `album`, those still in it.
  public func rows(_ ids: [RemoteId], album: RemoteId? = nil) async throws -> [WidgetPhotoRow] {
    let list = Self.hex(ids)
    return try await db.read { sql in
      let keys: [Int64] = try sql.query(Self.byId, list, album) { $0.long(0) }
      return try Self.rows(sql, keys)
    }
  }

  /// Those of `ids` still in the Space while `viewer` is a member of it, whatever they are now.
  public func rows(_ ids: [RemoteId], space: RemoteId, viewer: RemoteId) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      let keys: [Int64] = try sql.query(Self.inSpace, Self.hex(ids), space, viewer) { $0.long(0) }
      return try Self.rows(sql, keys)
    }
  }

  /// Those of `ids` still showing `person`, the viewer's own and not hidden.
  public func rows(_ ids: [RemoteId], person: RemoteId, viewer: RemoteId) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in try Self.rows(sql, try sql.query(Self.ofPerson, Self.hex(ids), person, viewer) { $0.long(0) }) }
  }

  /// Those of `ids` still showing somebody of a Space, in it, while the viewer is a member and they are not hidden.
  public func rows(_ ids: [RemoteId], space: RemoteId, person: RemoteId, viewer: RemoteId) async throws -> [WidgetPhotoRow] {
    try await db.read { sql in
      try Self.rows(sql, try sql.query(Self.ofSpacePerson, Self.hex(ids), space, person, viewer) { $0.long(0) })
    }
  }

  /// The Spaces the viewer is a member of, by name.
  public func spaces(of viewer: RemoteId) async throws -> [WidgetSpace] {
    try await db.read { sql in
      try sql.query(Self.spaces, viewer) { WidgetSpace(id: $0.id(0), name: $0.text(1), color: $0.textOrNil(2)) }
    }
  }

  /// Every Space the viewer is in, for Space pulse, by name.
  public func pulse(_ account: AccountKey) async throws -> [WidgetPulseSpace] {
    try await db.read { sql in
      let news = Dictionary(
        SpaceNews.decode(try sql.single(newsDocument, account.userId, account.local) { $0.text(0) }).map { ($0.id, $0) }
      ) { a, _ in a }
      return try sql.spaces(account).filter { $0.role != nil }.map { space in
        let said = news[space.id]
        let new = space.newPhotos
        let contributor = (new ?? 0) > 0 ? (said?.lastContributorId).flatMap { who -> WidgetPulseSpace.Contributor? in
          guard let name = said?.lastContributor else { return nil }
          return .init(id: who, name: name, color: space.members.first { $0.id == who }?.user.color)
        } : nil
        // Without a sync of its photos (a stock Immich server never has it) the server's count stands for the Space's.
        let total = said?.photos ?? space.photos
        let neverOpened = (new ?? 0) > 0 && new == total && said?.lastContributor == nil
        let wanted = said?.recent ?? []
        let inIt: [Int64] = wanted.isEmpty ? [] : try sql.query(Self.inSpace, Self.hex(wanted), space.id, account.userId) { $0.long(0) }
        let rows = Dictionary(try Self.rows(sql, inIt).compactMap { row in row.facts.ref.remote.map { ($0, row) } }) { a, _ in a }
        return WidgetPulseSpace(
          id: space.id, name: space.name, color: space.color.map { "\($0)" }, photos: space.photos, newPhotos: new,
          lastActivityAt: [space.lastActivityAt, said?.lastActivityAt].compactMap(\.self).max(), contributor: contributor, neverOpened: neverOpened,
          cover: try space.cover.flatMap { try Self.rows(sql, [$0.low]).first }, recent: wanted.compactMap { rows[$0] }
        )
      }.sorted { $0.name.lowercased() != $1.name.lowercased() ? $0.name.lowercased() < $1.name.lowercased() : "\($0.id)" < "\($1.id)" }
    }
  }

  /// The viewer's own people with a name, not hidden.
  public func people(of viewer: RemoteId) async throws -> [WidgetPerson] {
    try await db.read { sql in
      try sql.query(Self.people, viewer) { WidgetPerson(id: $0.id(0), name: $0.text(1), space: nil, spaceName: nil) }
    }
  }

  /// Somebody of each Space the viewer is in, named (as the viewer named them) and not hidden, pets where the Space has them;
  /// none until the people of Spaces came in full (`sync_state.space_people`), so that the list is not half of it.
  public func spacePeople(of viewer: RemoteId) async throws -> [WidgetPerson] {
    try await db.read { sql in
      guard try sql.long(Self.spacePeopleSynced, viewer) == 1 else { return [] }
      return try sql.query(Self.spacePeople, viewer) {
        WidgetPerson(id: $0.id(0), name: $0.text(1), space: $0.id(2), spaceName: $0.text(3))
      }
    }
  }

  private static func hex(_ ids: [RemoteId]) -> String {
    "[" + ids.map { id in "\"" + "\(id)".filter { $0 != "-" } + "\"" }.joined(separator: ",") + "]"
  }

  /// Photos, albums, Spaces or what is in them changed: what is on the shelf may have to go. Leaving a Space, or being removed
  /// from it, is one (`specs/2026-12-15-native-widgets-design.md`, "What may be shown").
  public func changes() -> AsyncStream<Void> {
    let (changes, put) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let observed = db.observe(
      [Self.own, Self.album, Self.albums, Self.inSpace, Self.spacePeopleRows, Self.person, Self.spaces] + photoFactsStatements
    ) { _ in }
    let task = Task {
      var isFirst = true
      do {
        for try await _ in observed {
          if !isFirst { put.yield() }
          isFirst = false
        }
      } catch {}
      put.finish()
    }
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return changes
  }

  static let albums = "SELECT id, name FROM remote_album ORDER BY lower(name), id"

  public func albums() async throws -> [(id: RemoteId, name: String)] {
    try await db.read { sql in try sql.query(Self.albums) { ($0.id(0), $0.text(1)) } }
  }

  private static func rows(_ sql: Sql, _ keys: [Int64]) throws -> [WidgetPhotoRow] {
    let facts = try sql.photoFacts(keys.map { RowKey(low: $0) })
    let list = "[" + keys.map(String.init).joined(separator: ",") + "]"
    var states: [Int64: WidgetPhotoRow] = [:]
    try sql.each(state, [list]) { row in
      guard let facts = facts[RowKey(low: row.long(0))] else { return }
      var one = WidgetPhotoRow(facts: facts, visibility: row.text(1), isTrashed: row.bool(2), isFavorite: row.bool(3))
      one.takenAt = Self.date(row.long(4))
      one.city = row.textOrNil(5)
      one.country = row.textOrNil(6)
      one.ownerName = row.textOrNil(7)
      states[row.long(0)] = one
    }
    return keys.compactMap { states[$0] }
  }

  /// `yyyy-MM-dd` of a day counted from 1970.
  static func date(_ day: Int64) -> String {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = .gmt
    let parts = calendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(day) * 86_400))
    return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
  }

  /// A photo is in Space ?S by the three ways its page has (`SpaceTimeline`), while ?V is a member of it.
  private static func inSpace(_ space: String, _ viewer: String) -> String {
    """
    (EXISTS (SELECT 1 FROM shared_space_asset sa WHERE sa.space_id = \(space) AND sa.asset_id = r.id)
      OR EXISTS (SELECT 1 FROM shared_space_library sl WHERE sl.space_id = \(space) AND sl.library_id = r.library_id)
      OR EXISTS (
        SELECT 1 FROM shared_space_album_asset aa CROSS JOIN shared_space_album_link k ON k.album_id = aa.album_id
        WHERE aa.asset_id = r.id AND k.space_id = \(space) AND k.show_in_timeline = 1
      ))
    AND EXISTS (SELECT 1 FROM shared_space_member m WHERE m.space_id = \(space) AND m.user_id = \(viewer))
    AND EXISTS (SELECT 1 FROM shared_space s WHERE s.id = \(space))
    """
  }

  static let space = """
    WITH reached AS MATERIALIZED (
      SELECT sa.asset_id AS id FROM shared_space_asset sa WHERE sa.space_id = ?1
      UNION
      SELECT aa.asset_id FROM shared_space_album_link l CROSS JOIN shared_space_album_asset aa ON aa.album_id = l.album_id
      WHERE l.space_id = ?1 AND l.show_in_timeline = 1
      UNION
      SELECT r.id FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id WHERE sl.space_id = ?1
    )
    SELECT r.row_key FROM reached CROSS JOIN remote_asset r ON r.id = reached.id
    WHERE r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive') AND r.type = 'image'
      AND EXISTS (SELECT 1 FROM shared_space_member m WHERE m.space_id = ?1 AND m.user_id = ?2)
    ORDER BY random() LIMIT ?3
    """

  /// As the People page shows somebody: their shown faces on photos in the timeline, whoever's.
  private static let personFace = """
    EXISTS (
      SELECT 1 FROM asset_face f CROSS JOIN person p ON p.id = f.person_id
      WHERE f.asset_id = r.id AND f.person_id = ?P AND f.is_visible = 1 AND f.deleted_at IS NULL AND p.owner_id = ?V AND p.is_hidden = 0
    )
    """

  static let person = """
    SELECT r.row_key FROM asset_face f CROSS JOIN remote_asset r ON r.id = f.asset_id
    WHERE f.person_id = ?1 AND f.is_visible = 1 AND f.deleted_at IS NULL
      AND r.deleted_at IS NULL AND r.visibility = 'timeline' AND r.type = 'image'
      AND EXISTS (SELECT 1 FROM person p WHERE p.id = ?1 AND p.owner_id = ?2 AND p.is_hidden = 0)
    GROUP BY r.row_key ORDER BY random() LIMIT ?3
    """

  static let ofPerson = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE \(personFace.replacingOccurrences(of: "?P", with: "?2").replacingOccurrences(of: "?V", with: "?3"))
    """

  /// Somebody of a Space on a photo: a shown face linked to them, while they are not hidden.
  private static func spacePersonFace(_ space: String, _ person: String) -> String {
    """
    EXISTS (
      SELECT 1 FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id
      CROSS JOIN shared_space_person sp ON sp.id = l.person_id
      WHERE l.person_id = \(person) AND f.asset_id = r.id AND f.is_visible = 1 AND f.deleted_at IS NULL
        AND sp.space_id = \(space) AND sp.is_hidden = 0
    )
    """
  }

  static let spacePerson = """
    SELECT r.row_key FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id
    CROSS JOIN remote_asset r ON r.id = f.asset_id
    WHERE l.person_id = ?2 AND f.is_visible = 1 AND f.deleted_at IS NULL
      AND r.deleted_at IS NULL AND r.visibility = 'timeline' AND r.type = 'image'
      AND EXISTS (SELECT 1 FROM shared_space_person sp WHERE sp.id = ?2 AND sp.space_id = ?1 AND sp.is_hidden = 0)
      AND \(inSpace("?1", "?3"))
    GROUP BY r.row_key ORDER BY random() LIMIT ?4
    """

  static let ofSpacePerson = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE \(inSpace("?2", "?4")) AND \(spacePersonFace("?2", "?3"))
    """

  static let personHead = """
    SELECT name, birth_date, updated_at FROM person WHERE id = ?1 AND owner_id = ?2 AND is_hidden = 0
    """

  static let spacePersonHead = """
    SELECT CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END, sp.birth_date, sp.updated_at, sp.asset_count
    FROM shared_space_person sp CROSS JOIN shared_space_member m ON m.space_id = sp.space_id AND m.user_id = ?3
    LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = ?3
    WHERE sp.id = ?2 AND sp.space_id = ?1 AND sp.is_hidden = 0
    """

  /// Their photos in the timeline, for the person widget, any type (the People page counts videos): their key, type, upload time and
  /// date taken. `?1` the person or the Space, `?2` the Space person, `?3` the viewer, `?4` the server's list.
  static let personShown = """
    SELECT DISTINCT r.row_key, r.type, coalesce(r.uploaded_at, r.created_at), coalesce(r.local_date_time, r.created_at) AS taken
    FROM asset_face f CROSS JOIN remote_asset r ON r.id = f.asset_id
    WHERE f.person_id = ?1 AND f.is_visible = 1 AND f.deleted_at IS NULL AND r.deleted_at IS NULL AND r.visibility = 'timeline'
    """

  static let spacePersonShown = """
    SELECT DISTINCT r.row_key, r.type, coalesce(r.uploaded_at, r.created_at), coalesce(r.local_date_time, r.created_at) AS taken
    FROM shared_space_person_face l CROSS JOIN asset_face f ON f.id = l.asset_face_id CROSS JOIN remote_asset r ON r.id = f.asset_id
    WHERE l.person_id = ?2 AND f.is_visible = 1 AND f.deleted_at IS NULL AND r.deleted_at IS NULL AND r.visibility = 'timeline'
      AND \(inSpace("?1", "?3"))
    """

  /// As the server listed them (`?4`), while they are in the Space.
  static let listedShown = """
    SELECT DISTINCT r.row_key, r.type, coalesce(r.uploaded_at, r.created_at), coalesce(r.local_date_time, r.created_at) AS taken
    FROM json_each(?4) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE r.deleted_at IS NULL AND r.visibility = 'timeline' AND \(inSpace("?1", "?3"))
    """

  static let spaces = """
    SELECT s.id, s.name, s.color FROM shared_space s CROSS JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?1
    ORDER BY lower(s.name), s.id
    """

  static let people = """
    SELECT id, name FROM person WHERE owner_id = ?1 AND is_hidden = 0 AND trim(name) <> '' ORDER BY lower(name), id
    """

  static let spacePeopleSynced = """
    SELECT count(*) FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND s.space_people = 1
    """

  static let spacePeople = """
    SELECT sp.id, CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END, sp.space_id, s.name
    FROM shared_space_person sp CROSS JOIN shared_space s ON s.id = sp.space_id
    CROSS JOIN shared_space_member m ON m.space_id = sp.space_id AND m.user_id = ?1
    LEFT JOIN shared_space_person_alias a ON a.person_id = sp.id AND a.user_id = ?1
    WHERE sp.is_hidden = 0 AND (sp.type <> 'pet' OR s.pets_enabled = 1)
      AND trim(CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END) <> ''
    ORDER BY lower(CASE WHEN trim(a.alias) <> '' THEN a.alias ELSE sp.name END), lower(s.name), sp.id
    """

  static let own = """
    SELECT row_key FROM remote_asset
    WHERE owner_id = ?1 AND deleted_at IS NULL AND visibility = 'timeline' AND type = 'image' AND (?2 = 0 OR is_favorite = 1)
    ORDER BY random() LIMIT ?3
    """

  static let newestInAlbum = album.replacingOccurrences(
    of: "ORDER BY random()", with: "ORDER BY coalesce(r.uploaded_at, r.created_at) DESC, r.row_key DESC"
  )

  static let newestInSpace = space.replacingOccurrences(
    of: "ORDER BY random()", with: "ORDER BY coalesce(r.uploaded_at, r.created_at) DESC, r.row_key DESC"
  )

  static let albumCount = """
    SELECT count(*) FROM remote_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id
    WHERE a.album_id = ?1 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
    """

  static let album = """
    SELECT r.row_key FROM remote_album_asset a CROSS JOIN remote_asset r ON r.id = a.asset_id
    WHERE a.album_id = ?1 AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive') AND r.type = 'image'
    ORDER BY random() LIMIT ?2
    """

  static let inSpace = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE \(inSpace("?2", "?3"))
    """

  /// Somebody of a Space, as the widgets will show them: watched so that one hidden or gone leaves at once.
  static let spacePeopleRows = "SELECT id, space_id, is_hidden FROM shared_space_person"

  /// Ids travel as hex: `json_each` has no blobs.
  static let byId = """
    SELECT r.row_key FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
    WHERE ?2 IS NULL OR EXISTS (SELECT 1 FROM remote_album_asset a WHERE a.album_id = ?2 AND a.asset_id = r.id)
    """

  static let state = """
    SELECT r.row_key, r.visibility, r.deleted_at IS NOT NULL, r.is_favorite, r.group_day, e.city, e.country, u.name
    FROM json_each(?1) k CROSS JOIN remote_asset r ON r.row_key = k.value
    LEFT JOIN remote_exif e ON e.asset_id = r.id LEFT JOIN user u ON u.id = r.owner_id
    """
}

/// What the server said of the Spaces, as `SpaceQueries` reads it.
private let newsDocument = """
  SELECT c.value FROM server_cache c JOIN account a ON a.id = c.account WHERE a.user_id = ?1 AND a.local = ?2 AND c.key = '\(SpaceNews.cacheKey)'
  """
