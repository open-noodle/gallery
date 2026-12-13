package de.opennoodle.gallery.ui.design.shell

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey

/** As on iOS: every photo is the Library, and what was the Library is Collections. The ids stay. */
val Tab.label: StringKey
  get() = when (this) {
    Tab.Photos -> S.library
    Tab.Albums -> S.nav_albums
    Tab.Spaces -> S.spaces
    Tab.Library -> S.collections
    Tab.People -> S.people
    Tab.Places -> S.places
    Tab.Map -> S.map
    Tab.Memories -> S.memories
    Tab.Favorites -> S.favorites
    Tab.Folders -> S.folders
    Tab.Cleanup -> S.cleanup
    Tab.Archive -> S.archive
    Tab.Trash -> S.trash
    Tab.SharedLinks -> S.shared_links
    Tab.Partners -> S.partners
  }

/** Material's, as the Library's rows show the same pages: filled while the place is shown. */
val Tab.icon: ImageVector
  get() = when (this) {
    Tab.Photos -> Icons.PhotoLibrary
    Tab.Albums -> Icons.Albums
    Tab.Spaces -> Icons.Spaces
    Tab.Library -> Icons.CollectionsBookmark
    Tab.People -> Icons.Person
    Tab.Places -> PlaceIcons.Place
    Tab.Map -> PlaceIcons.Map
    Tab.Memories -> PlaceIcons.Memories
    Tab.Favorites -> PlaceIcons.Favorite
    Tab.Folders -> PlaceIcons.Folder
    Tab.Cleanup -> PlaceIcons.Broom
    Tab.Archive -> PlaceIcons.Archive
    Tab.Trash -> PlaceIcons.Trash
    Tab.SharedLinks -> PlaceIcons.Link
    Tab.Partners -> PlaceIcons.Partners
  }

/** Outlined while another place is shown, where Material has an outline. */
val Tab.iconOff: ImageVector
  get() = when (this) {
    Tab.Photos -> Icons.PhotoLibraryOutline
    Tab.Albums -> Icons.AlbumsOutline
    Tab.Spaces -> Icons.SpacesOutline
    Tab.Library -> Icons.CollectionsBookmarkOutline
    Tab.Favorites -> PlaceIcons.FavoriteOutline
    Tab.Folders -> PlaceIcons.FolderOutline
    Tab.Map -> PlaceIcons.MapOutline
    else -> icon
  }

/** Material's, only those the bar's places use. */
internal object PlaceIcons {
  val Place = icon("M12 2C8.13 2 5 5.13 5 9c0 5.25 7 13 7 13s7-7.75 7-13c0-3.87-3.13-7-7-7zm0 9.5a2.5 2.5 0 0 1 0-5 2.5 2.5 0 0 1 0 5z")
  val Map = icon(
    "M20.5 3l-.16.03L15 5.1 9 3 3.36 4.9c-.21.07-.36.25-.36.48V20.5c0 .28.22.5.5.5l.16-.03L9 18.9l6 2.1 5.64-1.9c.21-.07.36-.25.36-.48V3.5" +
      "c0-.28-.22-.5-.5-.5zM15 19l-6-2.11V5l6 2.11V19z",
  )
  val MapOutline = icon(
    "M20.5 3l-.16.03L15 5.1 9 3 3.36 4.9c-.21.07-.36.25-.36.48V20.5c0 .28.22.5.5.5l.16-.03L9 18.9l6 2.1 5.64-1.9c.21-.07.36-.25.36-.48V3.5" +
      "c0-.28-.22-.5-.5-.5zM10 5.47l4 1.4v11.66l-4-1.4V5.47zm-5 .99l3-1.01v11.7l-3 1.16V6.46zm14 11.08l-3 1.01V6.86l3-1.16v11.84z",
  )
  val Memories = icon(
    "M19 9l1.25-2.75L23 5l-2.75-1.25L19 1l-1.25 2.75L15 5l2.75 1.25L19 9zm-7.5.5L9 4 6.5 9.5 1 12l5.5 2.5L9 20l2.5-5.5L17 12l-5.5-2.5zM19 15" +
      "l-1.25 2.75L15 19l2.75 1.25L19 23l1.25-2.75L23 19l-2.75-1.25L19 15z",
  )
  val Favorite = icon(
    "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22" +
      " 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z",
  )
  val FavoriteOutline = icon(
    "M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22" +
      " 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55l-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87" +
      "C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z",
  )
  val Folder = icon("M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z")
  val FolderOutline = icon("M9.17 6l2 2H20v10H4V6h5.17M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z")
  val Broom = icon(
    "M19.36 2.72 20.78 4.14 15.06 9.85C16.13 11.39 16.28 13.24 15.38 14.44L9.06 8.12C10.26 7.22 12.11 7.37 13.65 8.44zM5.93 17.57C3.92 15.56" +
      " 2.69 13.16 2.35 10.92L7.23 8.83 14.67 16.27 12.58 21.15C10.34 20.81 7.94 19.58 5.93 17.57z",
  )
  val Archive = icon(
    "M20.54 5.23l-1.39-1.68C18.88 3.21 18.47 3 18 3H6c-.47 0-.88.21-1.16.55L3.46 5.23C3.17 5.57 3 6.02 3 6.5V19c0 1.1.9 2 2 2h14c1.1 0 2-.9" +
      " 2-2V6.5c0-.48-.17-.93-.46-1.27zM6.24 5h11.52l.81.97H5.44l.8-.97zM5 19V8h14v11H5zm8.45-9h-2.9v3H8l4 4 4-4h-2.55z",
  )
  val Trash = icon("M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM8 9h8v10H8V9zm7.5-5l-1-1h-5l-1 1H5v2h14V4h-3.5z")
  val Link = icon(
    "M3.9 12c0-1.71 1.39-3.1 3.1-3.1h4V7H7c-2.76 0-5 2.24-5 5s2.24 5 5 5h4v-1.9H7c-1.71 0-3.1-1.39-3.1-3.1zM8 13h8v-2H8v2zm9-6h-4v1.9h4c1.71" +
      " 0 3.1 1.39 3.1 3.1s-1.39 3.1-3.1 3.1h-4V17h4c2.76 0 5-2.24 5-5s-2.24-5-5-5z",
  )

  /** `supervisor_account`. */
  val Partners = icon(
    "M16.5 12c1.38 0 2.49-1.12 2.49-2.5S17.88 7 16.5 7C15.12 7 14 8.12 14 9.5s1.12 2.5 2.5 2.5zM9 11c1.66 0 2.99-1.34 2.99-3S10.66 5 9 5" +
      "C7.34 5 6 6.34 6 8s1.34 3 3 3zm7.5 3c-1.83 0-5.5.92-5.5 2.75V19h11v-2.25c0-1.83-3.67-2.75-5.5-2.75zM9 13c-2.33 0-7 1.17-7 3.5V19h7" +
      "v-2.25c0-.85.33-2.34 2.37-3.47C10.5 13.1 9.66 13 9 13z",
  )

  private fun icon(path: String): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
      .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
      .build()
}
