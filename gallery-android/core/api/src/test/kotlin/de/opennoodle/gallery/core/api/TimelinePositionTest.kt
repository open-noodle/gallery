package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.SplittableRandom

class TimelinePositionTest {
  /** Rows as key to day; a negative key is one with a high half. */
  private fun index(
    vararg rows: Pair<Int, Int>,
    order: TimelineOrder = TimelineOrder.NewestFirst,
    flags: Int = TileFlags.ON_SERVER,
    successors: RowSuccessors = RowSuccessors.None,
  ): IndexSnapshot {
    val days = IntArray(rows.size) { rows[it].second }
    val high = if (rows.any { it.first < 0 }) LongArray(rows.size) { if (rows[it].first < 0) 7 else 0 } else null
    return IndexSnapshot(
      1, rows.size, high, LongArray(rows.size) { Math.abs(rows[it].first).toLong() }, days, IntArray(rows.size), IntArray(rows.size) { flags },
      days.indices.filter { it == 0 || days[it] != days[it - 1] }.toIntArray(), order, successors,
    )
  }

  private fun key(low: Int) = RowKey(0, low.toLong())
  private fun anchor(row: Int, day: Int) = TimelineAnchor(key(row), day, 40)
  private fun successors(vararg pairs: Pair<Int, Int>) =
    RowSuccessors(pairs.map { it.first.toLong() }.toLongArray(), pairs.map { it.second.toLong() }.toLongArray())

  @Test
  fun `the anchor is the photo, wherever it is now`() {
    val before = index(5 to 20, 4 to 20, 3 to 19)
    assertEquals(TimelineAnchor(key(4), 20, 40), before.anchorAt(1, 40))
    assertEquals(3, index(9 to 21, 8 to 20, 5 to 20, 4 to 20, 3 to 19).positionOf(before.anchorAt(1, 40), before))
  }

  @Test
  fun `a device photo that turned out to be on the server already takes the anchor along`() {
    val after = index(7 to 21, 8 to 20, 2 to 20, 3 to 19, successors = successors(4 to 2))
    assertEquals(2, after.positionOf(anchor(4, 20)))
    // One that leads out of this timeline leads nowhere.
    val elsewhere = index(7 to 21, 3 to 19, successors = successors(4 to 2))
    assertEquals(1, elsewhere.positionOf(anchor(4, 20)))
  }

  @Test
  fun `what moved into the place of a removed photo takes its place`() {
    val before = index(6 to 20, 5 to 20, 4 to 20, 3 to 19, 2 to 19)
    assertEquals(1, index(6 to 20, 3 to 19, 2 to 19).positionOf(anchor(5, 20), before))
    assertEquals("the one before where none follows", 1, index(9 to 22, 6 to 20).positionOf(anchor(5, 20), before))
    assertEquals("nothing of it is left", 1, index(30 to 25, 31 to 18).positionOf(anchor(5, 20), before))
    assertEquals(-1, index().positionOf(anchor(5, 20), before))
  }

  @Test
  fun `the day is found where nothing else is known`() {
    val snapshot = index(9 to 30, 8 to 30, 7 to 20, 6 to 10)
    assertEquals(listOf(0, 0, 2, 2, 3, 3), listOf(40, 30, 25, 20, 15, 10).map { snapshot.positionOf(anchor(99, it)) })
    assertEquals("older than everything", 3, snapshot.positionOf(anchor(99, 5)))
    val ascending = index(6 to 10, 7 to 20, 8 to 30, 9 to 30, order = TimelineOrder.OldestFirst)
    assertEquals(listOf(0, 0, 1, 1, 2, 2, 3), listOf(5, 10, 15, 20, 25, 30, 40).map { ascending.positionOf(anchor(99, it)) })
  }

  /** Its days are in no order: a search by relevance would open at its end. */
  @Test
  fun `a ranked list knows no place for a day, so it starts at its top`() {
    val ranked = index(9 to 30, 8 to 10, 7 to 40, 6 to 40, 5 to 20, order = TimelineOrder.Ranked)
    for (day in listOf(50, 40, 25, 20, 5)) assertEquals("day $day", 0, ranked.positionOf(anchor(99, day)))
    assertEquals("a photo that is there is found", 3, ranked.positionOf(anchor(6, 40)))
    val fewer = ranked.without(2, setOf(8L))
    assertEquals("still ranked", TimelineOrder.Ranked, fewer.order)
    assertEquals(0, fewer.positionOf(anchor(99, 5)))
  }

  @Test
  fun `a screen's position survives being written down`() {
    val scopes = listOf(
      TimelineScope.Main(LibraryView.Spaces), TimelineScope.Favorites, TimelineScope.Archive, TimelineScope.Trash, TimelineScope.Videos,
      TimelineScope.RecentlyAdded, TimelineScope.RecentlyTaken, TimelineScope.Album(RemoteId(1, 2)), TimelineScope.Space(RemoteId(1, 2)),
      TimelineScope.SpaceAlbum(RemoteId(1, 2), RemoteId(3, 4)), TimelineScope.Person(RemoteId(1, 2)), TimelineScope.Place("Berlin"),
      TimelineScope.Partner(RemoteId(1, 2)), TimelineScope.DeviceAlbum("external_primary", "-12"),
      TimelineScope.RemoteAssets(listOf(RemoteId(1, 2))), TimelineScope.Other("memory", "x"),
    )
    for (scope in scopes) {
      val position = TimelinePosition(scope, 4, TimelineAnchor(RowKey(1, -2), 20, -40))
      assertEquals(position, Json.decodeFromString<TimelinePosition>(Json.encodeToString(position)))
    }
  }

  @Test
  fun `a diff names what came, went, was uploaded and goes on as another row`() {
    val earlier = index(6 to 20, 5 to 20, 4 to 20, 3 to 19, flags = TileFlags.ON_DEVICE)
    val later = index(9 to 21, 6 to 20, 2 to 20, 3 to 19, successors = successors(5 to 2, 4 to 77))
    val diff = SnapshotDiff.between(earlier, later)
    assertArrayEquals(intArrayOf(1, 2), diff.removed)
    assertArrayEquals(intArrayOf(0, 2), diff.inserted)
    assertArrayEquals(intArrayOf(1, 3), diff.merged)
    assertEquals(mapOf(key(5) to key(2)), diff.continued)
    val none = SnapshotDiff.between(later, later)
    assertEquals(listOf(0, 0, 0, 0), listOf(none.removed.size, none.inserted.size, none.merged.size, none.continued.size))
  }

  @Test
  fun `rows of a server's search are told apart by both halves of their key`() {
    val diff = SnapshotDiff.between(index(5 to 20, -4 to 20), index(-5 to 20, -4 to 20))
    assertArrayEquals(intArrayOf(0), diff.removed)
    assertArrayEquals(intArrayOf(0), diff.inserted)
    assertEquals(1, index(5 to 20, -5 to 20).positionOf(RowKey(7, 5)))
    assertEquals("also from a list without the one to a list without the other", 1, SnapshotDiff.between(index(-5 to 20), index(5 to 20)).removed.size)
  }

  @Test
  fun `the diff of random lists is the difference of their sets`() {
    val random = SplittableRandom(5)
    repeat(200) {
      fun some() = (1..200).filter { random.nextInt(3) > 0 }.map { (if (it % 50 == 0 && random.nextBoolean()) -it else it * 37) to 1 }.toTypedArray()
      val a = index(*some())
      val b = index(*some())
      fun keys(of: IndexSnapshot) = List(of.size) { of.key(it) }
      val diff = SnapshotDiff.between(a, b)
      assertEquals(keys(a) - keys(b).toSet(), diff.removed.map { a.key(it) })
      assertEquals(keys(b) - keys(a).toSet(), diff.inserted.map { b.key(it) })
    }
  }

  @Test
  fun `two snapshots show the same when every tile does`() {
    val one = index(2 to 20, 1 to 19)
    assertTrue(one.shows(index(2 to 20, 1 to 19, successors = successors(3 to 1))))
    assertFalse(one.shows(index(2 to 20, 1 to 18)))
    assertFalse(one.shows(index(2 to 20)))
    assertFalse(one.shows(index(3 to 20, 1 to 19)))
    assertFalse(one.shows(index(-2 to 20, 1 to 19)))
    assertFalse(one.shows(index(2 to 20, 1 to 19, flags = 0)))
    assertFalse(one.shows(index(2 to 20, 1 to 19, order = TimelineOrder.OldestFirst)))
    assertFalse(one.shows(one.with(2, intArrayOf(1, 0), one.flags)))
    assertNull(RowSuccessors.None.of(key(1)))
  }

  @Test
  fun `nothing is called empty while it may only not have arrived`() {
    val photos = TimelineScope.Main()
    val never = SyncStatus()
    assertEquals(EmptyTimeline.NothingInView, emptyTimeline(TimelineScope.Main(LibraryView.Spaces), SyncStatus(isRunning = true), true))
    assertEquals(EmptyTimeline.Arriving, emptyTimeline(photos, SyncStatus(isRunning = true, completedAt = 1), true))
    assertEquals(EmptyTimeline.Arriving, emptyTimeline(photos, never, true))
    assertEquals(EmptyTimeline.Unreachable, emptyTimeline(photos, never, false))
    assertEquals(EmptyTimeline.NothingHere, emptyTimeline(photos, SyncStatus(completedAt = 1), false))
    assertEquals(EmptyTimeline.NothingHere, emptyTimeline(photos, null, false))
    assertEquals(EmptyTimeline.NothingHere, emptyTimeline(TimelineScope.DeviceAlbum("v", "b"), never, false))
  }

  @Test
  fun `the same places are the same rows and days in the same order, whatever the tiles show`() {
    fun list(keys: LongArray, days: IntArray, flags: Int = 0, order: TimelineOrder = TimelineOrder.NewestFirst) =
      IndexSnapshot(1, keys.size, null, keys, days, IntArray(keys.size), IntArray(keys.size) { flags }, intArrayOf(0), order)
    val one = list(longArrayOf(1, 2, 3), intArrayOf(5, 5, 4))
    assertTrue(one.hasSamePlaces(list(longArrayOf(1, 2, 3), intArrayOf(5, 5, 4), flags = 7)))
    assertTrue(one.hasSamePlaces(one.with(2, IntArray(3), IntArray(3))))
    assertFalse(one.hasSamePlaces(list(longArrayOf(1, 3, 2), intArrayOf(5, 5, 4))))
    assertFalse(one.hasSamePlaces(list(longArrayOf(1, 2, 3), intArrayOf(5, 4, 4))))
    assertFalse(one.hasSamePlaces(list(longArrayOf(1, 2), intArrayOf(5, 5))))
    assertFalse(one.hasSamePlaces(list(longArrayOf(1, 2, 3), intArrayOf(5, 5, 4), order = TimelineOrder.LastAddedFirst)))
  }

  @Test
  fun `a list that only grows at its end keeps every place it had`() {
    fun list(keys: LongArray, days: IntArray, order: TimelineOrder = TimelineOrder.NewestFirst) =
      IndexSnapshot(1, keys.size, null, keys, days, IntArray(keys.size), IntArray(keys.size), intArrayOf(0), order)
    val one = list(longArrayOf(1, 2, 3), intArrayOf(5, 5, 4))
    assertTrue(list(longArrayOf(1, 2, 3, 4), intArrayOf(5, 5, 4, 4)).grows(one))
    assertTrue(list(longArrayOf(1, 2, 3, 4, 5), intArrayOf(5, 5, 4, 3, 2)).grows(one))
    assertFalse("the same", one.grows(one))
    assertFalse("shorter", list(longArrayOf(1, 2), intArrayOf(5, 5)).grows(one))
    assertFalse("one came in between", list(longArrayOf(1, 4, 2, 3), intArrayOf(5, 5, 5, 4)).grows(one))
    assertFalse("at the start", list(longArrayOf(4, 1, 2, 3), intArrayOf(6, 5, 5, 4)).grows(one))
    assertFalse("another day", list(longArrayOf(1, 2, 3, 4), intArrayOf(5, 4, 4, 4)).grows(one))
    assertFalse("another order", list(longArrayOf(1, 2, 3, 4), intArrayOf(5, 5, 4, 4), TimelineOrder.OldestFirst).grows(one))
  }
}
