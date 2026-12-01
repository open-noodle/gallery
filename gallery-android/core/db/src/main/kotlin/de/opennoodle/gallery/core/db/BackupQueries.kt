package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.BackupCounts
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session

/**
 * The plan, derived (4.5): files of selected albums that can be read and that the server has in no form, newest first. A trashed, archived or
 * locked copy is a copy. [hashedOnly] leaves out what still has to be hashed.
 */
fun Sql.backupWork(session: Session, after: BackupCursor? = null, limit: Int, hashedOnly: Boolean = true): BackupWork {
  if (!isComplete(session)) return BackupWork.Checking
  val items = query(
    WORK, session.account.userId, account(session), after?.createdAt ?: Long.MAX_VALUE, after?.row ?: Long.MAX_VALUE, limit,
    hashedOnly,
  ) {
    BackupItem(
      RowKey(0, it.long(0)), DeviceKey(it.text(1), it.text(2), it.long(3)), it.text(4), it.blobOrNull(5), it.blobOrNull(6),
      it.long(7), it.long(8), it.long(9), it.long(10),
    )
  }
  return BackupWork.Page(items, items.lastOrNull()?.takeIf { items.size == limit }?.let { BackupCursor(it.createdAt, it.row.low) })
}

fun Sql.backupSummary(session: Session): BackupSummary {
  if (!isComplete(session)) return BackupSummary.Checking
  return BackupSummary.Known(
    single(COUNTS, session.account.userId, account(session)) {
      BackupCounts(
        total = it.int(0) - it.int(6), backedUp = it.int(1), inServerTrash = it.int(2), waiting = it.int(3), hashing = it.int(4),
        unreadable = it.int(5), unsupported = it.int(6),
      )
    }!!,
  )
}

private fun Sql.account(session: Session) =
  long("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", session.account.userId, session.account.local)

/**
 * A MediaStore row is in one bucket, so a file is in scope when its album is. An excluded album is simply not selected, and one
 * on a card that is out waits for it.
 */
private const val SELECTED = """(
    SELECT a.album_key FROM device_album a JOIN device_album_choice c ON c.volume = a.volume AND c.bucket_id = a.bucket_id
    WHERE c.account = ?2 AND c.selection = 'selected' AND a.volume NOT IN (SELECT volume FROM device_missing_volume)
  )"""

/** The server sent a list and this is not on it. No list means everything is accepted. */
private const val UNSUPPORTED = """(
    EXISTS (SELECT 1 FROM server_media_type WHERE account = ?2)
    AND NOT EXISTS (SELECT 1 FROM server_media_type t WHERE t.account = ?2 AND t.extension = d.extension)
  )"""

internal const val WORK = """
  SELECT d.row_key, d.volume, d.store_version, d.media_id, d.name, d.checksum, d.previous_checksum, d.size, d.modified_at,
    d.generation, d.created_at
  FROM device_asset d
  WHERE (d.created_at, d.row_key) < (?3, ?4)
  AND +d.album_key IN $SELECTED
  AND d.state <> 'unreadable' AND d.available = 1
  AND (d.checksum IS NOT NULL OR NOT ?6)
  AND NOT EXISTS (
    SELECT 1 FROM remote_asset r
    WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK
  )
  AND NOT $UNSUPPORTED
  ORDER BY d.created_at DESC, d.row_key DESC
  LIMIT ?5
"""

// server: 2 an untrashed copy, 1 only trashed ones, NULL none.
internal const val COUNTS = """
  WITH files AS MATERIALIZED (
    SELECT d.state AS state, $UNSUPPORTED AS unsupported, (
      SELECT max(CASE WHEN r.deleted_at IS NULL THEN 2 ELSE 1 END) FROM remote_asset r
      WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK
    ) AS server
    FROM device_asset d
    WHERE d.album_key IN $SELECTED AND d.available = 1
  )
  SELECT count(*),
    count(*) FILTER (WHERE server = 2),
    count(*) FILTER (WHERE server = 1),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state <> 'unreadable'),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'pending'),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'unreadable'),
    count(*) FILTER (WHERE server IS NULL AND unsupported)
  FROM files
"""
