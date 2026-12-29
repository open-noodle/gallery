package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.BackupCounts
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.BackupSummary
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.FileMark
import de.opennoodle.gallery.core.api.JournalMarks
import de.opennoodle.gallery.core.api.MarkedCounts
import de.opennoodle.gallery.core.api.MarkedFile
import de.opennoodle.gallery.core.api.SelectedFile
import de.opennoodle.gallery.core.api.SelectedPart
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SyncedAsset
import de.opennoodle.gallery.core.api.SyncedCopy
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * The plan, derived: files of selected albums that can be read and that the server has in no form, newest first. A trashed, archived or
 * locked copy is a copy, and so is what others share with the user where they chose so ([Transaction.skipShared]). [hashedOnly] leaves
 * out what still has to be hashed.
 */
fun Sql.backupWork(session: Session, after: BackupCursor? = null, limit: Int, hashedOnly: Boolean = true): BackupWork {
  if (!isComplete(session)) return BackupWork.Checking
  val items = query(
    WORK, session.account.userId, account(session), after?.createdAt ?: Long.MAX_VALUE, after?.row ?: Long.MAX_VALUE, limit,
    hashedOnly, row = ::item,
  )
  return BackupWork.Page(items, items.lastOrNull()?.takeIf { items.size == limit }?.let { BackupCursor(it.createdAt, it.row.low) })
}

fun Sql.backupSummary(session: Session): BackupSummary {
  if (!isComplete(session)) return BackupSummary.Checking
  return BackupSummary.Known(
    single(COUNTS, session.account.userId, account(session)) {
      BackupCounts(
        total = it.int(0) - it.int(6) - it.int(7), backedUp = it.int(1), inServerTrash = it.int(2), waiting = it.int(3), hashing = it.int(4),
        unreadable = it.int(5), unsupported = it.int(6), shared = it.int(7),
      )
    }!!,
  )
}

private fun item(row: Row) = BackupItem(
  RowKey(0, row.long(0)), DeviceKey(row.text(1), row.text(2), row.long(3)), row.text(4), row.blobOrNull(5), row.blobOrNull(6),
  row.long(7), row.long(8), row.long(9), row.long(10), if (row.text(11) == "video") DeviceFileType.Video else DeviceFileType.Image,
  row.text(12), row.longOrNull(13), row.boolean(14), DeviceAlbumId(row.text(1), row.text(15)),
)

/** A file of any album, selected or not, unless it is not here at the moment. */
fun Sql.backupItem(key: DeviceKey): BackupItem? = single(FIND, key.volume, key.storeVersion, key.id, row = ::item)

/** Files of the selected albums with what the server has of them, newest first. */
fun Sql.selectedFiles(session: Session, after: BackupCursor? = null, limit: Int, part: SelectedPart = SelectedPart.All): List<SelectedFile> {
  if (!isComplete(session)) return emptyList()
  return query(selectedFiles(part), session.account.userId, account(session), after?.createdAt ?: Long.MAX_VALUE, after?.row ?: Long.MAX_VALUE, limit, row = ::selectedFile)
}

private fun selectedFile(row: Row): SelectedFile {
  val hash = when (row.text(16)) {
    "unreadable" -> FileHash.Unreadable
    "pending" -> FileHash.Pending
    else -> FileHash.Hashed
  }
  return SelectedFile(item(row), copyOf(row.longOrNull(18)), !row.boolean(17), hash, row.boolean(19))
}

private fun Sql.selectedFiles(session: Session, sql: String, arguments: List<List<Any?>>): List<SelectedFile> {
  if (!isComplete(session)) return emptyList()
  val found = LinkedHashMap<RowKey, SelectedFile>()
  for (given in arguments) {
    query(sql, session.account.userId, account(session), *given.toTypedArray(), row = ::selectedFile).forEach { found[it.item.row] = it }
  }
  return found.values.sortedWith(compareByDescending<SelectedFile> { it.item.createdAt }.thenByDescending { it.item.row.low })
}

/** See [BackupFacts.withBytes]. */
fun Sql.selectedWith(session: Session, sha1s: List<ByteArray>): List<SelectedFile> =
  selectedFiles(session, FILES_WITH, sha1s.map { listOf(it) })

/** See [BackupFacts.files]. */
fun Sql.selectedFiles(session: Session, keys: List<DeviceKey>): List<SelectedFile> =
  selectedFiles(session, FILES_OF, keys.map { listOf(it.volume, it.storeVersion, it.id) })

private fun copyOf(rank: Long?): ServerCopy = when (rank) {
  null -> ServerCopy.None
  1L -> ServerCopy.Trashed
  2L -> ServerCopy.Locked
  else -> ServerCopy.Untrashed
}

/** The best copy of these bytes the server has of the user's own. */
fun Sql.syncedCopy(session: Session, sha1: ByteArray): SyncedCopy {
  if (!isComplete(session)) return SyncedCopy(ServerCopy.None)
  return single(COPY, session.account.userId, sha1) { SyncedCopy(copyOf(it.long(0)), it.id(1)) } ?: SyncedCopy(ServerCopy.None)
}

fun Sql.syncedAsset(session: Session, id: RemoteId): SyncedAsset? {
  if (!isComplete(session)) return null
  return single("SELECT owner_id, checksum, deleted_at IS NOT NULL, visibility = 'locked' FROM remote_asset WHERE id = ?1 AND mark = $MARK", id) {
    SyncedAsset(id, it.id(0), it.blob(1), it.boolean(2), it.boolean(3))
  }
}

/** How many files that wait have these bytes. */
fun Sql.waitingWith(session: Session, sha1: ByteArray): Int =
  if (!isComplete(session)) 0 else single(WAITING_SHA1, session.account.userId, account(session), sha1) { it.int(0) }!!

/** How many files that are left out because others share them have these bytes. */
fun Sql.sharedWith(session: Session, sha1: ByteArray): Int =
  if (!isComplete(session)) 0 else single(SHARED_SHA1, session.account.userId, account(session), sha1) { it.int(0) }!!

fun Sql.isWaiting(session: Session, key: DeviceKey): Boolean = isComplete(session) &&
  single(WAITING_FILE, session.account.userId, account(session), key.volume, key.storeVersion, key.id) { it.boolean(0) } == true

/** What [COUNTS] counts a file as. Its version counts where [marked] names one. */
fun Sql.markOf(session: Session, marked: MarkedFile): FileMark {
  if (!isComplete(session)) return FileMark.Other
  val key = marked.key
  val mark = single(
    MARK_OF, session.account.userId, account(session), key.volume, key.storeVersion, key.id, marked.version?.size, marked.version?.modifiedAt,
  ) { it.text(0) }
  return when (mark) {
    "waiting" -> FileMark.Waiting
    "unreadable" -> FileMark.Unreadable
    else -> FileMark.Other
  }
}

/** See [BackupFacts.deletedOnServer]. Null while checking. */
fun Sql.deletedOnServer(session: Session): List<DeletedOnServer>? {
  if (!isComplete(session)) return null
  return query(DELETED_ON_SERVER, session.account.userId, account(session)) {
    DeletedOnServer(
      DeviceKey(it.text(1), it.text(2), it.long(3)), RowKey(0, it.long(0)), it.text(4), it.long(5), it.blob(6), it.text(7) == "video", it.boolean(8),
    )
  }
}

/** Whether backup leaves out what others already share with the user. Off until they say so. */
fun Sql.skipsShared(account: AccountKey): Boolean =
  single("SELECT skip_shared FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { it.boolean(0) } ?: false

fun Transaction.skipShared(account: AccountKey, skip: Boolean) =
  execute("UPDATE account SET skip_shared = ?2 WHERE id = ?1 AND skip_shared <> ?2", accountId(account), skip)

/** Replaces the list of file types the server takes, if it is another one. */
fun Transaction.acceptTypes(account: AccountKey, extensions: Set<String>?) {
  val id = accountId(account)
  val now = extensions.orEmpty().mapTo(HashSet()) { it.lowercase() }
  val before = query("SELECT extension FROM server_media_type WHERE account = ?1", id) { it.text(0) }.toSet()
  for (gone in before - now) execute("DELETE FROM server_media_type WHERE account = ?1 AND extension = ?2", id, gone)
  for (new in now - before) execute("INSERT INTO server_media_type VALUES (?1, ?2)", id, new)
}

/** [BackupFacts] of the core database. */
class DatabaseBackupFacts(private val db: CoreDatabase) : BackupFacts {
  override val changes: Flow<Unit> = db.observe(listOf(WORK, COMPLETED_AT, HELD, DELETED_ON_SERVER)) { }.conflate()

  override suspend fun work(session: Session, after: BackupCursor?, limit: Int) = db.read { backupWork(session, after, limit) }

  override suspend fun summary(session: Session) = db.read { backupSummary(session) }

  override suspend fun marked(session: Session, marks: JournalMarks): Pair<BackupCounts, MarkedCounts>? = db.read {
    (backupSummary(session) as? BackupSummary.Known)?.let { known ->
      known.counts to MarkedCounts(
        marks.sha1s.map { waitingWith(session, it) }, marks.files.map { markOf(session, it) }, marks.sha1s.map { sharedWith(session, it) },
      )
    }
  }

  override suspend fun isWork(session: Session, key: DeviceKey) = db.read { isWaiting(session, key) }

  override suspend fun find(key: DeviceKey) = db.read { backupItem(key) }

  override suspend fun copies(session: Session, sha1s: List<ByteArray>) = db.read { sha1s.map { syncedCopy(session, it) } }

  override suspend fun assets(session: Session, ids: List<RemoteId>) = db.read { ids.map { syncedAsset(session, it) } }

  override suspend fun selected(session: Session, after: BackupCursor?, limit: Int, part: SelectedPart) = db.read { selectedFiles(session, after, limit, part) }

  override suspend fun withBytes(session: Session, sha1s: List<ByteArray>) = db.read { selectedWith(session, sha1s) }

  override suspend fun files(session: Session, keys: List<DeviceKey>) = db.read { selectedFiles(session, keys) }

  override suspend fun acceptTypes(account: AccountKey, extensions: Set<String>?) = db.write { acceptTypes(account, extensions) }

  override fun skipsShared(account: AccountKey) = db.observe(listOf(SKIPS_SHARED)) { skipsShared(account) }.distinctUntilChanged()

  override suspend fun skipShared(account: AccountKey, skip: Boolean) = db.write { skipShared(account, skip) }

  override suspend fun deletedOnServer(session: Session) = db.read { deletedOnServer(session) }
}

internal fun Sql.account(session: Session) =
  long("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", session.account.userId, session.account.local)

/**
 * The choice of album `a`, joined as `c`. A camera folder that came after the albums were chosen (a card put in later, a camera
 * app with a folder of its own) is backed up like the first one, until somebody turns it off; Flutter left it out unnoticed.
 */
internal const val CHOSEN = "coalesce(c.selection, CASE WHEN a.is_camera = 1 THEN 'selected' ELSE 'none' END)"

/**
 * A MediaStore row is in one bucket, so a file is in scope when its album is. An excluded album is simply not selected, and one
 * on a card that is out waits for it. A camera folder nobody chose for is selected ([CHOSEN]).
 */
internal const val SELECTED = """(
    SELECT a.album_key FROM device_album a
    LEFT JOIN device_album_choice c ON c.account = ?2 AND c.volume = a.volume AND c.bucket_id = a.bucket_id
    WHERE $CHOSEN = 'selected' AND a.volume NOT IN (SELECT volume FROM device_missing_volume)
  )"""

/** The server sent a list and this is not on it. No list means everything is accepted. */
private const val UNSUPPORTED = """(
    EXISTS (SELECT 1 FROM server_media_type WHERE account = ?2)
    AND NOT EXISTS (SELECT 1 FROM server_media_type t WHERE t.account = ?2 AND t.extension = d.extension)
  )"""

private const val ON_SERVER = "EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK)"

private const val UNTRASHED_ON_SERVER =
  "EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK AND r.deleted_at IS NULL)"

/**
 * The account chose to leave out what others share with it, and somebody else's asset with these bytes shows in its timeline. Nobody
 * backs that up but its owner: it is no copy of the user's, and once it shows no more the file is work like any other. Only asked of
 * files the server has no own copy of.
 */
private const val SHARED = """(
    (SELECT skip_shared FROM account WHERE id = ?2) = 1 AND EXISTS (
      SELECT 1 FROM remote_asset r LEFT JOIN stack s ON s.id = r.stack_id
      WHERE r.checksum = d.checksum AND r.mark = $MARK AND ${MainTimeline.SHOWS_OF_OTHERS}
    )
  )"""

private const val SKIPS_SHARED = "SELECT skip_shared FROM account"

private const val ITEM = """d.row_key, d.volume, d.store_version, d.media_id, d.name, d.checksum, d.previous_checksum, d.size,
    d.modified_at, d.generation, d.created_at, d.type, d.extension, d.duration_ms, d.is_favorite,
    (SELECT a.bucket_id FROM device_album a WHERE a.album_key = d.album_key)"""

/** Of one file: the server does not have it and takes its type, it can be read, and it is not left to others ([SHARED]). */
private const val WAITING = """(
    NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK)
    AND NOT $UNSUPPORTED AND d.state <> 'unreadable' AND d.available = 1 AND +d.album_key IN $SELECTED AND NOT $SHARED
  )"""

private const val WAITING_SHA1 = "SELECT count(*) FROM device_asset d WHERE d.checksum = ?3 AND $WAITING"

private const val SHARED_SHA1 = """
  SELECT count(*) FROM device_asset d
  WHERE d.checksum = ?3 AND NOT $ON_SERVER AND NOT $UNSUPPORTED AND d.available = 1 AND +d.album_key IN $SELECTED AND $SHARED
"""

private const val WAITING_FILE = "SELECT $WAITING FROM device_asset d WHERE d.volume = ?3 AND d.store_version = ?4 AND d.media_id = ?5"

/** Outside of [WAITING] because it cannot be read; otherwise the same. */
private const val MARK_OF = """
  SELECT CASE WHEN d.state = 'unreadable' THEN 'unreadable' ELSE 'waiting' END FROM device_asset d
  WHERE d.volume = ?3 AND d.store_version = ?4 AND d.media_id = ?5 AND (?6 IS NULL OR d.size = ?6 AND d.modified_at = ?7)
  AND NOT $ON_SERVER AND NOT $UNSUPPORTED AND d.available = 1 AND +d.album_key IN $SELECTED AND NOT $SHARED
"""

private const val FIND = """
  SELECT $ITEM FROM device_asset d WHERE d.volume = ?1 AND d.store_version = ?2 AND d.media_id = ?3 AND d.available = 1
  AND d.volume NOT IN (SELECT volume FROM device_missing_volume)
"""

// 3 a copy that can be looked at, 2 only locked ones, 1 only trashed ones.
private const val RANK = "CASE WHEN r.deleted_at IS NOT NULL THEN 1 WHEN r.visibility = 'locked' THEN 2 ELSE 3 END"

private const val COPY = """
  SELECT $RANK AS copy, r.id FROM remote_asset r WHERE r.checksum = ?2 AND r.owner_id = ?1 AND r.mark = $MARK
  ORDER BY copy DESC, r.library_id IS NOT NULL, r.row_key LIMIT 1
"""

private const val FILES = """
  SELECT $ITEM, d.state, $UNSUPPORTED, (
    SELECT max($RANK) FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK
  ), NOT $ON_SERVER AND $SHARED
  FROM device_asset d
  WHERE +d.album_key IN $SELECTED AND d.available = 1
"""

private const val PAGE = "AND (d.created_at, d.row_key) < (?3, ?4) ORDER BY d.created_at DESC, d.row_key DESC LIMIT ?5"

internal const val SELECTED_FILES = "$FILES $PAGE"

internal const val FILES_WITH = "$FILES AND d.checksum = ?3"

internal const val FILES_OF = "$FILES AND d.volume = ?3 AND d.store_version = ?4 AND d.media_id = ?5"

internal fun selectedFiles(part: SelectedPart): String = when (part) {
  SelectedPart.All -> SELECTED_FILES
  SelectedPart.Waiting -> "$FILES AND NOT $ON_SERVER AND NOT $UNSUPPORTED AND d.state <> 'unreadable' AND NOT $SHARED $PAGE"
  SelectedPart.InServerTrash -> "$FILES AND $ON_SERVER AND NOT $UNTRASHED_ON_SERVER $PAGE"
  SelectedPart.Unreadable -> "$FILES AND NOT $ON_SERVER AND NOT $UNSUPPORTED AND d.state = 'unreadable' $PAGE"
  SelectedPart.Unsupported -> "$FILES AND NOT $ON_SERVER AND $UNSUPPORTED $PAGE"
  SelectedPart.Shared -> "$FILES AND NOT $ON_SERVER AND NOT $UNSUPPORTED AND $SHARED $PAGE"
}

internal const val WORK = """
  SELECT $ITEM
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
  AND NOT $SHARED
  ORDER BY d.created_at DESC, d.row_key DESC
  LIMIT ?5
"""

/** An asset of the user's own, not of a library, in the server's trash as of this sync. */
internal const val OWN_TRASHED = "r.owner_id = ?1 AND r.deleted_at IS NOT NULL AND r.library_id IS NULL AND r.visibility <> 'locked' AND r.mark = $MARK"

/**
 * The bytes the user's server had and keeps no more, from both ends: an asset of theirs in the trash as of this sync, or one a sync
 * deleted. A file with them counts only while no asset of the user's has them untrashed, stale ones too: in the timeline, the archive or
 * the locked folder the server still has them. [deletedOnServer] reads it.
 */
internal const val DELETED_ON_SERVER = """
  WITH deleted (checksum) AS (
    SELECT r.checksum FROM remote_asset r WHERE $OWN_TRASHED
    UNION SELECT g.checksum FROM remote_asset_gone g WHERE g.owner_id = ?1
  )
  SELECT d.row_key, d.volume, d.store_version, d.media_id, d.name, d.created_at, d.checksum, d.type,
    EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND $OWN_TRASHED)
  FROM deleted x JOIN device_asset d ON d.checksum = x.checksum
  WHERE d.available = 1 AND +d.album_key IN $SELECTED
  AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL)
  ORDER BY d.created_at DESC, d.row_key DESC
"""

// server: 2 an untrashed copy, 1 only trashed ones, NULL none.
internal const val COUNTS = """
  WITH files AS MATERIALIZED (
    SELECT d.state AS state, $UNSUPPORTED AS unsupported, (
      SELECT max(CASE WHEN r.deleted_at IS NULL THEN 2 ELSE 1 END) FROM remote_asset r
      WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = $MARK
    ) AS server, $SHARED AS shared
    FROM device_asset d
    WHERE d.album_key IN $SELECTED AND d.available = 1
  )
  SELECT count(*),
    count(*) FILTER (WHERE server = 2),
    count(*) FILTER (WHERE server = 1),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state <> 'unreadable' AND NOT shared),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'pending'),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'unreadable'),
    count(*) FILTER (WHERE server IS NULL AND unsupported),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND shared)
  FROM files
"""
