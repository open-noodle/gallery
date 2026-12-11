package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.ui.timeline.GridMetrics
import de.opennoodle.gallery.ui.timeline.GridModel
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * A browse answer in the page's grid at the dense levels, as the grid takes each snapshot (`GridModel.swap`): months read under the
 * rows on screen while it is scrolled, also while the server's library grows under it (a sync or a backup running), as on the owner's
 * tablet (2026-12-06), where the grid jumped and its sections were drawn over each other.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ResultsGridTest {
  /** A phone: 1080 × 2400 px at 2.625. */
  private val phone = GridMetrics(1080, 2400, 2.625f, topInset = 80f, bottomInset = 60f, head = 220f, foot = 315f)

  private val months = (0 until 24).map { LocalDate.of(2024, 12, 1).minusMonths(it.toLong()) }

  private fun hit(month: Int, n: Int): SearchHit {
    val day = months[month].plusDays((n % 27).toLong())
    val noon = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + 12 * 3_600_000L
    return SearchHit(UUID(0x2000L + month, n.toLong()).toString(), null, false, noon, false, null, null, null, "timeline", 1f, takenAt = noon)
  }

  /** The server: each month's photos, newest day first; [grown] more in a month than its bucket said, as when it grew since. */
  private inner class Library(val count: Int, val grown: Map<Int, Int> = emptyMap()) {
    val reads = ConcurrentHashMap<String, AtomicInteger>()
    val results = Results(
      source = ResultsSource.Timeline, buckets = months.map { SearchBucket("$it", count) }, total = count * months.size,
      forState = SearchState().place(PlacePick("Japan")), round = 1,
    )

    fun photos(m: Int) = List(count + (grown[m] ?: 0)) { hit(m, it) }.sortedByDescending { it.localTime }

    fun month(text: String): List<SearchHit> {
      reads.getOrPut(text) { AtomicInteger() }.incrementAndGet()
      return photos(months.indexOf(LocalDate.parse(text.take(10))))
    }
  }

  private class Grid {
    val model = GridModel()
    var shown: IndexSnapshot? = null

    fun take(next: IndexSnapshot) {
      if (shown == null) model.show(next) else model.swap(next)
      shown = next
    }
  }

  private fun TestScope.open(library: Library, level: Int): Triple<ResultsIndex, Grid, CoroutineScope> {
    val work = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val index = ResultsIndex(library.results, work, TimelineScope.Other(ResultsIndex.SEARCH, ""), ZoneOffset.UTC) { library.month(it) }
    advanceUntilIdle()
    val grid = Grid()
    grid.model.resize(phone)
    grid.model.restyle(GridStyle(dayHeadings = true))
    grid.take(index.snapshot!!)
    grid.model.snapTo(level)
    return Triple(index, grid, work)
  }

  /** The photo just under the header, and where its row is on screen. */
  private fun Grid.top(): Pair<RowKey, Double> {
    val position = model.topPosition()
    return shown!!.key(position) to model.layout().top(position) - model.scroll
  }

  /** The rows the grid shows, as its pictures ask for them: their months are read. */
  private suspend fun Grid.ask(index: ResultsIndex) {
    val snapshot = shown!!
    val first = model.topPosition()
    val last = model.bottomPosition()
    index.details((first..last).map(snapshot::key))
  }

  /** No section's rows reach into the next one's. */
  private fun Grid.assertNoOverlap() {
    val layout = model.layout()
    for (s in 0 until layout.sections - 1) {
      val end = layout.tops[s] + layout.header + layout.rows(s) * layout.pitch
      assertTrue("section $s ends at $end, past where ${s + 1} begins, ${layout.tops[s + 1]}", end <= layout.tops[s + 1] + 1)
    }
  }

  /**
   * Given a browse answer of 24 months at each dense level, its grid resting in the middle of a month still made of stand-ins, when
   * that month is read (its photos replace the stand-ins, a new snapshot, a swap), then the photo in that place stays where it was on
   * screen: the grid does not jump to the month after it. When the server's month holds more than its bucket said (the library grew
   * meanwhile), the rows above stay too and the extra ones go below.
   */
  @Test
  fun `a month read under the screen keeps the rows on screen where they were, also when it holds more than its bucket said`() = runTest {
    for (level in Levels.PAGED..Levels.last) for (grows in listOf(0, 9)) {
      // Long enough to scroll at the furthest level too.
      val library = Library(200, grown = mapOf(11 to grows))
      val (index, grid, work) = open(library, level)
      // Part-way into month 11, which nobody has read.
      grid.model.jumpTo(11 * 200 + 100)
      grid.model.scrollTo(grid.model.scroll + 7.0)
      assertTrue("level $level scrolls", grid.model.scroll > 7.0)
      val position = grid.model.topPosition()
      val (row, y) = grid.top()
      assertEquals("a stand-in", ResultsIndex.STAND_IN, row.high)
      val slot = (row.low and 0xFFFFFFFFL).toInt()
      index.details(listOf(row))
      advanceUntilIdle()
      grid.take(index.snapshot!!)
      val (now, at) = grid.top()
      val case = "level $level, grown $grows"
      assertTrue("$case: moved ${at - y} px on screen", abs(at - y) < 1.0)
      assertEquals("$case: the same place", position, grid.model.topPosition())
      assertEquals("$case: the photo that took the stand-in's place", ResultsIndex.keyOf(library.photos(11)[slot]), now)
      grid.assertNoOverlap()
      work.cancel()
    }
  }

  /**
   * Given the grid flung through all 24 months at the furthest level, and the server growing by a few photos in each month as it is
   * read, when every snapshot is taken as it comes, then no section overlaps another in any of them, and each month is read once.
   */
  @Test
  fun `scrolled through every month while the library grows, sections never overlap and each month is read once`() = runTest {
    val library = Library(40, grown = (0 until 24).associateWith { it % 4 })
    val (index, grid, work) = open(library, Levels.last - 1)
    var taken = 0
    while (true) {
      grid.ask(index)
      advanceUntilIdle()
      val next = index.snapshot!!
      if (next !== grid.shown) {
        grid.take(next)
        taken++
      }
      grid.assertNoOverlap()
      val before = grid.model.scroll
      grid.model.scrollTo(before + phone.height * .8)
      if (grid.model.scroll == before) break
    }
    grid.ask(index)
    advanceUntilIdle()
    assertTrue("months read more than once: ${library.reads.filterValues { it.get() > 1 }.keys}", library.reads.values.all { it.get() == 1 })
    assertTrue("a snapshot per month read at most: $taken", taken <= months.size)
    work.cancel()
  }
}
