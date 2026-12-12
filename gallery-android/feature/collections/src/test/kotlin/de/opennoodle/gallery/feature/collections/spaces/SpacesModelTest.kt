package de.opennoodle.gallery.feature.collections.spaces

import de.opennoodle.gallery.core.api.AlbumListSettings
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.feature.collections.FakeCollections
import de.opennoodle.gallery.feature.collections.FakeSettings
import de.opennoodle.gallery.feature.collections.context
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.feature.collections.id
import de.opennoodle.gallery.feature.collections.space
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

private val Lenient = Json { ignoreUnknownKeys = true }

/** `app_config_test.dart` (the sorts of spaces and their albums), `spaces_page_test.dart` (create, refresh). */
@OptIn(ExperimentalCoroutinesApi::class)
class SpacesModelTest {
  @Test
  fun `sorts start as in the Flutter app, and survive being stored`() {
    val first = AppSettings()
    assertEquals(SpaceSortMode.RecentActivity, first.spaceSort)
    assertEquals(false, first.spaceSortReverse)
    assertEquals(SpaceAlbumSortMode.RecentlyLinked, first.spaceAlbumSort)
    assertEquals(SpacePick.AllOrNothing, first.spacePick)
    val chosen = first.copy(
      spaceSort = SpaceSortMode.Members, spaceSortReverse = true, spaceAlbumSort = SpaceAlbumSortMode.OldestPhoto, spaceAlbumSortReverse = true,
      albums = AlbumListSettings(AlbumSortMode.Oldest, reverse = true, grid = true), spacePick = SpacePick.OwnOnly,
    )
    assertEquals(chosen, Json.decodeFromString<AppSettings>(Json.encodeToString(chosen)))
    // Stored by an older version: the new parts take their defaults.
    assertEquals(first, Lenient.decodeFromString<AppSettings>("{}"))
  }

  @Test
  fun `the sort that is chosen turns round, another starts the right way round`() = runTest(UnconfinedTestDispatcher()) {
    val settings = FakeSettings()
    val model = SpacesModel(backgroundScope, FakeCollections(), settings, MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    model.sort(SpaceSortMode.RecentActivity)
    assertEquals(SpaceSortMode.RecentActivity to true, settings.state.value.let { it.spaceSort to it.spaceSortReverse })
    model.sort(SpaceSortMode.Name)
    assertEquals(SpaceSortMode.Name to false, settings.state.value.let { it.spaceSort to it.spaceSortReverse })
  }

  @Test
  fun `the cards are large until pinched or chosen, and stay as they were left`() = runTest(UnconfinedTestDispatcher()) {
    val settings = FakeSettings()
    val model = SpacesModel(backgroundScope, FakeCollections(), settings, MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    backgroundScope.launch { model.state.collect { } }
    assertEquals(CardDensity.Large, model.state.value.density)
    model.density(CardDensity.Small)
    assertEquals(CardDensity.Small, settings.state.value.cards.spaces)
    assertEquals(CardDensity.Small, model.state.value.density)
    assertEquals(CardDensity.Medium, settings.state.value.cards.albums)
    val stored = settings.state.value
    assertEquals(stored, Json.decodeFromString<AppSettings>(Json.encodeToString(stored)))
  }

  @Test
  fun `a page opens on the space as the list has it only for the viewer whose list it is`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections()
    val family = space("Family", SpaceRole.Owner)
    collections.spaceList.value = listOf(family)
    val model = SpacesModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    val watch = backgroundScope.launch { model.state.collect { } }
    assertEquals(family, model.known(family.id, id("me")))
    watch.cancel()
    // Kept since the last look, and the next one to sign in is somebody else.
    assertEquals(null, model.known(family.id, id("you")))
    assertEquals(null, model.known(family.id, null))
  }

  @Test
  fun `pulling down asks the server for its list, and syncs`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections()
    var synced = 0
    val model = SpacesModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context()), MutableStateFlow(SyncStatus())) { synced++ }
    model.refresh()
    assertEquals(1, collections.spacesList.refreshed)
    assertEquals(1, synced)
  }

  @Test
  fun `a new space has the name as typed, and no description rather than an empty one`() = runTest(UnconfinedTestDispatcher()) {
    val collections = FakeCollections()
    val model = SpacesModel(backgroundScope, collections, FakeSettings(), MutableStateFlow(context()), MutableStateFlow(SyncStatus())) {}
    model.create(" Family ", "  ").await()
    assertEquals(listOf<CollectionChange>(CollectionChange.CreateSpace("Family", null)), collections.changes)
  }
}
