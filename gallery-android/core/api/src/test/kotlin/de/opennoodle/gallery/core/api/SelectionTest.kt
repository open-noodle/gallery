package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.SplittableRandom
import kotlin.time.Duration.Companion.milliseconds

/** A timeline of photos by number; 10 to the day. */
@OptIn(ExperimentalCoroutinesApi::class)
class SelectionTest {
  @get:Rule val folder = TemporaryFolder()

  private class Source(override val scope: TimelineScope = TimelineScope.Main(), loadsMore: Boolean = false) : TimelineSource {
    override val capabilities = if (loadsMore) setOf(TimelineCapability.LoadsMore) else emptySet()
    override val state = MutableStateFlow<TimelineState>(TimelineState.Loading)
    override val changes: Flow<RowChange> = emptyFlow()
    private var version = 0L
    val local = HashSet<Int>()
    val liked = HashSet<Int>()
    var reads = 0
    var fails = false

    override suspend fun details(rows: Collection<RowKey>): List<AssetDetails> {
      delay(1.milliseconds)
      reads++
      check(!fails) { "the database is away" }
      val shown = (state.value as TimelineState.Ready).snapshot.let { s -> List(s.size, s::key).toSet() }
      return rows.filter { it in shown }.map { row ->
        val n = number(row)
        val ref = if (n in local) AssetRef(row, device = DeviceKey("v", "1", n.toLong())) else AssetRef(row, id("$n"))
        AssetDetails(
          ref, if (n in local) null else id(if (n % 2 == 0) "me" else "peer"), if (n % 5 == 0) AssetKind.Video else AssetKind.Image, "$n", 0, 0, 1, 1,
          null, n in liked, false, null, false, false, AssetVisibility.Timeline, null, null, null, null, null, null, 0,
        )
      }
    }

    override fun refresh() = Unit

    fun show(vararg photos: Int, successors: RowSuccessors = RowSuccessors.None): IndexSnapshot = index(++version, photos, successors).also { state.value = TimelineState.Ready(it) }
  }

  private val account = AccountKey(ME, "here")

  private fun Source.selection(test: CoroutineScope, files: SelectionFiles? = null, restored: SavedSelection? = null, fixed: Set<RowKey> = emptySet()) =
    Selection(test, this, account, files, fixed, restored)

  private fun scene(block: suspend TestScope.(CoroutineScope) -> Unit) = runTest {
    val scope = CoroutineScope(coroutineContext + Job())
    block(scope)
    scope.cancel()
  }

  private fun Selection.numbers() = save().rows.map(::number)

  @Test
  fun `photos are selected and deselected, and known a moment later`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21, 20, 10)
    val selection = source.selection(scope)
    selection.toggle(index, 1)
    selection.toggle(index, 2)
    assertEquals(2, selection.state.value.size)
    assertFalse("not read yet", selection.state.value.isComplete)
    advanceUntilIdle()
    assertTrue(selection.state.value.isComplete)
    assertEquals(listOf(21, 20), selection.state.value.facts.map { number(it.ref.row) })
    assertEquals(mapOf(id("peer") to 1, id("me") to 1), selection.state.value.owners)
    assertEquals(mapOf(AssetKind.Image to 1, AssetKind.Video to 1), selection.state.value.kinds)
    assertTrue(selection.contains(index, 1))
    selection.toggle(index, 1)
    assertFalse(selection.contains(index, 1))
    assertEquals(listOf(20), selection.numbers())
    selection.clear()
    assertTrue(selection.state.value.isEmpty)
  }

  @Test
  fun `the order of selecting is kept, for the first of a stack is its cover`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21, 20, 10)
    val selection = source.selection(scope)
    for (position in listOf(3, 0, 2)) selection.toggle(index, position)
    advanceUntilIdle()
    assertEquals(listOf(10, 30, 20), selection.state.value.facts.map { number(it.ref.row) })
  }

  @Test
  fun `a timeline that is read anew leaves the selection as it is`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21, 20, 10)
    val selection = source.selection(scope)
    selection.toggle(index, 2)
    advanceUntilIdle()
    val before = selection.state.value
    source.show(41, 40, 30, 22, 21, 20, 10)
    advanceUntilIdle()
    assertEquals(listOf(20), selection.numbers())
    assertEquals("nothing about it changed, so nothing is drawn again", before.version, selection.state.value.version)
    source.liked += 20
    source.show(41, 40, 30, 22, 21, 20)
    advanceUntilIdle()
    assertTrue("it was liked meanwhile", selection.state.value.facts.single().isFavorite)
  }

  @Test
  fun `what vanishes is let go of, and the user is told once`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21, 20, 10)
    val selection = source.selection(scope)
    selection.set(index, 0..3, true)
    advanceUntilIdle()
    source.show(30, 10)
    advanceUntilIdle()
    assertEquals(listOf(30, 10), selection.numbers())
    assertEquals(2, selection.state.value.vanished)
    source.show(10)
    advanceUntilIdle()
    assertEquals("also what came on top before anyone looked", 3, selection.state.value.vanished)
    selection.acknowledgeVanished()
    assertEquals(0, selection.state.value.vanished)
    source.show(40, 10)
    advanceUntilIdle()
    assertEquals(0, selection.state.value.vanished)
  }

  @Test
  fun `loading and failing take nothing away`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21)
    val selection = source.selection(scope)
    selection.set(index, 0..1, true)
    for (state in listOf(TimelineState.Loading, TimelineState.Failed(Exception()))) {
      source.state.value = state
      advanceUntilIdle()
      assertEquals(listOf(30, 21), selection.numbers())
    }
  }

  @Test
  fun `an upload keeps its photo selected, under the same row or the one that continues it`() = scene { scope ->
    val source = Source()
    source.local += listOf(30, 21)
    val index = source.show(30, 21, 10)
    val selection = source.selection(scope)
    selection.set(index, 0..1, true)
    advanceUntilIdle()
    assertEquals(2, selection.state.value.owners[null])
    source.local.clear()
    source.show(30, 22, 10, successors = RowSuccessors(longArrayOf(21), longArrayOf(22)))
    advanceUntilIdle()
    assertEquals(listOf(30, 22), selection.numbers())
    assertEquals("both are on the server now", listOf(id("30"), id("22")), selection.state.value.facts.map { it.ref.remote })
    assertEquals(0, selection.state.value.vanished)
  }

  @Test
  fun `what the user's own action takes away is no surprise, and what failed stays selected`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 21, 20, 10)
    val selection = source.selection(scope)
    selection.set(index, 0..2, true)
    advanceUntilIdle()
    selection.leaves(listOf(id("30"), id("21")))
    source.show(21, 20, 10)
    advanceUntilIdle()
    assertEquals("archived, as asked", 0, selection.state.value.vanished)
    selection.settled(listOf(id("30")))
    assertEquals("21 could not be", listOf(21, 20), selection.numbers())
    source.show(20, 10)
    advanceUntilIdle()
    assertEquals("later it went by itself", 1, selection.state.value.vanished)
  }

  @Test
  fun `a screen that is a snapshot behind cannot select what is gone`() = scene { scope ->
    val source = Source()
    val behind = source.show(30, 21, 20)
    val selection = source.selection(scope)
    advanceUntilIdle()
    source.show(30, 20)
    advanceUntilIdle()
    selection.toggle(behind, 1)
    assertEquals(emptyList<Int>(), selection.numbers())
    selection.toggle(behind, 2)
    assertEquals(listOf(20), selection.numbers())
  }

  @Test
  fun `a section is selected from its heading, then deselected`() = scene { scope ->
    val source = Source()
    val index = source.show(39, 38, 37, 28, 27, 15)
    val selection = source.selection(scope)
    fun state(at: Int) = selection.selected(index, index.section(at))
    assertEquals(listOf(0..2, 3..4, 5..5), (0 until 3).map(index::section))
    selection.toggle(index, 1)
    assertEquals(Selected.Some, state(0))
    assertEquals(Selected.None, state(1))
    selection.toggle(index, index.section(0))
    assertEquals(Selected.All, state(0))
    assertEquals(listOf(38, 39, 37), selection.numbers())
    selection.toggle(index, index.section(0))
    assertEquals(Selected.None, state(0))
    selection.toggle(index, index.section(2))
    assertEquals(Selected.All, state(2))
    assertEquals(listOf(15), selection.numbers())
  }

  @Test
  fun `a month is the days of it, in either order`() {
    // Days since 1970: the 31st of January, the 1st and 28th of February, the 1st of March 2024.
    val days = listOf(19783, 19781, 19754, 19753)
    val newest = days(days)
    assertEquals(listOf(0..0, 1..2, 1..2, 3..3), newest.days.indices.map(newest::month))
    val oldest = days(days.reversed(), TimelineOrder.OldestFirst)
    assertEquals(listOf(0..0, 1..2, 1..2, 3..3), oldest.days.indices.map(oldest::month))
    assertEquals("the same month of another year is another", listOf(0..0, 1..1), days(listOf(19754, 19754 - 366)).let { i -> listOf(0, 1).map(i::month) })
  }

  @Test
  fun `photos that are there already can be neither selected nor deselected`() = scene { scope ->
    val source = Source()
    val index = source.show(39, 38, 37)
    val selection = source.selection(scope, fixed = setOf(row(38)))
    selection.toggle(index, 1)
    assertEquals(emptyList<Int>(), selection.numbers())
    selection.toggle(index, index.section(0))
    assertEquals(listOf(39, 37), selection.numbers())
    assertEquals("all that can be", Selected.All, selection.selected(index, index.section(0)))
    selection.toggle(index, index.section(0))
    assertEquals(emptyList<Int>(), selection.numbers())
  }

  // Dragging

  @Test
  fun `a drag selects from where it began to where it is`() = scene { scope ->
    val source = Source()
    val index = source.show(40, 30, 20, 10)
    val selection = source.selection(scope)
    val drag = DragSelection(selection)
    drag.moveTo(index, 3)
    assertEquals("it has not begun", emptyList<Int>(), selection.numbers())
    drag.begin(index, 1)
    assertEquals(listOf(30), selection.numbers())
    drag.moveTo(index, 3)
    assertEquals(setOf(30, 20, 10), selection.numbers().toSet())
    drag.moveTo(index, 2)
    assertEquals(setOf(30, 20), selection.numbers().toSet())
    drag.moveTo(index, 0)
    assertEquals("to the other side of where it began", setOf(40, 30), selection.numbers().toSet())
    drag.moveTo(index, 99)
    assertEquals(setOf(40, 30), selection.numbers().toSet())
    drag.end()
    drag.moveTo(index, 3)
    assertEquals(setOf(40, 30), selection.numbers().toSet())
  }

  @Test
  fun `a drag over what was selected before gives it back as it was`() = scene { scope ->
    val source = Source()
    val index = source.show(40, 30, 20, 10)
    val selection = source.selection(scope)
    selection.toggle(index, 2)
    val drag = DragSelection(selection)
    drag.begin(index, 0)
    drag.moveTo(index, 3)
    assertEquals(setOf(40, 30, 20, 10), selection.numbers().toSet())
    drag.moveTo(index, 0)
    assertEquals(setOf(40, 20), selection.numbers().toSet())
    drag.moveTo(index, 3)
    drag.cancel()
    assertEquals(listOf(20), selection.numbers())
    assertFalse(drag.isActive)
  }

  @Test
  fun `a drag goes on over a new snapshot, from the photo it began on`() = scene { scope ->
    val source = Source()
    val index = source.show(40, 30, 20, 10)
    val selection = source.selection(scope)
    val drag = DragSelection(selection)
    drag.begin(index, 1)
    val next = source.show(60, 50, 40, 30, 20, 10)
    advanceUntilIdle()
    drag.moveTo(next, 4)
    assertEquals(setOf(30, 20), selection.numbers().toSet())
    val without = source.show(60, 50, 40, 20, 10)
    advanceUntilIdle()
    drag.moveTo(without, 4)
    assertEquals("from what moved into its place", setOf(20, 10), selection.numbers().toSet())
  }

  // Coming back

  @Test
  fun `a selection comes back after the process died, without those that went meanwhile`() = scene { scope ->
    val source = Source()
    val selection = source.selection(scope)
    selection.set(source.show(30, 21, 20, 10), 0..2, true)
    val saved = Json.decodeFromString<SavedSelection>(Json.encodeToString(SavedSelection.serializer(), selection.save()))

    val again = Source()
    val back = again.selection(scope, restored = saved)
    assertEquals("before the timeline is there", listOf(30, 21, 20), back.numbers())
    again.show(30, 20, 10)
    advanceUntilIdle()
    assertEquals(listOf(30, 20), back.numbers())
    assertEquals(1, back.state.value.vanished)
    assertEquals(listOf(30, 20), back.state.value.facts.map { number(it.ref.row) })
  }

  @Test
  fun `another timeline's selection, and another account's, is not this one's`() = scene { scope ->
    val saved = SavedSelection(TimelineScope.Main(), account, listOf(row(30)))
    val elsewhere = Source(TimelineScope.Archive)
    assertTrue(elsewhere.selection(scope, restored = saved).state.value.isEmpty)
    assertTrue(Source().selection(scope, restored = saved.copy(account = AccountKey(id("peer"), "here"))).state.value.isEmpty)
    assertFalse(Source().selection(scope, restored = saved).state.value.isEmpty)
  }

  @Test
  fun `where more is loaded step by step, what was not loaded yet is waited for`() = scene { scope ->
    val source = Source(loadsMore = true)
    val selection = source.selection(scope, restored = SavedSelection(source.scope, account, listOf(row(30), row(10))))
    source.show(30, 20)
    advanceUntilIdle()
    assertEquals(listOf(30, 10), selection.numbers())
    assertFalse(selection.state.value.isComplete)
    source.show(30, 20, 10)
    advanceUntilIdle()
    assertTrue(selection.state.value.isComplete)
    source.show(30, 20)
    advanceUntilIdle()
    assertEquals("it had been there", listOf(30), selection.numbers())
    assertEquals(1, selection.state.value.vanished)
  }

  @Test
  fun `a large selection goes to the disk, and not into the state of the screen`() = scene { scope ->
    val files = SelectionFiles(File(folder.root, "selections"))
    val source = Source()
    val photos = IntArray(10_000) { 10_000 - it }
    val selection = source.selection(scope, files)
    selection.set(source.show(*photos), 0..9_999, true)
    val saved = selection.save()
    assertEquals(emptyList<RowKey>(), saved.rows)
    selection.flush()

    val again = Source()
    val back = again.selection(scope, SelectionFiles(File(folder.root, "selections")), saved)
    again.show(*photos)
    runBlocking { while (back.state.value.size < 10_000) delay(5.milliseconds).also { advanceUntilIdle() } }
    assertEquals(10_000, back.state.value.size)
    assertEquals(0, back.state.value.vanished)
    assertEquals("under the same name", saved.file, back.save().file)

    back.set(again.show(*photos), 100..9_999, false)
    back.flush()
    assertEquals("a small one needs no file", 100, back.save().rows.size)
    assertNull(files.read(saved.file!!))
  }

  @Test
  fun `files of selections that will not come back go, and one that cannot be read is none`() = runBlocking {
    val files = SelectionFiles(folder.root)
    files.write("kept", listOf(row(1), RowKey(7, 2)))
    files.write("left", listOf(row(1)))
    files.keepOnly(setOf("kept"))
    assertEquals(listOf(row(1), RowKey(7, 2)), files.read("kept"))
    assertNull(files.read("left"))
    File(folder.root, "broken").writeBytes(byteArrayOf(0, 0, 0, 9, 1))
    assertNull(files.read("broken"))
  }

  @Test
  fun `a database that is away for a moment is asked again with the next snapshot`() = scene { scope ->
    val source = Source()
    val index = source.show(30, 20)
    val selection = source.selection(scope)
    source.fails = true
    selection.toggle(index, 0)
    advanceUntilIdle()
    assertFalse(selection.state.value.isComplete)
    source.fails = false
    source.show(30, 20, 10)
    advanceUntilIdle()
    assertTrue(selection.state.value.isComplete)
  }

  @Test
  fun `the set of rows is a set, whatever is put into it`() {
    val random = SplittableRandom(1)
    val set = RowKeys()
    val truth = HashSet<RowKey>()
    repeat(200_000) {
      val key = RowKey(if (random.nextInt(20) == 0) 7 else 0, random.nextLong(3_000) * if (random.nextInt(9) == 0) 64 else 1)
      if (random.nextInt(5) < 3) assertEquals(truth.add(key), set.add(key)) else assertEquals(truth.remove(key), set.remove(key))
      val other = RowKey(0, random.nextLong(3_000))
      assertEquals(other in truth, other in set)
      assertEquals(truth.size, set.size)
    }
    set.clear()
    assertEquals(0, set.size)
    assertTrue(truth.none { it in set })
  }

  private companion object {
    fun row(n: Int) = RowKey(0, n.toLong())
    fun number(row: RowKey) = row.low.toInt()

    fun index(version: Long, photos: IntArray, successors: RowSuccessors): IndexSnapshot {
      val days = IntArray(photos.size) { photos[it] / 10 }
      return IndexSnapshot(
        version, photos.size, null, LongArray(photos.size) { photos[it].toLong() }, days, IntArray(photos.size), IntArray(photos.size),
        days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(), successors = successors,
      )
    }

    fun days(days: List<Int>, order: TimelineOrder = TimelineOrder.NewestFirst) = IndexSnapshot(
      1, days.size, null, LongArray(days.size) { it.toLong() }, days.toIntArray(), IntArray(days.size), IntArray(days.size),
      days.indices.toList().toIntArray(), order,
    )
  }
}
