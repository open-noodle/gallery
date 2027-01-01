package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.SearchAvailability
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.Section
import de.opennoodle.gallery.core.rest.search.TextFilters

/** #910 (`specs/2026-08-04-interdependent-filter-sections-910-design.md`). */
enum class SectionState { Available, Greyed, Hidden }

/**
 * Hidden where the screen fixes it, or the whole scope has nothing for it; grey where only the other filters leave nothing; always
 * there while it holds a filter, so it can be changed or cleared. Never per option: whenever Rating shows, all five stars do.
 */
fun sectionState(section: Section, scope: SearchScope, state: SearchState, whole: SearchAvailability?, current: SearchAvailability?): SectionState {
  if (section in scope.fixed) return SectionState.Hidden
  if (isSet(section, state)) return SectionState.Available
  if (whole != null && !has(section, whole, wholeScope = true)) return SectionState.Hidden
  if (current != null && !has(section, current, wholeScope = false)) return SectionState.Greyed
  return SectionState.Available
}

fun isSet(section: Section, state: SearchState): Boolean {
  val f = state.filters
  return when (section) {
    Section.Favorites -> f.favoritesOnly
    Section.MediaType -> f.media != MediaFilter.All
    Section.Rating -> f.minRating != null
    Section.Camera -> f.camera != null
    Section.Albums -> f.album != AlbumFilter.Any
    Section.Text -> !f.text.isEmpty
    Section.Archived -> f.archivedOnly
    Section.Untagged -> f.untagged
    Section.UnidentifiedPeople -> f.unidentifiedPeople
    Section.People -> f.people.isNotEmpty()
    Section.When -> f.date != null
    Section.Places -> f.place != null
    Section.Tags -> f.tags.isNotEmpty()
  }
}

private fun has(section: Section, a: SearchAvailability, wholeScope: Boolean): Boolean = when (section) {
  Section.Favorites -> a.hasFavorites
  // It tells apart only where the scope has both; under filters it greys only when nothing is left at all.
  Section.MediaType -> if (wholeScope) a.hasImages && a.hasVideos else a.hasImages || a.hasVideos
  Section.Rating -> a.hasRatings
  Section.Camera -> a.hasCameras
  Section.Albums -> a.hasAssetsInAlbum && a.hasAssetsNotInAlbum
  Section.Untagged -> !wholeScope || a.hasTags
  Section.UnidentifiedPeople -> a.hasUnidentifiedPeople
  Section.People -> a.hasPeople
  Section.When -> a.hasAssets
  Section.Places -> a.hasPlaces
  Section.Tags -> a.hasTags
  Section.Text, Section.Archived -> true
}

/** The filters beyond People, When, Places and Tags, each a chip of its own with a cross. */
enum class Extra { Favorites, MediaType, Rating, Camera, Album, Text, DateRange, Archived, Untagged, UnidentifiedPeople }

fun extras(state: SearchState, scope: SearchScope): List<Extra> {
  val f = state.filters
  fun open(section: Section) = section !in scope.fixed
  return buildList {
    if (f.favoritesOnly && open(Section.Favorites)) add(Extra.Favorites)
    if (f.media != MediaFilter.All && open(Section.MediaType)) add(Extra.MediaType)
    if (f.minRating != null) add(Extra.Rating)
    if (f.camera != null) add(Extra.Camera)
    if (f.album != AlbumFilter.Any && open(Section.Albums)) add(Extra.Album)
    if (!f.text.isEmpty) add(Extra.Text)
    if (f.date is DateFilter.Custom) add(Extra.DateRange)
    if (f.archivedOnly && open(Section.Archived)) add(Extra.Archived)
    if (f.untagged && f.tags.isEmpty()) add(Extra.Untagged)
    if (f.unidentifiedPeople) add(Extra.UnidentifiedPeople)
  }
}

fun SearchState.without(extra: Extra): SearchState = when (extra) {
  Extra.Favorites -> favoritesOnly(false)
  Extra.MediaType -> media(MediaFilter.All)
  Extra.Rating -> minRating(null)
  Extra.Camera -> camera(null)
  Extra.Album -> album(AlbumFilter.Any)
  Extra.Text -> text(TextFilters())
  Extra.DateRange -> date(null)
  Extra.Archived -> archivedOnly(false)
  Extra.Untagged -> untagged(false)
  Extra.UnidentifiedPeople -> unidentifiedPeople(false)
}

/** Filters set, the query too: Clear all shows from two. A custom range is an extra, not When. */
fun activeCount(state: SearchState, scope: SearchScope): Int {
  val f = state.filters
  return listOf(
    f.people.isNotEmpty(), f.date != null && f.date !is DateFilter.Custom, f.place != null && Section.Places !in scope.fixed, f.tags.isNotEmpty(), state.isQueryMode,
  ).count { it } + extras(state, scope).size
}
