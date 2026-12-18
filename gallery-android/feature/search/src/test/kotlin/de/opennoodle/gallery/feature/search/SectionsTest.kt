package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.CameraPick
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.Section
import de.opennoodle.gallery.core.rest.search.TagPick
import org.junit.Assert.assertEquals
import org.junit.Test

/** #910 as `search_ui.providers.dart` has it, and the chips beyond the four. */
class SectionsTest {
  private val all = SearchAvailability(true, true, true, true, true, true, true, true, true, true, true)
  private val none = SearchAvailability(true, false, false, false, false, false, false, false, false, false, false)

  @Test
  fun `hidden where the screen fixes it or the whole scope has none, grey where the other filters leave none, there while set`() {
    val photos = SearchScope.Photos()
    assertEquals(SectionState.Hidden, sectionState(Section.Places, SearchScope.Place("Lisbon"), SearchState(), all, all))
    assertEquals(SectionState.Hidden, sectionState(Section.People, photos, SearchState(), none, all))
    assertEquals(SectionState.Greyed, sectionState(Section.People, photos, SearchState(), all, none))
    assertEquals(SectionState.Available, sectionState(Section.People, photos, SearchState().togglePerson(PersonPick("p", "P")), none, none))
    assertEquals(SectionState.Available, sectionState(Section.Camera, photos, SearchState(), null, null))
  }

  @Test
  fun `photo or video tells apart only where the scope has both, and greys only when nothing is left`() {
    val photos = SearchScope.Photos()
    assertEquals(SectionState.Hidden, sectionState(Section.MediaType, photos, SearchState(), all.copy(hasVideos = false), all))
    assertEquals(SectionState.Available, sectionState(Section.MediaType, photos, SearchState(), all, all.copy(hasVideos = false)))
    assertEquals(SectionState.Greyed, sectionState(Section.MediaType, photos, SearchState(), all, all.copy(hasVideos = false, hasImages = false)))
    assertEquals(SectionState.Hidden, sectionState(Section.Albums, photos, SearchState(), all.copy(hasAssetsNotInAlbum = false), all))
    assertEquals(SectionState.Hidden, sectionState(Section.Untagged, photos, SearchState(), all.copy(hasTags = false), all))
    assertEquals(SectionState.Available, sectionState(Section.Untagged, photos, SearchState(), all, all.copy(hasTags = false)))
    assertEquals(SectionState.Available, sectionState(Section.Text, photos, SearchState(), none, none))
  }

  @Test
  fun `the extras are chips, a screen's own filter never is, and Clear all counts the query`() {
    val state = SearchState().favoritesOnly(true).media(MediaFilter.Videos).minRating(3).camera(CameraPick("Sony")).album(AlbumFilter.InAlbum)
      .archivedOnly(true).date(DateFilter.Custom(from = 1))
    assertEquals(listOf(Extra.Favorites, Extra.MediaType, Extra.Rating, Extra.Camera, Extra.Album, Extra.DateRange, Extra.Archived), extras(state, SearchScope.Photos()))
    assertEquals(listOf(Extra.MediaType, Extra.Rating, Extra.Camera, Extra.Album, Extra.DateRange, Extra.Archived), extras(state, SearchScope.Favorites))
    assertEquals(MediaFilter.All, state.without(Extra.MediaType).filters.media)
    assertEquals(1, activeCount(SearchState().submit("x"), SearchScope.Photos()))
    assertEquals(2, activeCount(SearchState().submit("x").toggleTag(TagPick("t", "t")), SearchScope.Photos()))
    assertEquals("a custom range is an extra, not When", 1, activeCount(SearchState().date(DateFilter.Custom(to = 3)), SearchScope.Photos()))
    assertEquals(listOf(Extra.Untagged), extras(SearchState().untagged(true), SearchScope.Photos()))
  }
}
