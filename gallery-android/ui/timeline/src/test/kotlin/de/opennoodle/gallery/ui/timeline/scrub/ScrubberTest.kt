package de.opennoodle.gallery.ui.timeline.scrub

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.ColorUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.ui.motion.Haptic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The scrubber alone, over a list that only counts: what All, Years and Months have in common. */
@RunWith(AndroidJUnit4::class)
class ScrubberTest {
  private inner class Months(val steps: Boolean = false) : Scrubbed {
    override var isScrubbable = true
    override var isFree = true
    override var fraction = .25f
    var snapTo = 0f
    val asked = ArrayList<Float>()
    override val mark get() = (fraction * 100).toInt().let { ScrubMark(it, it / 12, "month $it") }
    override fun scrubTo(fraction: Float) {
      asked += fraction
      this.fraction = if (snapTo > 0f) Math.round(fraction / snapTo) * snapTo else fraction
    }
    var stepped = 0
    override fun step(by: Int) { stepped += by }
    var ribbons = 0
    override fun ribbon(parts: Int) = IntArray(parts) { Color.RED }.also { ribbons++ }
    override fun years() = List(40) { ScrubYear("${2025 - it}", it / 40f) }
  }

  private val list = Months()
  private val haptics = ArrayList<Haptic>()
  private val area = ScrubTrackArea().apply { set(1000, 2000, 200f, 1800f, false) }
  private val scrubber = Scrubber(area, list, 2f, 1f) { haptics += it }
  private var now = 0L

  private fun frames(count: Int, quiet: Boolean = false, reduced: Boolean = false): Boolean {
    var moving = false
    repeat(count) {
      now += 16
      moving = scrubber.plan(now, .016f, quiet, reduced)
    }
    return moving
  }

  private fun showItself() {
    scrubber.moved(now)
    frames(20)
  }

  @Test fun `hidden until something scrolls, and again a while after`() {
    frames(5)
    assertFalse(scrubber.isShown)
    showItself()
    assertTrue(scrubber.isShown)
    assertTrue(scrubber.wakeIn in 1..1250)
    now += 1300
    frames(40)
    assertFalse(scrubber.isShown)
    assertEquals("nothing to wake for", -1, scrubber.wakeIn)
  }

  @Test fun `quiet, it does not show itself`() {
    scrubber.moved(now)
    frames(20, quiet = true)
    assertFalse(scrubber.isShown)
  }

  @Test fun `hidden or in other hands it cannot be taken`() {
    assertFalse(scrubber.isOnHandle(990f, scrubber.handleY))
    showItself()
    assertTrue(scrubber.isOnHandle(990f, scrubber.handleY))
    assertFalse(scrubber.isOnHandle(850f, scrubber.handleY))
    assertFalse(scrubber.isOnHandle(990f, scrubber.handleY + 100))
    list.isFree = false
    assertFalse(scrubber.isOnHandle(990f, scrubber.handleY))
    list.isFree = true
    list.isScrubbable = false
    assertFalse(scrubber.isOnHandle(990f, scrubber.handleY))
  }

  @Test fun `the handle keeps the place it was taken at and follows one to one`() {
    showItself()
    val handle = scrubber.handleY
    scrubber.start(handle + 35)
    assertEquals(handle, scrubber.handleY, 0f)
    scrubber.move(handle + 35)
    assertEquals(.25f, list.asked.single(), .001f)
    scrubber.move(handle + 435)
    assertEquals(handle + 400, scrubber.handleY, .01f)
    assertEquals(.25f + 400 / 1600f, list.asked.last(), .001f)
  }

  @Test fun `it follows exactly where the list goes by steps, and slips to it when let go`() {
    list.snapTo = .2f
    showItself()
    scrubber.start(scrubber.handleY)
    scrubber.move(200f + 1600 * .55f)
    assertEquals(200f + 1600 * .55f, scrubber.handleY, .5f)
    scrubber.end(now)
    assertEquals("not a jump", 200f + 1600 * .55f, scrubber.handleY, .5f)
    frames(80)
    assertEquals(200f + 1600 * list.fraction, scrubber.handleY, .5f)
  }

  @Test fun `a start, a small tick per month, a larger one per year, an end`() {
    showItself()
    scrubber.start(scrubber.handleY)
    assertEquals(listOf(Haptic.DragStart), haptics)
    haptics.clear()
    for (k in 25..38) scrubber.move(200f + 1600 * (k + .5f) / 100)
    val years = (25..38).zipWithNext().count { (a, b) -> a / 12 != b / 12 }
    assertEquals(years, haptics.count { it == Haptic.Tick })
    assertEquals(13 - years, haptics.count { it == Haptic.FastTick })
    haptics.clear()
    scrubber.move(200f + 1600 * 38.6f / 100)
    assertTrue("once per crossing", haptics.isEmpty())
    scrubber.end(now)
    assertEquals(listOf(Haptic.End), haptics)
    scrubber.end(now)
    assertEquals(1, haptics.size)
  }

  @Test fun `without being taken a move does nothing`() {
    scrubber.move(500f)
    assertTrue(list.asked.isEmpty())
  }

  @Test fun `beyond the track is its end`() {
    showItself()
    scrubber.start(scrubber.handleY)
    scrubber.move(99_999f)
    assertEquals(1f, list.asked.last(), 0f)
    scrubber.move(-99_999f)
    assertEquals(0f, list.asked.last(), 0f)
  }

  @Test fun `mirrored, it is at the other edge`() {
    area.set(1000, 2000, 200f, 1800f, true)
    showItself()
    assertTrue(scrubber.isOnHandle(10f, scrubber.handleY))
    val strip = Rect()
    assertTrue(scrubber.exclusion(strip))
    assertEquals(0, strip.left)
  }

  @Test fun `the system's back keeps off only while there is something to hold`() {
    val strip = Rect()
    assertFalse(scrubber.exclusion(strip))
    showItself()
    assertTrue(scrubber.exclusion(strip))
    assertEquals(1000, strip.right)
    assertEquals(scrubber.handleY, strip.exactCenterY(), 1f)
    list.isScrubbable = false
    assertFalse(scrubber.exclusion(strip))
  }

  @Test fun `colors are read once per list, and again when the list changes under the finger`() {
    showItself()
    scrubber.start(scrubber.handleY)
    scrubber.end(now)
    scrubber.start(scrubber.handleY)
    assertEquals(1, list.ribbons)
    scrubber.reset()
    assertEquals(2, list.ribbons)
    scrubber.end(now)
    scrubber.reset()
    assertEquals(2, list.ribbons)
  }

  @Test fun `reduced, it does not bulge over time`() {
    showItself()
    scrubber.start(scrubber.handleY)
    assertFalse(frames(1, reduced = true))
  }

  @Test fun `too low a window has none`() {
    area.set(1000, 300, 100f, 200f, false)
    scrubber.moved(now)
    frames(5)
    assertFalse(scrubber.isUseful)
  }

  @Test fun `held it shows the ribbon of the library and where it is, in neutral colors`() {
    showItself()
    val bitmap = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    scrubber.colors = ScrubColors(ink = Color.BLACK, surface = Color.WHITE, bubble = Color.WHITE, unknown = Color.GRAY)
    scrubber.start(scrubber.handleY)
    frames(60)
    scrubber.paint(canvas)
    assertEquals(Color.RED, bitmap.getPixel(980, (200 + 120.5f * 1600 / Scrubber.PARTS).toInt()))
    // The bubble is the page's raised surface with a little of the photos' color where the handle is.
    val bubble = RectF()
    assertTrue(scrubber.bubble(bubble))
    assertEquals(ColorUtils.blendARGB(Color.WHITE, Color.RED, Scrubber.TINT), bitmap.getPixel((bubble.left + 8).toInt(), bubble.centerY().toInt()))
    assertEquals(0, bitmap.getPixel(100, 1500))
  }

  @Test fun `at rest the handle is the page's ink with a ring of its surface`() {
    showItself()
    val bitmap = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
    scrubber.colors = ScrubColors(ink = Color.BLACK, surface = Color.WHITE)
    scrubber.paint(Canvas(bitmap))
    val y = scrubber.handleY.toInt()
    val inner = bitmap.getPixel(1000 - 6 * 2 - 6, y)
    assertTrue("dark inside", Color.red(inner) < 100 && Color.alpha(inner) > 150)
    val ring = bitmap.getPixel(1000 - 6 * 2 - 6, y - 24 * 2 - 1)
    assertTrue("light ring", Color.red(ring) > 200 && Color.alpha(ring) > 100)
  }

  @Test fun `the bubble's corners are half its height at any font size`() {
    for (font in listOf(1f, 1.3f)) {
      val scrubber = Scrubber(area, list, 2f, font) {}
      scrubber.moved(now)
      scrubber.colors = ScrubColors(bubble = Color.WHITE)
      scrubber.start(scrubber.handleY)
      repeat(60) {
        now += 16
        scrubber.plan(now, .016f, false, false)
      }
      val bitmap = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
      scrubber.paint(Canvas(bitmap))
      val bubble = RectF()
      assertTrue(scrubber.bubble(bubble))
      val r = bubble.height() / 2
      // Just outside the round end, and just inside it.
      val a = 1 - 1 / Math.sqrt(2.0).toFloat()
      val outside = bitmap.getPixel((bubble.left + r * a - 3).toInt(), (bubble.top + r * a - 3).toInt())
      val inside = bitmap.getPixel((bubble.left + r * a + 4).toInt(), (bubble.top + r * a + 4).toInt())
      val bubbleColor = ColorUtils.blendARGB(Color.WHITE, Color.RED, Scrubber.TINT)
      assertTrue("font $font", outside != bubbleColor)
      assertEquals("font $font", bubbleColor, inside)
    }
  }

  @Test fun `the track and the bubble stay inside the room the page leaves, at any font size`() {
    val dp = 2.625f
    for (font in listOf(1f, 1.3f)) for (insets in listOf(0f, 48f)) {
      // A header of 72 dp below the system's bar, and the dock of 146 dp above the navigation.
      val top = (insets + 72) * dp
      val bottom = 2400 - (insets + 146) * dp
      val room = ScrubTrackArea().apply { set(1080, 2400, top, bottom, false, Scrubber.INSET * dp) }
      val scrubber = Scrubber(room, list, dp, font) {}
      scrubber.moved(now)
      assertTrue("handle below the header", room.top - 24 * dp >= top)
      assertTrue("handle above the dock", room.bottom + 24 * dp <= bottom)
      scrubber.start(scrubber.handleY)
      for (to in listOf(-99_999f, 99_999f)) {
        scrubber.move(to)
        repeat(60) {
          now += 16
          scrubber.plan(now, .016f, false, false)
        }
        val bubble = RectF()
        assertTrue(scrubber.bubble(bubble))
        assertTrue("font $font, insets $insets, to $to: $bubble in $top..$bottom", bubble.top >= top && bubble.bottom <= bottom)
      }
      scrubber.end(now)
    }
  }

  @Test fun `keys and screen readers step it`() {
    scrubber.step(1, now)
    scrubber.step(-1, now)
    scrubber.step(-1, now)
    assertEquals(-1, list.stepped)
    assertEquals("month 25", scrubber.description)
  }
}
