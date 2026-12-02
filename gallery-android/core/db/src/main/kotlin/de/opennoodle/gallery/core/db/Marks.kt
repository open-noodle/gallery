package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.TileMarks
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey

/**
 * What tiles of [rows] are marked with, in their order, without those that are gone or locked. Spaces count as mobile's
 * `space_badge.provider.dart` counts them: by all three ways in, whether a space or an album is hidden from the timeline or not.
 */
internal fun Sql.tileMarks(rows: Collection<RowKey>, account: AccountKey?): List<TileMarks> {
  if (rows.isEmpty()) return emptyList()
  val keys = rows.filter { it.high == 0L }.joinToString(",", "[", "]") { it.low.toString() }
  val found = HashMap<Long, TileMarks>(rows.size * 2)
  val locked = HashSet<Long>()
  query(SERVER_MARKS, keys, account?.userId ?: MainTimeline.NOBODY) { row ->
    val key = row.long(0)
    if (row.text(1) == "locked") {
      locked += key
    } else {
      val isVideo = row.text(2) == "video"
      val duration = row.longOrNull(3)
      val spaces = row.long(6).toInt()
      found[key] = TileMarks(
        RowKey(0, key), duration.takeIf { isVideo }, !isVideo && row.long(4) == 0L && duration != null && duration > 0,
        row.long(5).toInt(), spaces, row.textOrNull(7).takeIf { spaces == 1 },
      )
    }
  }
  query(FILE_MARKS, keys) { row ->
    val key = row.long(0)
    if (key !in locked && key !in found) {
      found[key] = TileMarks(RowKey(0, key), row.longOrNull(2).takeIf { row.text(1) == "video" }, row.text(3) == "imageAnimated", 0, 0, null)
    }
  }
  return rows.mapNotNull { if (it.high == 0L) found[it.low] else null }
}

internal val MARKS get() = listOf(SERVER_MARKS, FILE_MARKS)

private const val SPACES = """
  FROM shared_space s JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?2
  WHERE s.id IN (
    SELECT sa.space_id FROM shared_space_asset sa WHERE sa.asset_id = r.id
    UNION
    SELECT l.space_id FROM shared_space_album_asset aa JOIN shared_space_album_link l ON l.album_id = aa.album_id WHERE aa.asset_id = r.id
    UNION
    SELECT sl.space_id FROM shared_space_library sl WHERE sl.library_id = r.library_id
  )"""

private const val SERVER_MARKS = """
SELECT r.row_key, r.visibility, r.type, r.duration_ms, r.live_photo_video_id IS NOT NULL,
  CASE WHEN r.stack_id IS NULL THEN 0 ELSE (
    SELECT count(*) FROM remote_asset o WHERE o.stack_id = r.stack_id AND o.deleted_at IS NULL AND o.visibility IN ('timeline', 'archive')
  ) END,
  (SELECT count(*) $SPACES), (SELECT s.color $SPACES LIMIT 1)
FROM json_each(?1) k CROSS JOIN remote_asset r ON r.row_key = k.value"""

private const val FILE_MARKS = """
SELECT d.row_key, d.type, d.duration_ms, d.playback_style FROM json_each(?1) k CROSS JOIN device_asset d ON d.row_key = k.value"""
