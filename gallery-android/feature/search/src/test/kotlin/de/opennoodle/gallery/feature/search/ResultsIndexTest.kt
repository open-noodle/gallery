package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.rest.search.Results
import de.opennoodle.gallery.core.rest.search.ResultsSource
import de.opennoodle.gallery.core.rest.search.SearchBucket
import de.opennoodle.gallery.core.rest.search.SearchHit
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ResultsIndexTest {
  private fun hit(n: Int, day: LocalDate, video: Boolean = false, favorite: Boolean = false) = SearchHit(
    UUID(0x1000L + n, n.toLong()).toString(), null, video, day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), favorite, null, null, null, "timeline", 1f,
  )

  private val june = (1..3).map { hit(it, LocalDate.of(2024, 6, 10 - it)) }
  private val may = (4..5).map { hit(it, LocalDate.of(2024, 5, 3), video = it == 4, favorite = it == 5) }
  private val browse = Results(source = ResultsSource.Timeline, buckets = listOf(SearchBucket("2024-06-01", 3), SearchBucket("2024-05-01", 2), SearchBucket("2024-04-01", 7)), total = 12, forState = SearchState(), round = 1)

  @Test
  fun `the whole answer is there at once, its months read first, then where the grid asks`() = runTest {
    val asked = mutableListOf<String>()
    val index = ResultsIndex(browse, CoroutineScope(StandardTestDispatcher(testScheduler))) { month ->
      asked += month
      when (month) {
        "2024-06-01" -> june
        "2024-05-01" -> may
        else -> emptyList()
      }
    }
    assertEquals(12, index.snapshot.value!!.size)
    advanceUntilIdle()
    assertEquals(listOf("2024-06-01", "2024-05-01"), asked)
    val shown = index.snapshot.value!!
    assertEquals("the read months, then April's stand-ins", 3 + 2 + 7, shown.size)
    assertEquals(june.map { ResultsIndex.keyOf(it) }, (0 until 3).map(shown::key))
    assertEquals(LocalDate.of(2024, 6, 9).toEpochDay().toInt(), shown.days[0])
    assertEquals(TileFlags.ON_SERVER or TileFlags.VIDEO, shown.flags[3])
    assertEquals(TileFlags.ON_SERVER or TileFlags.FAVORITE, shown.flags[4])
    assertEquals("a stand-in sits on its month's first day", LocalDate.of(2024, 4, 1).toEpochDay().toInt(), shown.days[5])
    assertTrue(index.details(listOf(shown.key(5))).isEmpty())
    advanceUntilIdle()
    assertEquals("asking for a stand-in reads its month", "2024-04-01", asked.last())
    assertEquals(5, index.snapshot.value!!.size)
    assertEquals(june[0].id, index.idOf(shown.key(0)).toString())
    assertEquals("what the viewer swipes through: the read photos in order", (june + may).map { it.id }, index.shownIds().map { "$it" }.take(5))
    assertEquals(june[0].id, index.details(listOf(shown.key(0))).single().ref.remote.toString())
  }

  @Test
  fun `a month is read only where the grid asks for it, so reading one does not read the rest one after another`() = runTest {
    val asked = mutableListOf<String>()
    val many = browse.copy(buckets = (1..9).map { SearchBucket("2024-0$it-01", 3) }.reversed())
    val index = ResultsIndex(many, CoroutineScope(StandardTestDispatcher(testScheduler))) { month -> asked += month; emptyList() }
    advanceUntilIdle()
    val first = asked.toList()
    val shown = index.snapshot.value!!
    // A stand-in of the fifth month.
    val fifth = (0 until shown.size).first { shown.key(it).high == ResultsIndex.STAND_IN && (shown.key(it).low ushr 32).toInt() == 4 }
    index.details(listOf(shown.key(fifth)))
    advanceUntilIdle()
    assertEquals(first + "2024-05-01", asked)
  }

  @Test
  fun `a ranked answer has no days, and pages of it only add`() = runTest {
    val first = Results(source = ResultsSource.Smart, hits = june, nextPage = 2, order = SearchOrder.Relevance, forState = SearchState().submit("x"), round = 4)
    val index = ResultsIndex(first, CoroutineScope(StandardTestDispatcher(testScheduler))) { error("no months") }
    assertTrue(index.isRanked)
    assertTrue(index.snapshot.value!!.days.all { it == 0 })
    assertEquals(1, index.snapshot.value!!.sectionStarts.size)
    index.page(first.copy(hits = june + may, nextPage = null))
    assertEquals(5, index.snapshot.value!!.size)
    index.page(first.copy(round = 5, hits = may))
    assertEquals("another round is another index", 5, index.snapshot.value!!.size)
  }

  @Test
  fun `oldest first and by upload say so to the grid`() = runTest {
    val oldest = ResultsIndex(browse.copy(order = SearchOrder.Oldest, buckets = emptyList()), CoroutineScope(StandardTestDispatcher(testScheduler))) { emptyList() }
    assertEquals(TimelineOrder.OldestFirst, oldest.snapshot.value!!.order)
    val added = ResultsIndex(browse.copy(byUpload = true, buckets = emptyList()), CoroutineScope(StandardTestDispatcher(testScheduler))) { emptyList() }
    assertEquals(TimelineOrder.LastAddedFirst, added.snapshot.value!!.order)
  }
}
