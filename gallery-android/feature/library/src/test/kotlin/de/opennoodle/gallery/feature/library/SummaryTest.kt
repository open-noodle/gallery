package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SummaryTest {
  private val timelines = FakeTimelines()

  @Test
  fun `a list says how many it has and its newest, as it changes, and lets its timeline go`() = runTest(UnconfinedTestDispatcher()) {
    val seen = ArrayList<ListSummary>()
    val job = launch { timelines.summaryOf(TimelineScope.Favorites).collect { seen += it } }
    assertEquals("nothing while it is read", emptyList<ListSummary>(), seen)
    timelines.open(TimelineScope.Favorites, 3)
    timelines.open(TimelineScope.Favorites, 3)
    timelines.open(TimelineScope.Favorites, 0)
    assertEquals(listOf(3, 0), seen.map { it.count })
    assertEquals(snapshot(3).key(0), seen.first().cover?.ref?.row)
    assertEquals("the cover's own colour", snapshot(3).colors[0], seen.first().color)
    assertNull(seen.last().cover)
    job.cancel()
    assertTrue(timelines.opened.single().isClosed)
  }

  @Test
  fun `an index that cannot be read is empty, and so is a scope nothing shows`() = runTest(UnconfinedTestDispatcher()) {
    timelines.lists[TimelineScope.Trash] = TimelineState.Failed(IllegalStateException())
    assertTrue(timelines.summaryOf(TimelineScope.Trash).first().isEmpty)
    val nothing = object : de.opennoodle.gallery.core.api.TimelinePort by timelines {
      override fun open(scope: TimelineScope) = null
    }
    assertEquals(listOf(ListSummary.Empty), nothing.summaryOf(TimelineScope.Videos).take(1).toList())
  }
}
