package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapMarkers
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `getPlaces` of remote_asset.repository.dart, asset_provider_test.dart, map_repository_test.dart and map_state_provider_test.dart. */
class DatabasePlacesTest {
  private val World.read get() = DatabaseCollections(db)
  private suspend fun World.places(): List<Place> = read.places(session.account).first().sortedBy { it.city }
  private suspend fun World.markers(filter: MapFilter = MapFilter(), account: AccountKey = session.account): MapMarkers =
    read.markers(account, filter) { World.millis(World.NOW) }.first()

  private suspend fun World.marked(filter: MapFilter = MapFilter()) = markers(filter).let { found -> names(List(found.size) { found.row(it).low }) }

  @Test
  fun `the places are the cities of my own photos, with the newest of each`() = world {
    partner("partner")
    for ((name, at, city) in listOf(Triple("old", "2024-01-01T12:00:00Z", "Paris"), Triple("new", "2024-03-01T12:00:00Z", "Paris"), Triple("mid", "2024-02-01T12:00:00Z", "Paris"), Triple("home", "2024-01-01T12:00:00Z", "Berlin"))) {
      asset(name, at = at)
      taken(name, 48.0, if (name == "new") 2.5 else 2.0, city)
    }
    asset("partner's", owner = "partner", at = "2024-04-01T12:00:00Z")
    taken("partner's", 48.0, 2.0, "Paris")
    asset("only theirs", owner = "partner")
    taken("only theirs", 1.0, 1.0, "Rome")
    for ((name, visibility, deleted) in listOf(Triple("archived", "archive", false), Triple("locked", "locked", false), Triple("trashed", "timeline", true))) {
      asset(name, visibility = visibility, deleted = deleted)
      taken(name, 1.0, 1.0, "Nowhere")
    }
    asset("city unknown")
    taken("city unknown", 1.0, 1.0)
    assertEquals(listOf("Berlin", "Paris"), places().map { it.city })
    val paris = places().last()
    assertEquals("new", nameOf(paris.cover.ref.remote!!))
    assertEquals(GeoPoint(48.0, 2.5), paris.at)
    assertEquals("as many as its page shows", shows(TimelineScope.Place("Paris")).size, paris.photos)
    assertEquals(4, paris.photos)
  }

  @Test
  fun `a place says its country, where its photos say one, for list search`() = world {
    asset("photo")
    city("photo", "Kyoto", country = " Japan ")
    asset("other")
    city("other", "Nowhere")
    assertEquals(listOf("Japan" to "Kyoto", null to "Nowhere"), places().map { it.country to it.city })
  }

  @Test
  fun `a place whose photos have no coordinates has no point`() = world {
    asset("photo")
    city("photo", "Berlin")
    assertNull(places().single().at)
  }

  @Test
  fun `the list and the markers change with what is synced`() = world {
    asset("photo")
    taken("photo", 1.0, 2.0, "Berlin")
    coroutineScope {
      val named = async(Dispatchers.Default) { read.places(session.account).first { list -> list.map { it.city } == listOf("Rome") } }
      val moved = async(Dispatchers.Default) { read.markers(session.account, MapFilter()) { 0 }.first { it.size == 1 && it.latitude(0) == 42.0 } }
      taken("photo", 42.0, 12.0, "Rome")
      named.await()
      moved.await()
    }
  }

  @Test
  fun `markers are what the viewer may see on a map`() = world {
    partner("partner")
    member("space")
    member("quiet", shown = false)
    for ((name, owner) in listOf("mine" to viewer, "partner's" to "partner", "theirs" to "peer", "hidden away" to "peer", "stranger's" to "peer")) {
      asset(name, owner = owner)
      taken(name, 1.0, 2.0)
    }
    inSpace("space", "theirs")
    inSpace("quiet", "hidden away")
    assertEquals(setOf("mine", "theirs"), marked().toSet())
    assertEquals(setOf("mine", "theirs", "partner's"), marked(MapFilter(partners = true)).toSet())
    val found = markers()
    assertEquals(setOf("mine"), names((0 until found.size).filter(found::isOwn).map { found.row(it).low }).toSet())
  }

  @Test
  fun `a marker says its city and country, for the map's search`() = world {
    asset("named")
    city("named", "Kyoto", GeoPoint(35.0, 135.8), country = "Japan")
    asset("unnamed")
    taken("unnamed", 1.0, 1.0)
    val found = markers()
    assertEquals(setOf("Kyoto" to "Japan", null to null), (0 until found.size).map { found.city(it) to found.country(it) }.toSet())
  }

  @Test
  fun `coordinates there are none of are no markers`() = world {
    for ((name, at) in listOf("fine" to (90.0 to -180.0), "too far north" to (90.1 to 0.0), "too far west" to (0.0 to -180.5), "endless" to (Double.POSITIVE_INFINITY to 0.0))) {
      asset(name)
      taken(name, at.first, at.second)
    }
    asset("half")
    db.write { upsert(RemoteTable.RemoteExif, id("half"), null, null, null, null, null, null, null, null, null, null, null, null, 1.0, null, null, null, null, null, null, null, null) }
    assertEquals(listOf("fine"), marked())
    assertEquals(GeoPoint(90.0, -180.0), read.locationOf(session.account, id("fine")))
    assertNull(read.locationOf(session.account, id("too far north")))
    assertNull(read.locationOf(session.account, id("half")))
  }

  @Test
  fun `nothing of it is another account's`() = world {
    asset("photo")
    taken("photo", 1.0, 2.0, "Berlin")
    val other = AccountKey(id("somebody"), "here")
    assertEquals(0, markers(account = other).size)
    assertEquals(emptyList<Place>(), read.places(other).first())
    assertNull(read.locationOf(other, id("photo")))
    assertTrue(read.details(other, listOf(markers().row(0))).isEmpty())
    assertEquals(1, read.details(session.account, listOf(markers().row(0))).size)
    val another = AccountKey(session.account.userId, "a sign-in that ended")
    assertEquals("the same user, another sign-in", 0, markers(account = another).size)
  }

  @Test
  fun `a list that is opened again begins with what it was`() = world {
    asset("photo")
    taken("photo", 1.0, 2.0, "Berlin")
    val read = read
    assertEquals(1, read.places(session.account).first().size)
    asset("other")
    taken("other", 1.0, 2.0, "Paris")
    assertEquals(listOf("Berlin"), read.places(session.account).first().map { it.city })
  }

  /** Measured with 200,000 photos: reading by photo takes about 0.3 s however few there are, by place as long as there are many. */
  @Test
  fun `a map of most photos is read by photo, any other by place`() = world {
    for (i in 1..12) asset("photo $i")
    for (i in 1..5) taken("photo $i", 50.0, 10.0)
    suspend fun isFull(filter: MapFilter = MapFilter(), within: GeoBounds = GeoBounds.World) = db.read { isMapFull(filter, within) }
    assertFalse("five of twelve", isFull())
    taken("photo 6", -10.0, 179.0)
    assertTrue("half", isFull())
    assertFalse("the archive is not in the timeline's index", isFull(MapFilter(archived = true)))
    assertFalse("part of the map", isFull(within = GeoBounds(40.0, 0.0, 60.0, 20.0)))
    for (i in 7..12) taken("photo $i", -10.0, -179.0)
    assertTrue("across the date line", isFull(within = GeoBounds(-20.0, 170.0, 0.0, -170.0)))
    assertFalse("only one of them lies here", isFull(within = GeoBounds(-20.0, 170.0, 0.0, -179.5)))
    assertFalse("and not the other way around", isFull(within = GeoBounds(-20.0, -170.0, 0.0, 170.0)))
  }

  @Test
  fun `a map that is open follows what is synced, whichever way it is read`() = world {
    for (i in 1..6) asset("photo $i")
    taken("photo 1", 50.0, 10.0)
    suspend fun becomes(size: Int, change: suspend () -> Unit) = coroutineScope {
      val seen = Channel<Int>(Channel.UNLIMITED)
      val open = launch(Dispatchers.Default) { read.markers(session.account, MapFilter()) { 0 }.collect { seen.send(it.size) } }
      withTimeout(10_000) {
        seen.receive()
        change()
        while (seen.receive() != size) { /* not yet */ }
      }
      open.cancel()
    }
    becomes(5) { for (i in 2..5) taken("photo $i", 50.0, 10.0) }
    assertTrue(db.read { isMapFull(MapFilter(), GeoBounds.World) })
    becomes(6) { taken("photo 6", 50.0, 10.0) }
    becomes(1) { for (i in 2..6) asset("photo $i", visibility = "archive") }
  }

  @Test
  fun `read by photo, a map follows the timeline's index and looks places up, and its list is not sorted`() = world {
    suspend fun plan(sql: String) = db.read { query("EXPLAIN QUERY PLAN $sql") { it.text(3) } }
    for (sql in listOf(MAP_BY_PHOTO, MARKERS_BY_PHOTO)) {
      val plan = plan(sql)
      assertEquals("SCAN r USING INDEX remote_asset_timeline", plan.first())
      assertTrue("$plan", plan.any { it == "SEARCH e USING INDEX sqlite_autoindex_remote_exif_1 (asset_id=?)" })
    }
    assertTrue(plan(MAP_BY_PHOTO).none { "TEMP B-TREE" in it })
    assertTrue(plan(MAP_BY_PLACE).any { it == "SEARCH e USING INDEX remote_exif_place (latitude>? AND latitude<?)" })
  }
}
