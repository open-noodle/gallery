package de.opennoodle.gallery.feature.photos

import de.opennoodle.gallery.ui.timeline.DateWords
import de.opennoodle.gallery.ui.timeline.Levels
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * Given the photos on screen, when the title says their time:
 * - at a level whose photos carry month or year chips, then it says nothing;
 * - with day headings, then the month of the top photo over its year, however many months are on screen;
 * - else, as before, the time from the top photo to the bottom one.
 */
class TitleDatesTest {
  private val words = object : DateWords {
    override fun day(date: LocalDate) = "${date.dayOfMonth} ${month(date)}"
    override fun days(from: LocalDate, to: LocalDate) = "${from.dayOfMonth}–${to.dayOfMonth} ${month(to)}"
    override fun weekdayAndYear(date: LocalDate) = "${date.dayOfWeek}, ${date.year}"
    override fun month(date: LocalDate) = date.month.name.lowercase()
    override fun shortMonth(date: LocalDate) = month(date).take(3)
    override fun months(from: LocalDate, to: LocalDate) = "${shortMonth(from)}–${shortMonth(to)}"
    override fun shortDay(date: LocalDate) = "${date.dayOfMonth} ${shortMonth(date)}"
    override fun year(date: LocalDate) = "${date.year}"
    override fun monthAndYear(date: LocalDate) = "${month(date)} ${date.year}"
    override fun heading(date: LocalDate, thisYear: Int) = day(date)
    override fun full(date: LocalDate) = date.toString()
    override fun range(from: String, to: String) = "$from – $to"
    override fun count(number: Int) = "$number"
  }

  private fun day(text: String) = LocalDate.parse(text).toEpochDay().toInt()

  @Test
  fun `far out the photos say the dates and the title nothing`() {
    for (level in Levels.PAGED..Levels.last) {
      for (headings in listOf(false, true)) {
        val said = titleDates(day("2024-10-04"), day("2023-02-01"), level, headings, words)
        assertEquals("level $level", "", said.line)
        assertEquals("level $level", "", said.under)
      }
    }
  }

  @Test
  fun `with day headings it is the top photo's month over its year`() {
    for (level in 0 until Levels.PAGED) {
      val said = titleDates(day("2024-10-04"), day("2024-08-20"), level, dayHeadings = true, words)
      assertEquals("october", said.line)
      assertEquals("2024", said.under)
    }
  }

  @Test
  fun `without them the time from top to bottom, as before`() {
    val said = titleDates(day("2024-10-04"), day("2024-10-02"), Levels.START, dayHeadings = false, words)
    assertEquals("2–4 october", said.line)
    assertEquals("2024", said.under)
  }
}
