package de.opennoodle.gallery.bench.host

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.bench.probe.Point
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The harness draws the app as it is signed in: the shell, the Photos tab with its grid and lane, Library with the app's rows and
 * shelves, and over the grid the viewer, whose Edit opens the editor. What the scenes tap by its tag is there.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h914dp-xxhdpi")
class BenchAppTest {
  private lateinit var window: View

  private fun idle(ms: Long = 60_000, until: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end && !until()) {
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
      // Nothing is drawn here, and Compose lays out what changed as it draws: as its tests do, it is asked to.
      layOut(window)
      Thread.sleep(20)
    }
  }

  private fun layOut(view: View) {
    if (view is ViewRootForTest) view.measureAndLayoutForTest()
    if (view is ViewGroup) for (i in 0 until view.childCount) layOut(view.getChildAt(i))
  }

  /** Every test tag drawn, for the message of a failure. */
  private fun tags(): List<String> = buildList {
    fun walk(view: View) {
      if (view is ViewRootForTest) {
        view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).mapNotNullTo(this) { it.config.getOrNull(SemanticsProperties.TestTag) }
      }
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(window)
  }

  private fun waitFor(tag: String): Point {
    idle { tagged(window, tag) != null }
    val at = tagged(window, tag)
    assertNotNull("$tag is drawn; there are ${tags()}", at)
    return at!!
  }

  /** As a person's tap on it: its click, as the app's tests press what they find by tag. */
  private fun click(tag: String) {
    waitFor(tag)
    var done = false
    fun walk(view: View) {
      if (!done && view is ViewRootForTest) {
        val node = view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        node?.config?.getOrNull(SemanticsActions.OnClick)?.action?.invoke()?.let { done = true }
      }
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(window)
    assertTrue("$tag can be clicked", done)
    idle(1_000) { false }
  }

  private fun tap(at: Point) {
    val down = SystemClock.uptimeMillis()
    window.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, at.x, at.y, 0))
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
    window.dispatchTouchEvent(MotionEvent.obtain(down, down + 50, MotionEvent.ACTION_UP, at.x, at.y, 0))
    idle(1_000) { false }
  }

  private fun drag(from: Point, to: Point, steps: Int = 12) {
    val down = SystemClock.uptimeMillis()
    window.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, from.x, from.y, 0))
    for (i in 1..steps) {
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(12))
      val f = i / steps.toFloat()
      window.dispatchTouchEvent(MotionEvent.obtain(down, down + i * 12L, MotionEvent.ACTION_MOVE, from.x + (to.x - from.x) * f, from.y + (to.y - from.y) * f, 0))
    }
    window.dispatchTouchEvent(MotionEvent.obtain(down, down + steps * 12L + 12, MotionEvent.ACTION_UP, to.x, to.y, 0))
    idle(1_000) { false }
  }

  /** How far the lane is scrolled, as it tells TalkBack. */
  private fun laneScroll(): Float? {
    var value: Float? = null
    fun walk(view: View) {
      if (view is ViewRootForTest) view.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "memory-lane" }
        ?.config?.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.let { value = it.value() }
      if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(window)
    return value
  }

  @Test
  fun `the memory scenes' drag across the first card scrolls the lane`() {
    val intent = Intent(ApplicationProvider.getApplicationContext(), HostActivity::class.java).putExtra("cells", "3000")
    val activity = Robolectric.buildActivity(HostActivity::class.java, intent).setup().get()
    window = activity.window.decorView
    val tag = "memory:${de.opennoodle.gallery.core.model.RemoteId(8, 0)}"
    waitFor(tag)
    // As the scenes do: the tab is left to settle, and the card is looked for where it is then.
    idle(2_500) { false }
    val card = waitFor(tag)
    val before = laneScroll()
    assertNotNull("the lane says how far it is scrolled; there are ${tags()}", before)
    drag(Point(window.width * .8f, card.y), Point(window.width * .2f, card.y))
    assertTrue("the lane moved from $before to ${laneScroll()}", laneScroll()!! > before!!)
  }

  @Test
  fun `after the player has moved the lane on, the memory scenes still drag a card`() {
    val intent = Intent(ApplicationProvider.getApplicationContext(), HostActivity::class.java).putExtra("cells", "3000")
    val activity = Robolectric.buildActivity(HostActivity::class.java, intent).setup().get()
    window = activity.window.decorView
    val first = "memory:${de.opennoodle.gallery.core.model.RemoteId(8, 0)}"
    waitFor(first)
    idle(2_500) { false }
    // As closing the player leaves it: at a later memory, the first card scrolled out of sight.
    repeat(4) {
      val y = cards().first().y
      drag(Point(window.width * .9f, y), Point(window.width * .1f, y))
    }
    assertNull("the first card is out of sight; the lane is at ${laneScroll()}, tags ${tagsLike("memory:")}", tagged(window, first))
    val cards = cards().map { it.y }.toSet()
    val card = MemoriesStage(activity.bench!!).card()
    assertTrue("$card is on a card, at one of $cards", card.y in cards)
  }

  private fun tagsLike(prefix: String) = tags().filter { it.startsWith(prefix) }

  /** The memory cards in sight, as the scenes find them. */
  private fun cards() = taggedAll(window) { it.startsWith("memory:") }.also { assertTrue("a card is in sight; there are ${tagsLike("memory:")}", it.isNotEmpty()) }

  @Test
  fun `the scenes find what the app draws`() {
    val intent = Intent(ApplicationProvider.getApplicationContext(), HostActivity::class.java).putExtra("cells", "3000")
    val activity = Robolectric.buildActivity(HostActivity::class.java, intent).setup().get()
    window = activity.window.decorView
    for (tag in listOf("memory-lane", "grid", "page:Photos", "tab:Photos", "tab:Albums", "tab:Spaces", "tab:Search", "grouping:Years")) waitFor(tag)

    // Albums and Spaces both in the bar: Library leads with neither.
    click("tab:Library")
    for (tag in listOf("page:Library", "people-shelf", "memories-shelf")) waitFor(tag)

    click("tab:Photos")
    val grid = waitFor("grid")
    tap(Point(grid.x, grid.y))
    click("bar:Edit")
    waitFor("editor")
  }
}
