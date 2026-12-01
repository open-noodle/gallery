package de.opennoodle.gallery.ui.timeline.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPlacesTest {
  private val index = OverviewIndex.of(months(2025, 2012) { year, month -> if ((year + month) % 5 == 0) 0 else 4 })
  private val head = 400f

  private fun months(columns: Int) = CardPlaces.months(index, PHONE, PHONE_WIDTH, columns, head)
  private fun years(columns: Int) = CardPlaces.years(index, PHONE, PHONE_WIDTH, columns, head)

  @Test fun `cards do not overlap, fill their rows and begin below the header`() {
    for (columns in 1..6) for (places in listOf(months(columns), years(columns))) {
      assertEquals(head, places.cards.first().y, 0f)
      for (a in places.cards) {
        assertTrue(a.x >= PHONE.side - .5f && a.x + a.w <= PHONE.side + PHONE_WIDTH + .5f)
        assertTrue(a.end <= places.bottom + .01f)
      }
      for ((a, b) in places.cards.toList().zipWithNext()) {
        if (a.y == b.y) assertTrue(b.x >= a.x + a.w + PHONE.gap - .5f) else assertTrue(b.y >= a.end + PHONE.gap - .5f)
      }
    }
  }

  @Test fun `every month of a density is as high as every other`() {
    for (columns in 1..6) assertEquals(1, months(columns).cards.filter { !it.isHeading }.map { it.h }.distinct().size)
  }

  @Test fun `a year's heading stands over its first month, and only there`() {
    val places = months(3)
    val headings = places.cards.withIndex().filter { it.value.isHeading }
    assertEquals(index.years.size, headings.size)
    for ((k, heading) in headings) {
      assertEquals(heading.span.year, places.cards[k + 1].span.year)
      assertEquals(PHONE.side, places.cards[k + 1].x, 0f)
      assertTrue(k == 0 || places.cards[k - 1].span.year != heading.span.year)
    }
  }

  @Test fun `a photo is found in its card and in no heading`() {
    val places = months(2)
    for (i in 0 until index.snapshot.size) {
      val card = places.cards[places.indexOfPhoto(i)]
      assertFalse(card.isHeading)
      assertTrue(i in card.span)
    }
    assertEquals(-1, places.indexOfPhoto(index.snapshot.size))
  }

  @Test fun `what is below a place is found without looking at everything`() {
    val places = months(3)
    for (y in 0..places.bottom.toInt() step 37) assertEquals(places.cards.count { it.end <= y }, places.firstEndingAfter(y.toFloat()))
  }

  @Test fun `keys are dates, so they are the same when the list changes`() {
    val one = OverviewIndex.of(months(2025, 2020) { _, _ -> 5 })
    val other = OverviewIndex.of(months(2025, 2020) { _, _ -> 9 })
    fun keys(index: OverviewIndex) = CardPlaces.months(index, PHONE, PHONE_WIDTH, 1, 0f).cards.map { it.key }
    assertEquals(keys(one), keys(other))
    assertEquals(keys(one).size, keys(one).distinct().size)
  }

  @Test fun `a phone has one year in a row, a tablet lying down as many as it may`() {
    assertEquals(1, PHONE.yearColumns(PHONE_WIDTH, 3))
    val tablet = CardSizes(2f, 1f)
    assertEquals(2, tablet.yearColumns(776 * 2f, 3))
    assertEquals(3, tablet.yearColumns(1256 * 2f, 3))
    assertEquals(2, tablet.yearColumns(1256 * 2f, 2))
    assertEquals(1, tablet.yearColumns(100f, 3))
  }

  @Test fun `cards grow with the font`() {
    val large = CardSizes(2.625f, 2f)
    for (width in listOf(150f, 400f, 700f)) {
      assertTrue(large.year(width * 2.625f) > PHONE.year(width * 2.625f))
      assertTrue(large.month(width * 2.625f) > PHONE.month(width * 2.625f))
    }
  }
}
