package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/** What the user chose on this device (appendix C). Survives sign-out. Each slice adds its own, with the default. */
@Serializable
data class AppSettings(
  val theme: ThemeChoice = ThemeChoice.System,
  /** By name; one this version does not have is the first. */
  val primaryColor: String = "Indigo",
  val dynamicColor: Boolean = false,
  val colorfulInterface: Boolean = true,
  val spacesInDock: Boolean = true,
  val haptics: Boolean = true,
  val readOnly: Boolean = false,
  /** Tell when backup has stopped. */
  val staleNotice: Boolean = true,
  /** The first run has asked for what it needs. */
  val introduced: Boolean = false,
  val photoGrid: PhotoGridSettings = PhotoGridSettings(),
  /** Offers what helps to look into a problem, such as what is stored of a photo. */
  val troubleshooting: Boolean = false,
  /** The last "What's new" that was shown, or came with a sign-in. Empty: none. */
  val seenRelease: String = "",
  val peopleSort: PeopleSort = PeopleSort.PhotoCount,
  val peopleFilter: PeopleFilter = PeopleFilter.All,
  val map: MapSettings = MapSettings(),
  /** Android says whether it may ask for the location, but not whether it was ever asked. */
  val askedForLocation: Boolean = false,
  val albums: AlbumListSettings = AlbumListSettings(),
  /** How spaces, and the albums of a space, are ordered. */
  val spaceSort: SpaceSortMode = SpaceSortMode.RecentActivity,
  val spaceSortReverse: Boolean = false,
  val spaceAlbumSort: SpaceAlbumSortMode = SpaceAlbumSortMode.RecentlyLinked,
  val spaceAlbumSortReverse: Boolean = false,
  /** What the picker does with others' photos in a selection that goes into a space. */
  val spacePick: SpacePick = SpacePick.Default,
  /** Of the folders view; Flutter starts there each time and does not keep it. */
  val folderOrder: FolderOrder = FolderOrder.Ascending,
  /** What a tap on Share sends; a long press asks. */
  val shareQuality: ShareQuality = ShareQuality.Original,
  /** Library Cleanup's remembered choices (Flutter's `StoreKey.libraryCleanupPrefs`, 90007). */
  val cleanup: CleanupSettings = CleanupSettings(),
  val viewer: ViewerSettings = ViewerSettings(),
  /** The pinned row of Library, one page each as its own text. Null: never changed, which has a default. */
  val libraryPins: List<String>? = null,
)

/**
 * Library Cleanup: swipe or buttons (one choice for every deck), Swipe or Grid per cleanup, the filters per queue, and the first-run
 * lessons (`cleanup_prefs.dart`). Queues are named as the server names them.
 */
@Serializable
data class CleanupSettings(
  val buttons: Boolean = false,
  val grids: Set<String> = emptySet(),
  val blurry: CleanupFilterChoice = CleanupFilterChoice(),
  val spaceHogs: CleanupFilterChoice = CleanupFilterChoice(),
  /** The gesture lesson of the first photo deck. */
  val overlaySeen: Boolean = false,
  /** The series card's own lesson, the first time Bursts or Duplicates opens: its swipes mean other things. */
  val seriesOverlaySeen: Boolean = false,
  /** "Hold a photo for details", one flag for every grid. */
  val gridHintSeen: Boolean = false,
) {
  fun isGrid(queue: String) = queue in grids

  fun withGrid(queue: String, grid: Boolean) = copy(grids = if (grid) grids + queue else grids - queue)
}

/** As the server names them; one it does not know is its default. The web's defaults: balanced, all, faces hidden, videos from 100 MiB. */
@Serializable
data class CleanupFilterChoice(
  val strictness: String = "balanced",
  val reason: String = "all",
  val hideFaces: Boolean = true,
  val type: String = "video",
  val minSize: Long = 104_857_600,
)

/** How photos and videos are shown one at a time (appendix C, Viewer). */
@Serializable
data class ViewerSettings(
  /** The original whenever a photo is open, not only when it is zoomed beyond its preview. */
  val loadOriginal: Boolean = false,
  /** A tap on the outer quarters of a photo goes to the one before or after. */
  val tapToNavigate: Boolean = false,
  val autoplay: Boolean = true,
  val loop: Boolean = true,
  /** The file as it was uploaded, instead of the server's copy for playing. */
  val originalVideo: Boolean = false,
  /** The server's smaller copy of a video off unmetered networks, where it has one. */
  val dataSaver: Boolean = true,
)

/**
 * How the Albums tab lists them. Newest first: the Flutter app's stored default (`mostRecent`, reversed) shows the albums whose
 * last photo is oldest first, which is taken for a mistake there.
 */
@Serializable
data class AlbumListSettings(val sort: AlbumSortMode = AlbumSortMode.MostRecent, val reverse: Boolean = false, val grid: Boolean = false)

/** How photos are laid out and marked. */
@Serializable
data class PhotoGridSettings(
  val tilesPerRow: Int = 4,
  /** The grid's own number, as it was last left. Null: [tilesPerRow] says where it starts. */
  val density: Int? = null,
  val dayHeadings: Boolean = false,
  val storageIndicator: Boolean = true,
  val spaceBadges: Boolean = true,
  val smoothScrubbing: Boolean = false,
  /** Remembered also while it means nothing, because no space is on the timeline. */
  val libraryView: LibraryView = LibraryView.Both,
) {
  /** Where the grid starts from now on. */
  fun withTilesPerRow(count: Int) = copy(tilesPerRow = count.coerceIn(TILES), density = null)

  companion object {
    val TILES = 2..6
  }
}

@Serializable
enum class ThemeChoice { System, Light, Dark }

interface AppSettingsPort {
  val state: StateFlow<AppSettings>

  /** Takes effect at once and is stored soon after, in order. */
  fun change(edit: (AppSettings) -> AppSettings)
}
