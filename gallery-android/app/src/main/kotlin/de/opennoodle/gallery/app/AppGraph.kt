package de.opennoodle.gallery.app

import android.app.Application
import android.os.Build
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.app.platform.AndroidNetworkState
import de.opennoodle.gallery.app.platform.AppForeground
import de.opennoodle.gallery.app.platform.ClientCertificates
import de.opennoodle.gallery.app.platform.DeviceLog
import de.opennoodle.gallery.app.platform.KeystoreCipher
import de.opennoodle.gallery.app.platform.LanguageSetting
import de.opennoodle.gallery.core.api.AppLog
import de.opennoodle.gallery.core.api.ClientCertificate
import de.opennoodle.gallery.core.api.ConnectionSettings
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceSignals
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.db.CoreDatabase
import de.opennoodle.gallery.core.db.DeviceStore
import de.opennoodle.gallery.core.device.DeviceIndex
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.ClientTls
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.FileSessionStore
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.ProxyCookies
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.StoredNetwork
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.media.AndroidMediaEvents
import de.opennoodle.gallery.core.media.AndroidMediaSource
import de.opennoodle.gallery.core.media.AndroidOriginals
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.connect.LiveServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerSignIn
import de.opennoodle.gallery.core.rest.connect.SignIn
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Wires everything by hand. The only place that sees implementations. */
class AppGraph(private val app: Application) {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val redactor = Redactor()
  private val logDisk = Dispatchers.IO.limitedParallelism(1).asExecutor()
  val log = FileLog({ app.noBackupFilesDir.resolve("log") }, redactor, executor = logDisk, level = LogLevel.Info)
  val strings = StringsLoader(app)
  val language = LanguageSetting(app) { strings.shipped }
  private val foreground = AppForeground(app)

  /** Ready once the stored session is read; no network is involved. The activity keeps the splash screen until then. */
  val core: Deferred<AppCore> =
    scope.async(Dispatchers.IO) { AppCore(app, scope, log, redactor, AndroidNetworkState(app), foreground) }
}

/** What needs the disk or the Keystore to come up. */
class AppCore(
  private val app: Application,
  private val scope: CoroutineScope,
  private val log: FileLog,
  private val redactor: Redactor,
  private val network: NetworkState,
  foreground: AppForeground,
) {
  private val cipher = KeystoreCipher("gallery.secrets")
  private val folder = app.noBackupFilesDir.resolve("connection")

  private fun problem(what: String) = { e: Throwable -> log.write(LogLevel.Error, what, "cannot be read: ${e.javaClass.name}") }

  private val stored = NetworkSettings(SealedFile(folder.resolve("settings"), cipher, StoredNetwork.serializer(), problem("settings")))
    .also { log.level = it.state.value.logLevel }
  private val cookieDisk = Dispatchers.IO.limitedParallelism(1)
  private val cookies = ProxyCookies(
    SealedFile(folder.resolve("cookies"), cipher, ProxyCookies.serializer, problem("cookies")),
    run = { block -> cookieDisk.asExecutor().execute(block) },
  )
  private val certificates = ClientCertificates(app, stored, ::reconnect)
  private val tls = ClientTls(certificates.source)
  private val base = galleryHttpClient(ClientIdentity(BuildConfig.VERSION_NAME, Build.MODEL), log, cookies, tls)
  private val store = FileSessionStore(folder.resolve("session"), cipher, log)
  private val clearCookies = SessionEndHook { _, why -> if (why != SessionEnd.Replaced) cookies.clear() }

  val sessions: SessionManager = runBlocking {
    SessionManager.restore(scope, store, listOf(clearCookies)) { log.write(LogLevel.Error, "session", "end hook", it) }
  }

  init {
    sessions.secret?.let { secret ->
      redactor.remember(secret.token)
      secret.endpoint.toHttpUrlOrNull()?.let {
        redactor.remember(it.host)
        redactor.remember(it.password)
      }
    }
    stored.state.value.headers.forEach { redactor.remember(it.value) }
  }

  val connection = ServerConnection(scope, sessions, base, { stored.state.value.headers }, network, foreground.state, log)
  val api = ApiCaller(connection.transport)
  val facts = LiveServerFacts(scope, sessions, connection.link, connection::transport)
  val signIn: SignIn = ServerSignIn(scope, sessions, store, base, stored, network, redactor, DEMO)
  val appLog: AppLog = DeviceLog(app, log, stored, scope)

  /** Null when it cannot be opened. Apart from the rest: nothing that brings the app up waits for it. */
  val database: Deferred<CoreDatabase?> = scope.async(Dispatchers.IO) {
    try {
      CoreDatabase.open(BundledSQLiteDriver(), app.noBackupFilesDir.resolve("core.sqlite").path)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log.write(LogLevel.Error, "database", "cannot be opened", e)
      null
    }
  }

  /** Photos of this phone, with or without a server. */
  val device: Deferred<DeviceCatalogPort?> = scope.async {
    val events = AndroidMediaEvents(app)
    val signals = object : DeviceSignals {
      override val foreground = foreground.state
      override val resumes = foreground.resumes
      override val changes = events.changes
      override val screenOn = events.screenOn
    }
    database.await()?.let { database ->
      DeviceIndex(scope, AndroidMediaSource(app), DeviceStore(database), AndroidOriginals(app), sessions.state, signals) { what, e ->
        log.write(LogLevel.Warning, "device", what, e)
      }.also { it.start() }
    }
  }

  val settings = object : ConnectionSettings {
    override val headers: StateFlow<List<CustomHeader>> = part { it.headers }
    override val certificate: StateFlow<ClientCertificate?> = part { it.certificate }

    override suspend fun setHeaders(headers: List<CustomHeader>) {
      headers.forEach { redactor.remember(it.value) }
      stored.update { it.copy(headers = headers) }
    }

    override suspend fun importCertificate(pkcs12: ByteArray, password: String) = certificates.import(pkcs12, password)
    override suspend fun useInstalledCertificate(alias: String) = certificates.useInstalled(alias)
    override suspend fun removeCertificate() = certificates.remove()
  }

  private fun <T> part(of: (StoredNetwork) -> T): StateFlow<T> =
    stored.state.map(of).stateIn(scope, SharingStarted.Eagerly, of(stored.state.value))

  private fun reconnect() {
    tls.reload()
    base.connectionPool.evictAll()
  }

  private companion object {
    const val DEMO = "https://demo.opennoodle.de"
  }
}
