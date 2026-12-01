package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate

/** Of a locked photo, what its pictures were kept by before it was locked. */
class LockedPhoto(val id: RemoteId, val row: RowKey, val thumbHash: ByteArray?)

/** Photos nothing may be kept of, whoever's they are and however they came to be locked: here, or on another device. */
class DatabaseLockedPhotos(private val db: CoreDatabase) {
  /** All of them, and again when that may have changed. */
  val photos: Flow<List<LockedPhoto>> =
    db.observe(PHOTOS) { query(PHOTOS) { LockedPhoto(it.id(0), RowKey(0, it.long(1)), it.blobOrNull(2)) } }.conflate()

  /** For pictures that are asked for by an id alone. */
  suspend fun contains(asset: RemoteId): Boolean = db.read { long(IS_LOCKED, asset) } == 1L

  private companion object {
    const val PHOTOS = "SELECT id, row_key, thumb_hash FROM remote_asset WHERE visibility = 'locked'"
    const val IS_LOCKED = "SELECT count(*) FROM remote_asset WHERE id = ?1 AND visibility = 'locked'"
  }
}
