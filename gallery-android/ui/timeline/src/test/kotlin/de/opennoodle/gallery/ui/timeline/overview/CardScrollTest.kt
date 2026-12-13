package de.opennoodle.gallery.ui.timeline.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CardScrollTest {
  private val head = 400f
  private val foot = 300f
  private var width = PHONE_WIDTH
  private val scroll = CardScroll { index, columns -> CardPlaces.months(index, PHONE, width, columns, head) }
  private val index = OverviewIndex.of(months())

  private fun show(index: OverviewIndex? = this.index, columns: Int = 1, viewport: Float = 2400f, anchor: CardAnchor? = null, position: Int = -1) =
    scroll.show(index, columns, PHONE.mostColumns(width), viewport, head, foot, anchor, position)

  private fun rest() = repeat(400) { scroll.step(.016f, false) }

  private fun onScreen(key: Int): Float = scroll.places!!.cards.first { it.key == key }.y - scroll.y

  @Test fun `it opens at the top`() {
    show()
    assertEquals(0f, scroll.y, 0f)
    assertEquals(2025 * 12 + 11, scroll.first()!!.key)
  }

  @Test fun `it opens at a photo, its card under the header`() {
    val month = index.months[40]
    show(position = month.start + 1)
    assertEquals(month.month, scroll.first()!!.key)
    assertEquals(head, onScreen(month.month), 1f)
  }

  @Test fun `the first month of a year opens with the year's heading`() {
    val month = index.months[index.monthsOf(3).first]
    show(position = month.start)
    assertEquals(head, onScreen(-1 - month.year), 1f)
    assertEquals(month.month, scroll.first()!!.key)
  }

  @Test fun `what was left is found again where it was, also in another window`() {
    show(position = index.months[70].start)
    scroll.moveTo(scroll.y + 133f)
    val anchor = scroll.anchor()!!
    val again = CardScroll { i, columns -> CardPlaces.months(i, PHONE, width, columns, head) }
    again.show(index, 1, 2, 1500f, head, foot, anchor, 0)
    assertEquals(anchor.key, again.first()!!.key)
    assertEquals(anchor.offset, again.anchor()!!.offset, 1f)
  }

  @Test fun `turned, the card that is read stays`() {
    show(position = index.months[90].start)
    scroll.moveTo(scroll.y + 41f)
    val before = scroll.anchor()!!
    width = 2400f
    show(columns = 4, viewport = 1080f)
    assertEquals(before.offset, onScreen(before.key) - head, 1f)
    // And back, although with four in a row another card is the first one.
    assertEquals(before, scroll.anchor())
    width = PHONE_WIDTH
    show()
    assertEquals(before.key, scroll.first()!!.key)
    assertEquals(before.offset, onScreen(before.key) - head, 1f)
    scroll.moveTo(scroll.y + 900f)
    assertEquals(scroll.first()!!.key, scroll.anchor()!!.key)
  }

  @Test fun `photos that come in above leave the card where it is`() {
    show(position = index.months[30].start)
    scroll.moveTo(scroll.y + 88f)
    val key = scroll.first()!!.key
    val at = onScreen(key)
    val more = OverviewIndex.of(months(2026, 2012))
    show(more)
    assertEquals(at, onScreen(key), .5f)
  }

  @Test fun `at the top it stays there, for a month that is new`() {
    show(OverviewIndex.of(months(2025, 2012)))
    show(OverviewIndex.of(months(2026, 2012)))
    assertEquals(0f, scroll.y, 0f)
    assertEquals(2026, scroll.first()!!.span.year)
  }

  @Test fun `a month that is gone gives way to the next one`() {
    show(position = index.months[30].start)
    val gone = scroll.first()!!.span
    show(OverviewIndex.of(months { year, month -> if (year * 12 + month - 1 == gone.month) 0 else 5 }))
    assertEquals(gone.month - 1, scroll.first()!!.key)
  }

  @Test fun `everything gone and back begins at the top`() {
    show(position = index.months[30].start)
    show(OverviewIndex.of(listOf(IntArray(0))))
    assertEquals(0f, scroll.y, 0f)
    assertFalse(scroll.hasCards)
    show()
    assertTrue(scroll.hasCards)
  }

  @Test fun `it does not scroll past its ends, and a short list not at all`() {
    show()
    assertEquals(0f, scroll.moveTo(-50f), 0f)
    scroll.moveTo(1e9f)
    assertEquals(scroll.most, scroll.y, 0f)
    assertEquals(1f, scroll.fraction, 0f)
    show(OverviewIndex.of(months(2025, 2025) { _, month -> if (month < 3) 4 else 0 }))
    assertEquals(0f, scroll.most, 0f)
    assertEquals(0f, scroll.fraction, 0f)
  }

  @Test fun `at the end the last card is still one to read`() {
    show()
    scroll.moveTo(1e9f)
    assertNotNull(scroll.first())
  }

  // ---- two fingers

  @Test fun `fingers that close in make one more column, the card under them stays`() {
    width = 2400f
    for (x in listOf(200f, 900f, 2000f)) for (column in 1..4) {
      show(columns = column, position = index.months[60].start)
      val y = 1200f
      val hit = scroll.at(x, y)!!
      val at = onScreen(hit.key)
      scroll.beginPinch()
      assertFalse(scroll.pinch(.9f, x, y, true))
      assertTrue(scroll.pinch(.85f, x, y, true))
      assertEquals(column + 1, scroll.columns)
      assertEquals(at, onScreen(hit.key), 1f)
      scroll.endPinch()
      rest()
    }
  }

  @Test fun `apart for more, where the owner wants it so`() {
    show()
    scroll.beginPinch()
    assertTrue(scroll.pinch(1.3f, 500f, 900f, togetherForMore = false))
    assertEquals(2, scroll.columns)
    assertTrue(scroll.pinch(.7f, 500f, 900f, togetherForMore = false))
    assertEquals(1, scroll.columns)
  }

  @Test fun `one step at a time, between one column and the most`() {
    show()
    scroll.beginPinch()
    assertFalse(scroll.pinch(3f, 500f, 900f, true))
    assertTrue(scroll.pinch(.01f, 500f, 900f, true))
    assertEquals(2, scroll.columns)
    for (k in 0 until 20) scroll.pinch(.5f, 500f, 900f, true)
    assertEquals(scroll.mostColumns, scroll.columns)
  }

  @Test fun `a step goes on from the size on the screen and settles at one`() {
    show()
    scroll.beginPinch()
    scroll.pinch(.81f, 500f, 900f, true)
    val pulled = scroll.zoom
    assertTrue(pulled < 1f && pulled > .85f)
    scroll.pinch(.95f, 500f, 900f, true)
    // Cards are half as wide now and drawn twice as large, less what the fingers gave: no jump.
    assertEquals(1.7f, scroll.zoom, .1f)
    assertTrue(scroll.isSliding)
    scroll.endPinch()
    rest()
    assertEquals(1f, scroll.zoom, 0f)
    assertFalse(scroll.isMoving)
    assertTrue(scroll.fromX(3).isNaN())
  }

  @Test fun `the give of the fingers is let go without a step`() {
    show()
    scroll.beginPinch()
    scroll.pinch(.85f, 500f, 900f, true)
    scroll.endPinch()
    assertTrue(scroll.isMoving)
    rest()
    assertEquals(1f, scroll.zoom, 0f)
    assertEquals(1, scroll.columns)
  }

  @Test fun `cards know where they were, those that were not there nothing`() {
    show(position = index.months[60].start)
    val card = scroll.first()!!
    val was = card.y - scroll.y
    scroll.changeTo(2, 1080f)
    val now = scroll.places!!.indexOf(card.key)
    assertEquals(card.x, scroll.fromX(now), 0f)
    assertEquals(was, scroll.fromY(now), .5f)
    assertTrue(scroll.fromX(0).isNaN())
  }

  @Test fun `reduced motion is there at once`() {
    show()
    scroll.changeTo(2, 1080f)
    scroll.step(.016f, true)
    assertFalse(scroll.isMoving)
    assertEquals(1f, scroll.zoom, 0f)
  }

  @Test fun `in the mirrored page the card under the finger is the one that is seen there`() {
    show(columns = 2, position = index.months[60].start)
    val right = scroll.at(1080f - 200f, 1200f)!!
    val at = onScreen(right.key)
    scroll.beginPinch()
    scroll.pinch(.7f, 200f, 1200f, true, rtlWidth = 1080f)
    assertEquals(at, onScreen(right.key), 1f)
  }

  @Test fun `a column of a window that became too narrow for it is not kept`() {
    show(columns = 1)
    assertFalse(scroll.changeTo(1, 1080f))
    assertTrue(scroll.changeTo(99, 1080f))
    assertEquals(scroll.mostColumns, scroll.columns)
    assertTrue(abs(scroll.y) >= 0f)
  }
}
