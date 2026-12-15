package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.DeepLink
import de.opennoodle.gallery.core.model.DeepLinkParser
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** `cleanup_day_photos_test.dart`: the day search opens Photos search filtered to that one day. */
class SearchRouteTest {
  @Test
  fun `the day search opens Photos search filtered to that one day`() {
    val route = searchDay(LocalDate.of(2022, 8, 15))
    assertEquals(SearchScope.Photos(), Json.decodeFromString(SearchScope.serializer(), route.scope))
    val day = LocalDate.of(2022, 8, 15).toEpochDay()
    assertEquals(DateFilter.Custom(day, day), Json.decodeFromString<SearchState>(route.state).filters.date)
    assertEquals("", searchRoute(SearchScope.Videos).state)
  }

  @Test
  fun `a link to search opens the search of Photos`() {
    assertEquals(DeepLink.Open(searchRoute(SearchScope.Photos())), DeepLinkParser.parse("noodle-gallery://search", signedIn = true))
  }
}
