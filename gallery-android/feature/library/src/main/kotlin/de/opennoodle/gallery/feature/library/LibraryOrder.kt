package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey

/**
 * Which of Albums and Spaces leads the Library: the one the dock does not show (`library_collection_order_test.dart`). None where it
 * shows both, as the bar as it came does on a phone and a tablet, and no Spaces where the server has none. Until the server has
 * said, as the dock: Spaces is there.
 */
fun leadShelf(shown: List<Tab>, capabilities: Capabilities): Tab? {
  val spaces = Capability.SharedSpaces in capabilities || !capabilities.loaded
  return when {
    Tab.Albums !in shown -> Tab.Albums
    Tab.Spaces !in shown && spaces -> Tab.Spaces
    else -> null
  }
}

/** The lists Library opens, in the order of its tiles. */
val quickLists = listOf(PhotoList.Favorites, PhotoList.Videos, PhotoList.RecentlyAdded)

val PhotoList.scope: TimelineScope
  get() = when (this) {
    PhotoList.Favorites -> TimelineScope.Favorites
    PhotoList.Videos -> TimelineScope.Videos
    PhotoList.RecentlyAdded -> TimelineScope.RecentlyAdded
    PhotoList.RecentlyTaken -> TimelineScope.RecentlyTaken
    PhotoList.Archive -> TimelineScope.Archive
    PhotoList.Trash -> TimelineScope.Trash
  }

val PhotoList.title: StringKey
  get() = when (this) {
    PhotoList.Favorites -> S.favorites
    PhotoList.Videos -> S.videos
    PhotoList.RecentlyAdded -> S.recently_added
    PhotoList.RecentlyTaken -> S.recently_taken
    PhotoList.Archive -> S.archive
    PhotoList.Trash -> S.trash
  }

/** What an empty one says. */
val PhotoList.empty: StringKey
  get() = when (this) {
    PhotoList.Favorites -> S.no_favorites_message
    PhotoList.Archive -> S.no_archived_assets_message
    else -> S.nothing_here_yet
  }

/** The trash is there where the server keeps one. Unknown is absent. */
fun PhotoList.isOffered(capabilities: Capabilities): Boolean = this != PhotoList.Trash || Capability.Trash in capabilities
