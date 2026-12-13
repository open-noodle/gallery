package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.GeoBounds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.SplittableRandom

/** Archiving, locking and the trash take photos out of an index without reading it again, and come to the same. */
@OptIn(ExperimentalCoroutinesApi::class)
class LeavingTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `what leaves is taken out of every index as if it were read anew`() {
    var taken = 0
    for (seed in 1L..40L) runTest {
      val db = CoreDatabase.open(BundledSQLiteDriver(), folder.root.resolve("$seed.sqlite").path, context = StandardTestDispatcher(testScheduler))
      val world = World(db, "")
      db.write { startSession(world.session) }
      world.everyPath(seed)
      world.album("camera", camera = true)
      for (i in 0 until 40 step 3) world.file("asset $i", "camera")
      val id = world::id
      val scopes = LibraryView.entries.map { TimelineScope.Main(it) } + listOf(
        TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos, TimelineScope.RecentlyTaken, TimelineScope.RecentlyAdded,
        TimelineScope.Partner(id("partner")), TimelineScope.Album(id("album 1")), TimelineScope.SpaceAlbum(id("space 0"), id("linked 1")),
        TimelineScope.Space(id("space 0")), TimelineScope.Person(id("person 0")), TimelineScope.Place("Berlin"), TimelineScope.RemoteAssets(List(15) { id("asset $it") }),
        TimelineScope.Map(GeoBounds.World), TimelineScope.Map(GeoBounds.World, MapFilter(archived = true)), TimelineScope.Map(GeoBounds.World, MapFilter(onlyFavorites = true)),
      )
      val feeds = scopes.associateWith { IndexFeed(db, indexQuery(it, world.session.account, world.zone)!!, Pace(time = testScheduler.timeSource)) }
      val latest = HashMap<TimelineScope, IndexSnapshot>()
      val jobs = feeds.map { (scope, feed) -> launch { feed.snapshots.collect { latest[scope] = it } } }
      runCurrent()
      val random = SplittableRandom(seed)
      repeat(6) { round ->
        val ids = List(4) { id("asset ${random.nextInt(40)}") }
        db.write(urgent = true) {
          when (random.nextInt(4)) {
            0 -> patchVisibility(ids, "archive", 1)
            1 -> patchTrashed(ids, 1)
            2 -> patchVisibility(ids, "locked", 1)
            else -> {
              patchFavorites(ids, random.nextBoolean(), 1)
              patchTrashed(ids.take(1), 1)
            }
          }
        }
        advanceTimeBy(5_000)
        runCurrent()
        for ((scope, feed) in feeds) {
          val fresh = world.index(scope)
          val here = latest.getValue(scope)
          assertTrue("seed $seed, round $round, $scope: ${world.names(fresh)} and ${world.names(here)}", here.shows(fresh))
          assertEquals("$scope", fresh.sectionStarts.toList(), here.sectionStarts.toList())
          if (scope == TimelineScope.Main()) taken += feed.patches
        }
      }
      for (scope in listOf(TimelineScope.Main(), TimelineScope.RecentlyTaken, TimelineScope.Person(id("person 0")))) {
        assertEquals("$scope", 1, feeds.getValue(scope).builds)
      }
      jobs.forEach { it.cancel() }
      runCurrent()
      db.close()
    }
    assertTrue("$taken", taken > 100)
  }

  @Test
  fun `what comes back is read`() = world {
    asset("a")
    val before = db.version.value
    db.write { patchVisibility(listOf(id("a")), "archive", 1) }
    assertEquals(1, db.changesSince(before).left.size)
    val archived = db.version.value
    db.write { patchVisibility(listOf(id("a")), "timeline", 1) }
    assertEquals(null, db.changesSince(archived).retiled)
    assertEquals("and so is both at once", null, db.changesSince(before).retiled)
  }

  @Test
  fun `what was out of the timeline changes nothing in it`() = world {
    asset("a", visibility = "archive")
    val before = db.version.value
    db.write { patchTrashed(listOf(id("a")), 1) }
    assertEquals(emptySet<Long>() to 1, db.changesSince(before).let { it.retiled to it.left.size })
    val trashed = db.version.value
    db.write { patchTrashed(listOf(id("a")), 2) }
    assertEquals("nothing happened", emptySet<String>(), db.changesSince(trashed).tables!! - "patch")
  }
}
