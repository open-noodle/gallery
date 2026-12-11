package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFile
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.HashCounts
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.api.HashResult
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.Pass
import de.opennoodle.gallery.core.api.PlaybackStyle
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.coroutineContext
import java.time.ZoneId

class DeviceStore(private val db: CoreDatabase, private val zone: () -> ZoneId = ZoneId::systemDefault) : DeviceIndexStore {
  override suspend fun checkpoint(volume: String): Checkpoint? = db.read {
    single("SELECT store_version, generation FROM device_volume WHERE volume = ?1", volume) { Checkpoint(it.text(0), it.long(1)) }
  }

  override suspend fun pass(volume: String): Pass? = db.read {
    single("SELECT store_version, generation, before_id FROM device_pass WHERE volume = ?1", volume) {
      Pass(Checkpoint(it.text(0), it.long(1)), it.long(2))
    }
  }

  // A few files outside a pass are a photo that was just taken or changed, and the user waits to see it.
  override suspend fun put(volume: String, version: String, files: List<DeviceFile>, pass: Pass?) = db.write(urgent = pass == null && files.size <= JUST_TAKEN) {
    val zone = zone()
    val albums = HashMap<String, Long>()
    for ((bucket, inside) in files.groupBy { it.bucketId }) {
      val album = inside.maxBy { it.version.modifiedAt }
      albums[bucket] = putDeviceAlbum(volume, bucket, album.bucketName.orEmpty(), album.isCamera, album.version.modifiedAt)
    }
    for (file in files) putDeviceAsset(file.toRow(volume, version, albums.getValue(file.bucketId)), zone, file.isPresent)
    if (pass != null) execute(
      "INSERT INTO device_pass VALUES (?1, ?2, ?3, ?4) ON CONFLICT (volume) DO UPDATE SET " +
        "store_version = excluded.store_version, generation = excluded.generation, before_id = excluded.before_id",
      volume, pass.start.version, pass.start.generation, pass.before,
    )
  }

  override suspend fun available(volume: String, version: String): LongArray = db.read {
    val ids = Longs()
    use(IDS, arrayOf(volume, version)) { while (step()) ids.add(getLong(0)) }
    ids.toArray()
  }

  override suspend fun finish(volume: String, checkpoint: Checkpoint, visible: LongArray, access: MediaAccess) = db.write {
    val gone = Longs()
    sql.use("SELECT row_key, media_id, store_version = ?2 FROM device_asset WHERE volume = ?1", arrayOf(volume, checkpoint.version)) {
      while (step()) if (getLong(2) == 0L || visible.binarySearch(getLong(1)) < 0) gone.add(getLong(0))
    }
    coroutineContext.ensureActive()
    val statement = if (access == MediaAccess.Full) {
      "DELETE FROM device_asset WHERE row_key = ?1"
    } else {
      "UPDATE device_asset SET available = 0 WHERE row_key = ?1 AND available = 1"
    }
    for (row in gone.toArray()) execute(statement, row)
    execute(
      "DELETE FROM device_album WHERE volume = ?1 AND NOT EXISTS (SELECT 1 FROM device_asset d WHERE d.album_key = device_album.album_key) " +
        "AND NOT EXISTS (SELECT 1 FROM device_album_choice c WHERE c.volume = device_album.volume " +
        "AND c.bucket_id = device_album.bucket_id AND c.selection <> 'none')",
      volume,
    )
    execute(
      "INSERT INTO device_volume VALUES (?1, ?2, ?3) ON CONFLICT (volume) DO UPDATE SET store_version = excluded.store_version, " +
        "generation = excluded.generation",
      volume, checkpoint.version, checkpoint.generation,
    )
    execute("DELETE FROM device_pass WHERE volume = ?1", volume)
  }

  override suspend fun setMounted(mounted: Set<String>): Set<String> = db.write {
    val known = query("SELECT DISTINCT volume FROM device_album UNION SELECT volume FROM device_volume") { it.text(0) }
    val missing = known.toSet() - mounted
    val before = query("SELECT volume FROM device_missing_volume") { it.text(0) }.toSet()
    for (volume in missing - before) execute("INSERT INTO device_missing_volume VALUES (?1)", volume)
    for (volume in before - missing) execute("DELETE FROM device_missing_volume WHERE volume = ?1", volume)
    missing
  }

  override suspend fun refreshDays() = db.write { refreshDays(zone()) }

  override fun albums(account: AccountKey?): Flow<List<DeviceAlbum>> = db.observe(ALBUMS) {
    query(ALBUMS, account?.userId, account?.local) {
      DeviceAlbum(
        DeviceAlbumId(it.text(0), it.text(1)), it.text(2).ifEmpty { null }, it.boolean(3), it.int(4),
        it.longOrNull(8)?.let { id -> DeviceKey(it.text(0), it.text(7), id) }, it.longOrNull(9), albumSelection(it.textOrNull(5)), it.boolean(6),
        it.long(10), it.textOrNull(11) == "video",
      )
    }
  }

  override suspend fun choose(account: AccountKey, choices: Map<DeviceAlbumId, AlbumSelection>) = db.write {
    for ((album, selection) in choices) chooseAlbum(account, album.volume, album.bucketId, selection)
  }

  override suspend fun hashQueue(account: AccountKey, now: Long, limit: Int, except: Set<Long>): List<HashJob> = db.read {
    val jobs = ArrayList<HashJob>()
    // Each is one walk along device_asset_state: the newest first without sorting.
    for (state in listOf("pending", "unreadable", "recheck")) {
      if (jobs.size >= limit) break
      use(QUEUE, arrayOf(account.userId, account.local, state, now)) {
        while (jobs.size < limit && step()) {
          val row = getLong(0)
          if (row in except) continue
          jobs += HashJob(
            row, DeviceKey(getText(1), getText(2), getLong(3)), if (getText(4) == "video") DeviceFileType.Video else DeviceFileType.Image,
            FileVersion(getLong(5), getLong(6), getLong(7)), getLong(8).toInt(),
          )
        }
      }
    }
    jobs
  }

  override suspend fun nextRetry(account: AccountKey): Long? = db.read {
    single(NEXT_RETRY, account.userId, account.local) { it.longOrNull(0) }
  }

  override fun hashCounts(account: AccountKey): Flow<HashCounts> = db.observe(listOf(STATES, FAILURES)) {
    val states = query(STATES, account.userId, account.local) { it.text(0) to it.int(1) }.toMap()
    val failed = query(FAILURES, account.userId, account.local) { HashFailure.valueOf(it.text(0)) to it.int(1) }.toMap()
    HashCounts(
      states["hashed"] ?: 0, (states["pending"] ?: 0) + (states["unreadable"] ?: 0) - failed.values.sum(), states["recheck"] ?: 0, failed,
    )
  }

  override suspend fun storeHashes(results: List<Pair<HashJob, HashResult>>) = db.write {
    for ((job, result) in results) when (result) {
      is HashResult.Hashed -> setChecksum(job.row, job.version.size, job.version.modifiedAt, result.sha1)
      is HashResult.Failed -> {
        val state = single(
          "SELECT state FROM device_asset WHERE row_key = ?1 AND size = ?2 AND modified_at = ?3", job.row, job.version.size, job.version.modifiedAt,
        ) { it.text(0) } ?: continue
        // A recheck that cannot be read keeps the checksum it has.
        if (result.giveUp && state == "pending") execute("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1", job.row)
        execute(
          "INSERT INTO device_hash_failure VALUES (?1, ?2, ?3, ?4) ON CONFLICT (row_key) DO UPDATE SET reason = excluded.reason, " +
            "attempts = excluded.attempts, retry_at = excluded.retry_at",
          job.row, result.reason.name, job.attempts + 1, result.retryAt,
        )
      }
    }
  }

  override suspend fun retryFailed() = db.write {
    execute("UPDATE device_asset SET state = 'pending' WHERE state = 'unreadable'")
    execute("DELETE FROM device_hash_failure")
  }

  override suspend fun storeChecksum(key: DeviceKey, version: FileVersion, sha1: ByteArray): Boolean = db.write {
    rowOf(key)?.let { setChecksum(it, version.size, version.modifiedAt, sha1) } ?: false
  }

  override suspend fun rememberUploaded(key: DeviceKey, sha1: ByteArray) = db.write {
    rowOf(key)?.let { rememberUploaded(it, sha1) }
    Unit
  }

  private fun Transaction.rowOf(key: DeviceKey) =
    single("SELECT row_key FROM device_asset WHERE volume = ?1 AND store_version = ?2 AND media_id = ?3", key.volume, key.storeVersion, key.id) { it.long(0) }

  private fun DeviceFile.toRow(volume: String, version: String, album: Long) = DeviceAssetRow(
    DeviceKey(volume, version, id), album, name, extension, type.name.lowercase(), style.text, this.version.size, this.version.modifiedAt,
    this.version.generation, createdAt, width, height, durationMs, orientation, isFavorite,
  )

  internal companion object {
    /** A burst, and not a folder that was copied. */
    private const val JUST_TAKEN = 32

    private val PlaybackStyle.text: String get() = name.replaceFirstChar(Char::lowercase)

    private const val IDS = "SELECT media_id FROM device_asset WHERE volume = ?1 AND store_version = ?2 AND available = 1 ORDER BY media_id"

    private const val CHOICES =
      "LEFT JOIN device_album_choice c ON c.volume = a.volume AND c.bucket_id = a.bucket_id " +
        "AND c.account = (SELECT id FROM account WHERE user_id = ?1 AND local = ?2)"

    /** What shows and can be read. */
    private const val SHOWN = "(SELECT a.album_key FROM device_album a $CHOICES " +
      "WHERE (c.selection = 'selected' OR (a.is_camera = 1 AND c.selection IS NOT 'excluded')) " +
      "AND a.volume NOT IN (SELECT volume FROM device_missing_volume))"

    private const val ALBUMS = """
      SELECT a.volume, a.bucket_id, a.name, a.is_camera, count(d.row_key), CASE WHEN ?1 IS NULL THEN NULL ELSE $CHOSEN END,
        a.volume NOT IN (SELECT volume FROM device_missing_volume), d.store_version, d.media_id, max(d.created_at),
        coalesce(sum(d.size), 0), d.type
      FROM device_album a $CHOICES
      LEFT JOIN device_asset d ON d.album_key = a.album_key AND d.available = 1
      GROUP BY a.album_key
      ORDER BY a.is_camera DESC, max(d.created_at) DESC, a.album_key
    """

    // A time the clock has not come near is no reason to wait: it was set back.
    private const val QUEUE = """
      SELECT d.row_key, d.volume, d.store_version, d.media_id, d.type, d.size, d.modified_at, d.generation, coalesce(f.attempts, 0)
      FROM device_asset d LEFT JOIN device_hash_failure f ON f.row_key = d.row_key
      WHERE d.state = ?3 AND +d.album_key IN $SHOWN AND d.available = 1
      AND (f.retry_at IS NULL OR f.retry_at <= ?4 OR f.retry_at > ?4 + $LONGEST_WAIT)
      ORDER BY d.created_at DESC
    """

    private const val NEXT_RETRY = "SELECT min(f.retry_at) FROM device_hash_failure f JOIN device_asset d ON d.row_key = f.row_key " +
      "WHERE d.album_key IN $SHOWN AND d.available = 1"

    private const val STATES = "SELECT d.state, count(*) FROM device_asset d WHERE +d.album_key IN $SHOWN AND d.available = 1 GROUP BY d.state"

    private const val FAILURES = "SELECT f.reason, count(*) FROM device_hash_failure f JOIN device_asset d ON d.row_key = f.row_key " +
      "WHERE d.album_key IN $SHOWN AND d.available = 1 AND d.state <> 'recheck' GROUP BY f.reason"
  }
}

/** The longest a failed file is left alone. */
internal const val LONGEST_WAIT = 86_400_000L

private class Longs {
  private var values = LongArray(1024)
  private var size = 0

  fun add(value: Long) {
    if (size == values.size) values = values.copyOf(size * 2)
    values[size++] = value
  }

  fun toArray(): LongArray = values.copyOf(size)
}
