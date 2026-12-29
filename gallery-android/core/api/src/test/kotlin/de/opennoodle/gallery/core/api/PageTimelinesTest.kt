package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AssetRef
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

/** A search shown on the page it was started on, and nowhere else. */
@OptIn(ExperimentalCoroutinesApi::class)
class PageTimelinesTest {
  private class Source(vararg rows: Long, override val scope: TimelineScope = TimelineScope.Main()) : TimelineSource {
    override val capabilities = emptySet<TimelineCapability>()
    override val state = MutableStateFlow<TimelineState>(
      TimelineState.Ready(IndexSnapshot(1, rows.size, null, rows, IntArray(rows.size), IntArray(rows.size), IntArray(rows.size), IntArray(if (rows.isEmpty()) 0 else 1))),
    )
    override val changes = emptyFlow<RowChange>()
    override suspend fun details(rows: Collection<RowKey>) = emptyList<AssetDetails>()
    override fun refresh() = Unit
  }

  private class Port(val made: MutableList<Source> = mutableListOf()) : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource = Source(1, 2, scope = scope).also { made += it }
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private class Grid(var at: TimelineAnchor?) : GridPlace {
    val shown = mutableListOf<TimelineAnchor>()
    override var wasMoved = false
    override fun position() = at
    override fun show(anchor: TimelineAnchor) {
      shown += anchor
      wasMoved = false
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
    assertEquals("the answer from its top, then where it stood before the search, not since", listOf(TimelineAnchor(RowKey(0, 7), 0, TimelineAnchor.UNDER_HEADER), at), grid.shown)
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

  /**
   * Given a page scrolled to a photo, when one answer after another is shown there, then each opens at the place it was given, and the
   * place asked for the next one stays that photo until the user scrolls; at the very top there is none.
   */
  @Test
  fun `the place the answers open at is kept until the user scrolls`() = runTest {
    val pages = PageTimelines(Port(), backgroundScope)
    pages.of(4).open(TimelineScope.Main())!!
    val at = TimelineAnchor(RowKey(0, 2), 19_000, 40)
    val grid = Grid(at)
    pages.attach(4, grid)
    assertEquals(at, pages.placeOn(4)!!.anchor)
    val found = TimelineAnchor(RowKey(0, 8), 18_990, TimelineAnchor.UNDER_HEADER)
    pages.show(4, Source(7, 8, 9), at = found)
    assertEquals(listOf(found), grid.shown)
    grid.at = found
    assertEquals("not where this answer had to go", at, pages.placeOn(4)!!.anchor)
    pages.show(4, Source())
    grid.at = null
    assertEquals("an empty answer loses nothing", at, pages.placeOn(4)!!.anchor)
    val scrolled = TimelineAnchor(RowKey(0, 9), 18_000, 12)
    pages.show(4, Source(7, 8, 9), at = found)
    grid.at = scrolled
    grid.wasMoved = true
    assertEquals(scrolled, pages.placeOn(4)!!.anchor)
    pages.show(4, Source(7), at = null)
    grid.at = TimelineAnchor(RowKey(0, 7), 0, TimelineAnchor.UNDER_HEADER)
    grid.wasMoved = true
    assertNull("the very top stays the top", pages.placeOn(4))
    pages.show(4, null)
    assertEquals("the page itself, where it stood before the first", at, grid.shown.last())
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

  private fun photo(row: RowKey, remote: RemoteId, name: String = "", width: Int? = null, height: Int? = null, favorite: Boolean = false) = AssetDetails(
    AssetRef(row, remote), null, AssetKind.Image, name, 1, 2, width, height, null, favorite, false, null, false, false, AssetVisibility.Timeline,
    null, null, null, null, null, null, 0,
  )

  /** A server's answer: its rows are the photos' ids. */
  private class Answer(private val photos: List<AssetDetails>) : TimelineSource by Source() {
    override suspend fun details(rows: Collection<RowKey>) = photos.filter { it.ref.row in rows }
  }

  /** What was synced, by the rows of the database, and what was asked of it. */
  private class Synced(private val photos: List<AssetDetails>) : TimelinePort {
    val asked = mutableListOf<RemoteId>()
    var open = 0
    override fun open(scope: TimelineScope): TimelineSource = object : TimelineSource by Source() {
      init {
        open++
      }

      override val scope = scope
      override suspend fun details(rows: Collection<RowKey>) =
        photos.filter { it.ref.row in rows && (scope as? TimelineScope.RemoteAssets)?.assets?.contains(it.ref.remote) != false }

      override fun close() {
        open--
      }
    }

    override suspend fun rowOf(asset: RemoteId): RowKey? {
      asked += asset
      return photos.firstOrNull { it.ref.remote == asset }?.ref?.row
    }
  }

  private val here = RemoteId(9, 1)
  private val elsewhere = RemoteId(9, 2)
  private val whole = RemoteId(9, 3)
  private fun answered(id: RemoteId) = RowKey(id.high, id.low)

  /** Months of a search come without names and sizes (`/timeline/bucket`); the details sheet showed neither. */
  @Test
  fun `the viewer of a searched page has the names and sizes the answer left out, from what was synced`() = runTest {
    val port = Synced(listOf(photo(RowKey(0, 5), here, "IMG_0001.jpg", 3000, 2000), photo(RowKey(0, 6), whole, "other.jpg", 1, 1)))
    val pages = PageTimelines(port, backgroundScope)
    pages.of(4).open(TimelineScope.Main())
    val answer = Answer(
      listOf(photo(answered(here), here, favorite = true), photo(answered(elsewhere), elsewhere), photo(answered(whole), whole, "said.jpg", 40, 30)),
    )
    pages.show(4, answer)
    val viewed = pages.viewing().open(TimelineScope.Main())!!
    val shown = viewed.details(listOf(here, elsewhere, whole).map(::answered))
    assertEquals(listOf("IMG_0001.jpg", "", "said.jpg"), shown.map { it.name })
    assertEquals(listOf(3000 to 2000, null to null, 40 to 30), shown.map { it.width to it.height })
    assertEquals("the rows stay the answer's, which the viewer pages through", listOf(here, elsewhere, whole).map(::answered), shown.map { it.ref.row })
    assertEquals("and so does all else it said", listOf(true, false, false), shown.map { it.isFavorite })
    assertEquals("one that is whole is not looked up", listOf(here, elsewhere), port.asked)
    assertEquals("only the page's own is still open", 1, port.open)
  }

  /** Smart and metadata searches name their photos, without a size. */
  @Test
  fun `a name the answer has stays where only the size is missing`() = runTest {
    val pages = PageTimelines(Synced(listOf(photo(RowKey(0, 5), here, "synced.jpg", 3000, 2000))), backgroundScope)
    pages.of(4).open(TimelineScope.Main())
    pages.show(4, Answer(listOf(photo(answered(here), here, "said.jpg"))))
    val shown = pages.viewing().open(TimelineScope.Main())!!.details(listOf(answered(here))).single()
    assertEquals("said.jpg", shown.name)
    assertEquals(3000 to 2000, shown.width to shown.height)
  }

  @Test
  fun `a searched page is found by its scope while its own timeline is closed and opened again`() = runTest {
    val pages = PageTimelines(Port(), backgroundScope)
    val trip = TimelineScope.Album(RemoteId(1, 1))
    val album = pages.of(4).open(trip)!!
    val answer = Source(7, 8)
    pages.show(4, answer)
    album.close()
    assertSame("the window that drew the page is gone", answer, pages.shownFor(trip))
    assertNull("another album", pages.shownFor(TimelineScope.Album(RemoteId(1, 2))))
    val again = pages.of(4).open(trip)!!
    assertSame("the next window's", answer, pages.shownFor(trip))
    again.close()
    pages.show(4, null)
    assertNull("the search ended", pages.shownFor(trip))
  }

  @Test
  fun `a page searched before it opens its photos is found by their scope once it has opened them`() = runTest {
    val pages = PageTimelines(Port(), backgroundScope)
    val trip = TimelineScope.Album(RemoteId(1, 1))
    val answer = Source(7)
    pages.show(4, answer, TimelineAnchor(RowKey(0, 1), 5, 0))
    pages.of(4).open(trip)!!.close()
    assertSame(answer, pages.shownFor(trip))
  }
}
