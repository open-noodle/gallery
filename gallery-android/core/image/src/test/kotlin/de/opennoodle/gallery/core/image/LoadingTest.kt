package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.SplittableRandom

/**
 * How long a screen takes, from the grid's question to the last picture: pages or tiles, the loader and its disk cache, with a server
 * whose habits are known. In virtual time, so the machine's load says nothing; what the phone does itself takes none.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LoadingTest {
  @get:Rule val folder = TemporaryFolder()

  private inner class World(val test: TestScope, val server: SlowServer) {
    val graphics = FakeGraphics()
    private val squares = Squares(graphics, 24L shl 20)
    private val thread = StandardTestDispatcher(test.testScheduler)
    val thumbnails = DiskCache(File(folder.root, "thumbnails"), 1L shl 30)
    val loader = ImageLoader(
      test.backgroundScope, server, { _, _, _ -> throw ImageError.Missing() }, { _, side, _ -> graphics.picture("x", side) },
      thumbnails, DiskCache(File(folder.root, "previews"), 1L shl 30), { false }, thread, thread, decodes = 4, now = { test.currentTime },
    )

    suspend fun details(rows: List<RowKey>) = rows.map { ImageSubject.Photo(AssetRef(it, RemoteId(1, it.low)), 1) }
    suspend fun cell(photo: ImageSubject.Photo, side: Int, isLater: () -> Boolean) = loader.load(ImageRequest(photo, ImagePurpose.Cell, side), isLater)
    suspend fun near(photo: ImageSubject.Photo, side: Int) = loader.near(ImageRequest(photo, ImagePurpose.Cell, side))

    val pages = Pages(test.backgroundScope, graphics, ::details, ::cell, squares, thread, { test.currentTime }, near = ::near) { }
    val tiles = Tiles(test.backgroundScope, graphics, ::details, ::cell, { graphics.picture("blur", 8) }, squares, thread, { test.currentTime }, near = ::near) { }

    private val dense = PageGeometry(1, 35, 43f, 2f)

    /** The densest level of a tablet: a screen of 1,995 photos from [first] on. */
    fun screen(index: IndexSnapshot, first: Int = 0, cells: Int = 1_995) =
      (first until first + cells step dense.slotsPerPage).map { pages.get(dense, index, it, minOf(it + dense.slotsPerPage, first + cells)) }

    fun pass(ms: Long) {
      test.advanceTimeBy(ms)
      test.runCurrent()
    }

    /** Milliseconds until [done], or -1 after two minutes. */
    fun until(step: Long = 20, done: () -> Boolean): Long {
      val from = test.currentTime
      test.runCurrent()
      while (!done()) {
        if (test.currentTime - from > 120_000) return -1
        pass(step)
      }
      return test.currentTime - from
    }

    fun photo(row: Long) = cellKey(ImageSubject.Photo(AssetRef(RowKey(0, row), RemoteId(1, row)), 1))

    fun onDisk(row: Long) = thumbnails.put(photo(row), ByteArray(12_000))

    private fun cellKey(photo: ImageSubject.Photo) =
      (locations(ImageRequest(photo, ImagePurpose.Cell, 43), false).single() as ImageLocation.Server).cacheKey!!
  }

  private fun world(server: SlowServer, block: suspend World.() -> Unit) = runTest {
    val world = World(this, server)
    world.block()
    world.pages.close()
    world.tiles.close()
    File(folder.root, "thumbnails").deleteRecursively()
  }

  private val rows = index(List(20_000) { it + 1L })

  /** Milliseconds until a screen of the densest level is whole. */
  private fun whole(server: SlowServer): Long {
    var took = 0L
    world(server) {
      val list = screen(rows)
      pages.want(list, list.size, false, Long.MAX_VALUE)
      took = until { list.all { it.left == 0 && it.done.all { d -> d } } }
    }
    return took
  }

  @Test
  fun `a server far away is asked for much at once`() {
    // Eight at a time took 16, 40, 45 and 126 seconds.
    for ((travel, most) in listOf(55L to 5_000L, 155L to 11_500L, 175L to 13_000L, 495L to 36_000L)) {
      val server = SlowServer(travel)
      val took = whole(server)
      assertTrue("$travel ms away: $took", took in 1..most)
      assertTrue("${server.most}", server.most <= 32)
      assertEquals(1_995, server.sent)
    }
  }

  @Test
  fun `a small server is asked for no more than it works on, and is as fast`() {
    val pi = SlowServer(60, work = 80, capacity = 4)
    assertTrue(whole(pi) in 1..41_000)
    assertTrue("${pi.most}", pi.most <= 16)
    val larger = SlowServer(60, work = 100, capacity = 16)
    assertTrue(whole(larger) in 1..15_000)
    val line = SlowServer(60, bandwidth = 1_000_000)
    assertTrue(whole(line) in 1..25_000)
    assertTrue("${line.most}", line.most <= 20)
  }

  @Test
  fun `a server that fails some does not hold up the others`() {
    val took = whole(SlowServer(155, failsEvery = 20))
    assertTrue("$took", took in 1..18_000)
  }

  @Test
  fun `what is on the disk does not wait for the server`() = world(SlowServer(155)) {
    for (row in 1L..1_995L step 2) onDisk(row)
    val list = screen(rows)
    pages.want(list, list.size, false, Long.MAX_VALUE)
    val took = until { list.withIndex().all { (p, page) -> (0 until page.size).all { slot -> (p * list[0].size + slot) % 2 == 1 || page.done[slot] } } }
    // It was 20 seconds.
    assertTrue("$took", took in 0..100)
  }

  @Test
  fun `a first sync that pushes pages about throws no answers away`() {
    for (every in listOf(1_000L, 400L, 200L)) world(SlowServer(155)) {
      val random = SplittableRandom(1)
      var all = List(4_000) { it * 100L }
      var list = screen(index(all))
      pages.want(list, list.size, false, Long.MAX_VALUE)
      var next = every
      val took = until {
        if (test.currentTime >= next) {
          next += every
          // Photos come in the order they were uploaded, which is any order of the timeline.
          all = (all + List(20) { random.nextLong(400_000) }).distinct().sorted()
          pages.indexChanged()
          list = screen(index(all))
          pages.want(list, list.size, false, Long.MAX_VALUE)
        }
        list.all { it.done.count { d -> d } > it.size * .95 }
      }
      // Every 200 ms it was 72 seconds, 5,521 requests and 2,624 of them cancelled.
      assertTrue("every $every ms: $took", took in 1..14_000)
      assertEquals(0, server.cancelled)
      assertTrue("${server.sent}", server.sent < 2_400)
      assertEquals("each photo once", server.order.size, server.order.toSet().size)
    }
  }

  @Test
  fun `of large cells those on screen come first`() = world(SlowServer(155)) {
    fun frame() {
      for (i in 0 until 60) tiles.request(rows, i, TileTier.Medium)
      for (i in 60 until 150) tiles.request(rows, i, TileTier.Medium, isAhead = true)
      tiles.endFrame(6)
    }
    frame()
    val seen = until(16) { frame(); (0 until 60).all { tiles.tile(rows, it, TileTier.Medium) != null } }
    assertEquals("nothing that is not drawn", 0, server.order.take(60).count { it.takeLast(4).toInt(16) > 60 })
    val took = until(16) { frame(); (0 until 150).all { tiles.tile(rows, it, TileTier.Medium) != null } }
    assertTrue("$seen, then $took", seen in 1..1_600 && took in 1..1_500)
  }
}
