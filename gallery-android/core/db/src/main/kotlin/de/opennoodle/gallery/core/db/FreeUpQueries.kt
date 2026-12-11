package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.FreeUpKeep
import de.opennoodle.gallery.core.api.FreeUpPhoto
import de.opennoodle.gallery.core.api.FreeUpRules
import de.opennoodle.gallery.core.api.FreeUpScan
import de.opennoodle.gallery.core.api.FreeUpSource
import de.opennoodle.gallery.core.api.MirroredTrash
import de.opennoodle.gallery.core.api.TrashMirrorFacts
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate

// Slice 33: Free up space and device trash mirroring read the device index against what the user's server has.

/** See [FreeUpSource]. Null while checking. */
fun Sql.freeUp(session: Session, rules: FreeUpRules): FreeUpScan? {
  if (!isComplete(session)) return null
  val albums = rules.keptAlbums.joinToString(",", "[", "]") { json("${it.volume}/${it.bucketId}") }
  val keep = when (rules.keep) {
    FreeUpKeep.None -> ""
    FreeUpKeep.Photos -> "image"
    FreeUpKeep.Videos -> "video"
  }
  var notOnServer = 0
  val photos = ArrayList<FreeUpPhoto>()
  query(FREE_UP, session.account.userId, rules.before, rules.keepFavorites, keep, albums) {
    if (it.boolean(8)) {
      notOnServer++
    } else {
      photos += FreeUpPhoto(DeviceKey(it.text(1), it.text(2), it.long(3)), RowKey(0, it.long(0)), it.text(4), it.long(5), it.long(6), it.text(7) == "video")
    }
  }
  return FreeUpScan(photos, notOnServer)
}

private fun json(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

/** See [TrashMirrorFacts.toTrash]. Null while checking. */
fun Sql.mirrorToTrash(session: Session): List<DeletedOnServer>? {
  if (!isComplete(session)) return null
  return query(MIRROR_TO_TRASH, session.account.userId, account(session)) {
    DeletedOnServer(DeviceKey(it.text(1), it.text(2), it.long(3)), RowKey(0, it.long(0)), it.text(4), it.long(5), it.blob(6), it.text(7) == "video", true)
  }
}

/** See [TrashMirrorFacts.toRestore]. Null while checking. */
fun Sql.mirrorToRestore(session: Session): List<MirroredTrash>? {
  if (!isComplete(session)) return null
  return query(MIRROR_TO_RESTORE, session.account.userId) { MirroredTrash(DeviceKey(it.text(0), it.text(1), it.long(2)), it.blob(3), it.text(4) == "video") }
}

/** Remembers files the mirror moved to the phone's trash, for whoever is signed in. */
fun Transaction.mirroredToTrash(session: Session, photos: List<DeletedOnServer>) {
  for (photo in photos) {
    execute(
      "INSERT OR REPLACE INTO device_trash_mirror VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
      photo.device.volume, photo.device.storeVersion, photo.device.id, session.account.userId, photo.sha1, if (photo.isVideo) "video" else "image",
    )
  }
}

fun Transaction.forgetMirrored(files: Collection<DeviceKey>) {
  for (file in files) execute("DELETE FROM device_trash_mirror WHERE volume = ?1 AND store_version = ?2 AND media_id = ?3", file.volume, file.storeVersion, file.id)
}

/** [FreeUpSource] of the core database, for [session]. */
class DatabaseFreeUp(private val db: CoreDatabase, private val session: () -> Session?) : FreeUpSource {
  override suspend fun scan(rules: FreeUpRules): FreeUpScan? {
    val now = session() ?: return null
    return db.read { freeUp(now, rules) }
  }
}

/** [TrashMirrorFacts] of the core database. */
class DatabaseTrashMirror(private val db: CoreDatabase) : TrashMirrorFacts {
  override val changes: Flow<Unit> = db.observe(listOf(MIRROR_TO_TRASH, MIRROR_TO_RESTORE, COMPLETED_AT)) { }.conflate()

  override suspend fun toTrash(session: Session) = db.read { mirrorToTrash(session) }

  override suspend fun toRestore(session: Session) = db.read { mirrorToRestore(session) }

  override suspend fun trashed(session: Session, photos: List<DeletedOnServer>) = db.write { mirroredToTrash(session, photos) }

  override suspend fun forget(files: Collection<DeviceKey>) = db.write { forgetMirrored(files) }
}

/**
 * Files of this phone taken at or before ?2 that can be read, each with whether the user's (?1) server lacks their bytes as last
 * hashed here: it must have them in a photo of the user's own, out of its trash, out of the locked folder and of no library. Not
 * favorites here or on the server while they are kept (?3), not of the type kept (?4), not of a kept album (?5, `volume/bucket` as JSON).
 */
internal const val FREE_UP = """
  SELECT d.row_key, d.volume, d.store_version, d.media_id, d.name, d.created_at, d.size, d.type, NOT EXISTS (
    SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL AND r.library_id IS NULL
    AND r.visibility <> 'locked' AND r.mark = $MARK
  )
  FROM device_asset d
  WHERE d.available = 1 AND d.volume NOT IN (SELECT volume FROM device_missing_volume)
  AND d.created_at <= ?2
  AND NOT (?3 AND (d.is_favorite = 1 OR EXISTS (
    SELECT 1 FROM remote_asset f WHERE f.checksum = d.checksum AND f.owner_id = ?1 AND f.is_favorite = 1 AND f.deleted_at IS NULL AND f.mark = $MARK
  )))
  AND d.type <> ?4
  AND d.album_key NOT IN (SELECT a.album_key FROM device_album a WHERE a.volume || '/' || a.bucket_id IN (SELECT value FROM json_each(?5)))
  ORDER BY d.created_at DESC, d.row_key DESC
"""

/** As [DELETED_ON_SERVER], only those in the server's trash and not moved to the phone's yet. */
internal const val MIRROR_TO_TRASH = """
  WITH trashed (checksum) AS (SELECT r.checksum FROM remote_asset r WHERE $OWN_TRASHED)
  SELECT d.row_key, d.volume, d.store_version, d.media_id, d.name, d.created_at, d.checksum, d.type
  FROM trashed x JOIN device_asset d ON d.checksum = x.checksum
  WHERE d.available = 1 AND +d.album_key IN $SELECTED
  AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL)
  AND NOT EXISTS (
    SELECT 1 FROM device_trash_mirror m WHERE m.volume = d.volume AND m.store_version = d.store_version AND m.media_id = d.media_id
  )
  ORDER BY d.created_at DESC, d.row_key DESC
"""

/** Moved by the mirror for this user, whose bytes their own photo has out of the server's trash and out of the locked folder again. */
internal const val MIRROR_TO_RESTORE = """
  SELECT m.volume, m.store_version, m.media_id, m.checksum, m.type FROM device_trash_mirror m
  WHERE m.owner_id = ?1 AND EXISTS (
    SELECT 1 FROM remote_asset r WHERE r.checksum = m.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL AND r.visibility <> 'locked'
    AND r.mark = $MARK
  )
"""
