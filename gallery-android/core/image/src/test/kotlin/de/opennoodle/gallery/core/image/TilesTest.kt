package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TilesTest {
  private class Scene(val test: TestScope) {
    val graphics = FakeGraphics()
    val squares = Squares(graphics)
    val versions = HashMap<Long, Long>()
    val loads = mutableListOf<String>()
    var load: suspend (ImageSubject.Photo, Int) -> Loaded<FakePicture> = { photo, side -> picture(photo, side) }
    var near: suspend (ImageSubject.Photo, Int) -> Loaded<FakePicture>? = { _, _ -> null }
    val later = mutableListOf<Long>()
    var readies = 0

    /** While set, what the photos are is read at once and told only when it completes. */
    var answering: CompletableDeferred<Unit>? = null
    val tiles = Tiles(
      test.backgroundScope, graphics,
      { rows -> rows.mapNotNull { row -> versions[row.low]?.let { photo(row, it) } }.also { answering?.await() } },
      { photo, side, isLater ->
        if (isLater()) later += photo.ref.row.low
        loads += "${photo.ref.row.low}v${photo.version} $side"
        load(photo, side)
      },
      { graphics.picture("blur", 8) }, squares, StandardTestDispatcher(test.testScheduler), { test.currentTime }, reach = 8,
      near = { photo, side -> near(photo, side) },
    ) { readies++ }

    fun photo(row: RowKey, version: Long) =
      ImageSubject.Photo(AssetRef(row, RemoteId(1, row.low)), version, "1QcSHQRnh493V4dIh4eXh1h4kJUI")

    fun picture(photo: ImageSubject.Photo, side: Int) = Loaded(graphics.picture("${photo.ref.row.low}v${photo.version} $side", side), true)

    fun rows(vararg rows: Long) = index(rows.toList()).also { rows.forEach { row -> versions.putIfAbsent(row, 1) } }

    /** One frame that draws [positions] of [index], with everything that arrives meanwhile. */
    fun frame(index: IndexSnapshot, vararg positions: Int, tier: TileTier = TileTier.Medium, most: Int = 100): List<String?> {
      val drawn = positions.map { position ->
        tiles.request(index, position, tier)
        tiles.best(index, position)?.picture?.also { check(!it.isRecycled) }?.text
      }
      tiles.endFrame(most)
      test.runCurrent()
      return drawn
    }

    fun frames(count: Int, index: IndexSnapshot, vararg positions: Int, tier: TileTier = TileTier.Medium): List<String?> {
      repeat(count - 1) { frame(index, *positions, tier = tier) }
      return frame(index, *positions, tier = tier)
    }

    fun pass(ms: Long) {
      test.advanceTimeBy(ms)
      test.runCurrent()
    }
  }

  private fun scene(block: suspend Scene.() -> Unit) = runTest {
    val scene = Scene(this)
    scene.block()
    scene.tiles.close()
    scene.squares.clear()
    runCurrent()
    assertEquals("everything was let go", emptyList<String>(), scene.graphics.alive.map { it.text })
    assertEquals(0L, scene.tiles.bytes)
  }

  @Test
  fun `a picture is asked for once, and there some frames later`() = scene {
    val index = rows(1, 2)
    assertEquals(listOf(null, null), frame(index, 0, 1))
    assertEquals(listOf("1v1 320", "2v1 320"), frames(4, index, 0, 1))
    assertEquals(2, loads.size)
    assertTrue(readies > 0)
  }

  @Test
  fun `the sharpest there is, the blur until then`() = scene {
    val index = rows(1)
    val gate = CompletableDeferred<Unit>()
    load = { photo, side -> gate.await(); picture(photo, side) }
    frames(3, index, 0, tier = TileTier.Blur)
    assertEquals(listOf("blur"), frames(3, index, 0))
    gate.complete(Unit)
    assertEquals(listOf("1v1 320"), frames(4, index, 0))
    assertEquals(listOf("1v1 720"), frames(4, index, 0, tier = TileTier.Large))
    assertEquals("smaller ones do not replace it", listOf("1v1 720"), frames(4, index, 0, tier = TileTier.Small))
    assertEquals("1v1 320", tiles.tile(index, 0, TileTier.Medium)?.picture?.text)
  }

  @Test
  fun `the frame that takes a picture asks for one more, in which it is drawn, and that one for none`() = scene {
    val index = rows(1, 2)
    fun frame(position: Int): Boolean {
      tiles.request(index, position, TileTier.Medium)
      return tiles.endFrame(4).also { test.runCurrent() }
    }
    // The photo is looked up, its picture is loaded, and then taken.
    assertEquals(listOf(false, false, true, false, false, false), List(6) { frame(0) })
    load = { photo, side -> Loaded(graphics.picture("${photo.ref.row.low} $side", side), isExact = false) }
    assertEquals("a stand-in, as without the server", listOf(false, false, true, false, false, false), List(6) { frame(1) })
  }

  @Test
  fun `no burst lands in one frame`() = scene {
    val index = rows(*LongArray(10) { it + 1L })
    val all = IntArray(10) { it }
    repeat(3) { frame(index, *all, most = 0) }
    val counts = List(4) { frame(index, *all, most = 3); (0 until 10).count { tiles.tile(index, it, TileTier.Medium) != null } }
    assertEquals(listOf(3, 6, 9, 10), counts)
  }

  @Test
  fun `what is asked for now does not wait behind pictures that are still to be taken`() = scene {
    val index = rows(*LongArray(30) { it + 1L })
    // Twenty pictures of what was on screen are done, and taken three a frame.
    repeat(3) { frame(index, *IntArray(20) { it }, most = 0) }
    loads.clear()
    // The list jumped: what is on screen now is asked for, and loading starts in the next frame.
    frame(index, *IntArray(10) { 20 + it }, most = 3)
    frame(index, *IntArray(10) { 20 + it }, most = 3)
    assertEquals(10, loads.size)
  }

  @Test
  fun `the photo asked for last comes first`() = scene {
    val index = rows(*LongArray(30) { it + 1L })
    load = { photo, side -> delay(10); picture(photo, side) }
    repeat(3) { frame(index, *IntArray(30) { it }) }
    pass(1_000)
    assertEquals("30v1 320", loads.first())
  }

  @Test
  fun `what is here does not wait for what the server has`() = scene {
    val index = rows(*LongArray(60) { it + 1L })
    load = { _, _ -> awaitCancellation() }
    near = { photo, side -> if (photo.ref.row.low % 2 == 0L) picture(photo, side) else null }
    val all = IntArray(60) { it }
    frames(6, index, *all)
    assertEquals((1 until 60 step 2).toList(), all.filter { tiles.tile(index, it, TileTier.Medium) != null })
    assertEquals(8, loads.size)
  }

  @Test
  fun `what is drawn comes before what will be`() = scene {
    val index = rows(*LongArray(40) { it + 1L })
    load = { photo, side -> delay(50); picture(photo, side) }
    fun draw(from: Int) {
      for (i in from until from + 20) tiles.request(index, i, TileTier.Medium)
      for (i in 0 until 40) if (i !in from until from + 20) tiles.request(index, i, TileTier.Medium, isAhead = true)
      tiles.endFrame(0)
      test.runCurrent()
    }
    repeat(6) { draw(0) }
    assertEquals(8, loads.size)
    assertTrue("$loads", loads.all { it.substringBefore('v').toInt() <= 20 })
    assertEquals(emptyList<Long>(), later)
    // Those ahead come on screen.
    repeat(3) { draw(20) }
    pass(60)
    assertTrue("$loads", loads.drop(8).all { it.substringBefore('v').toInt() > 20 })
    assertEquals(emptyList<Long>(), later)
    repeat(12) { draw(20); pass(60) }
    assertEquals("and then the rest, for later", 40, loads.toSet().size)
    assertTrue(later.isNotEmpty() && later.all { it <= 20 })
  }

  @Test
  fun `what waits for the server and is asked for no more is not asked of it`() = scene {
    val index = rows(*LongArray(30) { it + 1L })
    load = { photo, side -> delay(5_000); picture(photo, side) }
    frames(4, index, *IntArray(20) { it })
    assertEquals(8, loads.size)
    frames(Tiles.FORGOTTEN.toInt() + 5, index, 25)
    pass(20_000)
    assertEquals("the one that is", 9, loads.size)
    frames(4, index, 0)
    pass(6_000)
    assertTrue("and again when it is", loads.count { it.startsWith("1v1") } >= 1)
  }

  @Test
  fun `what nobody asks for any more is not loaded to the end`() = scene {
    val index = rows(*LongArray(30) { it + 1L })
    var cancelled = 0
    load = { _, _ -> try { awaitCancellation() } finally { cancelled++ } }
    frames(3, index, *IntArray(20) { it })
    assertEquals(8, loads.size)
    load = { photo, side -> picture(photo, side) }
    frames(50, index, 25)
    assertEquals(8, cancelled)
    assertEquals("nor begun", setOf("26v1 320"), loads.drop(8).toSet())
    assertEquals("and asked for again it comes", listOf("1v1 320"), frames(5, index, 0))
  }

  @Test
  fun `pictures not asked for lately make room, those on screen stay`() = scene {
    val index = rows(1, 2, 3, 4)
    tiles.budget = 8_192L * 2
    frames(4, index, 0, 1)
    frames(4, index, 2, 3)
    assertEquals(listOf(false, false, true, true), (0..3).map { tiles.tile(index, it, TileTier.Medium) != null })
    frames(4, index, 0, 1, 2, 3)
    assertEquals("over the budget rather than blank", 4, (0..3).count { tiles.tile(index, it, TileTier.Medium) != null })
    tiles.trim(0)
    assertEquals(4, (0..3).count { tiles.tile(index, it, TileTier.Medium) != null })
  }

  @Test
  fun `a photo keeps its picture wherever it goes`() = scene {
    frames(4, rows(1, 2), 0, 1)
    val tile = tiles.tile(index(listOf(1, 2)), 0, TileTier.Medium)
    val after = rows(7, 1, 2)
    tiles.indexChanged()
    assertSame(tile, tiles.tile(after, 1, TileTier.Medium))
    assertEquals(listOf("1v1 320", "2v1 320"), frames(4, after, 1, 2))
    assertEquals(2, loads.size)
  }

  @Test
  fun `a changed photo shows its old picture until the new one is there`() = scene {
    val index = rows(1)
    frames(4, index, 0, tier = TileTier.Large)
    frames(4, index, 0)
    versions[1] = 2
    tiles.indexChanged()
    val gate = CompletableDeferred<Unit>()
    load = { photo, side -> gate.await(); picture(photo, side) }
    assertEquals(listOf("1v1 720"), frames(4, index, 0))
    gate.complete(Unit)
    assertEquals("and nothing of the old one after that", listOf("1v2 320"), frames(4, index, 0))
    assertNull(tiles.tile(index, 0, TileTier.Large))
  }

  @Test
  fun `a photo that changes while what it is is being asked is asked again`() = scene {
    val index = rows(1)
    val gate = CompletableDeferred<Unit>()
    answering = gate
    frames(2, index, 0)
    versions[1] = 2
    tiles.indexChanged()
    frames(2, index, 0)
    answering = null
    gate.complete(Unit)
    assertEquals("the answer from before the change is not the last word", listOf("1v2 320"), frames(6, index, 0))
  }

  @Test
  fun `a load for the old version that ends late does not count`() = scene {
    val index = rows(1)
    val gate = CompletableDeferred<Unit>()
    load = { photo, side -> if (photo.version == 1L) gate.await(); picture(photo, side) }
    frames(3, index, 0)
    versions[1] = 2
    tiles.indexChanged()
    frames(3, index, 0)
    gate.complete(Unit)
    val drawn = List(8) { frame(index, 0).single() }
    assertEquals("1v2 320", drawn.last())
    assertFalse("not even for a moment: $drawn", "1v1 320" in drawn)
  }

  @Test
  fun `what failed is tried later, and at once when the server is back`() = scene {
    val index = rows(1)
    var offline = true
    load = { photo, side -> if (offline) throw ImageError.Unavailable(null) else picture(photo, side) }
    frames(20, index, 0)
    assertEquals(1, loads.size)
    pass(2_000)
    frames(20, index, 0)
    assertEquals(2, loads.size)
    offline = false
    frames(5, index, 0)
    assertEquals(2, loads.size)
    tiles.recovered()
    assertEquals(listOf("1v1 320"), frames(4, index, 0))
  }

  @Test
  fun `what is not there is asked for once, until the photo changes`() = scene {
    val index = rows(1)
    load = { photo, side -> if (photo.version == 1L) throw ImageError.Missing() else picture(photo, side) }
    frames(5, index, 0)
    tiles.recovered()
    pass(600_000)
    frames(5, index, 0)
    assertEquals(1, loads.size)
    versions[1] = 2
    tiles.indexChanged()
    assertEquals(listOf("1v2 320"), frames(6, index, 0))
  }

  @Test
  fun `a stand-in is replaced by the photo`() = scene {
    val index = rows(1)
    var offline = true
    load = { photo, side -> if (offline) Loaded(graphics.picture("soft", side), false) else picture(photo, side) }
    assertEquals(listOf("soft"), frames(5, index, 0))
    assertEquals(1, loads.size)
    assertFalse("it is not the photo's", PictureKey(RowKey(0, 1), 1) in squares)
    offline = false
    tiles.recovered()
    assertEquals(listOf("1v1 320"), frames(5, index, 0))
    assertTrue(PictureKey(RowKey(0, 1), 1) in squares)
  }

  @Test
  fun `a row that is gone has no picture`() = scene {
    val index = index(listOf(99))
    assertEquals(listOf(null), frames(5, index, 0))
    assertEquals(0, loads.size)
  }

  @Test
  fun `everything goes on demand, in the middle of work too`() = scene {
    val index = rows(1, 2, 3)
    frames(4, index, 0)
    load = { photo, side -> delay(50); picture(photo, side) }
    frames(2, index, 1, 2)
    tiles.clear()
    pass(100)
    assertEquals(0L, tiles.bytes)
    assertEquals(listOf(null), frame(index, 0))
    pass(100)
    frames(3, index, 0)
    pass(100)
    assertNotNull(frames(3, index, 0).single())
  }

  @Test
  fun `a frame with nothing new makes no object`() = scene {
    val index = rows(*LongArray(24) { it + 1L })
    frames(5, index, *IntArray(24) { it })
    val meter = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val thread = Thread.currentThread().threadId()
    fun frame() {
      for (i in 0 until 24) {
        tiles.request(index, i, TileTier.Medium)
        tiles.best(index, i)
      }
      tiles.endFrame(4)
    }
    repeat(20_000) { frame() }
    val before = meter.getThreadAllocatedBytes(thread)
    repeat(1_000) { frame() }
    assertEquals(0L, (meter.getThreadAllocatedBytes(thread) - before) / 1_000)
  }
}
