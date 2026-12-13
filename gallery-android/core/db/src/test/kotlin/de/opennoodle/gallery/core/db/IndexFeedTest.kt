package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.DeviceFile
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.PlaybackStyle
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The pace of an index, in virtual time: a build takes 400 ms here, so a build rests 2,000. */
@OptIn(ExperimentalCoroutinesApi::class)
class IndexFeedTest {
  @get:Rule val folder = TemporaryFolder()

  private class Scene(val test: TestScope, val world: World, val feed: IndexFeed) {
    /** Snapshots with the time each came at. */
    val seen = mutableListOf<Pair<Long, IndexSnapshot>>()
    private var job: Job? = null

    fun collect() {
      job = test.launch { feed.snapshots.collect { seen += test.currentTime to it } }
      test.runCurrent()
    }

    suspend fun stop() = job!!.cancelAndJoin()

    /** Lets everything that is due happen, and [ms] pass. */
    fun pass(ms: Long) {
      test.advanceTimeBy(ms)
      test.runCurrent()
    }

    fun times() = seen.map { it.first }
    val latest get() = seen.last().second
  }

  private fun scene(scope: TimelineScope = TimelineScope.Main(), takes: Long = 400, block: suspend Scene.() -> Unit) = runTest {
    val path = folder.root.resolve("core.sqlite").path
    val db = CoreDatabase.open(BundledSQLiteDriver(), path, context = StandardTestDispatcher(testScheduler))
    val world = World(db, path)
    db.write { startSession(world.session) }
    val real = indexQuery(scope, world.session.account, world.zone)!!
    val slow = object : IndexQuery by real {
      override suspend fun snapshot(sql: Sql, version: Long) = real.snapshot(sql, version).also { delay(takes) }

      override fun retiled(sql: Sql, snapshot: IndexSnapshot, rows: Set<Long>, version: Long) = real.retiled(sql, snapshot, rows, version)
    }
    val scene = Scene(this, world, IndexFeed(db, slow, Pace(time = testScheduler.timeSource)))
    scene.block()
    scene.stop()
    db.close()
  }

  @Test
  fun `the first snapshot comes as soon as it can, and nothing comes while nothing changes`() = scene {
    world.asset("a")
    collect()
    pass(400)
    assertEquals(listOf(400L), times())
    pass(60_000)
    assertEquals(1, feed.builds)
  }

  @Test
  fun `however many commits there are, one build runs at a time and rests five times as long as it took`() = scene {
    collect()
    pass(400)
    // A sync: a batch every 50 ms, for ten seconds.
    repeat(200) {
      world.asset("asset $it")
      pass(50)
    }
    assertEquals(listOf(400L, 2_800L, 5_200L, 7_600L, 10_000L), times())
    pass(10_000)
    assertEquals(200, latest.size)
    assertEquals("the last of them is not missed", 6, feed.builds)
  }

  @Test
  fun `a small library is not shown anew for every batch either`() = scene(takes = 2) {
    collect()
    pass(2)
    repeat(100) {
      world.asset("asset $it")
      pass(10)
    }
    assertEquals(listOf(2L, 204L, 406L, 608L, 810L), times())
  }

  @Test
  fun `after a rest there is nothing to wait for`() = scene {
    collect()
    pass(5_000)
    world.asset("a")
    pass(400)
    assertEquals(listOf(400L, 5_400L), times())
  }

  @Test
  fun `what the user caused does not wait`() = scene {
    collect()
    pass(400)
    world.asset("a")
    pass(100)
    assertEquals(1, seen.size)
    world.db.write(urgent = true) { upsert(RemoteTable.Partner, world.id("partner"), world.id(world.viewer), true) }
    pass(400)
    assertEquals(listOf(400L, 900L), times())
    assertEquals("everything up to then is in it", 1, latest.size)
  }

  @Test
  fun `nor does a photo that was just taken, while a sync goes on`() = scene {
    collect()
    pass(400)
    world.asset("synced")
    pass(100)
    val store = DeviceStore(world.db) { world.zone }
    fun file(id: Long) = DeviceFile(
      id, "camera", "Camera", true, "IMG_$id.jpg", ".jpg", DeviceFileType.Image, PlaybackStyle.Image, FileVersion(1, 1, 1), World.millis(World.NOON),
      4, 3, null, 0, false,
    )
    store.put("external_primary", "v1", listOf(file(1)))
    pass(400)
    assertEquals(listOf(400L, 900L), times())
    assertEquals(2, latest.size)
    store.put("external_primary", "v1", (2L..200L).map(::file))
    pass(1_500)
    assertEquals("a whole folder waits", 2, latest.size)
    pass(1_000)
    assertEquals(201, latest.size)
  }

  @Test
  fun `nor does what the user asked for`() = scene {
    collect()
    pass(400)
    world.asset("a")
    pass(100)
    feed.refresh()
    pass(400)
    assertEquals(listOf(400L, 900L), times())
    feed.refresh()
    pass(400)
    assertEquals("the same again is nothing to show", 2, seen.size)
    assertEquals(3, feed.builds)
  }

  @Test
  fun `a favorite is a patch, and patches have a pace of their own`() = scene {
    world.asset("a")
    world.asset("b")
    collect()
    pass(400)
    val before = latest
    world.db.write { setFavorite(world.id("a"), true) }
    pass(0)
    assertEquals(2, seen.size)
    assertEquals(1, feed.patches)
    assertEquals(1, feed.builds)
    assertSame("where nothing moved, nothing was copied", before.days, latest.days)
    val flags = latest.flags[world.names(latest).indexOf("a")]
    assertEquals(TileFlags.FAVORITE, flags and TileFlags.FAVORITE)
  }

  @Test
  fun `patches rest too, and leave the rest of a build as it is`() = scene {
    world.asset("a")
    world.asset("b")
    collect()
    pass(400)
    world.db.write { setFavorite(world.id("a"), true) }
    pass(10)
    world.db.write { setFavorite(world.id("b"), true) }
    pass(180)
    assertEquals("not at once", 1, feed.patches)
    pass(20)
    assertEquals(2, feed.patches)
    world.asset("c")
    pass(2_150)
    assertEquals("after the build's own rest, and no sooner", 1, feed.builds)
    pass(100)
    assertEquals(3, latest.size)
  }

  @Test
  fun `a patch waits for nothing but a build, and a build in the same commits takes its place`() = scene {
    world.asset("a")
    collect()
    pass(400)
    world.asset("b")
    pass(10)
    world.db.write { setFavorite(world.id("a"), true) }
    pass(10)
    assertEquals("the new photo waits, and the favorite with it", 1, seen.size)
    pass(2_400)
    assertEquals(2, seen.size)
    assertEquals(2, latest.size)
    assertEquals(0, feed.patches)
  }

  @Test
  fun `a favorite that changes a list is no patch there`() = scene(TimelineScope.Favorites) {
    world.asset("a", favorite = true)
    world.asset("b")
    collect()
    pass(400)
    assertEquals(listOf("a"), world.names(latest))
    world.db.write { setFavorite(world.id("b"), true) }
    pass(3_000)
    assertEquals(setOf("a", "b"), world.names(latest).toSet())
    assertEquals(0, feed.patches)
  }

  @Test
  fun `a commit that changes nothing shown builds and shows nothing new`() = scene {
    world.asset("a")
    collect()
    pass(400)
    world.db.write { upsert(RemoteTable.Person, world.id("p"), 0L, 0L, world.id(world.viewer), "P", null, false, false, null, null) }
    pass(5_000)
    assertEquals(1, feed.builds)
    world.member("a space without photos")
    pass(5_000)
    assertEquals(2, feed.builds)
    assertEquals(1, seen.size)
  }

  @Test
  fun `who comes back sees what was there at once, and then what came meanwhile`() = scene {
    world.asset("a")
    collect()
    pass(400)
    stop()
    world.asset("b")
    pass(60_000)
    assertEquals("nobody looks, nothing is read", 1, feed.builds)
    collect()
    assertEquals(listOf(1, 1), seen.map { it.second.size })
    pass(400)
    assertEquals(listOf(1, 1, 2), seen.map { it.second.size })
  }

  @Test
  fun `a collector that leaves in the middle of a build leaves the database usable`() = scene {
    collect()
    pass(200)
    stop()
    world.asset("a")
    collect()
    pass(400)
    assertEquals(1, latest.size)
  }

  @Test
  fun `a photo hashed after it was shown goes on as the row the server already has`() = scene {
    world.album("camera", camera = true)
    world.asset("photo")
    val file = world.file("file", "camera", checksum = null)
    collect()
    pass(400)
    assertEquals(setOf("photo", "file"), world.names(latest).toSet())
    world.db.write { setChecksum(file, 1_000, World.millis(World.NOON), World.sha1("bytes of photo")) }
    pass(3_000)
    assertEquals(listOf("photo"), world.names(latest))
    assertEquals(latest.key(0), latest.successors.of(RowKey(0, file)))
    assertTrue(latest.flags[0] and TileFlags.ON_DEVICE != 0)
  }
}
