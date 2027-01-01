package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tag's photos: those the server named last at once, then those it names now (iOS `NamedPhotosTests`). */
@OptIn(ExperimentalCoroutinesApi::class)
class TagTimelinesTest {
  private fun id(n: Long) = RemoteId(0, n)

  private class Photos(override val scope: TimelineScope) : TimelineSource {
    override val capabilities = setOf(TimelineCapability.Days)
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes = emptyFlow<RowChange>()
    var closed = false
    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> = emptyList()
    override fun refresh() = Unit
    override fun close() {
      closed = true
    }

    fun show() {
      val rows = (scope as TimelineScope.RemoteAssets).assets.map { it.low }.toLongArray()
      state.value = TimelineState.Ready(IndexSnapshot(1, rows.size, null, rows, IntArray(rows.size), IntArray(rows.size), IntArray(rows.size), IntArray(1)))
    }
  }

  private class Names : ServerList<List<RemoteId>>, TagLists {
    override val state = MutableStateFlow(ServerListState<List<RemoteId>>())
    var refreshed = 0
    var asked: Pair<String, List<RemoteId>>? = null
    override suspend fun refresh(): AppError? = null.also { refreshed++ }
    override suspend fun loadMore(): AppError? = null
    override suspend fun patch(change: (List<RemoteId>) -> List<RemoteId>) = Unit
    override val all: ServerList<List<TagEntry>> get() = error("not asked")
    override fun photos(tag: String, ids: List<RemoteId>) = also { asked = tag to ids }
  }

  private val names = Names()
  private val opened = ArrayList<Photos>()
  private val port = object : TimelinePort {
    override fun open(scope: TimelineScope) = Photos(scope).also { opened += it }
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  private fun TestScope.open(): TimelineSource {
    val source = TagTimelines(backgroundScope, { port }, { names }).open(TagScope("Trips/Ski", listOf(id(8), id(9))).scope)!!
    backgroundScope.launch { source.state.collect { } }
    runCurrent()
    return source
  }

  private fun TimelineSource.rows() = (state.value as TimelineState.Ready).snapshot.let { s -> (0 until s.size).map(s::keyLow) }

  @Test
  fun `the last ones stay until those named now are there`() = runTest {
    val source = open()
    assertEquals("Trips/Ski" to listOf(id(8), id(9)), names.asked)
    assertEquals(TimelineState.Loading, source.state.value)
    names.state.value = ServerListState(listOf(id(1), id(2)))
    runCurrent()
    opened.single().show()
    runCurrent()
    assertEquals(listOf(1L, 2L), source.rows())
    names.state.value = ServerListState(listOf(id(2)))
    runCurrent()
    assertEquals("read, not here yet", listOf(1L, 2L), source.rows())
    opened.last().show()
    runCurrent()
    assertEquals(listOf(2L), source.rows())
    assertTrue("what is not drawn any more is closed", opened.first().closed && !opened.last().closed)
    source.close()
    runCurrent()
    assertTrue(opened.last().closed)
  }

  @Test
  fun `without the server the last ones stay, and with none it says so and asks again`() = runTest {
    val source = open()
    names.state.value = ServerListState(error = AppError.Unreachable)
    runCurrent()
    assertTrue(source.state.value is TimelineState.Failed)
    source.refresh()
    runCurrent()
    assertEquals(1, names.refreshed)
    names.state.value = ServerListState(listOf(id(1)))
    runCurrent()
    opened.single().show()
    names.state.value = ServerListState(listOf(id(1)), error = AppError.Unreachable)
    runCurrent()
    assertEquals(listOf(1L), source.rows())
  }

  @Test
  fun `a scope says its path and ids, whatever the path holds`() {
    for (tag in listOf(TagScope("Trips/Ski, 2024", listOf(id(8), id(9))), TagScope("Ski", emptyList()), TagScope("/odd", listOf(id(1))))) assertEquals(tag, TagScope.of(tag.scope))
    assertEquals(null, TagScope.of(TimelineScope.Other("search", "a/b")))
  }
}
