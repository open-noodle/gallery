package de.opennoodle.gallery.ui.timeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dropbox.differ.SimpleImageComparator
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import de.opennoodle.gallery.core.api.TileFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.ln

/** The grid as it looks. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w1300dp-h1300dp-mdpi")
class PicturesTest {
  @get:Rule val compose = createComposeRule()
  private val stage = TimelineStage()
  private val view get() = stage.state.view!!

  @OptIn(ExperimentalRoborazziApi::class)
  private fun picture(name: String) {
    var time = 100_000L
    compose.runOnIdle {
      view.clock = { time }
      stage.fake.now = { time }
    }
    // Everything has come and nothing fades any more.
    val canvas = Canvas(Bitmap.createBitmap(1300, 1300, Bitmap.Config.ARGB_8888))
    repeat(40) {
      time += 50
      compose.runOnUiThread { view.draw(canvas) }
      shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
    }
    compose.waitForIdle()
    val compare = RoborazziOptions.CompareOptions(changeThreshold = .003f, imageComparator = SimpleImageComparator(maxDistance = .1f, hShift = 1, vShift = 1))
    compose.onNodeWithTag("window").captureRoboImage("src/test/pictures/$name.png", RoborazziOptions(compareOptions = compare))
  }

  private fun show(name: String, level: Int = 2, size: DpSize = DpSize(411.dp, 900.dp), dark: Boolean = false, language: String = "en", fontScale: Float = 1f, then: () -> Unit = {}) {
    if (stage.snapshot == null && name != "skeleton") stage.snapshot = photos(9_000)
    stage.options = TimelineOptions(level = level, style = stage.options.style, rules = stage.options.rules)
    compose.setContent { stage.Show(size, dark, language, fontScale) }
    compose.waitForIdle()
    compose.runOnIdle(then)
    picture(name)
  }

  @Test fun skeleton() = show("skeleton")
  @Test fun largest() = show("level-0", 0)
  @Test fun photos() = show("level-2")
  @Test fun months() = show("level-3", 3)
  @Test fun dense() = show("level-4", 4)
  @Test fun years() = show("level-5", 5) { view.jumpTo(700) }
  @Test fun furthest() = show("level-6", 6) { view.jumpTo(700) }

  /** Held at the oldest end, on a phone with the dock: the handle, the bubble and the track stay between the header and the dock. */
  private fun scrubbing(name: String, insets: Int, dark: Boolean = false, dynamic: Boolean = false, fontScale: Float = 1f, to: Float = 1f) {
    stage.snapshot = photos(40_000)
    stage.room = GridRoom(insets.dp, insets.dp, 72.dp, 146.dp)
    stage.bars = true
    stage.dynamic = dynamic
    show(name, 4, dark = dark, fontScale = fontScale) {
      view.scrubber.start(view.scrubber.handleY)
      view.scrubber.move(view.scrubTop + (view.scrubBottom - view.scrubTop) * to + (if (to >= 1f) 999 else 0).toFloat())
    }
  }

  /** Scrolled, the photos under the title darken towards the top; on the JVM without the blur, as on Android 11. */
  @Test fun seeThroughTop() {
    stage.seeThroughTop = true
    show("see-through-top", 2, dark = true) { view.jumpTo(300) }
  }

  @Test fun scrubbingEnd() = scrubbing("scrub-end", 0)
  @Test fun scrubbingEndInsets() = scrubbing("scrub-end-insets-48", 48)
  @Test fun scrubbingStartDarkLarge() = scrubbing("scrub-start-dark-font-130", 48, dark = true, fontScale = 1.3f, to = 0f)
  @Test fun scrubbingDynamic() = scrubbing("scrub-dynamic", 0, dynamic = true, to = .5f)
  @Test fun scrubbingDynamicDarkLarge() = scrubbing("scrub-dynamic-dark-font-130", 48, dark = true, dynamic = true, fontScale = 1.3f, to = 1f)
  @Test fun darkMonths() = show("level-3-dark", 3, dark = true)
  @Test fun monthsRightToLeft() = show("level-3-rtl", 3, language = "ar")
  @Test fun tablet() = show("tablet", size = DpSize(800.dp, 1200.dp))
  @Test fun lying() = show("lying", 3, DpSize(900.dp, 411.dp))

  private fun headings() {
    stage.options = TimelineOptions(style = GridStyle(dayHeadings = true))
  }

  /** A heading leaves out the year it is now, which these photos are of in the pictures. */
  private fun in2026() {
    val words = view.words!!
    view.words = object : GridWords by words {
      override fun heading(date: LocalDate, thisYear: Int) = words.heading(date, 2026)
    }
  }

  @Test fun dayHeadings() {
    headings()
    show("headings") { in2026() }
  }

  @Test fun dayHeadingsSelecting() {
    headings()
    stage.snapshot = photos(9_000)
    stage.selection.set(stage.snapshot!!, 0, 9, true)
    show("headings-selecting") { in2026() }
  }

  @Test fun dayHeadingsRightToLeft() {
    headings()
    show("headings-rtl", language = "ar") { in2026() }
  }

  @Test fun dayHeadingsLargestFont() {
    headings()
    show("headings-font-200", fontScale = 2f, language = "de") { in2026() }
  }

  @Test fun monthsLargestFont() = show("level-3-font-200", 3, fontScale = 2f, language = "de")

  @Test fun selecting() {
    stage.snapshot = photos(9_000)
    stage.selection.set(stage.snapshot!!, 1, 6, true)
    show("selecting")
  }

  @Test fun selectingDense() {
    stage.snapshot = photos(9_000)
    stage.selection.set(stage.snapshot!!, 5, 30, true)
    show("selecting-dense", 3)
  }

  private fun allMarks() {
    val on = TileFlags.ON_SERVER
    val flags = intArrayOf(
      on, on or TileFlags.VIDEO, on or TileFlags.STACK, on or TileFlags.MOTION, on, TileFlags.ON_DEVICE, on or TileFlags.FAVORITE, on, on,
      TileFlags.ON_DEVICE, TileFlags.ON_DEVICE, TileFlags.ON_DEVICE, TileFlags.ON_DEVICE or TileFlags.VIDEO or TileFlags.FAVORITE, on or TileFlags.VIDEO, on, on,
    )
    stage.snapshot = snapshotOf(LongArray(flags.size) { it + 1L }, flags) { 20_000 }
    val facts = mapOf(
      2L to marks(2, duration = 7_400), 3L to marks(3, stack = 12), 5L to marks(5, animated = true), 8L to marks(8, spaces = 1, color = "green"),
      9L to marks(9, spaces = 3), 13L to marks(13, duration = 3_723_000, spaces = 1), 14L to marks(14, duration = 65_000),
    )
    stage.facts = FactsLoader(CoroutineScope(Job() + Dispatchers.Unconfined), { rows -> flowOf(rows.mapNotNull { facts[it.low] }) }, { "$it" }, {}).also { it.start() }
    stage.uploads = object : TileUploads {
      override fun state(high: Long, low: Long) = when (low) {
        10L -> TileUploads.WAITING
        11L -> .4f
        12L -> TileUploads.FAILED
        else -> TileUploads.NONE
      }
    }
  }

  @Test fun marks() {
    allMarks()
    show("marks", 1)
  }

  @Test fun marksRightToLeft() {
    allMarks()
    show("marks-rtl", 1, language = "ar")
  }

  @Test fun marksSmall() {
    allMarks()
    show("marks-small", 2, fontScale = 2f)
  }

  @Test fun lane() {
    stage.lane = { Box(Modifier.fillMaxWidth().height(160.dp).padding(14.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(26.dp))) }
    show("lane")
  }

  // ---- one a row at each photo's own shape

  /** Photos of every shape in turn, as the database says, and pictures of those shapes. */
  private fun shaped() {
    val list = photos(9_000).shaped()
    stage.snapshot = list
    stage.fake.shapeOf = { low -> list.shape(list.size - low.toInt()).let { if (it == 0f) 1f else it } }
  }

  /** From three a row [f] of the way to one a row (0 there), around the middle photo half-way down. */
  private fun stretched(f: Float) {
    val model = view.model
    val x = model.metrics.width / 2f
    val y = model.metrics.height * .5f
    val near = model.layout(0).pitch
    val far = model.layout(1).pitch
    model.pinchBegin(x, y, 600f)
    model.pinchTrack(x, y, 600f * exp(ln(near) + (ln(far) - ln(near)) * f) / far, 16)
  }

  @Test fun shapes() {
    shaped()
    show("level-0-shapes", 0) { view.jumpTo(4_000) }
  }

  @Test fun shapesRightToLeftDark() {
    shaped()
    show("level-0-shapes-rtl-dark", 0, dark = true, language = "ar") { view.jumpTo(4_000) }
  }

  @Test fun stretchingFromThree() {
    shaped()
    show("stretch-70", 1) {
      view.jumpTo(4_000)
      stretched(.7f)
    }
  }

  @Test fun stretchingNearlyThere() {
    shaped()
    show("stretch-20", 1) {
      view.jumpTo(4_000)
      stretched(.2f)
    }
  }

  /** The photos that came are all there; their frames are on the way to their shapes. */
  @Test fun stretchingFaded() {
    shaped()
    show("stretch-06", 1) {
      view.jumpTo(4_000)
      stretched(.06f)
    }
  }

  @Test fun withoutPictures() {
    stage.fake.loads = false
    show("colors")
  }

  @Test fun withoutPicturesDense() {
    stage.fake.loads = false
    show("colors-dense", 4)
  }

}
