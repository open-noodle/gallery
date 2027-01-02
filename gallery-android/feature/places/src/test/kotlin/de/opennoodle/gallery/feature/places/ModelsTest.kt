package de.opennoodle.gallery.feature.places

import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.PageTimeline
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** map.state.dart, map.widget.dart and map_bottom_sheet_timeline_test.dart, without their screens. */
@OptIn(ExperimentalCoroutinesApi::class)
class ModelsTest {
  private val places = FakePlaces()
  private val timelines = FakeTimelines()
  private val settings = FakeSettings()
  private val server = MutableStateFlow(MapServer("https://x/light", "https://x/dark"))
  private val europe = GeoBounds(40.0, 0.0, 60.0, 20.0)
  private val asia = GeoBounds(10.0, 60.0, 50.0, 120.0)
  private val berlin = GeoPoint(52.5, 13.4)

  private fun TestScope.map() = MapModel(backgroundScope, FakeCollections(places), timelines, settings, server, StandardTestDispatcher(testScheduler)).also { model ->
    backgroundScope.launch { model.state.collect { } }
    runCurrent()
  }

  private fun TestScope.rest() {
    advanceTimeBy(201)
    runCurrent()
  }

  private fun ready(size: Int) = TimelineState.Ready(snapshot(size))
  private fun MapModel.size() = (state.value.photos as? PhotosState.Shown)?.photos?.snapshot?.size

  @Test
  fun `what is in sight is marked and listed`() = runTest {
    val map = map()
    places.marked.value = markers(berlin, GeoPoint(35.0, 100.0))
    runCurrent()
    assertEquals("nothing is, before the map is anywhere", 0, map.state.value.clusters.size)
    assertEquals(0, timelines.opened.size)
    map.shows(europe, 5.0)
    runCurrent()
    assertEquals(listOf(0), map.state.value.clusters.map { it.newest })
    rest()
    assertEquals(TimelineScope.Map(europe, MapFilter()), timelines.opened.single().scope)
    timelines.opened.single().state.value = ready(7)
    runCurrent()
    assertEquals(7, map.size())
  }

  @Test
  fun `the list stays until the next one is there, and what a moving map passes is not read`() = runTest {
    val map = map()
    map.shows(europe, 5.0)
    rest()
    timelines.opened.single().state.value = ready(7)
    for (i in 1..5) {
      map.shows(GeoBounds(0.0, i.toDouble(), 10.0, 20.0), 5.0)
      advanceTimeBy(50)
      runCurrent()
    }
    map.shows(asia, 5.0)
    rest()
    assertEquals(listOf(europe, asia), timelines.opened.map { (it.scope as TimelineScope.Map).bounds })
    assertTrue(timelines.opened[0].isClosed)
    assertEquals("the one before, until then", 7, map.size())
    timelines.opened[1].state.value = ready(2)
    runCurrent()
    assertEquals(2, map.size())
  }

  @Test
  fun `under an open viewer nothing is read and nothing changes, and after it everything is as it is now`() = runTest {
    val map = map()
    places.marked.value = markers(berlin)
    map.shows(europe, 5.0)
    rest()
    timelines.opened.single().state.value = ready(7)
    runCurrent()
    map.cover(true)
    runCurrent()
    val before = map.state.value
    map.shows(asia, 5.0)
    settings.change { it.copy(map = MapSettings(filter = MapFilter(partners = true))) }
    places.marked.value = markers(berlin, berlin)
    rest()
    assertSame(before, map.state.value)
    assertEquals(1, timelines.opened.size)
    map.cover(false)
    rest()
    assertEquals(TimelineScope.Map(europe, MapFilter(partners = true)), timelines.opened.last().scope)
    assertEquals("what it was, until that is read", 7, map.size())
    assertEquals(2, map.state.value.index!!.markers.size)
  }

  @Test
  fun `every choice is kept, and reaches the markers and the list`() = runTest {
    val map = map()
    map.shows(europe, 5.0)
    rest()
    map.choose { it.copy(filter = MapFilter(onlyFavorites = true, archived = true, partners = true, days = 7)) }
    rest()
    val chosen = MapFilter(onlyFavorites = true, archived = true, partners = true, days = 7)
    assertEquals(chosen, settings.state.value.map.filter)
    assertEquals(chosen, places.filters.last())
    assertEquals(TimelineScope.Map(europe, chosen), timelines.opened.last().scope)
    val opened = timelines.opened.size
    map.choose { it.copy(theme = ThemeChoice.Dark) }
    rest()
    assertEquals("a theme is no reason to read anything", opened, timelines.opened.size)
    assertEquals(ThemeChoice.Dark, settings.state.value.map.theme)
  }

  private val travels = named(
    Triple(GeoPoint(38.7, -9.1), "Lisbon", "Portugal"), Triple(GeoPoint(41.15, -8.6), "Porto", "Portugal"), Triple(GeoPoint(35.0, 135.8), "Kyoto", "Japan"),
    Triple(GeoPoint(0.0, 0.0), null, null),
  )

  @Test
  fun `a search narrows the pins, the clusters and the list to the same places, and ending it brings everything back`() = runTest {
    val map = map()
    places.marked.value = travels
    map.shows(GeoBounds.World, 1.0)
    rest()
    assertNull(map.state.value.places)
    assertEquals(4, map.state.value.index!!.markers.size)
    map.search("")
    rest()
    assertEquals("opened, nothing changes yet", 1, timelines.opened.size)
    map.search("portugl")
    rest()
    assertEquals(setOf("Portugal"), map.state.value.places)
    assertEquals(2, map.state.value.index!!.markers.size)
    assertEquals(2, map.state.value.clusters.sumOf { it.count })
    assertEquals(TimelineScope.Map(GeoBounds.World, MapFilter(), setOf("Portugal")), timelines.opened.last().scope)
    assertEquals("a search reads no photo's place anew", 1, places.filters.size)
    val opened = timelines.opened.size
    map.search("portugal")
    rest()
    assertEquals("letters that name the same places change nothing", opened, timelines.opened.size)
    map.search("dog")
    rest()
    assertEquals("what is no place", emptySet<String>(), map.state.value.places)
    assertEquals(0, map.state.value.index!!.markers.size)
    map.search(null)
    rest()
    assertNull(map.state.value.places)
    assertEquals(4, map.state.value.index!!.markers.size)
    assertEquals(TimelineScope.Map(GeoBounds.World, MapFilter()), timelines.opened.last().scope)
  }

  @Test
  fun `a search lasts over photos read again`() = runTest {
    val map = map()
    places.marked.value = travels
    map.shows(GeoBounds.World, 1.0)
    map.search("kyoto")
    rest()
    assertEquals(1, map.state.value.index!!.markers.size)
    places.marked.value = named(Triple(GeoPoint(35.0, 135.8), "Kyoto", "Japan"), Triple(GeoPoint(35.1, 135.8), "Kyoto", "Japan"), Triple(berlin, "Berlin", "Germany"))
    rest()
    assertEquals(2, map.state.value.index!!.markers.size)
  }

  @Test
  fun `a list that cannot be read says so`() = runTest {
    val map = map()
    map.shows(europe, 5.0)
    rest()
    timelines.opened.single().state.value = TimelineState.Failed(IllegalStateException())
    runCurrent()
    val failed = map.state.value.photos as PhotosState.Failed
    failed.retry!!()
    assertEquals("Retry reads the list again", 1, timelines.opened.single().refreshes)
  }

  @Test
  fun `a map is as dark as the device, or as it was said to be (map_theme_override_test)`() {
    for (device in listOf(true, false)) {
      assertEquals(device, MapSettings().isDark(device))
      assertTrue(MapSettings(ThemeChoice.Dark).isDark(device))
      assertFalse(MapSettings(ThemeChoice.Light).isDark(device))
    }
    val server = MapServer("https://x/light", "http://x/dark")
    assertEquals("http://x/dark", server.look(true).style)
    assertEquals("https://x/light", server.look(false).style)
    assertNull("no style yet", MapServer().look(false).style)
    assertNull("nothing but the web", MapServer("file:///data/x", "asset://x").look(false).style)
    assertNull(MapServer("file:///data/x", "asset://x").look(true).style)
  }

  @Test
  fun `places are ordered as the language orders them, with the viewer's home`() = runTest {
    val model = PlacesModel(backgroundScope, FakeCollections(places), server, StandardTestDispatcher(testScheduler))
    backgroundScope.launch { model.state.collect { } }
    assertNull(model.state.value.places)
    places.list.value = listOf("Zürich", "berlin", "Ávila", "Berlin", "Paris").map { place(it) }
    places.marked.value = markers(berlin, berlin)
    runCurrent()
    assertEquals(listOf("Ávila", "berlin", "Berlin", "Paris", "Zürich"), model.state.value.places!!.map { it.city })
    assertEquals(13.4, model.state.value.home!!.longitude, 1e-6)
  }

  @Test
  fun `a place shows its photos, and where it is`() = runTest {
    places.list.value = listOf(place("Berlin", at = berlin), place("Paris", at = null))
    val model = PlaceModel(backgroundScope, FakeCollections(places), timelines, server, "Berlin")
    val job = backgroundScope.launch { model.state.collect { } }
    runCurrent()
    assertEquals(TimelineScope.Place("Berlin"), timelines.opened.single().scope)
    timelines.opened.single().state.value = ready(3)
    runCurrent()
    assertEquals(berlin, model.state.value.at)
    assertEquals(3, (model.state.value.photos as PhotosState.Shown).photos.snapshot.size)
    job.cancel()
    advanceTimeBy(5_001)
    runCurrent()
    assertTrue(timelines.opened.single().isClosed)
  }

  @Test
  fun `a search shown on a place's page brings its own photos, and closing it the place's again`() = runTest {
    val own = FakeTimelines.Source(TimelineScope.Place("Berlin")).apply { photos = listOf(details(1)) }
    // The search numbers its rows itself: the phone's list knows nothing of this one.
    val search = FakeTimelines.Source(TimelineScope.Place("Berlin")).apply { photos = listOf(details(900, "found")) }
    val page = PageTimeline(own, backgroundScope)
    val port = object : TimelinePort {
      override fun open(scope: TimelineScope) = page
      override suspend fun rowOf(asset: RemoteId): RowKey? = null
    }
    val model = PlaceModel(backgroundScope, FakeCollections(places), port, server, "Berlin")
    backgroundScope.launch { model.state.collect { } }
    suspend fun details(rows: List<RowKey>) = (model.state.value.photos as PhotosState.Shown).photos.source.details(rows)
    own.state.value = ready(1)
    runCurrent()
    assertEquals(listOf("photo 1.jpg"), details(listOf(RowKey(0, 1))).map { it.name })
    page.show(search)
    search.state.value = ready(1)
    runCurrent()
    assertEquals(listOf("found.jpg"), details(listOf(RowKey(0, 900))).map { it.name })
    page.show(null)
    runCurrent()
    assertEquals(listOf("photo 1.jpg"), details(listOf(RowKey(0, 1))).map { it.name })
  }

  @Test
  fun `where several photos are from is not known, of one it is`() = runTest {
    val mutations = FakeMutations()
    val edits = LocationEdits(FakeCollections(places), mutations)
    places.known[id("a")] = berlin
    places.known[id("b")] = berlin
    assertEquals(berlin, edits.known(listOf(id("a"))))
    assertNull(edits.known(listOf(id("a"), id("b"))))
    assertNull(edits.known(listOf(id("c"))))
    assertEquals(listOf(id("a"), id("b")), edits.save(listOf(id("a"), id("b")), berlin).done)
    assertEquals(Mutation.SetLocation(listOf(id("a"), id("b")), 52.5, 13.4), mutations.asked.single())
  }
}
