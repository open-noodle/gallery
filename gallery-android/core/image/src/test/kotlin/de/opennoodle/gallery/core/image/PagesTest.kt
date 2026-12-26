package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** What a page is drawn as: texts for photos, in a list of cells. Nothing may be drawn or recycled once it is recycled. */
internal class FakePicture(val text: String, val side: Int) {
  var isRecycled = false
}

internal class FakeGraphics : PageGraphics<FakePicture> {
  val alive = HashSet<FakePicture>()
  val canvases = HashSet<FakeCanvas>()
  var snapshots = 0

  fun picture(text: String, side: Int) = FakePicture(text, side).also { alive += it }

  inner class FakeCanvas : PageCanvas<FakePicture> {
    val cells = HashMap<Pair<Float, Float>, String>()
    val fills = HashMap<Pair<Float, Float>, Int>()
    private var isRecycled = false

    override fun photo(left: Float, top: Float, side: Float, tall: Float, picture: FakePicture) {
      check(!isRecycled && !picture.isRecycled)
      cells[left to top] = picture.text
    }

    override fun fill(left: Float, top: Float, side: Float, tall: Float, argb: Int) {
      check(!isRecycled)
      check(left to top !in cells) { "a color over a picture" }
      fills[left to top] = argb
    }

    override fun hash(left: Float, top: Float, side: Float, tall: Float, pixels: HashPixels) {
      check(!isRecycled)
      cells[left to top] = "hash"
    }

    override fun snapshot(): FakePicture? {
      check(!isRecycled)
      snapshots++
      return picture(cells.entries.sortedWith(compareBy({ it.key.second }, { it.key.first })).joinToString(" ") { it.value }, 0)
    }

    override fun recycle() {
      check(!isRecycled)
      isRecycled = true
      canvases -= this
    }
  }

  override fun canvas(width: Int, height: Int) = FakeCanvas().also { canvases += it }
  val backgrounds = ArrayList<Int>()
  override fun canvas(width: Int, height: Int, background: Int) = canvas(width, height).also { backgrounds += background }
  override fun tiny(colors: IntArray, cols: Int, rows: Int) = picture(colors.joinToString(" "), 1)
  override fun square(picture: FakePicture, side: Int): FakePicture {
    check(!picture.isRecycled)
    return picture(picture.text, minOf(side, picture.side))
  }

  override fun toScreen(picture: FakePicture): FakePicture = picture(picture.text, picture.side).also { recycle(picture) }
  override fun shorterSide(picture: FakePicture) = picture.side
  override fun bytes(picture: FakePicture) = 8_192L
  override fun recycle(picture: FakePicture) {
    check(!picture.isRecycled) { "recycled twice: ${picture.text}" }
    picture.isRecycled = true
    alive -= picture
  }
}

internal fun index(rows: List<Long>, version: Long = 1) = IndexSnapshot(
  version, rows.size, null, rows.toLongArray(), IntArray(rows.size), IntArray(rows.size) { rows[it].toInt() }, IntArray(rows.size),
  if (rows.isEmpty()) IntArray(0) else intArrayOf(0),
)

@OptIn(ExperimentalCoroutinesApi::class)
class PagesTest {
  private class Scene(val test: TestScope, workers: Int) {
    val graphics = FakeGraphics()
    val squares = Squares(graphics)

    /** Versions of the rows that are there. */
    val versions = HashMap<Long, Long>()
    val loads = mutableListOf<String>()
    var resolves = 0
    val later = mutableListOf<Long>()

    /** What needs no server. */
    var near: suspend (ImageSubject.Photo, Int) -> Loaded<FakePicture>? = { _, _ -> null }
    var database: () -> Unit = {}
    var load: suspend (ImageSubject.Photo, Int) -> Loaded<FakePicture> = { photo, side ->
      delay(10)
      picture(photo, side)
    }
    var readies = 0
    val pages = Pages(
      test.backgroundScope, graphics,
      { rows ->
        resolves++
        database()
        rows.mapNotNull { row -> versions[row.low]?.let { photo(row.low, it) } }
      },
      { photo, side, isLater ->
        if (isLater()) later += photo.ref.row.low
        loads += "${photo.ref.row.low}v${photo.version}"
        load(photo, side)
      },
      squares, StandardTestDispatcher(test.testScheduler), { test.currentTime }, workers, reach = workers,
      near = { photo, side -> near(photo, side) },
    ) { readies++ }

    fun photo(row: Long, version: Long, hash: String? = null) =
      ImageSubject.Photo(AssetRef(RowKey(0, row), RemoteId(1, row)), version, hash)

    fun picture(photo: ImageSubject.Photo, side: Int) = Loaded(graphics.picture("${photo.ref.row.low}v${photo.version}", side), true)

    fun rows(vararg rows: Long) = index(rows.toList()).also { rows.forEach { row -> versions.putIfAbsent(row, 1) } }

    fun want(vararg wanted: Page<FakePicture>, visible: Int = wanted.size, fast: Boolean = false, budget: Long = Long.MAX_VALUE) {
      pages.want(wanted.toList(), visible, fast, budget)
      test.runCurrent()
    }

    fun pass(ms: Long) {
      test.advanceTimeBy(ms)
      test.runCurrent()
    }

    /** What is on screen after everything that comes has come and faded in. */
    fun settle(vararg all: Page<FakePicture>): List<String?> {
      repeat(6) {
        pass(Pages.FADE + 1)
        for (page in all) pages.refresh(page, test.currentTime)
      }
      for (page in all) page.shown?.let { check(!it.isRecycled) }
      return all.map { it.shown?.text }
    }
  }

  private val two = PageGeometry(1, 2, 60f, 4f)

  private fun scene(workers: Int = 8, block: suspend Scene.() -> Unit) = runTest {
    val scene = Scene(this, workers)
    scene.block()
    scene.pages.close()
    scene.squares.clear()
    runCurrent()
    assertEquals("everything was let go", emptySet<Any>(), scene.graphics.alive.map { it.text }.toSet())
    assertEquals(emptySet<Any>(), scene.graphics.canvases)
  }

  @Test
  fun `a page is there at once, as colors, and fills in`() = scene {
    val page = pages.get(two, rows(1, 2, 3), 0, 3)
    assertEquals("1 2 3 0", page.tiny.text)
    assertNull(page.shown)
    want(page)
    assertEquals(listOf("1v1 2v1 3v1"), settle(page))
    assertTrue(page.isComplete && pages.isReady)
    assertEquals("the canvas is not kept", 0, graphics.canvases.size)
    assertEquals(3, loads.size)
    assertTrue(readies > 0)
  }

  @Test
  fun `a page is filled with what is behind it, and another theme starts anew`() = scene {
    pages.background = -1
    val page = pages.get(two, rows(1, 2, 3), 0, 3)
    want(page)
    settle(page)
    assertFalse("there is a picture, nothing is on the way", pages.isArriving(page))
    assertTrue(pages.isThere(page))
    assertEquals(listOf(-1), graphics.backgrounds)
    pages.background = -1
    assertSame(page, pages.get(two, rows(1, 2, 3), 0, 3))
    pages.background = -2
    val dark = pages.get(two, rows(1, 2, 3), 0, 3)
    assertNotSame(page, dark)
    assertFalse(pages.isThere(dark))
    want(dark)
    settle(dark)
    assertEquals(listOf(-1, -2), graphics.backgrounds)
  }

  @Test
  fun `making room takes nothing from the frame that is being drawn`() = scene {
    val index = rows(*LongArray(40) { it + 1L })
    val gone = (0 until 8).map { pages.get(two, index, it * 4, it * 4 + 4) }
    want(*gone.toTypedArray())
    settle(*gone.toTypedArray())
    val seen = pages.get(two, index, 36, 40)
    want(seen, budget = 1)
    assertTrue("there was room to make", gone.any { it.dead })
    assertSame("what was planned is there to be drawn", seen, pages.peek(two, 36))
    for ((i, page) in gone.withIndex()) if (page.dead) assertNull(pages.peek(two, i * 4))
  }

  @Test
  fun `a page that covers what is under it has the colors of the photos that have not come`() = scene {
    pages.background = -1
    val gate = CompletableDeferred<Unit>()
    load = { photo, side ->
      if (photo.ref.row.low == 2L || photo.ref.row.low == 4L) gate.await()
      Loaded(graphics.picture("${photo.ref.row.low}v${photo.version}", side), true)
    }
    val page = pages.get(two, rows(1, 2, 3, 4), -1, 4)
    want(page)
    test.advanceTimeBy(1000)
    test.runCurrent()
    assertTrue("shown early", pages.isThere(page))
    val fills = graphics.canvases.single().fills
    assertEquals("also those that are there by now, and no cell without a photo", setOf(1, 2, 3, 4), fills.values.toSet())
    assertEquals(4, fills.size)
    assertEquals("and where the photo will be", 2, fills[two.left(2) to two.top(2)])
    gate.complete(Unit)
    settle(page)
  }

  @Test
  fun `a photo whose color is not known yet has the placeholder's`() = scene {
    pages.background = -1
    pages.placeholder = 77
    load = { _, _ -> kotlinx.coroutines.awaitCancellation() }
    rows(1, 2)
    val unknown = IndexSnapshot(1, 2, null, longArrayOf(1, 2), IntArray(2), intArrayOf(0, 5), IntArray(2), intArrayOf(0))
    val page = pages.get(two, unknown, 0, 2)
    assertEquals("77 5", page.tiny.text)
    want(page)
    test.advanceTimeBy(500)
    test.runCurrent()
    assertEquals(setOf(77, 5), graphics.canvases.single().fills.values.toSet())
    pages.placeholder = 78
    assertNotSame(page, pages.get(two, unknown, 0, 2))
  }

  @Test
  fun `right to left the first photo is on the right`() = scene {
    val geometry = PageGeometry(2, 2, 60f, 4f, rtl = true)
    val page = pages.get(geometry, rows(1, 2, 3), 0, 3)
    assertEquals("2 1 0 3", page.tiny.text)
    want(page)
    assertEquals(listOf("2v1 1v1 3v1"), settle(page))
    assertEquals(listOf(64f, 0f, 64f), List(3, geometry::left))
  }

  @Test
  fun `where photos touch the last row goes on to the end of its page`() = scene {
    val page = pages.get(PageGeometry(1, 3, 33.4f, 0f), rows(1, 2, 3, 4, 5), 0, 5)
    assertEquals(67, page.height)
    assertEquals("a row ends where the next one starts", page.geometry.top(3), page.tall(0), 0f)
    for (slot in 3..4) assertEquals("nothing behind shows", 67f, page.geometry.top(slot) + page.tall(slot), 0f)
    val apart = pages.get(two, rows(1, 2, 3), 0, 3)
    assertEquals("with a gap every cell is square", listOf(60f, 60f, 60f), List(3, apart::tall))
  }

  @Test
  fun `a wall may begin with empty cells`() = scene {
    val page = pages.get(two, rows(1, 2, 3), -1, 3)
    assertEquals("0 1 2 3", page.tiny.text)
    want(page)
    assertEquals(listOf("1v1 2v1 3v1"), settle(page))
    assertEquals(3, loads.size)
  }

  @Test
  fun `photos arrive scattered, each once`() = scene(workers = 1) {
    val many = PageGeometry(1, 10, 60f, 4f)
    val page = pages.get(many, rows(*LongArray(60) { it + 1L }), 0, 60)
    want(page)
    settle(page)
    assertEquals((1L..60L).map { "${it}v1" }.toSet(), loads.toSet())
    assertEquals(60, loads.size)
    val jumps = loads.map { it.substringBefore('v').toInt() }.zipWithNext { a, b -> Math.abs(a - b) }
    assertTrue("not in a row: $jumps", jumps.count { it == 1 } < 10)
  }

  @Test
  fun `the screen advances together, and the margin waits for it`() = scene(workers = 1) {
    val index = rows(*LongArray(12) { it + 1L })
    val list = listOf(0, 4, 8).map { pages.get(two, index, it, it + 4) }
    want(*list.toTypedArray(), visible = 2)
    settle(*list.toTypedArray())
    val order = loads.map { (it.substringBefore('v').toInt() - 1) / 4 }
    assertEquals("one by one between the two on screen", setOf(0, 1), order.take(2).toSet())
    assertEquals(listOf(0, 0, 0, 0, 1, 1, 1, 1), order.take(8).sorted())
    assertEquals(listOf(2, 2, 2, 2), order.drop(8))
  }

  @Test
  fun `while nobody can read it nothing is loaded, what is there is shown`() = scene {
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page, fast = true)
    settle(page)
    assertEquals(0, loads.size)
    want(page, fast = false)
    pass(5)
    want(page, fast = true)
    assertEquals("what had begun ends", listOf("1v1 2v1"), settle(page))
    pages.hold = true
    pages.indexChanged()
    val other = pages.get(two, rows(3, 4), 0, 2)
    want(other)
    settle(other)
    assertEquals(2, loads.size)
    pages.hold = false
    assertEquals(listOf("3v1 4v1"), settle(other))
  }

  @Test
  fun `a page comes in steps, each faded in over the last`() = scene(workers = 1) {
    val page = pages.get(two, rows(1, 2, 3, 4), 0, 4)
    load = { photo, side -> delay(300); picture(photo, side) }
    want(page)
    pass(400)
    pages.refresh(page, test.currentTime)
    val first = page.shown
    assertNotNull("not only when it is whole", first)
    pass(310)
    pages.refresh(page, test.currentTime)
    assertSame("not before its fade is over", first, page.shown)
    // The one worker publishes between two photos.
    pass(250)
    pages.refresh(page, test.currentTime)
    assertNotSame(first, page.shown)
    assertSame(first, page.before)
    pass(Pages.FADE)
    pages.refresh(page, test.currentTime)
    assertTrue(first!!.isRecycled)
    settle(page)
  }

  @Test
  fun `a page that is not on screen yet starts complete`() = scene {
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page, visible = 0)
    pass(500)
    pages.warm(page, test.currentTime)
    assertEquals("1v1 2v1", page.shown?.text)
    assertTrue(test.currentTime - page.born >= Pages.FADE)
  }

  @Test
  fun `another density starts from pictures`() = scene {
    val index = rows(1, 2, 3, 4)
    val large = pages.get(PageGeometry(1, 2, 200f, 4f), index, 0, 4)
    want(large)
    settle(large)
    assertEquals(4, loads.size)
    val small = pages.get(PageGeometry(2, 4, 66f, 2f), index, 0, 4)
    want(small)
    assertEquals("sharp enough already: nothing is loaded", listOf("1v1 2v1 3v1 4v1"), settle(small))
    assertEquals(4, loads.size)
    val larger = pages.get(PageGeometry(3, 2, 300f, 4f), index, 0, 4)
    want(larger)
    settle(larger)
    assertEquals("too soft for this one", 8, loads.size)
  }

  @Test
  fun `a large cell shows its blur first`() = scene {
    val hash = "1QcSHQRnh493V4dIh4eXh1h4kJUI"
    val page = Pages(
      test.backgroundScope, graphics, { rows -> rows.map { photo(it.low, 1, hash) } }, { photo, side, _ -> delay(5_000); picture(photo, side) },
      squares, StandardTestDispatcher(test.testScheduler), { test.currentTime },
    ) { }.let { pages ->
      val page = pages.get(PageGeometry(1, 2, 200f, 4f), index(listOf(1, 2)), 0, 2)
      pages.want(listOf(page), 1, false, Long.MAX_VALUE)
      pass(400)
      pages.refresh(page, test.currentTime)
      assertEquals("hash hash", page.shown?.text)
      pages.close()
      page
    }
    assertNull(page.shown)
  }

  @Test
  fun `a new photo above moves pages down and loads nothing again`() = scene {
    val before = rows(1, 2, 3, 4)
    val page = pages.get(two, before, 0, 4)
    want(page)
    settle(page)
    // A section above it got two more.
    val after = rows(8, 9, 1, 2, 3, 4)
    pages.indexChanged()
    assertSame(page, pages.get(two, after, 2, 6))
    assertNull(pages.peek(two, 0))
    assertSame(page, pages.peek(two, 2))
    want(page)
    settle(page)
    assertEquals(4, loads.size)
    assertEquals("but it is looked at", 2, resolves)
  }

  @Test
  fun `a photo that changed is drawn anew behind what is shown`() = scene {
    val index = rows(1, 2)
    val page = pages.get(two, index, 0, 2)
    want(page)
    settle(page)
    val shown = page.shown
    versions[2] = 2
    pages.indexChanged()
    assertSame(page, pages.get(two, index, 0, 2))
    load = { photo, side -> delay(1_000); picture(photo, side) }
    want(page)
    pass(700)
    pages.refresh(page, test.currentTime)
    assertSame("nothing half done", shown, page.shown)
    assertEquals(listOf("1v1 2v2"), settle(page))
    assertEquals(listOf("2v2"), loads.drop(2))
  }

  @Test
  fun `an upload is the same picture`() = scene {
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page)
    settle(page)
    pages.indexChanged()
    want(pages.get(two, index(listOf(1, 2), 2), 0, 2))
    settle(page)
    assertEquals(2, loads.size)
    assertTrue(page.isComplete)
  }

  @Test
  fun `a photo that goes while its page is loading is not waited for`() = scene(workers = 2) {
    val page = pages.get(two, rows(1, 2, 3, 4), 0, 4)
    load = { photo, side -> delay(200); picture(photo, side) }
    want(page)
    pass(50)
    versions.remove(3L)
    pages.indexChanged()
    pages.get(two, index(listOf(1, 2, 3, 4), 2), 0, 4)
    assertEquals(listOf("1v1 2v1 4v1"), settle(page))
    assertTrue(page.isComplete)
  }

  @Test
  fun `a page started anew in the middle of its loads counts each photo once`() = scene {
    val page = pages.get(two, rows(1, 2, 3, 4), 0, 4)
    load = { photo, side -> delay(200); picture(photo, side) }
    want(page)
    pass(50)
    assertEquals("all of them are under way", 4, loads.size)
    versions[3] = 2
    pages.indexChanged()
    assertEquals(listOf("1v1 2v1 3v2 4v1"), settle(page))
    assertTrue(page.isComplete)
    assertEquals(8, loads.size)
  }

  @Test
  fun `what is here does not wait for what the server has`() = scene {
    load = { _, _ -> kotlinx.coroutines.awaitCancellation() }
    near = { photo, side -> if (photo.ref.row.low % 2 == 0L) picture(photo, side) else null }
    val many = PageGeometry(1, 10, 60f, 4f)
    val page = pages.get(many, rows(*LongArray(60) { it + 1L }), 0, 60)
    want(page)
    pass(1_000)
    assertEquals((2L..60L step 2).toSet(), (0 until 60).filter { page.done[it] }.map { it + 1L }.toSet())
    assertEquals("and no more are on their way than may be", 8, loads.size)
  }

  @Test
  fun `more are on their way than workers work, what is on screen first`() = runTest {
    val graphics = FakeGraphics()
    val asked = mutableListOf<Long>()
    val dispatcher = StandardTestDispatcher(testScheduler)
    val pages = Pages(
      backgroundScope, graphics, { rows -> rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), 1) } },
      { photo, _, _ -> asked += photo.ref.row.low; delay(1_000); Loaded(graphics.picture("x", 60), true) },
      Squares(graphics), dispatcher, { currentTime }, workers = 2, reach = 20,
    ) { }
    val many = PageGeometry(1, 10, 60f, 4f)
    val index = index(List(120) { it + 1L })
    val list = listOf(0, 30, 60, 90).map { pages.get(many, index, it, it + 30) }
    pages.want(list, 2, false, Long.MAX_VALUE)
    advanceTimeBy(500)
    assertEquals(20, asked.size)
    assertEquals("of both on screen", setOf(0L, 1L), asked.map { (it - 1) / 30 }.toSet())
    // Away from there: the others are not asked for.
    pages.want(list.drop(2), 2, false, Long.MAX_VALUE)
    advanceTimeBy(500)
    assertEquals(setOf(2L, 3L), asked.drop(20).map { (it - 1) / 30 }.toSet())
    advanceTimeBy(10_000)
    assertEquals(60, asked.drop(20).toSet().size)
    pages.close()
  }

  @Test
  fun `the margin is for later, and what comes on screen is not`() = scene {
    val index = rows(1, 2, 3, 4, 5, 6, 7, 8)
    val list = listOf(0, 4).map { pages.get(two, index, it, it + 4) }
    want(*list.toTypedArray(), visible = 1)
    settle(*list.toTypedArray())
    assertEquals(setOf(5L, 6L, 7L, 8L), later.toSet())
  }

  /** What the furthest level of the grid asks for is kept for the nearer ones (#1545). */
  @Test
  fun `a cell smaller than the kept square is loaded as large as it`() = scene {
    val sides = mutableListOf<Int>()
    load = { photo, side -> sides += side; picture(photo, side) }
    settle(pages.get(PageGeometry(1, 2, 20f, 1f), rows(1, 2), 0, 2).also { want(it) })
    assertEquals(listOf(64, 64), sides)
    assertEquals(64, squares.use(photo(1, 1).key) { it.side })
    settle(pages.get(PageGeometry(1, 2, 100f, 1f), rows(3, 4), 0, 2).also { want(it) })
    assertEquals("a larger one in its own size", listOf(64, 64, 100, 100), sides)
  }

  @Test
  fun `small copies for later are asked for when nothing else is`() = scene(workers = 2) {
    load = { photo, side -> delay(100); picture(photo, side) }
    val page = pages.get(two, rows(1, 2, 3, 4, 11, 12), 0, 4)
    want(page)
    pages.prepare(listOf(RowKey(0, 11), RowKey(0, 12)))
    settle(page)
    assertEquals(setOf("11v1", "12v1"), loads.drop(4).toSet())
    assertEquals(listOf(11L, 12L), later.sorted())
    near = { photo, side -> picture(photo, side) }
    versions[13] = 1
    pages.prepare(listOf(RowKey(0, 13)))
    pass(100)
    assertEquals("near is asked first", 6, loads.size)
    assertTrue(photo(13, 1).key in squares)
  }

  @Test
  fun `rows that come later are looked at again`() = scene {
    val index = rows(1, 2, 3, 4)
    versions.remove(2L)
    versions.remove(3L)
    val page = pages.get(two, index, 0, 4)
    want(page)
    assertEquals(listOf("1v1 4v1"), settle(page))
    assertTrue(page.isComplete)
    versions[2] = 1
    versions[3] = 1
    pages.indexChanged()
    assertSame(page, pages.get(two, index(listOf(1, 2, 3, 4), 2), 0, 4))
    assertEquals(listOf("1v1 2v1 3v1 4v1"), settle(page))
  }

  @Test
  fun `an index that changes while the page is read is not missed`() = scene {
    val gate = CompletableDeferred<Unit>()
    val index = rows(1, 2)
    versions.remove(2L)
    val found = ArrayList<Int>()
    val slow = Pages(
      test.backgroundScope, graphics,
      { rows ->
        // As it was when the question was asked.
        val then = rows.mapNotNull { row -> versions[row.low]?.let { photo(row.low, it) } }
        found += then.size
        if (found.size == 1) gate.await()
        then
      },
      { photo, side, _ -> picture(photo, side) }, squares, StandardTestDispatcher(test.testScheduler), { test.currentTime },
    ) { }
    val page = slow.get(two, index, 0, 2)
    slow.want(listOf(page), 1, false, Long.MAX_VALUE)
    pass(10)
    versions[2] = 1
    slow.indexChanged()
    slow.get(two, index, 0, 2)
    gate.complete(Unit)
    repeat(4) {
      pass(Pages.FADE + 1)
      slow.refresh(page, test.currentTime)
    }
    assertEquals("1v1 2v1", page.shown?.text)
    assertEquals(listOf(1, 2, 2), found)
    slow.close()
  }

  @Test
  fun `a look at the photos that failed is made again`() = scene {
    val index = rows(1, 2)
    versions.remove(2L)
    val page = pages.get(two, index, 0, 2)
    want(page)
    assertEquals(listOf("1v1"), settle(page))
    versions[2] = 1
    database = { error("busy") }
    pages.indexChanged()
    want(page)
    pass(100)
    val tries = resolves
    pass(Retries.FIRST * 2)
    assertTrue("not all the time: ${resolves - tries}", resolves - tries in 1..3)
    database = {}
    pass(Retries.FIRST)
    assertEquals(listOf("1v1 2v1"), settle(page))
  }

  @Test
  fun `what failed is tried again later, and at once when the server is back`() = scene {
    var offline = true
    load = { photo, side -> if (offline && photo.ref.row.low == 2L) throw ImageError.Unavailable(null) else picture(photo, side) }
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page)
    assertEquals(listOf("1v1"), settle(page))
    assertTrue("what can be shown is shown", pages.isReady)
    val tries = loads.count { it == "2v1" }
    pass(30_000)
    assertTrue("${loads.size}", loads.count { it == "2v1" } in tries..tries + 4)
    offline = false
    pages.recovered()
    pass(1)
    assertEquals(listOf("1v1 2v1"), settle(page))
    assertEquals(0, graphics.canvases.size)
  }

  @Test
  fun `what is not there is not asked for again`() = scene {
    load = { photo, side -> if (photo.ref.row.low == 2L) throw ImageError.Undecodable("image/jxl") else picture(photo, side) }
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page)
    settle(page)
    pages.recovered()
    pass(600_000)
    assertEquals(2, loads.size)
    assertTrue(page.isComplete)
    assertEquals(0, graphics.canvases.size)
  }

  @Test
  fun `a stand-in is shown, and replaced when the server is back`() = scene {
    var offline = true
    load = { photo, side -> if (offline) Loaded(graphics.picture("soft", side), false) else picture(photo, side) }
    val page = pages.get(two, rows(1), 0, 1)
    want(page)
    assertEquals(listOf("soft"), settle(page))
    offline = false
    pages.recovered()
    assertEquals(listOf("1v1"), settle(page))
    assertTrue("a stand-in is not kept as the photo", squares.use(PictureKey(RowKey(0, 1), 1)) { it.text } == "1v1")
  }

  @Test
  fun `a failure nobody foresaw stops one photo and no worker`() = scene(workers = 1) {
    load = { photo, side -> if (photo.ref.row.low == 1L) error("boom") else picture(photo, side) }
    val page = pages.get(two, rows(1, 2, 3), 0, 3)
    want(page)
    assertEquals(listOf("2v1 3v1"), settle(page))
  }

  @Test
  fun `loads for what is scrolled away end, and go on when it comes back`() = scene(workers = 2) {
    var cancelled = 0
    load = { photo, side ->
      try {
        delay(1_000)
      } catch (e: kotlinx.coroutines.CancellationException) {
        cancelled++
        throw e
      }
      picture(photo, side)
    }
    val index = rows(1, 2, 3, 4)
    val one = pages.get(two, index, 0, 2)
    val other = pages.get(two, index, 2, 4)
    want(one)
    pass(100)
    want(other)
    pass(1)
    assertEquals(2, cancelled)
    assertEquals("the workers are free for it", setOf("3v1", "4v1"), loads.drop(2).toSet())
    load = { photo, side -> picture(photo, side) }
    want(one, other)
    assertEquals(listOf("1v1 2v1", "3v1 4v1"), settle(one, other))
  }

  @Test
  fun `pages that are not wanted go, the ones wanted last first, until all fit`() = scene {
    val index = rows(*LongArray(16) { it + 1L })
    val list = (0 until 16 step 4).map { pages.get(two, index, it, it + 4) }
    for (page in list) {
      want(page)
      settle(page)
    }
    // Two rows of 64, two columns of 64, four bytes.
    val each = 128 * 128 * 4L
    want(list[3], budget = each * 2)
    assertEquals(listOf(null, null), list.take(2).map { it.shown })
    assertNotNull(list[2].shown)
    assertNotNull(list[3].shown)
    assertNotSame("a new one", list[0], pages.get(two, index, 0, 4))
    want(list[3], budget = 0)
    assertNotNull("what is wanted stays", list[3].shown)
  }

  @Test
  fun `a page is kept alive for a fade that outlasts it`() = scene {
    val page = pages.get(two, rows(1, 2), 0, 2)
    want(page)
    settle(page)
    pages.keep(page)
    want(pages.get(two, rows(3, 4), 0, 2), budget = 0)
    assertFalse(page.shown!!.isRecycled)
    pages.drop(page)
    assertNull(page.shown)
  }

  @Test
  fun `everything goes on demand, in the middle of work too, and comes back`() = scene {
    load = { photo, side -> delay(100); picture(photo, side) }
    val index = rows(1, 2, 3, 4)
    want(pages.get(two, index, 0, 4))
    pass(50)
    pages.clear()
    pass(50)
    assertEquals("nothing is left, only what the workers hold", 0, graphics.canvases.size)
    val again = pages.get(two, index, 0, 4)
    want(again)
    assertEquals(listOf("1v1 2v1 3v1 4v1"), settle(again))
  }

  @Test
  fun `photos of the next density are fetched when there is nothing else to do`() = scene(workers = 1) {
    load = { photo, side -> delay(50); picture(photo, side) }
    val index = rows(1, 2, 3, 4, 5, 6)
    val page = pages.get(two, index, 0, 2)
    pages.prepare((3L..6L).map { RowKey(0, it) })
    want(page)
    settle(page)
    assertEquals(setOf("1v1", "2v1"), loads.take(2).toSet())
    assertEquals(6, loads.size)
    pages.prepare(listOf(RowKey(0, 1), RowKey(0, 6)))
    settle(page)
    assertEquals("not twice", 6, loads.size)
    pages.prepare(emptyList())
  }

  @Test
  fun `a frame with nothing new makes no object`() = scene {
    val index = rows(*LongArray(16) { it + 1L })
    val list = (0 until 16 step 4).map { pages.get(two, index, it, it + 4) }
    want(*list.toTypedArray())
    settle(*list.toTypedArray())
    val meter = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val thread = Thread.currentThread().threadId()
    fun frame() {
      for (i in 0 until 4) pages.refresh(pages.get(two, index, i * 4, i * 4 + 4), 1_000_000)
      pages.want(list, 4, false, Long.MAX_VALUE)
    }
    repeat(20_000) { frame() }
    val before = meter.getThreadAllocatedBytes(thread)
    repeat(1_000) { frame() }
    assertEquals(0L, (meter.getThreadAllocatedBytes(thread) - before) / 1_000)
  }
}

/** The same on real threads, where a page may go while somebody draws on it. */
class PagesStressTest {
  private class Watched : PageGraphics<Watched.Picture> {
    class Picture(val side: Int) {
      val isRecycled = AtomicBoolean()
    }

    val wrong = ConcurrentLinkedQueue<String>()
    val alive = AtomicInteger()
    val canvases = AtomicInteger()
    var drawn = AtomicInteger()

    fun picture(side: Int) = Picture(side).also { alive.incrementAndGet() }
    private fun use(picture: Picture) {
      if (picture.isRecycled.get()) wrong += "used after it was recycled"
    }

    inner class Canvas : PageCanvas<Picture> {
      private val isRecycled = AtomicBoolean()
      private fun draw() {
        if (isRecycled.get()) wrong += "drawn on after it was recycled"
        Thread.sleep(0, 200_000)
        if (isRecycled.get()) wrong += "recycled while it was drawn on"
        drawn.incrementAndGet()
      }

      override fun photo(left: Float, top: Float, side: Float, tall: Float, picture: Picture) {
        use(picture)
        draw()
        use(picture)
      }

      override fun fill(left: Float, top: Float, side: Float, tall: Float, argb: Int) = draw()
      override fun hash(left: Float, top: Float, side: Float, tall: Float, pixels: HashPixels) = draw()
      override fun snapshot(): Picture {
        draw()
        return picture(0)
      }

      override fun recycle() {
        if (isRecycled.getAndSet(true)) wrong += "a canvas recycled twice"
        canvases.decrementAndGet()
      }
    }

    override fun canvas(width: Int, height: Int) = Canvas().also { canvases.incrementAndGet() }
    override fun tiny(colors: IntArray, cols: Int, rows: Int) = picture(1)
    override fun square(picture: Picture, side: Int): Picture {
      use(picture)
      return picture(minOf(side, picture.side))
    }

    override fun toScreen(picture: Picture) = picture
    override fun shorterSide(picture: Picture) = picture.side
    override fun bytes(picture: Picture) = 8_192L
    override fun recycle(picture: Picture) {
      if (picture.isRecycled.getAndSet(true)) wrong += "recycled twice"
      alive.decrementAndGet()
    }
  }

  @Test
  fun `nothing is drawn, shown or recycled that is gone, and nothing is left`() {
    val graphics = Watched()
    val squares = Squares(graphics, 8_192L * 100)
    val scope = CoroutineScope(Job() + CoroutineExceptionHandler { _, e -> graphics.wrong += "$e" })
    val version = AtomicLong(1)
    val pages = Pages(
      scope, graphics,
      { rows -> rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), version.get() / 20 + it.low % 2 * (version.get() / 7)) } },
      { photo, side, _ ->
        delay(photo.ref.row.low % 5)
        if (photo.ref.row.low % 37 == 0L) throw ImageError.Unavailable(null)
        Loaded(graphics.picture(side), photo.ref.row.low % 41 != 0L)
      },
      squares, Dispatchers.Default, { System.nanoTime() / 1_000_000 },
      near = { photo, side ->
        delay(photo.ref.row.low % 2)
        if (photo.ref.row.low % 43 == 0L) throw ImageError.Undecodable(null)
        if (photo.ref.row.low % 3 == 0L) Loaded(graphics.picture(side), true) else null
      },
    ) { }
    val random = SplittableRandom(4)
    val geometries = List(3) { PageGeometry(it, 4 + it * 4, 100f - it * 30, 4f) }
    var index = index(List(2_000) { it + 1L })
    val began = System.nanoTime()
    val long = began + 120_000_000_000
    // For so long, or until there was something to see.
    while (System.nanoTime() - began < 3_000_000_000 || (graphics.drawn.get() <= 1_000 && System.nanoTime() < long)) {
      val geometry = geometries[random.nextInt(3)]
      val n = geometry.slotsPerPage
      val first = random.nextInt(2_000 / n - 4)
      val list = List(4) { pages.get(geometry, index, (first + it) * n, (first + it + 1) * n) }
      repeat(1 + random.nextInt(12)) {
        pages.want(list, 2, random.nextInt(10) == 0, random.nextLong(1L shl 22))
        for (page in list) {
          pages.refresh(page, System.nanoTime() / 1_000_000)
          page.shown?.let { if (it.isRecycled.get()) graphics.wrong += "shown after it was recycled" }
        }
        Thread.sleep(2)
      }
      when (random.nextInt(12)) {
        0 -> pages.clear()
        1 -> {
          version.incrementAndGet()
          pages.indexChanged()
        }
        2 -> {
          index = index(List(2_000) { it + 1L + random.nextInt(2) })
          pages.indexChanged()
        }
        3 -> pages.recovered()
        4 -> pages.keep(list[0]).also { pages.drop(list[0]) }
        5 -> squares.trim(0)
        6 -> pages.prepare(List(30) { RowKey(0, it + 500L) })
      }
    }
    pages.close()
    scope.cancel()
    val patience = System.nanoTime() + 120_000_000_000
    squares.clear()
    while ((graphics.alive.get() > 0 || graphics.canvases.get() > 0) && System.nanoTime() < patience) {
      Thread.sleep(20)
      squares.clear()
    }
    assertEquals(emptySet<String>(), graphics.wrong.toSet())
    assertEquals(0 to 0, graphics.alive.get() to graphics.canvases.get())
    assertTrue("${graphics.drawn}", graphics.drawn.get() > 1_000)
  }
}
