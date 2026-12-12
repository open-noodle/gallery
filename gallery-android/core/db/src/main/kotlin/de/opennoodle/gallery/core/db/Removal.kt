package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId

// What goes with a deleted row. The schema has no foreign keys among remote tables, because streams arrive in any order
// (4.4, rule 2), so each delete names its dependents: the ones the Flutter app's foreign keys take along. A row that is not
// there is fine.

private val ABOUT_AN_ASSET = listOf(
  "remote_exif", "asset_edit", "asset_ocr", "asset_face", "remote_asset_cloud_id", "remote_album_asset", "memory_asset",
).map { "DELETE FROM $it WHERE asset_id = ?1" }

/**
 * Also its place in albums and memories. Its links to spaces and their albums are the server's to delete. [gone]: the server deleted
 * them for good, which is remembered of those whose bytes a file of this phone has (`remote_asset_gone`). Not of a library's: those
 * were never this phone's.
 */
fun Transaction.deleteAssets(ids: Collection<RemoteId>, gone: Boolean = false) {
  if (ids.isEmpty()) return
  for (id in ids) {
    val bytes = id.toBytes()
    if (gone) {
      execute(
        """
        INSERT OR REPLACE INTO remote_asset_gone (owner_id, checksum, asset_id)
        SELECT r.owner_id, r.checksum, r.id FROM remote_asset r
        WHERE r.id = ?1 AND r.library_id IS NULL AND r.visibility <> 'locked' AND EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)
        """,
        bytes,
      )
    }
    deleteAbout(bytes)
    execute("DELETE FROM remote_asset WHERE id = ?1", bytes)
    forgetPatches(bytes, "remote_asset", "remote_exif")
  }
  val gone = ids as? Set ?: ids.toSet()
  query("SELECT id, thumbnail_asset_id FROM remote_album WHERE thumbnail_asset_id IS NOT NULL") { it.id(0) to it.id(1) }
    .filter { (_, cover) -> cover in gone }
    .forEach { (album, _) -> execute("UPDATE remote_album SET thumbnail_asset_id = NULL WHERE id = ?1", album) }
}

private fun Transaction.deleteAbout(asset: ByteArray) {
  for (statement in ABOUT_AN_ASSET) execute(statement, asset)
}

/** The row of [replaced] is about to become another asset: same owner, same bytes, another id. */
internal fun Transaction.deleteReplaced(replaced: RemoteId) = deleteAbout(replaced.toBytes())

fun Transaction.deleteUser(id: RemoteId) {
  deleteAssets(query("SELECT id FROM remote_asset WHERE owner_id = ?1", id) { it.id(0) })
  query("SELECT id FROM memory WHERE owner_id = ?1", id) { it.id(0) }.forEach { deleteMemory(it) }
  query("SELECT id FROM shared_space WHERE created_by_id = ?1", id) { it.id(0) }.forEach { deleteSpace(it) }
  for (where in listOf(
    "person WHERE owner_id", "stack WHERE owner_id", "library WHERE owner_id", "user_metadata WHERE user_id",
    "shared_space_member WHERE user_id", "remote_album_user WHERE user_id", "partner WHERE shared_by_id",
    "partner WHERE shared_with_id", "user WHERE id",
  )) {
    execute("DELETE FROM $where = ?1", id)
  }
}

/** Its photos stay until nothing else reaches them, see [prune]. */
fun Transaction.deleteSpace(id: RemoteId) {
  for (table in listOf(
    "shared_space_member", "shared_space_asset", "shared_space_library", "shared_space_album_link",
    "shared_space_album_hidden", "shared_space_album_folder",
  )) {
    execute("DELETE FROM $table WHERE space_id = ?1", id)
  }
  // Its people go with it; their faces stay, as AssetFacesV3 or another space may hold them.
  execute("DELETE FROM shared_space_person_alias WHERE person_id IN (SELECT id FROM shared_space_person WHERE space_id = ?1)", id)
  execute("DELETE FROM shared_space_person_face WHERE space_id = ?1", id)
  execute("DELETE FROM shared_space_person WHERE space_id = ?1", id)
  delete(RemoteTable.SharedSpace, id)
}

/** `SharedSpacePersonDeleteV1`: no deletes of their links or of the viewer's nickname for them come with it. */
fun Transaction.deleteSpacePerson(id: RemoteId) {
  execute("DELETE FROM shared_space_person_face WHERE person_id = ?1", id)
  execute("DELETE FROM shared_space_person_alias WHERE person_id = ?1", id)
  delete(RemoteTable.SharedSpacePerson, id)
}

fun Transaction.deleteAlbum(id: RemoteId) {
  execute("DELETE FROM remote_album_asset WHERE album_id = ?1", id)
  execute("DELETE FROM remote_album_user WHERE album_id = ?1", id)
  delete(RemoteTable.RemoteAlbum, id)
}

/** Its links to spaces have their own deletes. */
fun Transaction.deleteSpaceAlbum(id: RemoteId) {
  execute("DELETE FROM shared_space_album_asset WHERE album_id = ?1", id)
  delete(RemoteTable.SharedSpaceAlbum, id)
}

fun Transaction.deleteMemory(id: RemoteId) {
  execute("DELETE FROM memory_asset WHERE memory_id = ?1", id)
  delete(RemoteTable.Memory, id)
}

/** With what came only through it: not [viewer]'s own, not a partner's, in no album and no space. */
fun Transaction.deleteLibrary(id: RemoteId, viewer: RemoteId) {
  delete(RemoteTable.Library, id)
  deleteAssets(query("SELECT id FROM remote_asset a WHERE library_id = ?2 AND $UNREACHED", viewer, id) { it.id(0) })
}

/**
 * Removes up to [limit] assets that none of the six paths of rule 5 reaches (owner, partner, album, space, space album, space
 * library) and returns how many. Only after `SyncCompleteV1`: until then a path may just not have arrived.
 */
fun Transaction.prune(viewer: RemoteId, limit: Int): Int {
  val ids = query(
    "SELECT id FROM remote_asset a WHERE $UNREACHED " +
      "AND (library_id IS NULL OR library_id NOT IN (SELECT library_id FROM shared_space_library)) LIMIT ?2",
    viewer, limit,
  ) { it.id(0) }
  deleteAssets(ids)
  return ids.size
}

private const val UNREACHED = "owner_id <> ?1 " +
  "AND NOT EXISTS (SELECT 1 FROM partner p WHERE p.shared_by_id = a.owner_id AND p.shared_with_id = ?1) " +
  "AND NOT EXISTS (SELECT 1 FROM remote_album_asset l WHERE l.asset_id = a.id) " +
  "AND NOT EXISTS (SELECT 1 FROM shared_space_asset l WHERE l.asset_id = a.id) " +
  "AND NOT EXISTS (SELECT 1 FROM shared_space_album_asset l WHERE l.asset_id = a.id)"

/**
 * Removes up to [limit] rows that a resync did not bring, except of [keep], and returns how many; 0 when none is left. In steps, so that the
 * writer is not held for the seconds a whole library takes: [completeSync] comes after the last one.
 */
fun Transaction.sweep(limit: Int, keep: Set<RemoteTable> = emptySet()): Int {
  if (long("SELECT resetting FROM sync_state") == 0L) return 0
  var left = limit
  for (table in RemoteTable.entries - keep) {
    val before = long("SELECT total_changes()")
    val key = table.key.joinToString()
    execute("DELETE FROM ${table.table} WHERE ($key) IN (SELECT $key FROM ${table.table} WHERE mark < $MARK LIMIT ?1)", left)
    left -= (long("SELECT total_changes()") - before).toInt()
    if (left <= 0) break
  }
  return limit - left
}

private val EXIF_WIDTH = RemoteTable.RemoteExif.columns.indexOfFirst { it.name == "width" }
private val EXIF_HEIGHT = RemoteTable.RemoteExif.columns.indexOfFirst { it.name == "height" }
private val EXIF_ORIENTATION = RemoteTable.RemoteExif.columns.indexOfFirst { it.name == "orientation" }
private val TURNED = setOf(5, 6, 7, 8, 90, -90)

/** Values in the order of the columns. An asset that came without a size takes the picture's, as it is seen. */
fun Transaction.upsertExif(vararg values: Any?) {
  upsert(RemoteTable.RemoteExif, *values)
  val width = values[EXIF_WIDTH]
  val height = values[EXIF_HEIGHT]
  if (width == null && height == null) return
  val turned = (values[EXIF_ORIENTATION] as String?)?.trim()?.toIntOrNull() in TURNED
  // Not part of what a timeline draws.
  run(
    "UPDATE remote_asset SET width = ?2, height = ?3 WHERE id = ?1 AND width IS NULL AND height IS NULL",
    values[0], if (turned) height else width, if (turned) width else height,
  )
}

/** What was read in the picture of [asset]. */
fun Transaction.deleteOcr(asset: RemoteId) = execute("DELETE FROM asset_ocr WHERE asset_id = ?1", asset)

/** The server sends all of it again. */
fun Transaction.clearOcr() = execute("DELETE FROM asset_ocr")

/** [edits] in the order of the columns. */
fun Transaction.replaceEdits(asset: RemoteId, edits: List<Array<Any?>>) {
  execute("DELETE FROM asset_edit WHERE asset_id = ?1", asset)
  for (edit in edits) upsert(RemoteTable.AssetEdit, *edit)
}
