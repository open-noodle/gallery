package de.opennoodle.gallery.ui.timeline.overview

import android.graphics.Bitmap
import android.graphics.Color
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.image.BitmapGraphics
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.Squares
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/** What no JVM has: the GPU's layers, which are thrown away while nobody draws them, and the tree an accessibility service reads. */
@RunWith(AndroidJUnit4::class)
class OverviewOnDeviceTest {
  private val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
  private lateinit var scenario: ActivityScenario<ComponentActivity>
  private val state = OverviewState()

  // Red on every card, on a page that is not.
  private val list = IntArray(5_000) { LocalDate.of(2025, 12, 31).minusDays(it / 5L).toEpochDay().toInt() }.let { days ->
    IndexSnapshot(
      1, days.size, null, LongArray(days.size) { days.size - it.toLong() }, days, IntArray(days.size) { Color.RED }, IntArray(days.size) { 32 },
      days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(),
    )
  }

  private fun tiles() = OverviewTiles { onReady ->
    Tiles(CoroutineScope(Job()), BitmapGraphics, { emptyList() }, { _, _, _ -> throw ImageError.Unavailable(null) }, BitmapGraphics::hash, Squares(BitmapGraphics), Dispatchers.Default, { 0 }, 1, onReady = onReady)
  }

  @Before fun show() {
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
    scenario.onActivity { activity ->
      val years = tiles()
      val months = tiles()
      activity.setContent {
        ProvideStrings(rememberStringsLoader()) {
          GalleryTheme {
            TimelineLayers(state, rememberOverviewIndex(list), years, months, "all", Modifier.fillMaxSize(), OverviewRoom(40.dp, 40.dp, 80.dp, 100.dp)) {
              Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Blue))
            }
          }
        }
      }
    }
  }

  @After fun leave() = scenario.close()

  private fun choose(grouping: Grouping) {
    scenario.onActivity { state.choose(grouping) }
    Thread.sleep(1500)
  }

  private fun nodes(): List<AccessibilityNodeInfo> {
    val out = ArrayList<AccessibilityNodeInfo>()
    fun walk(node: AccessibilityNodeInfo?) {
      node ?: return
      out += node
      for (k in 0 until node.childCount) walk(node.getChild(k))
    }
    walk(automation.rootInActiveWindow)
    return out
  }

  private fun buttons(): List<AccessibilityNodeInfo> {
    // The first question turns accessibility on.
    repeat(20) {
      nodes().filter { it.className == "android.widget.Button" && it.contentDescription != null }.let { if (it.isNotEmpty()) return it }
      Thread.sleep(200)
    }
    return emptyList()
  }

  private fun redShare(): Float {
    val screen = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
    var red = 0
    var all = 0
    for (y in screen.height / 5 until screen.height * 9 / 10 step 7) for (x in 0 until screen.width step 7) {
      all++
      val c = screen.getPixel(x, y)
      if (Color.red(c) > 3 * Color.blue(c) && Color.red(c) > 40) red++
    }
    return red / all.toFloat()
  }

  @Test fun a_screen_reader_finds_the_cards_and_opens_them() {
    choose(Grouping.Months)
    val months = buttons()
    assertTrue(months.joinToString { "${it.contentDescription}" }, months.size >= 2)
    assertTrue(months.all { it.contentDescription.contains("2025") && it.isClickable && it.actionList.isNotEmpty() })
    assertTrue(months.first().performAction(AccessibilityNodeInfo.ACTION_CLICK))
    Thread.sleep(1000)
    assertEquals(Grouping.All, state.current)
    assertTrue("covered, they are gone", buttons().isEmpty())
  }

  @Test fun a_screen_reader_finds_the_years_and_the_months_on_them() {
    choose(Grouping.Years)
    val year = buttons().first()
    val march = year.actionList.first { it.label?.contains("March") == true }
    assertTrue(year.performAction(march.id))
    Thread.sleep(1000)
    assertEquals(Grouping.Months, state.current)
    assertTrue(buttons().first().contentDescription.startsWith("March"))
  }

  @Test fun cards_are_there_again_whenever_they_come_back() {
    for (grouping in listOf(Grouping.Months, Grouping.Years, Grouping.All, Grouping.Months, Grouping.Years, Grouping.Months)) {
      choose(grouping)
      if (grouping != Grouping.All) assertTrue("$grouping: ${redShare()}", redShare() > .5f)
    }
  }

  @Test fun cards_are_there_again_after_the_app_was_away() {
    choose(Grouping.Months)
    scenario.moveToState(Lifecycle.State.CREATED)
    Thread.sleep(1000)
    scenario.moveToState(Lifecycle.State.RESUMED)
    Thread.sleep(2000)
    assertTrue("${redShare()}", redShare() > .5f)
  }
}
