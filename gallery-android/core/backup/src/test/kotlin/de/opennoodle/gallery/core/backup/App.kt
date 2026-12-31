package de.opennoodle.gallery.core.backup

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.HashResult
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DatabaseBackupFacts
import de.opennoodle.gallery.core.db.DatabaseServerCache
import de.opennoodle.gallery.core.db.DeviceStore
import de.opennoodle.gallery.core.db.completedAt
import de.opennoodle.gallery.core.db.openTestDatabase
import de.opennoodle.gallery.core.device.DeviceIndex
import de.opennoodle.gallery.core.device.DeviceScanner
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerWaits
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.sync.SyncCoordinator
import de.opennoodle.gallery.core.sync.clearSyncedData
import de.opennoodle.gallery.testing.conformance.LONG
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import java.io.File
import java.security.MessageDigest
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** The process ended here. Nothing that was not on disk is left. */
class Killed(step: String) : Error("killed at $step")

/** What a phone keeps when the app is gone. */
class Install(val root: File) {
  val phone = Phone()
  var stored = StoredSession()
  @Volatile var clock = 1_767_225_600_000L
  val system = Android { clock }
  private var generation = 0
  var folder = File(root, "0").apply { mkdirs() }
    private set

  /** The files as they are at this moment, without a goodbye. */
  fun crash() {
    val next = File(root, "${++generation}").apply { mkdirs() }
    for (name in listOf("core.sqlite", "core.sqlite-wal", "backup.sqlite", "backup.sqlite-wal")) {
      File(folder, name).takeIf { it.exists() }?.copyTo(File(next, name))
    }
    folder = next
  }
}

/** The app in one process: all of it but the screens, over a phone and a server that behave as the real ones do. */
class App(
  val install: Install,
  private val server: HttpUrl,
  private val killAt: (String) -> Boolean = { false },
  limits: UploadLimits = UploadLimits(parallel = 1, settlesMillis = LONG),
  wrapFacts: (BackupFacts) -> BackupFacts = { it },
) : AutoCloseable {
  val phone = install.phone
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val places = object : NetworkState {
    override val changes = MutableSharedFlow<Unit>()
    override fun isConnected() = conditions.network.value != NetworkKind.None
    override fun fingerprint() = "home"
  }
  val db: CoreDatabase = runBlocking { openTestDatabase(File(install.folder, "core.sqlite").path) }
  /** Runs before a session is saved, which a sign-in waits for. */
  var onSessionSave: suspend () -> Unit = {}
  private val store = object : SessionStore {
    override suspend fun load() = install.stored
    override suspend fun save(stored: StoredSession) {
      onSessionSave()
      install.stored = stored
    }

    override suspend fun destroySecret(reason: SessionEnd) {
      install.stored = install.stored.copy(secret = null)
    }
  }
  private val cache = DatabaseServerCache(db)

  inner class Conditions : BackupConditions {
    override val network = MutableStateFlow(NetworkKind.Unmetered)
    override val batteryLow = MutableStateFlow(false)
    override val charging = MutableStateFlow(true)
    override val foreground = MutableStateFlow(true)
    override val localNetworkAllowed = MutableStateFlow(true)
  }

  val conditions = Conditions()
  val steps = CopyOnWriteArrayList<String>()
  val logged = CopyOnWriteArrayList<String>()
  @Volatile private var dead = false

  val isDead get() = dead

  /** At this very moment: what the rest of the process still writes does not count. */
  @Synchronized
  fun die(at: String): Killed {
    if (!dead) {
      // Files that are copied while they are written to are those of no moment.
      runBlocking { db.write { journal.still { install.crash() } } }
      dead = true
    }
    return Killed(at)
  }

  private val watch = Steps { step ->
    if (dead) throw Killed(step)
    steps += step
    if (killAt(step)) throw die(step)
    onStep(step)
  }

  /** Runs at each step. */
  var onStep: suspend (String) -> Unit = {}
  val journal = runBlocking { Journal.open(BundledSQLiteDriver(), File(install.folder, "backup.sqlite").path, watch) }
  val sessions = runBlocking { SessionManager.restore(scope, store, listOf(clearSyncedData(db, cache), endBackup(journal))) { throw it } }
  private val fileLog = FileLog({ File(install.folder, "log") }, Redactor())

  /** On a busy machine a server that is there may seem to be gone: none of this is about how long is waited. */
  private val client = galleryHttpClient(ClientIdentity("5.12.0", "test"), fileLog).newBuilder()
    .connectTimeout(Duration.ofMillis(LONG)).readTimeout(Duration.ofMillis(LONG)).writeTimeout(Duration.ofMillis(LONG)).build()
  /**
   * On the phone's clock, as the backup's own pauses are: a server that failed is tried again without a screen once
   * [de.opennoodle.gallery.core.http.Reachability.RETRY_IN_BACKGROUND] has passed on it, and a transfer that waits through its
   * patience moves only this clock.
   */
  val connection = ServerConnection(
    scope, sessions, client, { emptyList() }, places, MutableStateFlow(false), fileLog, now = { install.clock },
    waits = ServerWaits(patience = LONG, probe = LONG),
  )
  private val zone = MutableStateFlow(ZoneId.of("UTC"))
  /** Times of the syncs of this app, and not of another one over the same files. */
  private val ownSyncs = ConcurrentHashMap.newKeySet<Long>()
  val sync = SyncCoordinator(scope, sessions, connection, db, cache, MutableStateFlow(false), zone, { level, text, e -> logged += "$level $text ${e ?: ""}" }, now = { syncClock.incrementAndGet().also(ownSyncs::add) })
  private val deviceStore = DeviceStore(db) { zone.value }
  private val signals = object : DeviceSignals {
    override val foreground = MutableStateFlow(false)
    override val resumes = emptyFlow<Unit>()
    override val changes = emptyFlow<Unit>()
    override val screenOn = MutableStateFlow(true)
  }
  val device = DeviceIndex(scope, phone, deviceStore, phone, sessions.state, signals)
  val facts = wrapFacts(DatabaseBackupFacts(db))
  val engine = BackupEngine(
    scope, sessions, connection, facts, device, phone, sync, journal, conditions, limits = limits, clock = { install.clock }, steps = watch,
    log = { text, e -> logged += "$text ${e?.stackTraceToString() ?: ""}" },
  )

  @Volatile private var closed = false

  /** Android as this process reaches it. What still runs while the process ends tells Android nothing any more. */
  private inner class Jobs(private val system: Android) : BackgroundJobs by system {
    private val isGone get() = dead || closed

    override fun put(spec: JobSpec) = !isGone && system.put(spec)

    override fun cancel(kind: RunKind) {
      if (!isGone) system.cancel(kind)
    }

    override fun startService() = !isGone && system.startService()

    override fun alarm(at: Long?) {
      if (!isGone) system.alarm(at)
    }
  }

  /** What runs without a screen, begun as the app begins it. Off unless a test wants it. */
  val background by lazy {
    val system = install.system
    conditions.network.value = system.network
    conditions.foreground.value = system.visible
    BackgroundBackup(
      scope, engine, sessions, device, sync, conditions, Jobs(system), clock = { install.clock },
      wait = { millis ->
        install.clock += millis
        delay(20)
      },
      steps = watch, log = { text, e -> logged += "$text ${e?.stackTraceToString() ?: ""}" },
    ).also { backgroundIsOn = true }
  }
  private var backgroundIsOn = false

  /** The process of the app is there; [visible] is its screen. */
  fun begin(visible: Boolean = false) {
    install.system.visible = visible
    install.system.app = background
    device.start()
    ForegroundBackup(scope, engine, sessions, facts, conditions.foreground) { install.clock }.start()
    background.start()
  }

  fun show(visible: Boolean) {
    install.system.visible = visible
    signals.foreground.value = visible
    conditions.foreground.value = visible
  }

  fun network(kind: NetworkKind) {
    install.system.network = kind
    conditions.network.value = kind
  }

  fun charging(on: Boolean) {
    install.system.charging = on
    conditions.charging.value = on
  }

  fun batteryLow(on: Boolean) {
    install.system.batteryLow = on
    conditions.batteryLow.value = on
  }

  val session: Session get() = (sessions.state.value as SessionState.Active).session
  val account: AccountKey get() = session.account

  /** Each is a session of its own, as with a real server. */
  suspend fun signIn(user: Cloud.User) {
    sessions.signIn(user.key, SessionSecret("$server", "${user.token}-${tokens.incrementAndGet()}", SignedInUser(user.name, "")))
  }

  suspend fun signIn(key: AccountKey, token: String) {
    sessions.signIn(key, SessionSecret("$server", token, SignedInUser("", "")))
  }

  val token get() = sessions.secret!!.token

  /** Signed in, backup on, the camera folder chosen. */
  suspend fun setUp(user: Cloud.User, vararg folders: String = arrayOf(Phone.CAMERA)) {
    signIn(user)
    turn(true)
    for (folder in folders) choose(folder)
  }

  suspend fun turn(on: Boolean, rules: NetworkRules = NetworkRules()) = engine.choose(account, BackupSettings(on, rules))

  suspend fun choose(folder: String, selection: AlbumSelection = AlbumSelection.Selected, account: AccountKey = this.account) =
    device.choose(account, mapOf(DeviceAlbumId(Phone.PRIMARY, Phone.bucket(folder)) to selection))

  /** The index and the checksums are as the phone is now. */
  suspend fun index() {
    scan()
    hash()
  }

  suspend fun scan() {
    DeviceScanner(phone, deviceStore).scan().let { check(it.isComplete || phone.media == MediaAccess.None) { "$it" } }
  }

  /** As the hasher does: only of a file that is what the index says it is. */
  suspend fun hash() {
    for (job in deviceStore.hashQueue(account, 0, 100_000, emptySet())) {
      val volume = phone.volumes.getValue(job.key.volume).takeIf { it.version == job.key.storeVersion } ?: continue
      val file = volume.files.singleOrNull { it.id == job.key.id && it.onDisk && !it.trashed } ?: continue
      if (file.data.size.toLong() != job.version.size || file.second * 1000 != job.version.modifiedAt) continue
      deviceStore.storeHashes(listOf(job to HashResult.Hashed(MessageDigest.getInstance("SHA-1").digest(file.data))))
    }
  }

  suspend fun syncs() {
    check(sync.sync()) { logged.joinToString("\n") }
    synced()
  }

  suspend fun run(reason: RunReason = RunReason.App, budget: Budget = Budget.Unlimited): RunResult {
    synced()
    return engine.run(reason, budget)
  }

  /**
   * The status hears of a sync from the database a moment later. A run that begins before that counts the sync as not there yet and
   * leaves what depends on it to the run after it, and whatever else starts next would take it for news. It never hears of the sync of
   * another process.
   */
  private suspend fun synced() {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return
    val at = db.read { completedAt(session) }?.takeIf { it in ownSyncs } ?: return
    withTimeout(LONG) { sync.status.first { (it.completedAt ?: 0) >= at } }
  }

  /** Everything there is, with the index first. */
  suspend fun backUp(): RunResult {
    index()
    return run()
  }

  fun key(file: Phone.File) = DeviceKey(file.volume, phone.volumes.getValue(file.volume).version, file.id)

  suspend fun status() = engine.status()

  override fun close() {
    closed = true
    if (backgroundIsOn) install.system.killed()
    scope.cancel()
    runBlocking {
      journal.close()
      db.close()
    }
    connection.client.connectionPool.evictAll()
    connection.client.dispatcher.executorService.shutdown()
  }

  companion object {
    /** No two syncs end at the same time. */
    private val tokens = AtomicLong()
    private val syncClock = AtomicLong(1_767_000_000_000L)
  }
}
