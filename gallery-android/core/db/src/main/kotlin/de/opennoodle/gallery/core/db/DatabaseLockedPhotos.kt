package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate

/**
 * Photos nothing may be kept of, whoever's they are and however they came to be locked: here, or on another device. For no screen:
 * [DatabaseTimelines] shows them.
 */
class DatabaseLockedPhotos(private val db: CoreDatabase) {
  /** All of them, and again when that may have changed. */
  val rows: Flow<Set<RowKey>> = db.observe(ROWS) { query(ROWS) { RowKey(0, it.long(0)) }.toSet() }.conflate()

  /** What the pictures of those of [rows] that are locked were kept by before. */
  suspend fun details(rows: Collection<RowKey>): List<AssetDetails> =
    db.read { serverRows(rows) }.filter { it.visibility == AssetVisibility.Locked }

  /** For pictures that are asked for by an id alone. */
  suspend fun contains(asset: RemoteId): Boolean = db.read { long(IS_LOCKED, asset) } == 1L

  private companion object {
    const val ROWS = "SELECT row_key FROM remote_asset WHERE visibility = 'locked'"
    const val IS_LOCKED = "SELECT count(*) FROM remote_asset WHERE id = ?1 AND visibility = 'locked'"
  }
}
