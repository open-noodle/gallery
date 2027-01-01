package de.opennoodle.gallery.feature.search

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchTiming
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Search as it opens: the field rises into place once, frame by frame, and has the keyboard when the dock's Search asked for it. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h800dp-mdpi")
class SearchOpeningTest {
  @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  @After
  fun end() = work.cancel()

  private class Settings : AppSettingsPort {
    override val state = MutableStateFlow(AppSettings())
    override fun change(edit: (AppSettings) -> AppSettings) {
      state.value = edit(state.value)
    }
  }

  private fun model(scope: SearchScope = SearchScope.Photos()) =
    SearchModel(scope, LibraryServer(), work, SearchState(), Settings(), "me", MutableStateFlow(true), today = { LocalDate.of(2026, 12, 6) }, timing = SearchTiming(0, 0))

  private var model by mutableStateOf(model())

  private fun show(typing: TypingModel = TypingModel(work), list: ListSearch? = null, reduced: Boolean = false) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      ProvideStrings(rememberStringsLoader()) {
        CompositionLocalProvider(LocalMotionPolicy provides MotionPolicy(reduced), LocalHaptics provides Haptics(LocalView.current)) {
          GalleryTheme { if (list != null) ListSearchBar(list, null, {}) else SearchControls(model, {}, typing = typing) }
        }
      }
    }
  }

  private fun tops(tag: String, frames: Int = 60): List<Float> = List(frames) {
    compose.mainClock.advanceTimeByFrame()
    compose.onNodeWithTag(tag).getBoundsInRoot().top.value
  }

  private fun rises(tops: List<Float>) {
    assertTrue("starts below: ${tops.first()}, rests at ${tops.last()}", tops.first() > tops.last() + 20)
    assertTrue("passes in between: $tops", tops.any { it in tops.last() + 5..tops.first() - 5 })
    assertEquals("at rest on the foot of the screen", 736f, tops.last(), 1f)
  }

  @Test
  fun `the field and the quick filters rise into place, and moving to another page does not play it again`() {
    show()
    rises(tops("search-bar"))
    model = model(SearchScope.Album("a"))
    val moved = tops("search-bar", 20)
    assertEquals("stands still: $moved", 1, moved.map { Math.round(it) }.distinct().size)
  }

  @Test
  fun `a list's field rises the same way`() {
    show(list = ListSearch().also { it.follow(SearchedList.Albums) })
    rises(tops("list-search-bar"))
  }

  @Test
  fun `with reduced motion nothing moves`() {
    show(reduced = true)
    val tops = tops("search-bar", 20).drop(1)
    assertEquals("$tops", listOf(736), tops.map { Math.round(it) }.distinct())
  }

  @Test
  fun `typing asked for as search opens gives the field the focus, and not asked for it does not`() {
    val typing = TypingModel(work).also { it.want() }
    show(typing)
    tops("search-bar", 20)
    compose.onNodeWithTag("search-field").assertIsFocused()
    assertFalse("asked once", typing.wanted.value)
  }

  @Test
  fun `a search opened with something to show leaves the keyboard down`() {
    show()
    tops("search-bar", 20)
    compose.onNodeWithTag("search-field").assertIsNotFocused()
  }
}
