package de.opennoodle.gallery.app

import android.app.Application
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.feature.widget.CleanupPlanner
import de.opennoodle.gallery.feature.widget.Shelf
import de.opennoodle.gallery.feature.widget.ShelfCleanup
import de.opennoodle.gallery.feature.widget.ShelfCleanupQueue
import de.opennoodle.gallery.feature.widget.ShelfContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Where the Cleanup widget's taps take the app (`specs/2026-12-15-native-widgets-design.md`, "9. Cleanup"): the widget and its Review to
 * Cleanup, each queue it lists to Cleanup on that queue, as MainActivity's way in follows the link the launcher starts it with.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class CleanupWidgetFlowTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private val session = object : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.Active(Session(AccountKey(RemoteId(0, 1), "a"), 1)))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret): Session = throw UnsupportedOperationException()
    override suspend fun signOut() = Unit
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = Unit
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit) = Outcome.Dropped
  }

  @Before
  fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

  @After
  fun reset() = Dispatchers.resetMain()

  private fun launched(link: String): List<Route> {
    val model = MainViewModel(SavedStateHandle(), CompletableDeferred(session), Registry::canOpen) { error("opened nothing: $it") }
    model.follow(appAt(context, "noodle-gallery://$link")) {}
    return model.state.value!!.navigation.pages.map { it.route }
  }

  @Test
  fun `the widget and Review open Cleanup, each queue Cleanup on that queue`() {
    val shelf = ShelfContents.Ready(
      Shelf(
        1, "a",
        cleanup = ShelfCleanup(
          1, 30, listOf(ShelfCleanupQueue("space_hogs", 6, 20), ShelfCleanupQueue("duplicates", 2, 6), ShelfCleanupQueue("blurry", 3, 4)),
        ),
      ),
    )
    val small = CleanupPlanner.plan(shelf, "systemSmall", 2)
    val medium = CleanupPlanner.plan(shelf, "systemMedium", 2)
    assertEquals(listOf(Route.Cleanup), launched(small.link!!))
    assertEquals(
      listOf(listOf(Route.CleanupQueue("space_hogs")), listOf(Route.CleanupQueue("duplicates")), listOf(Route.CleanupQueue("blurry"))),
      medium.rows.map { launched(it.link) },
    )
    assertEquals("the deep link knows the quick wins", CleanupQueue.quickWins.map { it.wire }.toSet(), DeepLinkParser.CLEANUP_QUEUES)
  }
}
