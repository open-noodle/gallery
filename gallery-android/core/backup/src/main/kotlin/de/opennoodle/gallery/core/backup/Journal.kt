package de.opennoodle.gallery.core.backup

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteStatement
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/**
 * What the user chose about backup, for one account. [chargingOnly] and [delaySeconds] are about what runs without a screen:
 * [delaySeconds] is how long to wait for more photos after a new one. [pausedUntil] ends by itself. [syncAlbums]: each chosen
 * device album goes into a server album of its name ([LinkedAlbums]).
 */
data class BackupSettings(
  val enabled: Boolean = false, val rules: NetworkRules = NetworkRules(), val chargingOnly: Boolean = false, val delaySeconds: Int = DELAYS[1],
  val pausedUntil: Long? = null, val syncAlbums: Boolean = false,
) {
  companion object {
    val DELAYS = listOf(5, 30, 120, 600)
  }
}

enum class Relation { Same, Other, Unknown }

/** See the table. [absentAt] is the end of the first complete sync after [syncedAt] that did not bring [id]. */
data class Accepted(
  val sha1: Sha1, val id: RemoteId, val relation: Relation, val trashed: Boolean, val acceptedAt: Long, val syncedAt: Long?, val absentAt: Long?,
) {
  val fact: JournalFact
    get() = when {
      relation != Relation.Other -> JournalFact.Accepted
      trashed -> JournalFact.TrashedDuplicate
      else -> JournalFact.KeptDuplicate
    }
}

sealed interface Destination {
  val id: RemoteId

  data class Album(override val id: RemoteId) : Destination

  data class Space(override val id: RemoteId) : Destination
}

sealed interface Followup {
  /** What the server has of the file now; the file's next edit replaces it. */
  data class Remember(val file: DeviceKey) : Followup

  /** On top of the asset with the bytes of [previous]. */
  data class Stack(val previous: Sha1) : Followup

  data class Add(val to: Destination) : Followup
}

/** What the camera bubble put what was taken from [from] on, until [to], into. Null [to]: what is chosen now. */
data class CameraWindow(val from: Long, val to: Long?, val targets: List<CollectionTarget>)

/** A device album and the server album it goes into. Null [remote]: that one was deleted. */
data class AlbumLink(val album: DeviceAlbumId, val remote: RemoteId?, val name: String)

data class PendingFollowup(
  val row: Long, val sha1: Sha1, val remote: RemoteId, val what: Followup, val tries: Int, val failedAt: Long, val nextAt: Long,
)

/** A file the user asked to upload. [path] is the copy of a shared one. */
data class ManualRequest(
  val id: Long, val source: Source, val path: String?, val name: String, val type: DeviceFileType, val createdAt: Long,
  val destinations: List<Destination>, val failed: Boolean, val error: AttemptError?, val detail: String?,
)

/** A new [ManualRequest]. */
data class ManualFile(
  val device: DeviceKey?, val path: String?, val name: String, val type: DeviceFileType, val createdAt: Long, val destinations: List<Destination>,
)

/**
 * What cannot be derived: attempts, accepted ids and what is still to do for them, manual requests, and the choices about
 * backup. Every call that writes is one transaction, on disk when it returns. Everything belongs to an account.
 */
class Journal private constructor(private val db: JournalDatabase, private val steps: Steps) {
  /** Moves with every change. */
  val version: Long get() = db.version.value

  /** Emits at once and after every change. */
  val changes: Flow<Unit> = db.version.map { }.conflate()

  private suspend fun <T> write(what: String, block: JournalSql.() -> T): T {
    steps.at("journal $what: before")
    return db.write(block).also { steps.at("journal $what: after") }
  }

  // The account

  private fun JournalSql.account(account: AccountKey): Long =
    single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { it.getLong(0) }
      ?: single("INSERT INTO account (user_id, local) VALUES (?1, ?2) RETURNING id", account.userId, account.local) { it.getLong(0) }!!

  private fun JournalSql.known(account: AccountKey): Long =
    single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { it.getLong(0) } ?: -1

  fun settings(account: AccountKey): Flow<BackupSettings> = db.version.map { settingsNow(account) }.distinctUntilChanged()

  suspend fun settingsNow(account: AccountKey): BackupSettings = db.read {
    single(
      "SELECT enabled, mobile_photos, mobile_videos, charging_only, delay_seconds, paused_until, sync_albums FROM account WHERE user_id = ?1 AND local = ?2",
      account.userId, account.local,
    ) {
      BackupSettings(it.boolean(0), NetworkRules(it.boolean(1), it.boolean(2)), it.boolean(3), it.int(4), it.longOrNull(5), it.boolean(6))
    } ?: BackupSettings()
  }

  /** [at]: now, which is when backup was turned on if it was off. */
  suspend fun choose(account: AccountKey, settings: BackupSettings, at: Long? = null) = write("choose") {
    execute(
      "UPDATE account SET on_at = CASE WHEN ?2 AND NOT enabled THEN ?9 ELSE on_at END, enabled = ?2, mobile_photos = ?3, mobile_videos = ?4, " +
        "charging_only = ?5, delay_seconds = ?6, paused_until = ?7, sync_albums = ?8 WHERE id = ?1",
      account(account), settings.enabled, settings.rules.photosOnMobileData, settings.rules.videosOnMobileData, settings.chargingOnly,
      settings.delaySeconds, settings.pausedUntil, settings.syncAlbums, at,
    )
  }

  /** When backup was last turned on, if that is known. */
  suspend fun onAt(account: AccountKey): Long? = db.read { single("SELECT on_at FROM account WHERE id = ?1", known(account)) { it.longOrNull(0) } }

  /** When every photo was asked about. */
  suspend fun verifiedAt(account: AccountKey): Long? = db.read { single("SELECT verified_at FROM account WHERE id = ?1", known(account)) { it.longOrNull(0) } }

  suspend fun verified(account: AccountKey, now: Long) = write("verified") { execute("UPDATE account SET verified_at = ?2 WHERE id = ?1", account(account), now) }

  /** Null ends it. */
  suspend fun pause(account: AccountKey, until: Long?) =
    write("pause") { execute("UPDATE account SET paused_until = ?2 WHERE id = ?1", account(account), until) }

  /** What every upload of this installation names as its device. */
  suspend fun deviceId(): String = write("device id") {
    execute("INSERT INTO install VALUES (1, ?1) ON CONFLICT DO NOTHING", UUID.randomUUID().toString())
    single("SELECT device_id FROM install") { it.getText(0) }!!
  }

  // What ran without a screen

  /** Returns the number of the run. */
  suspend fun runBegan(account: AccountKey, kind: RunKind, conditions: String, now: Long): Long = write("run began") {
    execute("DELETE FROM run WHERE id <= (SELECT max(id) FROM run) - $KEEP_RUNS")
    single("INSERT INTO run (account, kind, began_at, conditions) VALUES (?1, ?2, ?3, ?4) RETURNING id", account(account), kind, now, conditions) { it.getLong(0) }!!
  }

  suspend fun runEnded(run: Long, end: RunEnd, uploaded: Int, failed: Int, now: Long) = write("run ended") {
    execute(
      "UPDATE run SET ended_at = ?2, ended = ?3, detail = ?4, uploaded = ?5, failed = ?6 WHERE id = ?1 AND ended_at IS NULL",
      run, now, end.why, end.detail, uploaded, failed,
    )
  }

  /** Those of a process that is no more. [at] and [detail] are what the system says about its end, where it does. */
  suspend fun runsDied(before: Long, at: Long?, detail: String?) = write("runs died") {
    execute(
      "UPDATE run SET ended_at = max(began_at, coalesce(?2, began_at)), ended = ?3, detail = ?4 WHERE ended_at IS NULL AND began_at < ?1",
      before, at, RunEnded.Died, detail,
    )
  }

  /** The newest first. */
  suspend fun runs(account: AccountKey, limit: Int): List<BackgroundRun> = db.read {
    query("SELECT id, kind, began_at, conditions, ended_at, ended, detail, uploaded, failed FROM run WHERE account = ?1 ORDER BY id DESC LIMIT ?2", known(account), limit) {
      BackgroundRun(
        it.getLong(0), enumNamed(it.getText(1)), it.getLong(2), it.getText(3), it.longOrNull(4),
        it.textOrNull(5)?.let { why -> RunEnd(enumNamed(why), it.textOrNull(6)) }, it.int(7), it.int(8),
      )
    }
  }

  suspend fun good(account: AccountKey, at: Long) = write("good") { execute("UPDATE account SET good_at = ?2 WHERE id = ?1", account(account), at) }

  suspend fun goodAt(account: AccountKey): Long? = db.read { single("SELECT good_at FROM account WHERE id = ?1", known(account)) { it.longOrNull(0) } }

  suspend fun watch(): Watch = db.read { watchRow() }

  private fun JournalSql.watchRow(): Watch = single("SELECT armed_at, looked_at, interrupted_at, interrupted_by FROM watch") {
    Watch(it.longOrNull(0), it.getLong(1), it.longOrNull(2)?.let { at -> Interruption(at, enumNamed(it.getText(3))) })
  } ?: Watch()

  suspend fun watch(change: (Watch) -> Watch) = write("watch") {
    val next = change(watchRow())
    execute(
      "INSERT INTO watch VALUES (1, ?1, ?2, ?3, ?4) ON CONFLICT (one) DO UPDATE SET armed_at = ?1, looked_at = ?2, interrupted_at = ?3, interrupted_by = ?4",
      next.armedAt, next.lookedAt, next.interruption?.at, next.interruption?.by,
    )
  }

  // Attempts

  /**
   * What another process was sending when it ended. Nobody knows whether the server has it. A photo with which the process ended
   * time and again has to let others go first, in case it is why.
   */
  suspend fun recover(account: AccountKey, now: Long) = write("recover") {
    val id = known(account)
    for (attempt in query("$ATTEMPT WHERE account = ?1 AND phase = 'sending'", id) { attempt(it) }) {
      val (volume, store, media) = attempt.source.columns()
      val tries = attempt.tries + 1
      execute(
        "UPDATE attempt SET phase = 'checking', tries = ?5, failed_at = ?6, next_at = ?7 " +
          "WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4",
        id, volume, store, media, tries, now, if (tries < DEATHS) now else now + Backoff.wait(tries - DEATHS + 1),
      )
    }
  }

  suspend fun attempts(account: AccountKey): List<Attempt> =
    db.read { query("$ATTEMPT WHERE account = ?1", known(account)) { attempt(it) } }

  suspend fun attempts(account: AccountKey, sources: List<Source>): List<Attempt?> = db.read {
    val id = known(account)
    sources.map { source ->
      val (volume, version, media) = source.columns()
      single("$ATTEMPT WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", id, volume, version, media) { attempt(it) }
    }
  }

  /** Before the first byte goes out. The tries of another version count no more, its changes do. */
  suspend fun sending(account: AccountKey, source: Source, version: FileVersion, sha1: Sha1, requestId: String) = write("sending") {
    val (volume, store, media) = source.columns()
    execute(
      "INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 'sending', 0, 0, 0, 0, NULL, NULL, 0, 0, 0) " +
        "ON CONFLICT (account, volume, store_version, media_id) DO UPDATE SET size = ?5, modified_at = ?6, sha1 = ?7, request_id = ?8, " +
        "phase = 'sending', ignored = 0, kept_off = 0, tries = CASE WHEN $SAME_VERSION THEN tries ELSE 0 END, " +
        "cuts = CASE WHEN $SAME_VERSION THEN cuts ELSE 0 END",
      account(account), volume, store, media, version.size, version.modifiedAt, sha1, requestId,
    )
  }

  /** It did not work. [phase] says whether the server may have it all the same; [wait] gets the number of tries and of changes. */
  suspend fun failed(
    account: AccountKey, source: Source, version: FileVersion, sha1: Sha1?, phase: AttemptPhase, error: AttemptError, detail: String?, now: Long,
    wait: (tries: Int, changes: Int) -> Long,
  ): Attempt = write("failed") {
    val (volume, store, media) = source.columns()
    val id = account(account)
    val before = single("$ATTEMPT WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", id, volume, store, media) { attempt(it) }
    val tries = (before?.takeIf { it.isOf(version) }?.tries ?: 0) + 1
    val changes = (before?.changes ?: 0) + if (error == AttemptError.Changed) 1 else 0
    val attempt = Attempt(source, version, sha1, before?.requestId.orEmpty(), phase, tries, changes, now, now + wait(tries, changes), error, detail)
    execute(
      "INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, 0, 0, 0) " +
        "ON CONFLICT (account, volume, store_version, media_id) DO UPDATE SET size = ?5, modified_at = ?6, sha1 = ?7, phase = ?9, tries = ?10, " +
        "changes = ?11, failed_at = ?12, next_at = ?13, error = ?14, detail = ?15",
      id, volume, store, media, version.size, version.modifiedAt, sha1, attempt.requestId, phase, tries, changes, now, attempt.nextAt, error,
      detail,
    )
    attempt
  }

  /**
   * Given up for a reason that is nobody's fault: not counted, and asked about before it is sent again. [cut]: a job was stopped
   * long into sending it, which is counted in [Attempt.cuts].
   */
  suspend fun withdrawn(account: AccountKey, source: Source, cut: Boolean = false) = write("withdrawn") {
    val (volume, store, media) = source.columns()
    execute(
      "UPDATE attempt SET phase = 'checking', cuts = cuts + ?5 " +
        "WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4 AND phase = 'sending'",
      known(account), volume, store, media, if (cut) 1 else 0,
    )
  }

  /**
   * Tries of long ago, of files that are gone or have another id since, and camera bubble windows that ended long ago. One that still waits begins anew. Not those of which nobody
   * knows whether the server has the bytes: what is to be done after the upload hangs on them, and a withdrawn one has no time at all.
   */
  suspend fun prune(account: AccountKey, before: Long) = write("prune") {
    val id = known(account)
    execute("DELETE FROM attempt WHERE account = ?1 AND phase NOT IN ('sending', 'checking') AND ignored = 0 AND failed_at < ?2 AND next_at < ?2", id, before)
    // What was taken in them has long been uploaded, or is not going to be.
    execute("DELETE FROM camera_window WHERE account = ?1 AND to_at < ?2", id, before)
  }

  /** Files no job sends any more ([CUTS]): only a run that may take long does. */
  suspend fun tooLargeForJobs(account: AccountKey): Int =
    db.read { single("SELECT count(*) FROM attempt WHERE account = ?1 AND cuts >= ?2 AND ignored = 0", known(account), CUTS) { it.getLong(0).toInt() } } ?: 0

  /** Those counted in [tooLargeForJobs] are of files no longer to be sent as they were: jobs may send what comes of them. */
  suspend fun uncut(account: AccountKey) {
    if (tooLargeForJobs(account) > 0) write("uncut") { execute("UPDATE attempt SET cuts = 0 WHERE account = ?1 AND cuts >= ?2", known(account), CUTS) }
  }

  suspend fun forget(account: AccountKey, source: Source) = write("forget") { deleteAttempt(known(account), source) }

  /** The user wants them tried again now. */
  suspend fun retryFailed(account: AccountKey) = write("retry") {
    execute("UPDATE attempt SET next_at = 0, failed_at = 0, tries = 0, changes = 0 WHERE account = ?1 AND ignored = 0", known(account))
  }

  /** The same for some of them, also for those that were left out. */
  suspend fun retry(account: AccountKey, sources: List<Source>) = write("retry some") {
    val id = known(account)
    for (source in sources) {
      val (volume, store, media) = source.columns()
      execute(
        "UPDATE attempt SET next_at = 0, failed_at = 0, tries = 0, changes = 0, ignored = 0, kept_off = 0 " +
          "WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4",
        id, volume, store, media,
      )
    }
  }

  /**
   * The user leaves these versions out. Another version is a photo like any other, and so is one that is asked for. One that was
   * never tried has no failure. [keptOff]: kept on this phone after the server deleted it, whatever was tried.
   */
  suspend fun ignore(account: AccountKey, files: List<Pair<Source, FileVersion>>, now: Long, keptOff: Boolean = false) = write("ignore") {
    val id = account(account)
    for ((source, version) in files) {
      val (volume, store, media) = source.columns()
      execute(
        "INSERT INTO attempt VALUES (?1, ?2, ?3, ?4, ?5, ?6, NULL, '', 'failed', 0, 0, ?7, ?7, NULL, NULL, 1, ?8, 0) " +
          "ON CONFLICT (account, volume, store_version, media_id) DO UPDATE SET ignored = 1, kept_off = ?8, " +
          // Nobody else tries another version of it for this, nor says why that one failed.
          "tries = CASE WHEN $SAME_VERSION THEN tries ELSE 0 END, error = CASE WHEN $SAME_VERSION AND NOT ?8 THEN error END, " +
          "detail = CASE WHEN $SAME_VERSION AND NOT ?8 THEN detail END, size = ?5, modified_at = ?6",
        id, volume, store, media, version.size, version.modifiedAt, now, keptOff,
      )
    }
  }

  private fun JournalSql.deleteAttempt(account: Long, source: Source) {
    val (volume, store, media) = source.columns()
    execute("DELETE FROM attempt WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", account, volume, store, media)
  }

  // Accepted

  suspend fun accepted(account: AccountKey): List<Accepted> = db.read { query("$ACCEPTED WHERE account = ?1", known(account)) { accepted(it) } }

  suspend fun accepted(account: AccountKey, sha1s: List<Sha1>): List<Accepted?> = db.read {
    val id = known(account)
    sha1s.map { single("$ACCEPTED WHERE account = ?1 AND sha1 = ?2", id, it) { row -> accepted(row) } }
  }

  /**
   * The server has these bytes, as [accepted] says: the attempts of [sources] are over, what is to do for it is written down, and
   * the manual requests for [sources] are answered. Returns those.
   */
  suspend fun accept(account: AccountKey, accepted: Accepted, sources: List<Source>, followups: List<Followup>): List<ManualRequest> = write("accept") {
    val id = account(account)
    execute(
      "INSERT INTO accepted VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, NULL) ON CONFLICT (account, sha1) DO UPDATE SET remote_id = ?3, relation = ?4, " +
        "trashed = ?5, accepted_at = ?6, synced_at = ?7, absent_at = NULL",
      id, accepted.sha1, accepted.id, accepted.relation, accepted.trashed, accepted.acceptedAt, accepted.syncedAt,
    )
    followups.forEach { addFollowup(id, accepted.sha1, accepted.id, it) }
    sources.flatMap { source ->
      deleteAttempt(id, source)
      answerManual(id, source, accepted)
    }
  }

  /** The same bytes under an account: what was wanted of the upload is wanted of what the server has. */
  private fun JournalSql.answerManual(account: Long, source: Source, accepted: Accepted): List<ManualRequest> {
    val (volume, store, media) = source.columns()
    val requests = query("$MANUAL WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", account, volume, store, media) { manual(it) }
    if (!accepted.trashed) for (to in requests.flatMap { it.destinations }) addFollowup(account, accepted.sha1, accepted.id, Followup.Add(to))
    for (request in requests) execute("DELETE FROM manual WHERE id = ?1", request.id)
    return requests
  }

  private fun JournalSql.addFollowup(account: Long, sha1: Sha1, remote: RemoteId, what: Followup) {
    val file = (what as? Followup.Remember)?.file
    val (kind, target) = when (what) {
      is Followup.Remember -> "remember" to ByteArray(0)
      is Followup.Stack -> "stack" to what.previous.bytes
      is Followup.Add -> (if (what.to is Destination.Album) "album" else "space") to what.to.id.toBytes()
    }
    execute(
      "INSERT INTO followup (account, sha1, remote_id, kind, volume, store_version, media_id, target) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8) " +
        "ON CONFLICT DO NOTHING",
      account, sha1, remote, kind, file?.volume.orEmpty(), file?.storeVersion.orEmpty(), file?.id ?: 0, target,
    )
  }

  suspend fun resolve(account: AccountKey, sha1: Sha1, relation: Relation, trashed: Boolean) = write("resolve") {
    execute("UPDATE accepted SET relation = ?3, trashed = ?4 WHERE account = ?1 AND sha1 = ?2", known(account), sha1, relation, trashed)
  }

  /** Not in a complete sync that ended at [at]; null: it is there again. */
  suspend fun absent(account: AccountKey, sha1s: List<Sha1>, at: Long?) = write("absent") {
    val id = known(account)
    for (sha1 in sha1s) execute("UPDATE accepted SET absent_at = ?3 WHERE account = ?1 AND sha1 = ?2", id, sha1, at)
  }

  /** A sync says it, or the server does not have it any more. */
  suspend fun settled(account: AccountKey, sha1s: List<Sha1>) = write("settled") {
    val id = known(account)
    for (sha1 in sha1s) execute("DELETE FROM accepted WHERE account = ?1 AND sha1 = ?2", id, sha1)
  }

  // Follow-ups

  suspend fun followups(account: AccountKey): List<PendingFollowup> = db.read {
    query(
      "SELECT id, sha1, remote_id, kind, volume, store_version, media_id, target, tries, failed_at, next_at FROM followup WHERE account = ?1 ORDER BY id",
      known(account),
    ) {
      val what = when (val kind = it.getText(3)) {
        "remember" -> Followup.Remember(DeviceKey(it.getText(4), it.getText(5), it.getLong(6)))
        "stack" -> Followup.Stack(it.sha1(7))
        "album" -> Followup.Add(Destination.Album(it.id(7)))
        "space" -> Followup.Add(Destination.Space(it.id(7)))
        else -> error("a follow-up $kind")
      }
      PendingFollowup(it.getLong(0), it.sha1(1), it.id(2), what, it.int(8), it.getLong(9), it.getLong(10))
    }
  }

  /** [added]: its asset is in the album it was to go into, and is not put there again once somebody took it out. */
  suspend fun followupDone(row: Long, added: Boolean = false) = write("follow-up done") {
    if (added) execute("INSERT INTO album_added SELECT account, target, remote_id FROM followup WHERE id = ?1 AND kind = 'album' ON CONFLICT DO NOTHING", row)
    execute("DELETE FROM followup WHERE id = ?1", row)
  }

  // Device albums into server albums

  suspend fun links(account: AccountKey): List<AlbumLink> = db.read {
    query("SELECT volume, bucket_id, remote_id, name FROM album_link WHERE account = ?1", known(account)) {
      AlbumLink(DeviceAlbumId(it.getText(0), it.getText(1)), if (it.isNull(2)) null else it.id(2), it.getText(3))
    }
  }

  suspend fun link(account: AccountKey, link: AlbumLink) = write("link") {
    execute(
      "INSERT INTO album_link VALUES (?1, ?2, ?3, ?4, ?5) ON CONFLICT (account, volume, bucket_id) DO UPDATE SET remote_id = ?4, name = ?5",
      account(account), link.album.volume, link.album.bucketId, link.remote, link.name,
    )
  }

  /** Their server albums are gone, and so is what is known of what was put there. */
  suspend fun unlink(account: AccountKey, remotes: Collection<RemoteId>) = write("unlink") {
    val id = known(account)
    for (remote in remotes) {
      execute("UPDATE album_link SET remote_id = NULL WHERE account = ?1 AND remote_id = ?2", id, remote)
      execute("DELETE FROM album_added WHERE account = ?1 AND album = ?2", id, remote)
    }
  }

  /** The user chose again: what was unlinked is linked anew. */
  suspend fun relink(account: AccountKey) = write("relink") { execute("DELETE FROM album_link WHERE account = ?1 AND remote_id IS NULL", known(account)) }

  suspend fun addedTo(account: AccountKey, album: RemoteId): Set<RemoteId> = db.read {
    query("SELECT asset FROM album_added WHERE account = ?1 AND album = ?2", known(account), album) { it.id(0) }.toHashSet()
  }

  suspend fun added(account: AccountKey, album: RemoteId, assets: Collection<RemoteId>) = write("added") {
    val id = account(account)
    for (asset in assets) execute("INSERT INTO album_added VALUES (?1, ?2, ?3) ON CONFLICT DO NOTHING", id, album, asset)
  }

  suspend fun followupFailed(row: Long, now: Long, nextAt: Long) =
    write("follow-up failed") { execute("UPDATE followup SET tries = tries + 1, failed_at = ?2, next_at = ?3 WHERE id = ?1", row, now, nextAt) }

  // The camera bubble

  /** What new photos go into now, besides the backup. Emits at once and after every change. */
  fun cameraTargets(account: AccountKey): Flow<List<CollectionTarget>> = db.version.map { cameraTargetsNow(account) }.distinctUntilChanged()

  suspend fun cameraTargetsNow(account: AccountKey): List<CollectionTarget> = db.read { openWindow(known(account))?.targets.orEmpty() }

  /**
   * From [at] on, what is taken goes into [targets]; none: only into the backup. What was taken before keeps going where it was to
   * go, also when it is uploaded later.
   */
  suspend fun aimCamera(account: AccountKey, targets: List<CollectionTarget>, at: Long) = write("aim camera") {
    val id = account(account)
    val wanted = targets.distinct()
    val open = openWindow(id)
    if (open?.targets == wanted || (open == null && wanted.isEmpty())) return@write
    // A clock set back would end a window before it began.
    execute("UPDATE camera_window SET to_at = max(from_at, ?2) WHERE account = ?1 AND to_at IS NULL", id, at)
    if (wanted.isNotEmpty()) {
      execute("INSERT INTO camera_window (account, from_at, targets) VALUES (?1, ?2, ?3)", id, at, wanted.joinToString("\n") { it.text() })
    }
  }

  /**
   * From [at] on, nothing is chosen for any account but [keep]: the bubble is not there to show it. What was taken before keeps
   * going where it was to go.
   */
  suspend fun endCamera(keep: AccountKey?, at: Long) {
    val open = "to_at IS NULL AND account != ?1"
    // Asked again and again, and hardly ever is there one: no write then, which everybody who follows the journal would hear of.
    if (db.read { single("SELECT 1 FROM camera_window WHERE $open LIMIT 1", keep?.let { known(it) } ?: -1L) { true } } == null) return
    write("end camera") { execute("UPDATE camera_window SET to_at = max(from_at, ?2) WHERE $open", keep?.let { known(it) } ?: -1L, at) }
  }

  /** The windows, the newest first. */
  suspend fun cameraWindows(account: AccountKey): List<CameraWindow> = db.read {
    query("$WINDOW WHERE account = ?1 ORDER BY from_at DESC, id DESC", known(account)) { window(it) }
  }

  /** Where a photo taken at [takenAt] goes, besides the backup. A space album is an album as far as adding goes. */
  suspend fun cameraDestinations(account: AccountKey, takenAt: Long): List<Destination> = db.read {
    query("$WINDOW WHERE account = ?1 AND from_at <= ?2 AND (to_at IS NULL OR ?2 < to_at) ORDER BY from_at DESC, id DESC", known(account), takenAt) { window(it) }
  }.flatMap { it.targets }.map { it.destination }.distinct()

  private fun JournalSql.openWindow(account: Long): CameraWindow? =
    single("$WINDOW WHERE account = ?1 AND to_at IS NULL ORDER BY id DESC LIMIT 1", account) { window(it) }

  // What the user asked for

  /** In the order they were asked for. A file that is asked for again is one request, with the destinations of both. */
  suspend fun request(account: AccountKey, files: List<ManualFile>): List<ManualRequest> = write("request") {
    val id = account(account)
    files.map { file ->
      val key = file.device
      val before = key?.let {
        single("$MANUAL WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", id, it.volume, it.storeVersion, it.id) { row -> manual(row) }
      }
      val destinations = (before?.destinations.orEmpty() + file.destinations).distinct().joinToString("\n") { it.text() }
      val row = if (before != null) {
        execute("UPDATE manual SET destinations = ?2, state = 'waiting', error = NULL, detail = NULL WHERE id = ?1", before.id, destinations)
        before.id
      } else {
        single(
          "INSERT INTO manual (account, volume, store_version, media_id, path, name, video, created_at, destinations, state) " +
            "VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, 'waiting') RETURNING id",
          id, key?.volume.orEmpty(), key?.storeVersion.orEmpty(), key?.id ?: 0, file.path, file.name, file.type == DeviceFileType.Video, file.createdAt,
          destinations,
        ) { it.getLong(0) }!!
      }
      if (key == null) execute("UPDATE manual SET media_id = id WHERE id = ?1", row)
      // A photo that waits for another try is tried now.
      key?.let { execute("UPDATE attempt SET next_at = 0, failed_at = 0, ignored = 0, kept_off = 0 WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4", id, it.volume, it.storeVersion, it.id) }
      single("$MANUAL WHERE id = ?1", row) { manual(it) }!!
    }
  }

  suspend fun manual(account: AccountKey): List<ManualRequest> = db.read { query("$MANUAL WHERE account = ?1 ORDER BY id", known(account)) { manual(it) } }

  suspend fun manualFailed(account: AccountKey, source: Source, error: AttemptError, detail: String?): List<ManualRequest> = write("manual failed") {
    val id = known(account)
    val (volume, store, media) = source.columns()
    val where = "WHERE account = ?1 AND volume = ?2 AND store_version = ?3 AND media_id = ?4 AND state = 'waiting'"
    query("$MANUAL $where", id, volume, store, media) { manual(it) }.map { it.copy(failed = true, error = error, detail = detail) }
      .also { execute("UPDATE manual SET state = 'failed', error = ?5, detail = ?6 $where", id, volume, store, media, error, detail) }
  }

  /** Returns those that were there. */
  suspend fun cancelManual(account: AccountKey, ids: Collection<Long>): List<ManualRequest> = write("cancel") {
    val id = known(account)
    ids.mapNotNull { row ->
      single("$MANUAL WHERE id = ?1 AND account = ?2", row, id) { manual(it) }?.also { request ->
        execute("DELETE FROM manual WHERE id = ?1", row)
        if (request.source is Source.Shared) deleteAttempt(id, request.source)
      }
    }
  }

  suspend fun close() = db.close()

  /** For tests: nothing is written to the file during [block]. */
  internal suspend fun still(block: () -> Unit) = db.read { block() }

  /** As on a disk that is full from now on, for tests. */
  internal suspend fun fill() = db.limit(full = true)

  internal suspend fun unfill() = db.limit(full = false)

  // Rows

  private fun attempt(row: SQLiteStatement) = Attempt(
    source(row, 0), FileVersion(row.getLong(3), row.getLong(4), 0), if (row.isNull(5)) null else row.sha1(5), row.getText(6), enumNamed(row.getText(7)), row.int(8), row.int(9),
    row.getLong(10), row.getLong(11), row.textOrNull(12)?.let { enumNamed<AttemptError>(it) }, row.textOrNull(13), row.boolean(14),
    row.boolean(15), row.int(16),
  )

  private fun accepted(row: SQLiteStatement) = Accepted(
    row.sha1(0), row.id(1), enumNamed(row.getText(2)), row.boolean(3), row.getLong(4), row.longOrNull(5), row.longOrNull(6),
  )

  private fun manual(row: SQLiteStatement) = ManualRequest(
    row.getLong(0), source(row, 1), row.textOrNull(4), row.getText(5), if (row.boolean(6)) DeviceFileType.Video else DeviceFileType.Image,
    row.getLong(7), row.getText(8).lines().mapNotNull(::destination), row.getText(9) == "failed",
    row.textOrNull(10)?.let { enumNamed<AttemptError>(it) }, row.textOrNull(11),
  )

  private fun window(row: SQLiteStatement) = CameraWindow(row.getLong(0), row.longOrNull(1), row.getText(2).lines().mapNotNull(::target))

  companion object {
    suspend fun open(driver: SQLiteDriver, path: String, steps: Steps = Steps { }, context: CoroutineContext = Dispatchers.IO) =
      Journal(JournalDatabase.open(driver, path, context), steps)

    /** How often a process may end during one upload before that upload has to wait. */
    private const val DEATHS = 3

    private const val KEEP_RUNS = 500

    private const val ATTEMPT = "SELECT volume, store_version, media_id, size, modified_at, sha1, request_id, phase, tries, changes, failed_at, " +
      "next_at, error, detail, ignored, kept_off, cuts FROM attempt"
    private const val ACCEPTED = "SELECT sha1, remote_id, relation, trashed, accepted_at, synced_at, absent_at FROM accepted"
    private const val WINDOW = "SELECT from_at, to_at, targets FROM camera_window"
    private const val MANUAL = "SELECT id, volume, store_version, media_id, path, name, video, created_at, destinations, state, error, detail FROM manual"

    /** In an upsert: the stored version is the one of the new row. */
    private const val SAME_VERSION = "attempt.size = ?5 AND attempt.modified_at = ?6"

    private fun Source.columns(): Triple<String, String, Long> = when (this) {
      is Source.Device -> Triple(key.volume, key.storeVersion, key.id)
      is Source.Shared -> Triple("", "", request)
    }

    private fun source(row: SQLiteStatement, at: Int): Source =
      if (row.getText(at).isEmpty()) Source.Shared(row.getLong(at + 2)) else Source.Device(DeviceKey(row.getText(at), row.getText(at + 1), row.getLong(at + 2)))

    private fun Destination.text() = if (this is Destination.Album) "album $id" else "space $id"

    private fun CollectionTarget.text() = when (this) {
      is CollectionTarget.Album -> "album $album"
      is CollectionTarget.Space -> "space $space"
      is CollectionTarget.SpaceAlbum -> "space-album $space $album"
    }

    private fun target(text: String): CollectionTarget? {
      val words = text.split(' ')
      val ids = words.drop(1).map { RemoteId.parse(it) ?: return null }
      return when {
        words[0] == "album" && ids.size == 1 -> CollectionTarget.Album(ids[0])
        words[0] == "space" && ids.size == 1 -> CollectionTarget.Space(ids[0])
        words[0] == "space-album" && ids.size == 2 -> CollectionTarget.SpaceAlbum(ids[0], ids[1])
        else -> null
      }
    }

    private fun destination(text: String): Destination? {
      val id = RemoteId.parse(text.substringAfter(' ')) ?: return null
      return if (text.startsWith("album ")) Destination.Album(id) else Destination.Space(id)
    }
  }
}

/** What the end of a session clears of the journal: that backup is on. The rest belongs to the account and waits for it. */
fun endBackup(journal: Journal) = SessionEndHook { account, reason ->
  if (AccountData.BackupSwitch in reason.clears) journal.choose(account, journal.settingsNow(account).copy(enabled = false))
}
