package de.opennoodle.gallery.app

import android.content.Context
import android.os.Build
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.LogLevel
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async

/** Wires everything by hand. The only place that sees implementations. */
class AppGraph(context: Context) {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val redactor = Redactor()
  val log = FileLog({ context.noBackupFilesDir.resolve("log") }, redactor, executor = Dispatchers.IO.limitedParallelism(1).asExecutor())
  val strings = StringsLoader(context)

  val http by lazy { galleryHttpClient(ClientIdentity(BuildConfig.VERSION_NAME, Build.MODEL), log) }
  val api by lazy { ApiCaller(HttpTransport(http, endpoint = { null })) }

  /** Ready once the stored session is read. The activity keeps the splash screen until then. */
  val session: Deferred<SessionPort> = scope.async {
    SessionManager.restore(scope, MemorySessionStore(), hooks = emptyList()) { log.write(LogLevel.Error, "session", "end hook", it) }
  }
}

/** Slice 5 replaces it with an encrypted file. */
private class MemorySessionStore : SessionStore {
  private var stored = StoredSession()

  override suspend fun load() = stored

  override suspend fun save(stored: StoredSession) {
    this.stored = stored
  }
}
