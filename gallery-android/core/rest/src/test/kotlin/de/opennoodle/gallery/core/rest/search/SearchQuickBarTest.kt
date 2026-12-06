package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.rest.search.SearchWidgetsTest.Companion.availability
import de.opennoodle.gallery.core.rest.search.SearchWidgetsTest.Companion.everything
import de.opennoodle.gallery.core.rest.search.SearchWidgetsTest.Companion.gallery
import de.opennoodle.gallery.core.rest.search.SearchWidgetsTest.Companion.loaded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quick filter bar (iOS `SearchQuickBarTests`): up to five quick filters, as the page and the server allow, and the badge. */
class SearchQuickBarTest {
  private fun bar(
    stored: List<SearchWidgetId> = SearchWidget.defaultQuick,
    scope: SearchScope = SearchScope.Photos(),
    capabilities: SearchCapabilities = gallery,
    options: Options = loaded,
    whole: SearchAvailability? = everything,
    change: (SearchState) -> SearchState = { it },
  ) = SearchQuickBar(stored, change(SearchState()), scope, capabilities, options, whole)

  @Test
  fun `the defaults are the three the owner named`() {
    val quick = bar()
    assertEquals(listOf(SearchWidgetId.People, SearchWidgetId.When, SearchWidgetId.Places), quick.filters.map { it.id })
    assertEquals(0, quick.elsewhere)
    assertTrue(quick.filters.all { it.isEnabled && !it.isActive })
  }

  @Test
  fun `at most five drawn, and one the page fixes is not drawn and does not count`() {
    val stored = listOf(SearchWidgetId.Favorites, SearchWidgetId.People, SearchWidgetId.Tags, SearchWidgetId.When, SearchWidgetId.Places, SearchWidgetId.Camera, SearchWidgetId.Rating)
    assertEquals(stored.take(5), bar(stored).filters.map { it.id })
    assertEquals(stored.drop(1).take(5), bar(stored, SearchScope.Favorites).filters.map { it.id })
    // Stored twice is drawn once.
    assertEquals(listOf(SearchWidgetId.People), bar(listOf(SearchWidgetId.People, SearchWidgetId.People)).filters.map { it.id })
  }

  @Test
  fun `empty for the scope is hidden, empty because of the others greyed`() {
    val stored = listOf(SearchWidgetId.People, SearchWidgetId.Tags)
    assertEquals(listOf(SearchWidgetId.People), bar(stored, whole = availability { it.copy(hasTags = false) }).filters.map { it.id })
    val greyed = bar(stored, options = loaded.copy(availability = availability { it.copy(hasTags = false) })).filters
    assertEquals(stored, greyed.map { it.id })
    assertEquals(listOf(true, false), greyed.map { it.isEnabled })
  }

  @Test
  fun `stock Immich hides what it cannot do`() {
    val quick = bar(listOf(SearchWidgetId.People, SearchWidgetId.Albums, SearchWidgetId.Favorites, SearchWidgetId.MediaType), capabilities = SearchCapabilities.Stock, options = Options.Unsupported, whole = null)
    assertEquals(listOf(SearchWidgetId.Favorites, SearchWidgetId.MediaType), quick.filters.map { it.id })
    assertFalse(SearchWidgetId.Albums.descriptor.requires(SearchCapabilities.Stock))
    assertTrue(SearchWidgetId.Albums.descriptor.requires(gallery))
  }

  @Test
  fun `the badge counts what is on elsewhere`() {
    val quick = bar { it.favoritesOnly(true).camera(CameraPick("Sony")).togglePerson(PersonPick("person:a", "Anna")).submit("dogs") }
    assertEquals(2, quick.elsewhere)
    assertEquals(listOf(true, false, false), quick.filters.map { it.isActive })
    assertEquals(0, bar(scope = SearchScope.Favorites) { it.favoritesOnly(true) }.elsewhere)
    assertEquals(0, bar(listOf(SearchWidgetId.Favorites, SearchWidgetId.People)) { it.favoritesOnly(true) }.elsewhere)
  }

  @Test
  fun `a toggle flips`() {
    val favorites = SearchWidgetId.Favorites.descriptor
    val untagged = SearchWidgetId.Untagged.descriptor
    var f = favorites.flip(Filters())
    assertTrue(f.favoritesOnly)
    f = favorites.flip(f)
    assertFalse(f.favoritesOnly)
    f = untagged.flip(f.copy(tags = listOf(TagPick("t", "beach"))))
    assertTrue(f.untagged && f.tags.isEmpty())
    // Anything but a toggle is left as it is.
    assertEquals(Filters(), SearchWidgetId.Rating.descriptor.flip(Filters()))
  }
}
