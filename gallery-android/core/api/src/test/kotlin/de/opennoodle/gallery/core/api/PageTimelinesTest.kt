package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** A search shown on the page it was started on, and nowhere else (search spec 4.7, slice 21b). */
@OptIn(ExperimentalCoroutinesApi::class)
class PageTimelinesTest {
  private class Source(vararg rows: Long) : TimelineSource {
    override val scope: TimelineScope = TimelineScope.Main()
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(
      TimelineState.Ready(IndexSnapshot(1, rows.size, null, rows, IntArray(rows.size), IntArray(rows.size), IntArray(rows.size), IntArray(if (rows.isEmpty()) 0 else 1))),
    )
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private class Port(val made: MutableList<Source> = mutableListOf()) : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Source(1, 2).also { made += it }
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private class Grid(var at: TimelineAnchor?) : GridPlace {
    val shown = mutableListOf<TimelineAnchor>()
    override fun position() = at
    override fun show(anchor: TimelineAnchor) {
      shown += anchor
    }
  }

  private fun TimelineSource.rows() = (state.value as TimelineState.Ready).snapshot.let { s -> (0 until s.size).map { s.keyLow(it) } }

  @Test
  fun `a search stands on its own page's photos, and the grid goes back to where it stood`() = runTest {
    val pages = PageTimelines(Port(), backgroundScope)
    val album = pages.of(4).open(TimelineScope.Album(RemoteId(1, 1)))!!
    val other = pages.of(5).open(TimelineScope.Album(RemoteId(1, 2)))!!
    backgroundScope.launch { album.state.collect {} }
    backgroundScope.launch { other.state.collect {} }
    val at = TimelineAnchor(RowKey(0, 2), 19_000, 0)
    val grid = Grid(at)
    pages.attach(4, grid)
    runCurrent()
    val search = Source(7, 8, 9)
    pages.show(4, search)
    runCurrent()
    assertEquals(listOf(7L, 8L, 9L), album.rows())
    assertEquals("another page keeps its photos", listOf(1L, 2L), other.rows())
    assertSame(search, pages.shownOn(4))
    grid.at = TimelineAnchor(RowKey(0, 9), 1, 0)
    pages.show(4, search)
    pages.show(4, null)
    runCurrent()
    assertEquals(listOf(1L, 2L), album.rows())
    assertEquals("the answer from its top, then where it stood before the search, not since", listOf(TimelineAnchor(RowKey(0, 7), 0, 0), at), grid.shown)
    assertNull(pages.shownOn(4))
  }

  @Test
  fun `a page that opens its photos again while searched shows the search, and a restored search its saved place`() = runTest {
    val pages = PageTimelines(Port(), backgroundScope)
    val search = Source(7)
    val saved = TimelineAnchor(RowKey(0, 1), 5, 0)
    pages.show(-1, search, saved)
    val photos = pages.of(-1).open(TimelineScope.Main())!!
    backgroundScope.launch { photos.state.collect {} }
    runCurrent()
    assertEquals(listOf(7L), photos.rows())
    val grid = Grid(null)
    pages.attach(-1, grid)
    pages.show(-1, null)
    assertEquals(listOf(saved), grid.shown)
  }

  @Test
  fun `a closed timeline is let go`() = runTest {
    val port = Port()
    val pages = PageTimelines(port, backgroundScope)
    val photos = pages.of(3).open(TimelineScope.Main())!!
    photos.close()
    pages.show(3, Source(9))
    assertEquals("the page's own is closed with it", 1, port.made.size)
  }
}
