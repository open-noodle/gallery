package de.opennoodle.gallery.app

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.transfer.Downloads
import de.opennoodle.gallery.core.rest.transfer.OutgoingShares
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(AndroidJUnit4::class)
class LockedShareTest {
  @get:Rule val folder = TemporaryFolder()

  private val photo = AssetDetails(
    AssetRef(RowKey(0, 1), RemoteId(1, 1), null), RemoteId(0x77, 1), AssetKind.Image, "IMG_1.jpg", 0, 0, 4000, 3000, null, false, false, null, false, false,
    AssetVisibility.Locked, null, null, null, null, null, null, 0,
  )

  private inline fun <reified T> unused(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> error("$method") } as T

  /** The viewer and the folder's page show what this answers; what it throws would end the app. */
  @Test
  fun `a share that cannot be got ready says so`() = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val log = FileLog({ folder.root.resolve("log") }, Redactor())
      val network = object : NetworkState {
        override val changes = MutableSharedFlow<Unit>()
        override fun isConnected() = true
        override fun fingerprint() = "home"
      }
      val store = object : SessionStore {
        override suspend fun load() = StoredSession()
        override suspend fun save(stored: StoredSession) = Unit
        override suspend fun destroySecret(reason: SessionEnd) = Unit
      }
      val sessions = SessionManager.restore(scope, store, emptyList()) { throw it }
      val connection = ServerConnection(scope, sessions, galleryHttpClient(ClientIdentity("5.12.0", "test"), log), { emptyList() }, network, MutableStateFlow(false), log)
      val tasks = TaskProgressStore()
      val outgoing = folder.newFolder("outgoing").also { it.resolve("old").mkdir() }
      // Not one photo that fails, which it counts, but the disk under all of them.
      val shares = OutgoingShares(scope, sessions, connection, outgoing, tasks) { throw IOException("no disk") }
      val app = ApplicationProvider.getApplicationContext<Application>()
      val transfers = AppLockedTransfers(app, scope, shares, Downloads(scope, sessions, connection, unused(), unused(), tasks))
      assertEquals(AppError.Unreachable, transfers.share(listOf(photo)))
    } finally {
      scope.cancel()
    }
  }
}
