import CSQLite
import Foundation

/// What a column holds, beyond how SQLite stores it. Decides how it is bound and how the canonical export prints it.
public enum Kind: Sendable { case id, text, `enum`, int, real, bool, time, day, bytes, json }

/// `canonical` is the column's name in `fixtures/sync`, nil for one that other apps do not have.
public struct Column: Sendable {
  public let name: String
  public let kind: Kind
  public let nullable: Bool
  public let canonical: String?
}

/// The remote tables, once: what wipe, sweep, the generic write and the canonical export all go through. The schema itself is
/// Schema1.swift; a test holds the two together.
public enum RemoteTable: String, CaseIterable, Sendable {
  case user
  case authUser = "auth_user"
  case userMetadata = "user_metadata"
  case partner
  case remoteAsset = "remote_asset"
  case remoteExif = "remote_exif"
  case remoteAssetCloudId = "remote_asset_cloud_id"
  case assetEdit = "asset_edit"
  case assetOcr = "asset_ocr"
  case assetFace = "asset_face"
  case person
  case stack
  case memory
  case memoryAsset = "memory_asset"
  case remoteAlbum = "remote_album"
  case remoteAlbumAsset = "remote_album_asset"
  case remoteAlbumUser = "remote_album_user"
  case library
  case sharedSpace = "shared_space"
  case sharedSpaceMember = "shared_space_member"
  case sharedSpaceAsset = "shared_space_asset"
  case sharedSpaceLibrary = "shared_space_library"
  case sharedSpaceAlbum = "shared_space_album"
  case sharedSpaceAlbumAsset = "shared_space_album_asset"
  case sharedSpaceAlbumLink = "shared_space_album_link"
  case sharedSpaceAlbumFolder = "shared_space_album_folder"
  case sharedSpaceAlbumHidden = "shared_space_album_hidden"
  case sharedSpacePerson = "shared_space_person"
  case sharedSpacePersonFace = "shared_space_person_face"
  case sharedSpacePersonAlias = "shared_space_person_alias"
  case faceIdentityFavorite = "face_identity_favorite"
  case personIdentity = "person_identity"

  public var table: String { rawValue }
  public var key: [String] { spec.key }
  public var columns: [Column] { spec.columns }

  final class Spec: Sendable {
    let key: [String]
    let columns: [Column]
    let times: [Bool]

    init(key: [String], _ columns: [Column]) {
      self.key = key
      self.columns = columns
      times = columns.map { $0.kind == .time }
    }

    func upsert(into table: String) -> String {
      let names = columns.map(\.name) + ["mark"]
      let changed = names.filter { !key.contains($0) }
      return "INSERT INTO \(table) (\(names.joined(separator: ", "))) VALUES "
        + "(\(columns.indices.map { "?\($0 + 1)" }.joined(separator: ", ")), \(mark)) "
        + "ON CONFLICT (\(key.joined(separator: ", "))) DO UPDATE SET "
        + changed.map { "\($0) = excluded.\($0)" }.joined(separator: ", ")
    }

    func delete(from table: String) -> String {
      "DELETE FROM \(table) WHERE " + key.enumerated().map { "\($1) = ?\($0 + 1)" }.joined(separator: " AND ")
    }
  }

  var spec: Spec { Self.specs[self] ?? Spec(key: [], []) }
  fileprivate var upsert: String { Self.upserts[self] ?? "" }
  fileprivate var delete: String { Self.deletes[self] ?? "" }

  private static let upserts = Dictionary(uniqueKeysWithValues: specs.map { ($0, $1.upsert(into: $0.table)) })
  private static let deletes = Dictionary(uniqueKeysWithValues: specs.map { ($0, $1.delete(from: $0.table)) })

  // `remoteAsset` is written by `Transaction.upsertAssets`, which fills the derived columns.
  private static let specs: [RemoteTable: Spec] = [
    .user: Spec(key: ["id"], [
      .id("id"), .text("name"), .text("email"), .bool("has_profile_image"), .time("profile_changed_at"),
      .enum("avatar_color"),
    ]),
    .authUser: Spec(key: ["id"], [
      .id("id"), .text("name"), .text("email"), .bool("is_admin"), .bool("has_profile_image"), .time("profile_changed_at"),
      .enum("avatar_color"), .int("quota_size_in_bytes"), .int("quota_usage_in_bytes"), .text("pin_code", null: true),
    ]),
    .userMetadata: Spec(key: ["user_id", "key"], [
      .id("user_id"), .enum("key"), .json("value"),
    ]),
    .partner: Spec(key: ["shared_by_id", "shared_with_id"], [
      .id("shared_by_id"), .id("shared_with_id"), .bool("in_timeline"),
    ]),
    .remoteAsset: Spec(key: ["id"], [
      .id("id"), .id("owner_id"), .bytes("checksum"), .text("name"), .enum("type"), .enum("visibility"), .time("created_at"),
      .time("updated_at"), .time("uploaded_at", null: true), .time("local_date_time", null: true),
      .time("deleted_at", null: true), .int("width", null: true), .int("height", null: true),
      .int("duration_ms", null: true), .bool("is_favorite"), .bool("is_edited"), .id("live_photo_video_id", null: true),
      .id("stack_id", null: true), .id("library_id", null: true), .bytes("thumb_hash", null: true),
      .day("group_day", canonical: "group_date"), .int("row_key", canonical: nil), .int("color", canonical: nil),
      .bool("is_ai_starred", canonical: nil),
    ]),
    .remoteExif: Spec(key: ["asset_id"], [
      .id("asset_id"), .text("city", null: true), .text("state", null: true), .text("country", null: true),
      .time("date_time_original", null: true), .text("description", null: true), .int("height", null: true),
      .int("width", null: true), .text("exposure_time", null: true), .real("f_number", null: true),
      .int("file_size", null: true), .real("focal_length", null: true), .real("latitude", null: true),
      .real("longitude", null: true), .int("iso", null: true), .text("make", null: true), .text("model", null: true),
      .text("lens", null: true), .text("orientation", null: true), .text("time_zone", null: true),
      .int("rating", null: true), .text("projection_type", null: true),
    ]),
    .remoteAssetCloudId: Spec(key: ["asset_id"], [
      .id("asset_id"), .text("cloud_id", null: true), .time("created_at", null: true), .time("adjustment_time", null: true),
      .real("latitude", null: true), .real("longitude", null: true),
    ]),
    .assetEdit: Spec(key: ["id"], [
      .id("id"), .id("asset_id"), .enum("action"), .json("parameters"), .int("sequence"),
    ]),
    .assetOcr: Spec(key: ["id"], [
      .id("id"), .id("asset_id"), .real("x1"), .real("y1"), .real("x2"), .real("y2"), .real("x3"), .real("y3"), .real("x4"),
      .real("y4"), .real("box_score"), .real("text_score"), .text("recognized_text"), .bool("is_visible"),
    ]),
    .assetFace: Spec(key: ["id"], [
      .id("id"), .id("asset_id"), .id("person_id", null: true), .int("image_width"), .int("image_height"),
      .int("bounding_box_x1"), .int("bounding_box_y1"), .int("bounding_box_x2"), .int("bounding_box_y2"),
      .enum("source_type"), .bool("is_visible"), .time("deleted_at", null: true),
    ]),
    .person: Spec(key: ["id"], [
      .id("id"), .time("created_at"), .time("updated_at"), .id("owner_id"), .text("name"), .id("face_asset_id", null: true),
      .bool("is_favorite"), .bool("is_hidden"), .text("color", null: true), .time("birth_date", null: true),
    ]),
    .stack: Spec(key: ["id"], [
      .id("id"), .time("created_at"), .time("updated_at"), .id("owner_id"), .id("primary_asset_id"),
    ]),
    .memory: Spec(key: ["id"], [
      .id("id"), .time("created_at"), .time("deleted_at", null: true), .id("owner_id"), .enum("type"), .json("data"),
      .bool("is_saved"), .time("memory_at"), .time("seen_at", null: true), .time("show_at", null: true),
      .time("hide_at", null: true),
    ]),
    .memoryAsset: Spec(key: ["memory_id", "asset_id"], [
      .id("memory_id"), .id("asset_id"),
    ]),
    .remoteAlbum: Spec(key: ["id"], [
      .id("id"), .text("name"), .text("description"), .time("created_at"), .time("updated_at"),
      .id("thumbnail_asset_id", null: true), .bool("is_activity_enabled"), .bool("is_pinned"),
      .enum("asset_order", canonical: "order"),
    ]),
    .remoteAlbumAsset: Spec(key: ["album_id", "asset_id"], [
      .id("album_id"), .id("asset_id"),
    ]),
    .remoteAlbumUser: Spec(key: ["album_id", "user_id"], [
      .id("album_id"), .id("user_id"), .enum("role"),
    ]),
    .library: Spec(key: ["id"], [
      .id("id"), .text("name"), .id("owner_id"), .time("created_at"), .time("updated_at"),
    ]),
    .sharedSpace: Spec(key: ["id"], [
      .id("id"), .text("name"), .text("description", null: true), .enum("color", null: true), .id("created_by_id"),
      .id("thumbnail_asset_id", null: true), .int("thumbnail_crop_y", null: true), .bool("face_recognition_enabled"),
      .bool("pets_enabled"), .time("last_activity_at", null: true), .time("created_at"), .time("updated_at"),
    ]),
    .sharedSpaceMember: Spec(key: ["space_id", "user_id"], [
      .id("space_id"), .id("user_id"), .enum("role"), .time("joined_at"), .bool("show_in_timeline"),
    ]),
    .sharedSpaceAsset: Spec(key: ["space_id", "asset_id"], [
      .id("space_id"), .id("asset_id"),
    ]),
    .sharedSpaceLibrary: Spec(key: ["space_id", "library_id"], [
      .id("space_id"), .id("library_id"), .id("added_by_id", null: true), .time("created_at"),
    ]),
    .sharedSpaceAlbum: Spec(key: ["id"], [
      .id("id"), .text("name"), .text("description", null: true), .id("thumbnail_asset_id", null: true), .time("created_at"),
      .time("updated_at"), .bool("is_activity_enabled"), .enum("asset_order", canonical: "order"),
    ]),
    .sharedSpaceAlbumAsset: Spec(key: ["album_id", "asset_id"], [
      .id("album_id"), .id("asset_id"),
    ]),
    .sharedSpaceAlbumLink: Spec(key: ["space_id", "album_id"], [
      .id("space_id"), .id("album_id"), .bool("show_in_timeline"), .id("folder_id", null: true),
      .id("added_by_id", null: true), .time("created_at"), .time("updated_at"),
    ]),
    .sharedSpaceAlbumFolder: Spec(key: ["id"], [
      .id("id"), .id("space_id"), .id("parent_id", null: true), .text("name"), .time("created_at"), .time("updated_at"),
    ]),
    .sharedSpaceAlbumHidden: Spec(key: ["space_id", "album_id", "user_id"], [
      .id("space_id"), .id("album_id"), .id("user_id"),
    ]),
    .sharedSpacePerson: Spec(key: ["id"], [
      .id("id"), .id("space_id"), .text("name"), .time("birth_date", null: true), .bool("is_hidden"), .enum("type"),
      .id("identity_id", null: true), .id("representative_face_id", null: true), .int("face_count"), .int("asset_count"),
      .time("created_at"), .time("updated_at"),
    ]),
    .sharedSpacePersonFace: Spec(key: ["person_id", "asset_face_id"], [
      .id("person_id"), .id("asset_face_id"), .id("space_id"),
    ]),
    .sharedSpacePersonAlias: Spec(key: ["person_id"], [
      .id("person_id"), .id("user_id"), .text("alias"),
    ]),
    .faceIdentityFavorite: Spec(key: ["identity_id"], [.id("identity_id")]),
    .personIdentity: Spec(key: ["person_id", "identity_id"], [
      .id("person_id"), .id("identity_id"),
    ]),
  ]
}

extension Column {
  fileprivate static func id(_ name: String, null: Bool = false) -> Column { make(.id, name, null, name) }
  fileprivate static func text(_ name: String, null: Bool = false) -> Column { make(.text, name, null, name) }
  fileprivate static func `enum`(_ name: String, null: Bool = false) -> Column { make(.enum, name, null, name) }
  fileprivate static func `enum`(_ name: String, canonical: String) -> Column { make(.enum, name, false, canonical) }
  fileprivate static func int(_ name: String, null: Bool = false) -> Column { make(.int, name, null, name) }
  fileprivate static func int(_ name: String, canonical: String?) -> Column { make(.int, name, false, canonical) }
  fileprivate static func real(_ name: String, null: Bool = false) -> Column { make(.real, name, null, name) }
  fileprivate static func bool(_ name: String) -> Column { make(.bool, name, false, name) }
  fileprivate static func bool(_ name: String, canonical: String?) -> Column { make(.bool, name, false, canonical) }
  fileprivate static func time(_ name: String, null: Bool = false) -> Column { make(.time, name, null, name) }
  fileprivate static func day(_ name: String, canonical: String) -> Column { make(.day, name, false, canonical) }
  fileprivate static func bytes(_ name: String, null: Bool = false) -> Column { make(.bytes, name, null, name) }
  fileprivate static func json(_ name: String) -> Column { make(.json, name, false, name) }

  private static func make(_ kind: Kind, _ name: String, _ null: Bool, _ canonical: String?) -> Column {
    Column(name: name, kind: kind, nullable: null, canonical: canonical)
  }
}

/// The reset generation rows are written in.
let mark = "(SELECT mark FROM sync_state)"

extension Transaction {
  /// Writes one row as it arrived, in the order of `RemoteTable.columns`, replacing the one with the same key. Times are clamped
  /// to the years 1 to 9999, as the Flutter app stores them. Assets go through `upsertAssets`.
  public func upsert(_ table: RemoteTable, _ values: (any Bindable)?...) throws { try upsert(table, values) }

  public func upsert(_ table: RemoteTable, _ values: [(any Bindable)?]) throws {
    guard table != .remoteAsset else {
      throw DatabaseError(code: SQLITE_MISUSE, message: "assets go through upsertAssets", statement: nil)
    }
    var values = values
    for (i, isTime) in table.spec.times.enumerated() where isTime && i < values.count {
      if let time = values[i] as? Int64 { values[i] = clampTime(time) }
      if let time = values[i] as? Int { values[i] = clampTime(Int64(time)) }
    }
    try execute(table.upsert, values)
  }

  /// Deletes one row by its key, in the order of `RemoteTable.key`. A row that is not there is fine.
  public func delete(_ table: RemoteTable, _ key: any Bindable...) throws { try delete(table, key: key) }

  public func delete(_ table: RemoteTable, key: [any Bindable]) throws { try execute(table.delete, key) }
}
