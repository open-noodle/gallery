package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.SyncedCounts
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.db.COMPLETED_AT
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.HELD
import de.opennoodle.gallery.core.db.PREFERENCES
import de.opennoodle.gallery.core.db.SYNCED_COUNTS
import de.opennoodle.gallery.core.db.Transaction
import de.opennoodle.gallery.core.db.completedAt
import de.opennoodle.gallery.core.db.heldTypes
import de.opennoodle.gallery.core.db.isUnknownAsset
import de.opennoodle.gallery.core.db.preferences
import de.opennoodle.gallery.core.db.refreshDays
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.storedCounts
import de.opennoodle.gallery.core.db.wipeRemote
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerUnavailable
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Clears what belongs to an account when its session ends (4.4, rule 9). Device rows, hashes and choices stay. */
fun clearSyncedData(db: CoreDatabase, cache: ServerCache) = SessionEndHook { account, reason ->
  if (AccountData.RemoteTables in reason.clears) db.write { wipeRemote() }
  if (AccountData.Caches in reason.clears) cache.clear(account)
}

/** Where a sync may come from, and when. */
class SyncTimings(
  /** After an event: until none has come for this long, at most for [eventsLongest]. */
  val eventsQuiet: Duration = 1.seconds,
  val eventsLongest: Duration = 5.seconds,
  val uploadsQuiet: Duration = 5.seconds,
  val uploadsLongest: Duration = 10.seconds,
  val firstRetry: Duration = 30.seconds,
  val longestRetry: Duration = 10.minutes,
  val firstReconnect: Duration = 1.seconds,
  val longestReconnect: Duration = 30.seconds,
)

/**
 * When to sync, and what else keeps the database like the server while the app is in front: one sync at a time, started by
 * coming to the front, by the server coming back, by its events, or asked for.
 */
class SyncCoordinator(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val db: CoreDatabase,
  private val cache: ServerCache,
  foreground: StateFlow<Boolean>,
  private val zone: StateFlow<ZoneId>,
  private val log: (LogLevel, String, Throwable?) -> Unit,
  private val timings: SyncTimings = SyncTimings(),
  private val now: () -> Long = System::currentTimeMillis,
  /** The newest release the server has heard of, as it sent it. */
  private val onRelease: suspend (JsonElement) -> Unit = {},
  /** The server's config or features may have changed. */
  private val onServerChanged: suspend () -> Unit = {},
) : SyncStatusPort {
  private val current = MutableStateFlow(SyncStatus())
  private var statusOf: Session? = null
  override val status: StateFlow<SyncStatus> = current.asStateFlow()

  private val editedAssets = MutableSharedFlow<RemoteId>(extraBufferCapacity = 64)
  override val edited: Flow<RemoteId> = editedAssets.asSharedFlow()

  private val engine = SyncEngine(db, now, { zone.value }, { level, text -> log(level, text, null) }, onProgress = { _, lines ->
    current.update { it.copy(received = it.received + lines) }
  })
  private val socket = EventSocket(connection)

  private val session: Flow<Session?> = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged()
  private val active get() = (sessions.state.value as? SessionState.Active)?.session

  @OptIn(ExperimentalCoroutinesApi::class)
  override val preferences: Flow<UserPreferences?> = session.flatMapLatest { session ->
    if (session == null) flowOf(null) else db.observe(PREFERENCES) { preferences(session.account.userId) }.map { it?.let(::readPreferences) }
  }.distinctUntilChanged()

  @OptIn(ExperimentalCoroutinesApi::class)
  override val counts: Flow<SyncedCounts?> = session.flatMapLatest { session ->
    if (session == null) flowOf(null) else db.observe(SYNCED_COUNTS) { storedCounts() }.map { (photos, albums, memories) -> SyncedCounts(photos, albums, memories) }
  }.distinctUntilChanged()

  private class Task(val session: Session, val job: Deferred<Boolean>)

  private val lock = Any()
  private var task: Task? = null
  private var again = false
  private val events = Batcher<Unit>(timings.eventsQuiet, timings.eventsLongest) { syncOnceMore() }

  init {
    scope.launch { events.run() }
    scope.launch { zone.collect { zone -> db.write { refreshDays(zone) } } }
    scope.launch {
      session.collectLatest { session ->
        statusBelongsTo(active)
        if (session != null) {
          db.observe(listOf(COMPLETED_AT, HELD)) { completedAt(session) to heldTypes() }.collect { (at, held) ->
            current.update { it.copy(completedAt = at, held = held.keys, holdsBackup = held.values.any { decides -> decides }) }
          }
        }
      }
    }
    val reachable = connection.link.map { it != null && it.state == ServerState.Reachable && it.isAvailable }.distinctUntilChanged()
    scope.launch {
      var inFront = false
      combine(session, foreground, reachable, ::Triple).distinctUntilChanged().collectLatest { (session, up, reachable) ->
        // What was under way when the app was frozen may hang on a connection that no longer exists.
        if (up && !inFront) stopRunning()
        inFront = up
        if (session != null && up && reachable) keepTrying()
      }
    }
    scope.launch {
      combine(session, foreground, reachable, ::Triple).distinctUntilChanged().collectLatest { (session, up, reachable) ->
        if (session != null && up && reachable) listen(session)
      }
    }
  }

  override suspend fun sync(): Boolean = try {
    start()?.await() ?: false
  } catch (_: CancellationException) {
    // It was stopped, and whoever waits for it was not.
    currentCoroutineContext().ensureActive()
    false
  }

  override fun request() {
    // One that does not fit any more is one of many that do.
    events.add(Unit)
  }

  override suspend fun resync(): Boolean {
    val session = active ?: return false
    stopRunning()
    val outcome = sessions.run(session, { engine.forget(session) }) { }
    return outcome == Outcome.Committed && sync()
  }

  /** The running sync, or a new one. Null while nobody is signed in. */
  private fun start(): Deferred<Boolean>? {
    val session = active ?: return null
    return synchronized(lock) {
      task?.takeIf { it.session == session && it.job.isActive }?.job
        ?: scope.async(start = CoroutineStart.LAZY) { runUntilQuiet(session) }.also { task = Task(session, it) }
    }.also { it.start() }
  }

  private fun syncOnceMore() {
    synchronized(lock) {
      if (task?.let { it.session == active && it.job.isActive } == true) {
        again = true
        return
      }
    }
    start()
  }

  private suspend fun stopRunning() {
    val running = synchronized(lock) {
      again = false
      task?.job.also { task = null }
    }
    running?.cancelAndJoin()
  }

  private suspend fun runUntilQuiet(session: Session): Boolean {
    val me = currentCoroutineContext().job
    while (true) {
      val complete = run(session)
      synchronized(lock) {
        val more = again && complete
        again = false
        if (!more) {
          if (task?.job === me) task = null
          return complete
        }
      }
    }
  }

  /** Nothing of one session's shows in the next; whoever notices first that there is another begins its status. */
  private fun statusBelongsTo(session: Session?) = synchronized(lock) {
    if (statusOf != session) {
      statusOf = session
      current.value = SyncStatus()
    }
  }

  private suspend fun run(session: Session): Boolean {
    statusBelongsTo(session)
    current.update { it.copy(isRunning = true, received = 0, error = null) }
    var result: SyncResult? = null
    var error: AppError? = null
    try {
      val started = System.nanoTime()
      sessions.run(session, { sync(session) }) { result = it }
      log(LogLevel.Info, "$result after ${(System.nanoTime() - started) / 1_000_000} ms, ${current.value.received} lines", null)
      if (result == SyncResult.Incomplete) error = AppError.Unreachable
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      error = errorOf(e)
      log(LogLevel.Warning, "not finished: $error", e)
    } finally {
      if (active == session) current.update { it.copy(isRunning = false, error = error) }
    }
    return result is SyncResult.Complete
  }

  private suspend fun sync(session: Session): SyncResult {
    val server = SyncServer(connection, session, { level, text -> log(level, text, null) })
    val version = server.version()
    val facts = SyncServer.facts(version, features(session, server)) ?: throw AppException(AppError.Unreachable)
    return engine.sync(session, server, facts)
  }

  /** What was declared last, when it cannot be read now: without it a reset would drop what the server still has. */
  private suspend fun features(session: Session, server: SyncServer): JsonObject? = try {
    server.features().also { cache.write(session.account, FEATURES, "$it") }
  } catch (e: AppException) {
    currentCoroutineContext().ensureActive()
    log(LogLevel.Warning, "features: ${e.error}", null)
    cache.read(session.account, FEATURES)?.let(SyncServer::parse)
  }

  private suspend fun keepTrying() {
    var pause = timings.firstRetry
    while (!sync()) {
      delay(pause)
      pause = minOf(pause * 2, timings.longestRetry)
    }
  }

  // The server's events

  private suspend fun listen(session: Session) {
    var pause = timings.firstReconnect
    while (true) {
      coroutineScope {
        val uploads = Batcher<Heard>(timings.uploadsQuiet, timings.uploadsLongest) { batch -> storeUploads(session, batch) }
        val batching = launch { uploads.run() }
        socket.events(session).collect { event ->
          if (event.name == EventSocket.CONNECTED) pause = timings.firstReconnect
          handle(session, event, uploads)
        }
        batching.cancel()
      }
      delay(pause)
      pause = minOf(pause * 2, timings.longestReconnect)
    }
  }

  private suspend fun handle(session: Session, event: ServerEvent, uploads: Batcher<Heard>) {
    when (event.name) {
      // Whatever happened while nobody listened.
      EventSocket.CONNECTED -> {
        request()
        onServerChanged()
      }
      // The sync brings what is too much at once.
      UPLOAD_READY_V1, UPLOAD_READY_V2 -> if (!uploads.add(Heard(event, engine.heardAt()))) request()
      EDIT_READY_V1, EDIT_READY_V2 -> edit(session, Heard(event, engine.heardAt()))
      "on_config_update" -> onServerChanged()
      "on_new_release" -> (event.data as? JsonObject)?.get("releaseVersion")?.let { onRelease(it) }
      in CHANGES -> request()
    }
  }

  /** An event and the streams begun when it was heard, see [SyncEngine.heardAt]. */
  private class Heard(val event: ServerEvent, val at: Long?)

  /**
   * A new upload is here before the next sync, which would bring it too. Only where no stream began since it was heard, and only
   * a photo that is not here: a sync in between may have brought it trashed or deleted, which the event must not undo. What a
   * stream may have missed is left to the next one.
   */
  private suspend fun storeUploads(session: Session, batch: List<Heard>) = engine.between { now ->
    val (fresh, overtaken) = batch.partition { it.at == now }
    if (overtaken.isNotEmpty()) request()
    val read = uploads(fresh.map { it.event })
    if (read.isNotEmpty()) {
      store(session) {
        val new = read.filter { (asset, _) -> asset.row.let { isUnknownAsset(it.id, it.ownerId, it.checksum) } }
        new.map { it.first } + new.map { it.second }
      }
    }
  }

  private fun uploads(batch: List<ServerEvent>): List<Pair<Change.Asset, Change>> = batch.mapNotNull { event ->
    read(event) { data ->
      val asset = data["asset"] as? JsonObject ?: return@read null
      val exif = data["exif"] as? JsonObject ?: return@read null
      val type = if (event.name == UPLOAD_READY_V1) SyncEntity.AssetV1 else SyncEntity.AssetV2
      (type.read(Payload(asset)) as? Change.Asset ?: return@read null) to SyncEntity.AssetExifV1.read(Payload(exif))
    }
  }

  /**
   * The editor's own edit, written at once: only while no stream runs and none began since it was heard, as [storeUploads]. One
   * that a sync overtook is left to the next sync, and the editor hears of it once that one is done.
   */
  private suspend fun edit(session: Session, heard: Heard) {
    val event = heard.event
    val (asset, edits) = read(event) { data ->
      val type = if (event.name == EDIT_READY_V1) SyncEntity.AssetV1 else SyncEntity.AssetV2
      val asset = type.read(Payload(data["asset"] as? JsonObject ?: return@read null)) as Change.Asset
      asset to edits(asset.row.id, Payload(data).list("edit").filterIsInstance<JsonObject>().map(::Payload))
    } ?: return
    val stored = engine.between { now -> if (heard.at == now) store(session) { listOf(asset, edits) } else null }
    when (stored) {
      true -> editedAssets.emit(asset.row.id)
      false -> Unit
      // Every sync from here on began after the event, so it has the edit.
      null -> scope.launch { if (sync()) editedAssets.emit(asset.row.id) }
    }
  }

  /** Null, and a sync soon, for an event that cannot be read. */
  private fun <T : Any> read(event: ServerEvent, block: (JsonObject) -> T?): T? {
    val value = try {
      (event.data as? JsonObject)?.let(block)
    } catch (_: Undecodable) {
      null
    }
    if (value == null) {
      log(LogLevel.Warning, "unreadable event ${event.name}", null)
      request()
    }
    return value
  }

  private suspend fun store(session: Session, changes: Transaction.() -> List<Change>): Boolean {
    return try {
      sessions.run(session, {
        db.write {
          startSession(session)
          write(changes(), Viewer(session.account.userId, now(), zone.value))
        }
        engine.rowsChanged()
      }) { } == Outcome.Committed
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log(LogLevel.Error, "an event could not be stored", e)
      request()
      false
    }
  }

  private fun errorOf(e: Exception): AppError = when (e) {
    is AppException -> e.error
    is ServerUnavailable -> e.error
    is IOException -> AppError.Unreachable
    else -> AppError.Bug(e)
  }

  private companion object {
    const val FEATURES = "sync.features"
    const val UPLOAD_READY_V1 = "AssetUploadReadyV1"
    const val UPLOAD_READY_V2 = "AssetUploadReadyV2"
    const val EDIT_READY_V1 = "AssetEditReadyV1"
    const val EDIT_READY_V2 = "AssetEditReadyV2"

    /** What another device or a background job of the server changed. The end of the session shows in the sync's answer. */
    val CHANGES = setOf(
      "on_album_update", "on_asset_stack_update", "on_asset_delete", "on_asset_trash", "on_asset_restore", "on_asset_hidden",
      "on_asset_update", "on_user_delete", "on_session_delete",
    )
  }
}
