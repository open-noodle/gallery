package de.opennoodle.gallery.app.bubble

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Application
import android.os.Process
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.backup.Destination
import de.opennoodle.gallery.core.backup.Journal
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowSettings
import java.io.File
import java.lang.reflect.Proxy

/** Whatever takes the bubble off the screen ends what is chosen in it: no photo goes into a shared space without a sign of it. */
@RunWith(AndroidJUnit4::class)
class CameraBubbleTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val me = AccountKey(RemoteId(1, 1), "me")
  private val space = CollectionTarget.Space(RemoteId(2, 2))
  private val there = listOf(Destination.Space(space.space))
  private val nowhere = emptyList<Destination>()
  private val sessions = MutableStateFlow<SessionState>(SessionState.Active(Session(me, 1)))
  private val settings = object : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings(cameraBubble = true))
    override fun change(edit: (AppSettings) -> AppSettings) = state.update(edit)
  }
  private val journal by lazy { runBlocking { Journal.open(BundledSQLiteDriver(), File(folder.root, "backup.sqlite").path) } }

  /** Only names and covers come from it, which nobody looks at here. */
  private val collections = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CollectionsPort::class.java)) { _, method, _ -> error(method.name) } as CollectionsPort

  @Before
  fun allow() = ShadowSettings.setCanDrawOverlays(true)

  @After
  fun stop() {
    scope.cancel()
    runBlocking { journal.close() }
  }

  private fun bubble() = CameraBubble(app, scope, sessions, journal, settings, collections) { _, _ -> }.also { it.follow(MutableSharedFlow()) }

  private suspend fun until(what: String, condition: suspend () -> Boolean) {
    val end = System.nanoTime() + 10_000_000_000
    while (!condition()) {
      check(System.nanoTime() < end) { "never: $what" }
      delay(5)
    }
  }

  private suspend fun CameraBubble.chooses() {
    choose(listOf(space))
    until("chosen") { journal.cameraTargetsNow(me) == listOf(space) }
  }

  /** [end] ends it: what was taken before goes there, what is taken from then on does not. */
  private fun endsWith(end: suspend (CameraBubble) -> Unit) = runBlocking {
    val bubble = bubble()
    bubble.chooses()
    val before = System.currentTimeMillis()
    delay(20)
    end(bubble)
    until("ended") { journal.cameraTargetsNow(me).isEmpty() }
    assertEquals(there, journal.cameraDestinations(me, before))
    assertEquals(nowhere, journal.cameraDestinations(me, System.currentTimeMillis()))
  }

  @Test
  fun `turned off in the notification`() = endsWith { it.turnOff() }

  @Test
  fun `turned off in the settings, and on again it begins with nothing`() = endsWith { bubble ->
    settings.change { it.copy(cameraBubble = false) }
    until("ended") { journal.cameraTargetsNow(me).isEmpty() }
    settings.change { it.copy(cameraBubble = true) }
    until("nothing is chosen") { bubble.wanted && bubble.chosen.value.isEmpty() }
  }

  @Test
  fun `no longer allowed over other apps, while the app is not in front`() = endsWith {
    ShadowSettings.setCanDrawOverlays(false)
    shadowOf(app.getSystemService(AppOpsManager::class.java))
      .setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), app.packageName, AppOpsManager.MODE_ERRORED)
  }

  @Test
  fun `signed out`() = endsWith { sessions.value = SessionState.SignedOut }

  @Test
  fun `the session ended by the server`() = endsWith { sessions.value = SessionState.Expired(me) }

  @Test
  fun `nothing can be chosen while it is off`() = runBlocking {
    settings.change { it.copy(cameraBubble = false) }
    val bubble = bubble()
    bubble.choose(listOf(space))
    delay(200)
    assertEquals(emptyList<CollectionTarget>(), journal.cameraTargetsNow(me))
  }

  @Test
  fun `a new process keeps what is chosen while the bubble is on`() = runBlocking {
    journal.aimCamera(me, listOf(space), 100)
    bubble()
    delay(200)
    assertEquals(listOf(space), journal.cameraTargetsNow(me))
  }

  /** Force-stopped, then forbidden to draw over other apps: nobody was there to see it, and photos were taken since. */
  @Test
  fun `forbidden while no process ran, it ended with the last process`() = runBlocking {
    journal.aimCamera(me, listOf(space), 100)
    shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
      ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(app.packageName).setTimestamp(5_000).build(),
    )
    ShadowSettings.setCanDrawOverlays(false)
    bubble()
    until("ended") { journal.cameraTargetsNow(me).isEmpty() }
    assertEquals(there, journal.cameraDestinations(me, 4_999))
    assertEquals(nowhere, journal.cameraDestinations(me, 5_000))
  }
}
