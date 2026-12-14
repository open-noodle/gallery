package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** What the user chose on this device. Survives sign-out. Each slice adds its own, with the default. */
@Serializable
data class AppSettings(
  val theme: ThemeChoice = ThemeChoice.System,
  /** By name; one this version does not have is the first. */
  val primaryColor: String = "Indigo",
  val dynamicColor: Boolean = false,
  val colorfulInterface: Boolean = true,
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
  val search: SearchSettings = SearchSettings(),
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
  /** Whose [libraryPins] they are: another account that signs in here has the default ones. Null: as they were before it was kept. */
  val libraryPinsOf: String? = null,
  /** The size of the cards of each list, as it was last pinched or chosen. */
  val cards: CardSizes = CardSizes(),
  /**
   * The places of a phone's bar as the user arranged them, each by its name (`Tab`), in their order, without the Library and
   * Search, which are always there. Null: never arranged. A name this version does not know is dropped where it is read.
   */
  val bar: List<String>? = null,
  /** The same for a wide window (a tablet's), arranged apart. */
  val barWide: List<String>? = null,
  /** Free up space's remembered choices (Flutter's `cleanup*` keys). */
  val freeUp: FreeUpSettings = FreeUpSettings(),
  /** Device trash mirroring (Flutter's `manageLocalMediaAndroid`): off until the user turns it on. */
  val mirrorServerTrash: Boolean = false,
  /** What this phone does with notifications: when they come, and backup's own. */
  val notifications: NotificationSettings = NotificationSettings(),
)

/**
 * Of this phone, not the account (`specs/2026-12-14-mobile-notifications-design.md`, "Control: whether and when"): minutes of the day,
 * device-local. A window whose start is its end is all day.
 */
@Serializable
data class NotificationSettings(
  val deliverFrom: Int = 8 * 60,
  val deliverUntil: Int = 21 * 60,
  val memoryAt: Int = 9 * 60,
  /** Tell when photos could not be backed up, or backup cannot go on. */
  val backupFailed: Boolean = true,
  /** Tell when a run has backed photos up. */
  val backupCompleted: Boolean = false,
  /** The one-time card that says what Gallery now tells of, shown. */
  val cardSeen: Boolean = false,
  /** Asked for the permission once, at a moment it is worth something: after the first backup or the first memory. */
  val askedAtMoment: Boolean = false,
)

/**
 * What Free up space keeps: favorites (on), a type (none), albums, and the cutoff in days before today (none: not chosen
 * yet). [albumsChosen]: the albums of messaging apps were kept once, on first use, so a later choice is the user's own.
 */
@Serializable
data class FreeUpSettings(
  val keepFavorites: Boolean = true,
  val keep: FreeUpKeep = FreeUpKeep.None,
  val keptAlbums: Set<DeviceAlbumId> = emptySet(),
  val cutoffDays: Int? = null,
  val albumsChosen: Boolean = false,
)

/** Per page, as the iOS app has them: Spaces one to a row on a phone, Albums and People in between. */
@Serializable
data class CardSizes(
  val spaces: CardDensity = CardDensity.Large,
  val albums: CardDensity = CardDensity.Medium,
  val people: CardDensity = CardDensity.Medium,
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

/** How photos and videos are shown one at a time. */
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
  val slideshow: SlideshowSettings = SlideshowSettings(),
)

/** A slideshow's (`slideshow_config.dart`). [seconds] is each photo's time, [SLIDE_SECONDS]. */
@Serializable
data class SlideshowSettings(
  /** After the last it begins again. */
  val repeat: Boolean = true,
  val seconds: Int = 5,
  val look: SlideshowLook = SlideshowLook.Blurred,
  val order: SlideshowOrder = SlideshowOrder.Forward,
  /** A video plays to its end; off, videos are left out. Not in Flutter, where they always play. */
  val playVideos: Boolean = true,
) {
  /** What was stored by hand or by an older version is brought within bounds. */
  val slideSeconds: Int get() = seconds.coerceIn(SLIDE_SECONDS)

  companion object {
    val SLIDE_SECONDS = 5..30
  }
}

/** How a photo fills the screen: whole, filling it, or whole over a soft copy of itself. */
@Serializable
enum class SlideshowLook { Contain, Cover, Blurred }

/** Forward and Backward go through the list as it is; Shuffle once through all of it in a random order, each round anew. */
@Serializable
enum class SlideshowOrder { Forward, Backward, Shuffle }

/**
 * What search remembers. [searchLayout] is the Filters page and the quick bar as the user arranged
 * them, iOS's JSON text (`SearchLayout` in `core:rest` reads and writes it); null while never arranged. The orders of the people and
 * places lists and the people type stay as Flutter's `search_filter_prefs.dart` had them. [recent] holds each account's recent
 * searches and opened albums and spaces, by its user id, so nobody else's turn up after a sign-in: `{"searches":[…],"opened":[…]}`,
 * which `SearchRecents` reads; a list of texts, as earlier versions kept them, reads as searches of those texts alone.
 *
 * Earlier versions also kept `folded` (gone with the sections it folded) and `pane` (gone with the pane): they are dropped when read.
 * Their `hidden` sections are [oldHidden], which `SearchSettings.migrated` moves into [searchLayout] once.
 */
@Serializable
data class SearchSettings(
  val searchLayout: String? = null,
  val peopleByName: Boolean = false,
  val placesByName: Boolean = false,
  val peopleType: PeopleFilter = PeopleFilter.All,
  val recent: Map<String, JsonElement> = emptyMap(),
  /** The sections hidden by name (`People`, `MediaType`, ..., `dateRange`) before [searchLayout]; empty once moved there. */
  @SerialName("hidden") val oldHidden: Set<String> = emptySet(),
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
  /** The memories above the Library's photos. Per device, as on iOS. */
  val memoryLane: Boolean = true,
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
