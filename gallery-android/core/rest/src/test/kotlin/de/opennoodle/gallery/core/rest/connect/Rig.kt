package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.FileSessionStore
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.ProxyCookies
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.SecretCipher
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerWaits
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.StoredNetwork
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Everything behind the sign-in screen, as the app wires it, over one folder. A new one is the process starting again. */
internal class Rig(
  private val folder: File,
  demo: String = "http://127.0.0.1:1",
  hosts: okhttp3.Dns = okhttp3.Dns.SYSTEM,
  clock: () -> Long = System::currentTimeMillis,
  waits: ServerWaits = patient,
) : AutoCloseable {
  class Cipher : SecretCipher {
    var lost = false
    override fun seal(plain: ByteArray) = if (lost) error("no key") else plain.reversedArray()
    override fun open(sealed: ByteArray) = if (lost) error("no key") else sealed.reversedArray()
  }

  class Network : NetworkState {
    @Volatile var place: String? = "home"
    override val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    override fun isConnected() = place != null
    override fun fingerprint() = place
  }

  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val cipher = Cipher()
  val network = Network()
  val redactor = Redactor()
  val log = FileLog({ File(folder, "log") }, redactor)
  val store = FileSessionStore(File(folder, "session.json"), cipher, log)
  val failures = CopyOnWriteArrayList<Throwable>()
  val ended = CopyOnWriteArrayList<Pair<AccountKey, SessionEnd>>()
  val sessions = runBlocking { SessionManager.restore(scope, store, listOf(SessionEndHook { who, why -> ended += who to why })) { failures += it } }
  val settings = NetworkSettings(SealedFile(File(folder, "network"), cipher, StoredNetwork.serializer()) { })
  private val base = galleryHttpClient(ClientIdentity("5.11.1", "test"), log).patient().newBuilder().dns(hosts).build()
  val cookies = ProxyCookies(SealedFile(File(folder, "cookies"), cipher, ProxyCookies.serializer) { })
  val foreground = MutableStateFlow(false)
  val connection = ServerConnection(scope, sessions, base, { settings.state.value.headersFor(it) }, network, foreground, log, cookies, store::link, waits = waits)
  val facts = LiveServerFacts(scope, sessions, connection.link, connection::transport)
  val signIn: SignIn = ServerSignIn(
    scope, sessions, store, base, settings, network, redactor, cookies,
    SealedFile(File(folder, "oauth"), cipher, ServerSignIn.PendingOAuth.serializer()) { }, demo, clock, waits,
  )

  suspend fun call(path: List<String>): String =
    connection.transport((sessions.state.value as SessionState.Active).session).execute(ApiRequest("GET", path))

  fun logText() = ByteArrayOutputStream().also { log.export(it) }.toString(Charsets.UTF_8)

  override fun close() = scope.cancel()
}
