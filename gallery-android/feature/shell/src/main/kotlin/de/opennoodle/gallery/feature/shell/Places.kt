package de.opennoodle.gallery.feature.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr

/** One place of the bar or the rail. [tab] null: search. */
internal class Place(val tab: Tab?, val label: String, val on: ImageVector, val off: ImageVector, val enabled: Boolean)

/** As on iOS: every photo is the Library, and what was the Library is Collections. The ids stay. */
internal val Tab.label: StringKey
  get() = when (this) {
    Tab.Photos -> S.library
    Tab.Albums -> S.nav_albums
    Tab.Spaces -> S.spaces
    Tab.Library -> S.collections
  }

@Composable
internal fun Tab.place(enabled: Boolean): Place = when (this) {
  Tab.Photos -> Place(this, tr(label), Icons.PhotoLibrary, Icons.PhotoLibraryOutline, enabled)
  Tab.Albums -> Place(this, tr(label), Icons.Albums, Icons.AlbumsOutline, enabled)
  Tab.Spaces -> Place(this, tr(label), Icons.Spaces, Icons.SpacesOutline, enabled)
  Tab.Library -> Place(this, tr(label), Icons.CollectionsBookmark, Icons.CollectionsBookmarkOutline, enabled)
}

@Composable
internal fun searchPlace(enabled: Boolean) = Place(null, tr(S.search), Icons.Search, Icons.Search, enabled)

/** What the dock and the rail show, and what they are told. */
internal class BarState(
  val places: List<Place>,
  /** The tab that is shown. */
  val tab: Tab,
  val searching: Boolean,
) {
  val hasSearch get() = places.any { it.tab == null }

  /** Where the highlight stands; search has none of its own on a phone. */
  fun at(searchHasPlace: Boolean): Int =
    places.indexOfFirst { if (searching && searchHasPlace) it.tab == null else it.tab == tab }.coerceAtLeast(0)
}
