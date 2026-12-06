package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page's grid handed a search in place of its own photos (search spec D1, the seam of slice 21b). */
@OptIn(ExperimentalCoroutinesApi::class)
class PageTimelineTest {
  private class Source(val name: String, override val scope: TimelineScope = TimelineScope.Main()) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes = kotlinx.coroutines.flow.emptyFlow<RowChange>()
    var refreshed = 0
    var closed = false

    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = rows.map { row ->
      AssetDetails(
        AssetRef(row, RemoteId(1, row.low)), null, AssetKind.Image, name, 0, null, null, null, null, false, false, null, false, false, null, null, null,
        null, null, null, null, 0,
      )
    }

    override fun refresh() {
      refreshed++
    }

    override fun close() {
      closed = true
    }

    fun show(vararg rows: Long) {
      state.value = TimelineState.Ready(IndexSnapshot(rows.size.toLong(), rows.size, null, rows, IntArray(rows.size), IntArray(rows.size), IntArray(rows.size), IntArray(if (rows.isEmpty()) 0 else 1)))
    }
  }

  private fun TimelineState.rows() = (this as TimelineState.Ready).snapshot.let { s -> (0 until s.size).map { s.keyLow(it) } }

  @Test
  fun `the page's photos stay until the search has its first answer, and come back when it ends`() = runTest {
    val own = Source("page").apply { show(1, 2, 3) }
    val page = PageTimeline(own, backgroundScope)
    backgroundScope.launch { page.state.collect {} }
    runCurrent()
    assertEquals(listOf(1L, 2L, 3L), page.state.value.rows())
    val search = Source("search", TimelineScope.Other("search", ""))
    page.show(search)
    runCurrent()
    assertEquals("asked, not answered: the page's photos stay", listOf(1L, 2L, 3L), page.state.value.rows())
    assertEquals("their pictures are the page's", "page", page.details(listOf(RowKey(0, 1))).single().name)
    search.show(7, 8)
    runCurrent()
    assertEquals(listOf(7L, 8L), page.state.value.rows())
    assertEquals("search", page.details(listOf(RowKey(0, 7))).single().name)
    assertSame(search, page.instead.value)
    assertEquals(TimelineScope.Main(), page.scope)
    page.refresh()
    assertEquals(1, search.refreshed)
    page.show(null)
    runCurrent()
    assertEquals(listOf(1L, 2L, 3L), page.state.value.rows())
    assertNull(page.instead.value)
    page.close()
    assertTrue(own.closed)
    assertTrue("a search shown here is closed by whoever opened it", !search.closed)
  }

  @Test
  fun `a search's last answer stays while the next is asked`() = runTest {
    val own = Source("page").apply { show(1) }
    val page = PageTimeline(own, backgroundScope)
    backgroundScope.launch { page.state.collect {} }
    val first = Source("first").apply { show(5, 6) }
    page.show(first)
    runCurrent()
    page.show(Source("second"))
    runCurrent()
    assertEquals(listOf(5L, 6L), page.state.value.rows())
  }
}
