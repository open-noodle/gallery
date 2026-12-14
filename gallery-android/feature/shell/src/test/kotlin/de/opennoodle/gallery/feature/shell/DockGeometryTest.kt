package de.opennoodle.gallery.feature.shell

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `gallery_dock_test.dart`, geometry; sizes of `2026-11-17-mobile-nav-dock-design.md`. */
class DockGeometryTest {
  private val width = 372f

  private fun dock(places: Int = 4, search: Boolean = true, density: Float = 1f) = DockGeometry(width * density, places, search, density)

  private fun assertRect(expected: Rect, actual: Rect) {
    for ((e, a) in listOf(expected.left to actual.left, expected.top to actual.top, expected.right to actual.right, expected.bottom to actual.bottom)) {
      assertEquals("$expected $actual", e, a, .01f)
    }
  }

  @Test
  fun `unfolded, the row lies above a bar of full width with search in its last place`() {
    val dock = dock()
    assertEquals(64f + 10 + 46, dock.height, 0f)
    assertRect(Rect(0f, 56f, 372f, 120f), dock.tabs(0f))
    assertRect(Rect(0f, 0f, 372f, 46f), dock.row(0f, 0f))
    assertRect(Rect(279f, 56f, 372f, 120f), dock.search(0f, 0f))
    for (k in 0..3) assertRect(Rect(93f * k, 56f, 93f * (k + 1), 120f), dock.place(k, 0f))
    assertRect(Rect(93f - 4, 62f, 186f + 4, 114f), dock.highlight(1f, 0f))
  }

  @Test
  fun `the highlight is wider than the longest label a place can show, and stays inside the bar at both ends`() {
    val dock = dock()
    // A label is at most its place less LabelSide on each side: the highlight holds it, in the middle with room to spare.
    val side = LabelSide.value
    for (k in 0..3) {
      val h = dock.highlight(k.toFloat(), 0f)
      assertTrue("$k $h", h.left <= dock.slot * k + side && h.right >= dock.slot * (k + 1) - side)
    }
    assertEquals(dock.slot + 8, dock.highlight(1f, 0f).width, .01f)
    assertEquals(6f, dock.highlight(0f, 0f).left, .01f)
    assertEquals(372f - 6, dock.highlight(3f, 0f).right, .01f)
    // Its corners follow the bar's: 32 round, 6 in.
    assertEquals(26f, HighlightRadius.value, 0f)
  }

  @Test
  fun `a label as wide as its place allows stays clear of the highlight's rounded corners`() {
    val dock = dock()
    val h = dock.highlight(1f, 0f)
    val r = HighlightRadius.value
    // The label's line (labelSmall, 1.2em) sits in a 22dp box 13dp below the place's middle: its foot is about 19.6dp down.
    val middle = (h.top + h.bottom) / 2
    val foot = middle + 13 + 6.6f
    val left = dock.slot + LabelSide.value
    // Where the corner's circle crosses the label's foot.
    val dy = foot - (h.bottom - r)
    val curve = h.left + r - kotlin.math.sqrt(r * r - dy * dy)
    assertTrue("label foot at $left, curve at $curve", left - curve >= LabelClearance.value)
  }

  @Test
  fun `folded, a circle, the row between, a search circle, all on one line`() {
    val dock = dock()
    assertRect(Rect(0f, 64f, 56f, 120f), dock.tabs(1f))
    assertRect(Rect(316f, 64f, 372f, 120f), dock.search(1f, 0f))
    assertRect(Rect(66f, 69f, 306f, 115f), dock.row(1f, 0f))
    for (k in 0..2) assertRect(Rect(0f, 64f, 56f, 120f), dock.place(k, 1f))
    assertRect(Rect(316f, 64f, 372f, 120f), dock.place(3, 1f))
    assertEquals("content under it does not jump", 120f, dock.height, 0f)
  }

  @Test
  fun `in search the row takes the place of the search circle`() {
    val dock = dock()
    assertRect(Rect(66f, 69f, 372f, 115f), dock.row(1f, 1f))
    assertRect(Rect(372f, 64f, 372f + 56 * .4f, 120f), dock.search(1f, 1f))
  }

  @Test
  fun `without search there are only tabs, and the folded row reaches the end`() {
    val dock = dock(places = 3, search = false)
    for (k in 0..2) assertRect(Rect(124f * k, 56f, 124f * (k + 1), 120f), dock.place(k, 0f))
    for (k in 0..2) assertRect(Rect(0f, 64f, 56f, 120f), dock.place(k, 1f))
    assertRect(Rect(66f, 69f, 372f, 115f), dock.row(1f, 0f))
    assertRect(Rect(0f, 0f, 372f, 46f), dock.row(0f, 0f))
  }

  @Test
  fun `it is the same in every density`() {
    val one = dock()
    val three = dock(density = 3f)
    for (fold in listOf(0f, .3f, 1f, 1.07f)) {
      fun Rect.third() = Rect(left / 3, top / 3, right / 3, bottom / 3)
      assertRect(one.tabs(fold), three.tabs(fold).third())
      assertRect(one.row(fold, .5f), three.row(fold, .5f).third())
      assertRect(one.search(fold, .5f), three.search(fold, .5f).third())
      assertRect(one.place(2, fold), three.place(2, fold).third())
      assertRect(one.highlight(1.4f, fold), three.highlight(1.4f, fold).third())
    }
  }

  @Test
  fun `windows`() {
    for ((size, both, rail) in listOf(
      Triple(412 to 915, false, false), // a phone
      Triple(915 to 412, false, true), // lying down
      Triple(412 to 400, false, false), // the upper half of a split screen: too narrow for a rail
      Triple(800 to 1280, true, false), Triple(1280 to 800, true, false), // a tablet
      Triple(640 to 800, true, false), Triple(420 to 800, false, false), // its halves
      Triple(1000 to 500, false, true), // a low desktop window
      Triple(673 to 841, true, false), // a fold, open
      Triple(700 to 599, false, true), Triple(700 to 600, true, false),
    )) assertEquals("$size", ShellWindow(both, rail), ShellWindow.of(size.first.dp, size.second.dp))
  }
}
