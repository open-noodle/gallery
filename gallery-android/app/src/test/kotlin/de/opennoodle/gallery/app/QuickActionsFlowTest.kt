package de.opennoodle.gallery.app

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.widget.QuickPlanner
import de.opennoodle.gallery.feature.widget.Shelf
import de.opennoodle.gallery.feature.widget.ShelfCollection
import de.opennoodle.gallery.feature.widget.ShelfFacts
import de.opennoodle.gallery.feature.widget.ShortcutPublisher
import de.opennoodle.gallery.feature.widget.WidgetShelf
import de.opennoodle.gallery.ui.design.strings.AppLocale
import de.opennoodle.gallery.ui.design.strings.StringsLoader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The Quick actions widget's tiles and the app's shortcuts, end to end (`specs/2026-12-15-native-widgets-design.md`, "8. Quick
 * actions"): the shelf's facts as the app wrote them, the shortcuts as the launcher is given them, and each one, as the launcher starts
 * the app with it, taken by MainActivity's way in to where it leads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class QuickActionsFlowTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val family = RemoteId.parse("50000000-0000-4000-8000-000000000001")!!
  private val folder = File(context.noBackupFilesDir, "widget-shelf")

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
  fun reset() {
    Dispatchers.resetMain()
    folder.deleteRecursively()
  }

  private var runs = 0

  /** A launch of the app with [intent], from where the app was at its start; where it is then. */
  private fun launched(intent: Intent): Navigation {
    val model = MainViewModel(SavedStateHandle(), CompletableDeferred(session), Registry::canOpen) { error("opened nothing: $it") }
    model.follow(intent) { runs++ }
    return model.state.value!!.navigation
  }

  @Test
  fun `the shelf's facts, the shortcuts given to the launcher, and where each one takes the app`() {
    val shelf = WidgetShelf(folder, Dispatchers.Unconfined)
    runBlocking {
      shelf.write(
        Shelf(
          writtenAt = 1, account = "a",
          collections = listOf(ShelfCollection("space:$family", "Family", ShelfCollection.SPACE)),
          facts = mapOf("space:$family" to ShelfFacts(name = "Family", newCount = 23, lastActivityAt = 5)),
        ),
      )
    }
    ShortcutPublisher(context) { appAt(context, it) }.publish(QuickPlanner.shortcuts(shelf.contents.value), StringsLoader(context).load(AppLocale("en")))
    val shortcuts = ShortcutManagerCompat.getDynamicShortcuts(context).sortedBy { it.rank }
    assertEquals(listOf("Search", "Family", "Back up now", "On this day"), shortcuts.map { "${it.shortLabel}" })
    assertEquals(MainActivity::class.java.name, shortcuts.map { it.intent.component?.className }.distinct().single())
    val where = shortcuts.map { launched(it.intent).pages.map { page -> page.route } }
    assertEquals(
      listOf(listOf(Route.Search(DeepLinkParser.LIBRARY_SEARCH)), listOf(Route.Space(family)), listOf(Route.Backup), listOf(Route.Memory())),
      where,
    )
    assertEquals("Back up now starts a run, the others none", 1, runs)
  }

  @Test
  fun `each tile of the widget takes the app where it says, Spaces to the Spaces tab at its start`() {
    val tiles = QuickPlanner.plan("systemMedium").let { listOfNotNull(it.field) + it.tiles }
    val where = tiles.map { tile -> launched(appAt(context, "noodle-gallery://${tile.link}")).let { it.tab to it.pages.map { page -> page.route } } }
    assertEquals(
      listOf(
        Tab.Photos to listOf(Route.Search(DeepLinkParser.LIBRARY_SEARCH)),
        Tab.Photos to listOf(Route.Search(DeepLinkParser.LIBRARY_SEARCH)),
        Tab.Spaces to emptyList(),
        Tab.Photos to listOf(Route.Backup),
        Tab.Photos to listOf(Route.Memory()),
      ),
      where,
    )
    assertEquals("the tile opens backup, and starts nothing", 0, runs)
  }
}
