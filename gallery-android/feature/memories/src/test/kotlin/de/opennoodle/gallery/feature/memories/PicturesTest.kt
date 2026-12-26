package de.opennoodle.gallery.feature.memories

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.dropbox.differ.SimpleImageComparator
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryFacts
import de.opennoodle.gallery.core.api.MemoryKind
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.motion.MotionPolicy
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()

  private lateinit var world: World

  private val day = LocalDate.of(2021, 6, 1)
  private val lane = listOf(
    memory("a", *(0 until 5).map { photo("a$it", day, city = "Lisbon") }.toTypedArray()),
    memory("b", photo("b0", width = 4000, height = 3000), facts = MemoryFacts(MemoryKind.Birthday, 1990, "Alice")),
    memory("c", photo("c0", film = true, width = 1920, height = 1080), photo("c1"), facts = MemoryFacts(MemoryKind.Rule, rule = "trip_anniversary", texts = mapOf("placeLabel" to "San Francisco, United States of America")), saved = true),
    memory("d", photo("d0")),
  )

  @OptIn(ExperimentalRoborazziApi::class)
  private fun capture(name: String) {
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun picture(name: String, size: DpSize = Phone, dark: Boolean = false, fontScale: Float = 1f, language: String = "en", set: World.() -> Unit = {}, content: @Composable (World) -> Unit) {
    compose.setContent {
      Window(size, dark, fontScale, language) {
        val scope = rememberCoroutineScope()
        world = remember { World(scope).apply(set) }
        content(world)
      }
    }
    compose.waitForIdle()
    capture(name)
  }

  /** [act] with the player, [after] the time it took. */
  private fun player(
    name: String, size: DpSize = Phone, fontScale: Float = 1f, language: String = "en", list: List<Memory> = lane, at: Int = 0, cards: MemoryCards? = OneCard(), policy: MotionPolicy = MotionPolicy.Reduced, ms: Long = 1_500,
    set: World.() -> Unit = {}, act: () -> Unit = {}, after: Long = 0,
  ) {
    compose.mainClock.autoAdvance = false
    compose.setContent {
      Window(size, fontScale = fontScale, language = language, policy = policy) {
        val scope = rememberCoroutineScope()
        world = remember { World(scope).apply(set) }
        Box(Modifier.fillMaxSize()) {
          MemoryRow(list, world.stage)
          MemoryPlayer(world.stage)
        }
      }
    }
    compose.mainClock.advanceTimeByFrame()
    compose.runOnIdle { world.stage.open(list, at, cards) }
    pass(ms)
    compose.runOnIdle(act)
    if (after > 0) pass(after)
    capture(name)
  }

  private fun pass(ms: Long) {
    compose.waitForIdle()
    compose.mainClock.advanceTimeBy(ms)
    compose.waitForIdle()
    compose.mainClock.advanceTimeByFrame()
    compose.waitForIdle()
  }

  // The lane. Its cards are of the window, which a forced size does not change.

  @Composable
  private fun Lane(world: World) = Column(Modifier.fillMaxSize()) { MemoryRow(lane, world.stage) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun lane() = picture("lane") { Lane(it) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneDark() = picture("lane-dark", dark = true) { Lane(it) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneRightToLeft() = picture("lane-rtl", language = "ar") { Lane(it) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneLargestFont() = picture("lane-font-200", fontScale = 2f, language = "de") { Lane(it) }

  @Config(qualifiers = "w915dp-h412dp-land-mdpi")
  @Test fun laneLying() = picture("lane-lying", PhoneLying) { Lane(it) }

  @Config(qualifiers = "w800dp-h1280dp-mdpi")
  @Test fun laneTablet() = picture("lane-tablet", Tablet) { Lane(it) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneWithSuggestions() = picture("lane-extras") { Suggested(it) }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneWithSuggestionsLargestFont() = picture("lane-extras-font-200-rtl", fontScale = 2f, language = "ar") { Suggested(it) }

  @Composable
  private fun Suggested(world: World) = Column(Modifier.fillMaxSize()) {
    val extras = remember { SomeExtras(extra("Collage"), extra("Golden", 300, 200), extra("Photo booth strip", 100, 320)) }
    CompositionLocalProvider(LocalMemoryExtras provides extras) { MemoryRow(lane.take(1), world.stage) }
  }

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun laneBeforeItsPictures() = picture("lane-loading", set = { pictures.inMemory = false; pictures.missing = lane.map { it.cover.id }.toSet() }) { Lane(it) }

  // The player

  @Test fun player() = player("player")

  @Config(qualifiers = "w412dp-h915dp-mdpi")
  @Test fun playerOpening() = player("player-opening", policy = MotionPolicy.Full, ms = 64)

  @Test fun playerLargestFont() = player("player-font-200", fontScale = 2f, language = "de", at = 2)

  @Test fun playerRightToLeft() = player("player-rtl", language = "ar", ms = 3_000)

  @Test fun playerLying() = player("player-lying", PhoneLying)

  @Test fun playerTablet() = player("player-tablet", Tablet)

  @Test fun playerTabletLying() = player("player-tablet-lying", DpSize(Tablet.height, Tablet.width), at = 1)

  @Test fun playerLandscapePhoto() = player("player-wide", at = 1)

  @Test fun playerFilmOffline() = player("player-film-offline", at = 2, set = {
    clips.isThere = false
    online.value = false
    actions.offers = mapOf(MemoryAction.Favorite to Offer.Offline, MemoryAction.Share to Offer.Offline, MemoryAction.Timeline to Offer.Enabled)
  })

  @Test fun playerReadOnly() = player("player-read-only", set = { actions.offers = mapOf(MemoryAction.Timeline to Offer.Enabled) })

  @Test fun playerWithoutPictures() = player("player-no-picture", set = { pictures.inMemory = false; pictures.missing = lane.flatMap { one -> one.photos.map { it.id } }.toSet() })

  @Test fun epilogue() = player("epilogue", act = { world.stage.play!!.at = lane.size }, after = 800)

  @Test fun epilogueLying() = player("epilogue-lying", PhoneLying, act = { world.stage.play!!.at = lane.size }, after = 800)

  @Test fun epilogueLargestFont() = player("epilogue-font-200", fontScale = 2f, language = "de", act = { world.stage.play!!.at = lane.size }, after = 800)

  // The list

  private val many = (0 until 9).map { memory("m$it", day = LocalDate.of(2025, 10, 7).minusDays(it * 40L), saved = it == 1) }

  private val none = object : MemoryListActions {
    override fun back() = Unit
    override fun showSaved(on: Boolean) = Unit
    override fun more() = Unit
    override fun retry() = Unit
  }

  @Composable
  private fun Listed(world: World, page: MemoryPage = MemoryPage(many), saved: Boolean = false) = MemoryListScreen(page, saved, world.stage, none)

  @Test fun list() = picture("list") { Listed(it) }

  @Test fun listDark() = picture("list-dark", dark = true) { Listed(it) }

  @Test fun listRightToLeft() = picture("list-rtl", language = "ar") { Listed(it) }

  @Test fun listLargestFont() = picture("list-font-200", fontScale = 2f, language = "de") { Listed(it) }

  @Test fun listTablet() = picture("list-tablet", Tablet) { Listed(it) }

  @Test fun listLying() = picture("list-lying", PhoneLying) { Listed(it) }

  @Test fun listOffline() = picture("list-offline", set = { online.value = false }) { Listed(it, MemoryPage(many.take(3), isLocal = true, error = AppError.Unreachable)) }

  @Test fun listLoading() = picture("list-loading") { Listed(it, MemoryPage()) }

  @Test fun listEmpty() = picture("list-empty") { Listed(it, MemoryPage(emptyList()), saved = true) }

  @Test fun listMissing() = picture("list-missing", set = { online.value = false }) { Listed(it, MemoryPage(emptyList(), isLocal = true, error = AppError.Unreachable)) }
}
