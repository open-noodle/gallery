package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId

/** What a column holds, beyond how SQLite stores it. Decides how it is bound and how the canonical export prints it. */
enum class Kind { Id, Text, Enum, Int, Real, Bool, Time, Day, Bytes, Json }

/** [canonical] is the column's name in `fixtures/sync`, null for one that other apps do not have. */
class Column(val name: String, val kind: Kind, val nullable: Boolean = false, val canonical: String? = name)

/**
 * The remote tables, once: what wipe, sweep, the generic write and the canonical export all go through. The schema itself is
 * schema/N.sql; a test holds the two together.
 */
enum class RemoteTable(val table: String, val key: List<String>, val columns: List<Column>) {
  User("user", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("email", Kind.Text), Column("has_profile_image", Kind.Bool),
    Column("profile_changed_at", Kind.Time), Column("avatar_color", Kind.Enum),
  )),
  AuthUser("auth_user", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("email", Kind.Text), Column("is_admin", Kind.Bool),
    Column("has_profile_image", Kind.Bool), Column("profile_changed_at", Kind.Time), Column("avatar_color", Kind.Enum),
    Column("quota_size_in_bytes", Kind.Int), Column("quota_usage_in_bytes", Kind.Int), Column("pin_code", Kind.Text, true),
  )),
  UserMetadata("user_metadata", listOf("user_id", "key"), listOf(
    Column("user_id", Kind.Id), Column("key", Kind.Enum), Column("value", Kind.Json),
  )),
  Partner("partner", listOf("shared_by_id", "shared_with_id"), listOf(
    Column("shared_by_id", Kind.Id), Column("shared_with_id", Kind.Id), Column("in_timeline", Kind.Bool),
  )),
  /** Written by [Transaction.upsertAssets], which fills the derived columns. */
  RemoteAsset("remote_asset", listOf("id"), listOf(
    Column("id", Kind.Id), Column("owner_id", Kind.Id), Column("checksum", Kind.Bytes), Column("name", Kind.Text),
    Column("type", Kind.Enum), Column("visibility", Kind.Enum), Column("created_at", Kind.Time),
    Column("updated_at", Kind.Time), Column("uploaded_at", Kind.Time, true), Column("local_date_time", Kind.Time, true),
    Column("deleted_at", Kind.Time, true), Column("width", Kind.Int, true), Column("height", Kind.Int, true),
    Column("duration_ms", Kind.Int, true), Column("is_favorite", Kind.Bool), Column("is_edited", Kind.Bool),
    Column("live_photo_video_id", Kind.Id, true), Column("stack_id", Kind.Id, true), Column("library_id", Kind.Id, true),
    Column("thumb_hash", Kind.Bytes, true), Column("group_day", Kind.Day, canonical = "group_date"),
    Column("row_key", Kind.Int, canonical = null), Column("color", Kind.Int, canonical = null),
    Column("is_ai_starred", Kind.Bool, canonical = null),
  )),
  RemoteExif("remote_exif", listOf("asset_id"), listOf(
    Column("asset_id", Kind.Id), Column("city", Kind.Text, true), Column("state", Kind.Text, true),
    Column("country", Kind.Text, true), Column("date_time_original", Kind.Time, true), Column("description", Kind.Text, true),
    Column("height", Kind.Int, true), Column("width", Kind.Int, true), Column("exposure_time", Kind.Text, true),
    Column("f_number", Kind.Real, true), Column("file_size", Kind.Int, true), Column("focal_length", Kind.Real, true),
    Column("latitude", Kind.Real, true), Column("longitude", Kind.Real, true), Column("iso", Kind.Int, true),
    Column("make", Kind.Text, true), Column("model", Kind.Text, true), Column("lens", Kind.Text, true),
    Column("orientation", Kind.Text, true), Column("time_zone", Kind.Text, true), Column("rating", Kind.Int, true),
    Column("projection_type", Kind.Text, true),
  )),
  RemoteAssetCloudId("remote_asset_cloud_id", listOf("asset_id"), listOf(
    Column("asset_id", Kind.Id), Column("cloud_id", Kind.Text, true), Column("created_at", Kind.Time, true),
    Column("adjustment_time", Kind.Time, true), Column("latitude", Kind.Real, true), Column("longitude", Kind.Real, true),
  )),
  AssetEdit("asset_edit", listOf("id"), listOf(
    Column("id", Kind.Id), Column("asset_id", Kind.Id), Column("action", Kind.Enum), Column("parameters", Kind.Json),
    Column("sequence", Kind.Int),
  )),
  AssetOcr("asset_ocr", listOf("id"), listOf(
    Column("id", Kind.Id), Column("asset_id", Kind.Id), Column("x1", Kind.Real), Column("y1", Kind.Real),
    Column("x2", Kind.Real), Column("y2", Kind.Real), Column("x3", Kind.Real), Column("y3", Kind.Real),
    Column("x4", Kind.Real), Column("y4", Kind.Real), Column("box_score", Kind.Real), Column("text_score", Kind.Real),
    Column("recognized_text", Kind.Text), Column("is_visible", Kind.Bool),
  )),
  AssetFace("asset_face", listOf("id"), listOf(
    Column("id", Kind.Id), Column("asset_id", Kind.Id), Column("person_id", Kind.Id, true), Column("image_width", Kind.Int),
    Column("image_height", Kind.Int), Column("bounding_box_x1", Kind.Int), Column("bounding_box_y1", Kind.Int),
    Column("bounding_box_x2", Kind.Int), Column("bounding_box_y2", Kind.Int), Column("source_type", Kind.Enum),
    Column("is_visible", Kind.Bool), Column("deleted_at", Kind.Time, true),
  )),
  Person("person", listOf("id"), listOf(
    Column("id", Kind.Id), Column("created_at", Kind.Time), Column("updated_at", Kind.Time), Column("owner_id", Kind.Id),
    Column("name", Kind.Text), Column("face_asset_id", Kind.Id, true), Column("is_favorite", Kind.Bool),
    Column("is_hidden", Kind.Bool), Column("color", Kind.Text, true), Column("birth_date", Kind.Time, true),
  )),
  Stack("stack", listOf("id"), listOf(
    Column("id", Kind.Id), Column("created_at", Kind.Time), Column("updated_at", Kind.Time), Column("owner_id", Kind.Id),
    Column("primary_asset_id", Kind.Id),
  )),
  Memory("memory", listOf("id"), listOf(
    Column("id", Kind.Id), Column("created_at", Kind.Time), Column("deleted_at", Kind.Time, true), Column("owner_id", Kind.Id),
    Column("type", Kind.Enum), Column("data", Kind.Json), Column("is_saved", Kind.Bool), Column("memory_at", Kind.Time),
    Column("seen_at", Kind.Time, true), Column("show_at", Kind.Time, true), Column("hide_at", Kind.Time, true),
  )),
  MemoryAsset("memory_asset", listOf("memory_id", "asset_id"), listOf(Column("memory_id", Kind.Id), Column("asset_id", Kind.Id))),
  RemoteAlbum("remote_album", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("description", Kind.Text), Column("created_at", Kind.Time),
    Column("updated_at", Kind.Time), Column("thumbnail_asset_id", Kind.Id, true), Column("is_activity_enabled", Kind.Bool),
    Column("is_pinned", Kind.Bool), Column("asset_order", Kind.Enum, canonical = "order"),
  )),
  RemoteAlbumAsset("remote_album_asset", listOf("album_id", "asset_id"), listOf(
    Column("album_id", Kind.Id), Column("asset_id", Kind.Id),
  )),
  RemoteAlbumUser("remote_album_user", listOf("album_id", "user_id"), listOf(
    Column("album_id", Kind.Id), Column("user_id", Kind.Id), Column("role", Kind.Enum),
  )),
  Library("library", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("owner_id", Kind.Id), Column("created_at", Kind.Time),
    Column("updated_at", Kind.Time),
  )),
  SharedSpace("shared_space", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("description", Kind.Text, true), Column("color", Kind.Enum, true),
    Column("created_by_id", Kind.Id), Column("thumbnail_asset_id", Kind.Id, true), Column("thumbnail_crop_y", Kind.Int, true),
    Column("face_recognition_enabled", Kind.Bool), Column("pets_enabled", Kind.Bool),
    Column("last_activity_at", Kind.Time, true), Column("created_at", Kind.Time), Column("updated_at", Kind.Time),
  )),
  SharedSpaceMember("shared_space_member", listOf("space_id", "user_id"), listOf(
    Column("space_id", Kind.Id), Column("user_id", Kind.Id), Column("role", Kind.Enum), Column("joined_at", Kind.Time),
    Column("show_in_timeline", Kind.Bool),
  )),
  SharedSpaceAsset("shared_space_asset", listOf("space_id", "asset_id"), listOf(
    Column("space_id", Kind.Id), Column("asset_id", Kind.Id),
  )),
  SharedSpaceLibrary("shared_space_library", listOf("space_id", "library_id"), listOf(
    Column("space_id", Kind.Id), Column("library_id", Kind.Id), Column("added_by_id", Kind.Id, true),
    Column("created_at", Kind.Time),
  )),
  SharedSpaceAlbum("shared_space_album", listOf("id"), listOf(
    Column("id", Kind.Id), Column("name", Kind.Text), Column("description", Kind.Text, true),
    Column("thumbnail_asset_id", Kind.Id, true), Column("created_at", Kind.Time), Column("updated_at", Kind.Time),
    Column("is_activity_enabled", Kind.Bool), Column("asset_order", Kind.Enum, canonical = "order"),
  )),
  SharedSpaceAlbumAsset("shared_space_album_asset", listOf("album_id", "asset_id"), listOf(
    Column("album_id", Kind.Id), Column("asset_id", Kind.Id),
  )),
  SharedSpaceAlbumLink("shared_space_album_link", listOf("space_id", "album_id"), listOf(
    Column("space_id", Kind.Id), Column("album_id", Kind.Id), Column("show_in_timeline", Kind.Bool),
    Column("folder_id", Kind.Id, true), Column("added_by_id", Kind.Id, true), Column("created_at", Kind.Time),
    Column("updated_at", Kind.Time),
  )),
  SharedSpaceAlbumFolder("shared_space_album_folder", listOf("id"), listOf(
    Column("id", Kind.Id), Column("space_id", Kind.Id), Column("parent_id", Kind.Id, true), Column("name", Kind.Text),
    Column("created_at", Kind.Time), Column("updated_at", Kind.Time),
  )),
  SharedSpaceAlbumHidden("shared_space_album_hidden", listOf("space_id", "album_id", "user_id"), listOf(
    Column("space_id", Kind.Id), Column("album_id", Kind.Id), Column("user_id", Kind.Id),
  )),
  SharedSpacePerson("shared_space_person", listOf("id"), listOf(
    Column("id", Kind.Id), Column("space_id", Kind.Id), Column("name", Kind.Text), Column("birth_date", Kind.Time, true),
    Column("is_hidden", Kind.Bool), Column("type", Kind.Enum), Column("identity_id", Kind.Id, true),
    Column("representative_face_id", Kind.Id, true), Column("face_count", Kind.Int), Column("asset_count", Kind.Int),
    Column("created_at", Kind.Time), Column("updated_at", Kind.Time),
  )),
  SharedSpacePersonFace("shared_space_person_face", listOf("person_id", "asset_face_id"), listOf(
    Column("person_id", Kind.Id), Column("asset_face_id", Kind.Id), Column("space_id", Kind.Id),
  )),
  SharedSpacePersonAlias("shared_space_person_alias", listOf("person_id"), listOf(
    Column("person_id", Kind.Id), Column("user_id", Kind.Id), Column("alias", Kind.Text),
  )),
  FaceIdentityFavorite("face_identity_favorite", listOf("identity_id"), listOf(Column("identity_id", Kind.Id))),
  PersonIdentity("person_identity", listOf("person_id", "identity_id"), listOf(
    Column("person_id", Kind.Id), Column("identity_id", Kind.Id),
  ));

  internal val upsert: String = run {
    val names = columns.map { it.name } + "mark"
    val changed = names - key.toSet()
    "INSERT INTO $table (${names.joinToString()}) VALUES (${columns.indices.joinToString { "?${it + 1}" }}, $MARK) " +
      "ON CONFLICT (${key.joinToString()}) DO UPDATE SET " + changed.joinToString { "$it = excluded.$it" }
  }

  /** The row with a key of as many parameters. */
  internal val byKey: String = key.withIndex().joinToString(" AND ") { (i, c) -> "$c = ?${i + 1}" }

  /** What users change that a stream might still contradict. All of these have ids for keys. */
  internal val isPatched: Boolean get() = this in PATCHED

  internal val delete: String = "DELETE FROM $table WHERE ${key.withIndex().joinToString(" AND ") { (i, c) -> "$c = ?${i + 1}" }}"
}

/** The reset generation rows are written in. */
internal const val MARK = "(SELECT mark FROM sync_state)"

/**
 * Writes one row as it arrived, in the order of [RemoteTable.columns], replacing the one with the same key. Times are
 * clamped to the years 1 to 9999, as the Flutter app stores them.
 */
fun Transaction.upsert(table: RemoteTable, vararg values: Any?) {
  require(table != RemoteTable.RemoteAsset) { "assets go through upsertAssets" }
  require(values.size == table.columns.size) { "${table.table} has ${table.columns.size} columns, not ${values.size}" }
  val bound = Array(values.size) { i ->
    val value = values[i]
    if (table.columns[i].kind == Kind.Time && value is Long) clampTime(value) else value
  }
  afterPatches(table, bound)?.let { execute(table.upsert, *it) }
}

/** Deletes one row by its key, in the order of [RemoteTable.key]. A row that is not there is fine. */
fun Transaction.delete(table: RemoteTable, vararg key: Any) {
  if (!hasPatches || !table.isPatched) return execute(table.delete, *key)
  val id = key.map { (it as RemoteId).toBytes() }.reduce(ByteArray::plus)
  if (holdsRemoval(table, id)) return
  execute(table.delete, *key)
  forgetPatches(id, table.table)
}

private val PATCHED = setOf(
  RemoteTable.RemoteAsset, RemoteTable.RemoteExif, RemoteTable.Stack, RemoteTable.RemoteAlbum, RemoteTable.RemoteAlbumAsset,
  RemoteTable.RemoteAlbumUser, RemoteTable.SharedSpace, RemoteTable.SharedSpaceMember, RemoteTable.SharedSpaceAsset, RemoteTable.SharedSpaceAlbum,
  RemoteTable.SharedSpaceAlbumAsset, RemoteTable.SharedSpaceAlbumLink, RemoteTable.SharedSpaceAlbumFolder, RemoteTable.SharedSpaceAlbumHidden,
  RemoteTable.Partner,
  RemoteTable.Person,
)

internal fun tableOf(name: String): RemoteTable = RemoteTable.entries.first { it.table == name }
