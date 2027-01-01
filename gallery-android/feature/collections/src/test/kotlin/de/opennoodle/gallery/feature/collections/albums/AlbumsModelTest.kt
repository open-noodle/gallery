package de.opennoodle.gallery.feature.collections.albums

import de.opennoodle.gallery.feature.collections.tag
import de.opennoodle.gallery.core.api.AlbumFilter
import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumOperation
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.DisabledReason
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.feature.collections.DAY
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeSettings
import de.opennoodle.gallery.feature.collections.NOW
import de.opennoodle.gallery.feature.collections.album
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.feature.collections.id
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `album_selector.widget.dart`, `album_sort_by_options.provider.dart`, `remote_album.service.dart` (search), as the Albums tab has them. */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumsModelTest {
  @Test
  fun `tapping the sort that is chosen turns it round, another starts the right way round`() {
    val start = AlbumListSettings(AlbumSortMode.Title, reverse = false)
    assertEquals(AlbumListSettings(AlbumSortMode.Title, reverse = true), start.choose(AlbumSortMode.Title))
    assertEquals(AlbumListSettings(AlbumSortMode.Title, reverse = false), start.choose(AlbumSortMode.Title).choose(AlbumSortMode.Title))
    assertEquals(AlbumListSettings(AlbumSortMode.PhotoCount, reverse = false), start.choose(AlbumSortMode.Title).choose(AlbumSortMode.PhotoCount))
  }

  @Test
  fun `the cards are of the middle size until pinched or chosen, and stay as they were left`() = runTest(UnconfinedTestDispatcher()) {
    val settings = FakeSettings()
    val model = AlbumsModel(backgroundScope, FakeCollections(), settings, MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    backgroundScope.launch { model.state.collect { } }
    assertEquals(CardDensity.Medium, model.state.value.density)
    model.density(CardDensity.Large)
    assertEquals(CardDensity.Large, settings.state.value.cards.albums)
    assertEquals(CardDensity.Large, model.state.value.density)
    assertEquals(CardDensity.Large, settings.state.value.cards.spaces)
  }

  @Test
  fun `the first visit shows the newest albums first`() {
    val state = AlbumsState(listOf(album("old", lastAt = NOW - 9 * DAY), album("new", lastAt = NOW), album("empty", photos = 0, lastAt = null, firstAt = null)), AppSettings().albums, context())
    assertEquals(listOf("new", "old", "empty"), state.shown(ListQuery(), AlbumFilter.All).map { it.name })
  }

  @Test
  fun `search finds names and descriptions, and the filter says whose`() {
    val state = AlbumsState(
      listOf(album("Alps", description = "skiing"), album("Beach", owner = "ben"), album("Ski club", owner = "ben"), album("City")), AlbumListSettings(AlbumSortMode.Title), context(),
    )
    assertEquals(listOf("Alps", "Ski club"), state.shown(ListQuery("ski"), AlbumFilter.All).map { it.name })
    assertEquals("the filter row first, then the search", listOf("Ski club"), state.shown(ListQuery("ski"), AlbumFilter.SharedWithMe).map { it.name })
    assertEquals("by owner", listOf("Beach", "Ski club"), state.shown(ListQuery(tokens = listOf(ListToken("${id("ben")}", "Ben"))), AlbumFilter.All).map { it.name })
    assertEquals(listOf("Alps", "City"), state.shown(ListQuery(), AlbumFilter.Mine).map { it.name })
    assertEquals(listOf("Beach", "Ski club"), state.shown(ListQuery(), AlbumFilter.SharedWithMe).map { it.name })
  }

  @Test
  fun `the list's search keeps the list's sort, and follows it when it changes`() {
    val albums = listOf(album("Summer 2024", lastAt = NOW), album("Lisbon", lastAt = NOW - DAY), album("Summer in Portugal", lastAt = NOW - 2 * DAY))
    fun shown(list: AlbumListSettings) = AlbumsState(albums, list, context()).shown(ListQuery("sumer"), AlbumFilter.All).map { it.name }
    assertEquals(listOf("Summer 2024", "Summer in Portugal"), shown(AlbumListSettings(AlbumSortMode.MostRecent)))
    assertEquals(listOf("Summer in Portugal", "Summer 2024"), shown(AlbumListSettings(AlbumSortMode.Title).choose(AlbumSortMode.Title)))
  }

  @Test
  fun `only an owner deletes, and not without the server`() {
    val mine = album("mine")
    val theirs = album("theirs", owner = "ben", role = AlbumRole.Editor)
    assertEquals(CollectionAccess.Allowed, AlbumsState(listOf(mine), context = context()).access(AlbumOperation.Delete, mine))
    assertEquals(CollectionAccess.Hidden, AlbumsState(listOf(theirs), context = context()).access(AlbumOperation.Delete, theirs))
    assertEquals(CollectionAccess.Disabled(DisabledReason.Offline), AlbumsState(context = context(online = false)).access(AlbumOperation.Delete, mine))
    assertEquals(CollectionAccess.Hidden, AlbumsState(context = context(readOnly = true)).access(AlbumOperation.Delete, mine))
  }

  @Test
  fun `making an album needs the server and somebody signed in`() {
    assertEquals(CollectionAccess.Allowed, AlbumsState(context = context()).create)
    assertEquals(CollectionAccess.Disabled(DisabledReason.Offline), AlbumsState(context = context(online = false)).create)
    assertEquals(CollectionAccess.Hidden, AlbumsState(context = context(readOnly = true)).create)
    assertEquals(CollectionAccess.Hidden, AlbumsState(context = context(viewer = null)).create)
  }

  @Test
  fun `the list is what was synced, and while the first sync runs no album is not yet no album`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections()
    val status = MutableStateFlow(SyncStatus(isRunning = true))
    collections.albumList.value = null
    val model = AlbumsModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context()), status) {}
    backgroundScope.launch { model.state.collect { } }
    assertNull(model.state.value.albums)
    collections.albumList.value = emptyList()
    assertTrue(model.state.value.isFirstSync)
    status.value = SyncStatus(completedAt = NOW)
    assertFalse(model.state.value.isFirstSync)
    collections.albumList.value = listOf(album("Alps"))
    assertEquals(listOf("Alps"), model.state.first().albums!!.map { it.name })
  }

  @Test
  fun `a new album is named as typed, without the spaces around it, and sorting is remembered`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections()
    val settings = FakeSettings()
    val model = AlbumsModel(backgroundScope, collections, settings, MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    model.create("  Alps  ", " in winter ").await()
    assertEquals(CollectionChange.CreateAlbum("Alps", "in winter"), collections.changes.single())
    model.sort(AlbumSortMode.Title)
    model.toggleView()
    assertEquals(AlbumListSettings(AlbumSortMode.Title, reverse = false, grid = true), settings.state.value.albums)
  }

  @Test
  fun `a tag narrows the list to its albums and those of the tags below it, and the search finds by tag`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections().apply {
      albumList.value = listOf(album("Alps"), album("Lisbon"), album("Garden", owner = "ben"))
      albumTags.set(listOf(tag("Trips", "Lisbon"), tag("Trips/Ski", "Alps"), tag("Home", "Garden"), tag("Photos only")))
    }
    val model = AlbumsModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context(tags = true)), MutableStateFlow(SyncStatus())) {}
    backgroundScope.launch { model.state.collect { } }
    fun shown(words: String = "", filter: AlbumFilter = AlbumFilter.All) = model.state.value.shown(ListQuery(words), filter).map { it.name }.toSet()
    assertEquals(listOf("Home", "Trips", "Trips/Ski"), model.state.value.tagChoices.map { it.value })
    assertEquals("by tag", setOf("Alps"), shown("ski"))
    model.choose(id("Trips"))
    assertEquals(setOf("Alps", "Lisbon"), shown())
    assertEquals("with the search", setOf("Lisbon"), shown("lisb"))
    assertEquals("with whose they are", emptySet<String>(), shown(filter = AlbumFilter.SharedWithMe))
    collections.albumTags.set(listOf(tag("Trips"), tag("Home", "Garden")))
    assertNull("on no album any more, it narrows nothing", model.state.value.tag)
    assertEquals(3, shown().size)
    model.show(id("Home"))
    assertEquals(setOf("Garden"), shown())
    assertEquals("the list begins anew", 1, model.shows.value)
  }

  @Test
  fun `without tags turned on there are none, and the list is as it was`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections().apply {
      albumList.value = listOf(album("Alps"))
      albumTags.set(listOf(tag("Trips", "Alps")))
    }
    val model = AlbumsModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    backgroundScope.launch { model.state.collect { } }
    assertNull(model.state.value.tags)
    assertEquals(emptyList<Any>(), model.state.value.tagChoices)
  }
}
