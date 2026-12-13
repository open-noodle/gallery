package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.DatabaseServerCache
import de.opennoodle.gallery.core.db.RawJson
import de.opennoodle.gallery.core.db.canonicalExport
import de.opennoodle.gallery.core.db.openDatabase
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerWaits
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.conformance.LONG
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import java.io.File
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

/** For whatever is not about how long is waited: on a busy machine a server that is there may seem to be gone. */
internal val patient = ServerWaits(patience = LONG, probe = LONG)

internal fun patientClient(log: FileLog): OkHttpClient = galleryHttpClient(ClientIdentity("5.12.0", "test"), log).newBuilder()
  .connectTimeout(Duration.ofMillis(LONG)).readTimeout(Duration.ofMillis(LONG)).writeTimeout(Duration.ofMillis(LONG)).build()

/**
 * A core over [folder], as the app wires it up to the coordinator. A new one over the same folder is the process starting again;
 * [stored] is what the session store would have kept.
 */
internal class Rig(
  folder: File,
  address: HttpUrl,
  private val user: RemoteId? = null,
  var stored: StoredSession = StoredSession(),
  private val faults: Faults = Faults { },
  limits: SyncServer.Limits = SyncServer.Limits(),
  steps: Int = 3,
) : AutoCloseable {
  private val network = object : NetworkState {
    override val changes = MutableSharedFlow<Unit>()
    override fun isConnected() = true
    override fun fingerprint() = "home"
  }
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val file = File(folder, "core.sqlite")
  val db = runBlocking { openDatabase(file.path) }
  val cache = DatabaseServerCache(db)
  val logged = CopyOnWriteArrayList<String>()
  private val store = object : SessionStore {
    override suspend fun load() = stored
    override suspend fun save(stored: StoredSession) {
      this@Rig.stored = stored
    }

    override suspend fun destroySecret(reason: SessionEnd) {
      stored = stored.copy(secret = null)
    }
  }
  val ended = CopyOnWriteArrayList<SessionEnd>()
  val sessions = runBlocking {
    SessionManager.restore(
      scope, store,
      listOf(clearSyncedData(db, cache), SessionEndHook { _, why -> ended += why }),
    ) { throw it }
  }
  val foreground = MutableStateFlow(false)
  val connection = ServerConnection(
    scope, sessions, patientClient(FileLog({ File(folder, "log") }, Redactor())), { emptyList() },
    network, foreground, FileLog({ File(folder, "log") }, Redactor()), waits = patient,
  )
  /** Told of every step of the engine, besides [faults]. */
  var onStep: (String) -> Unit = {}
  var now = 1_767_225_600_000L
  val engine = SyncEngine(db, { now }, { ZoneId.of("UTC") }, { level, text -> logged += "$level $text" }, { onStep(it); faults.at(it) }, steps = steps)

  val session: Session by lazy { (sessions.state.value as? SessionState.Active)?.session ?: runBlocking { signIn(user!!, address) } }

  suspend fun signIn(user: RemoteId, address: HttpUrl): Session =
    sessions.signIn(AccountKey(user, "here"), SessionSecret("$address", "token", SignedInUser("Viewer", "viewer@test.local")))

  val server by lazy { SyncServer(connection, session, { level, text -> logged += "$level $text" }, limits) }

  /** The engine alone, without the coordinator around it. */
  suspend fun sync(): SyncResult {
    val features = runCatching { server.features() }.getOrNull()
    return engine.sync(session, server, SyncServer.facts(server.version(), features)!!)
  }

  suspend fun tables(id: (RemoteId) -> String = RemoteId::toString, bytes: ((ByteArray) -> String)? = null): JsonObject {
    val export = db.read { if (bytes == null) canonicalExport(id) else canonicalExport(id, bytes) }
    return JsonObject(export.mapValues { (_, rows) -> JsonArray(rows.map { row -> JsonObject(row.mapValues { json(it.value) }) }) })
  }

  private fun json(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is RawJson -> Json.parseToJsonElement(value.text)
    else -> JsonPrimitive(value.toString())
  }

  override fun close() {
    scope.cancel()
    runBlocking { db.close() }
  }
}
