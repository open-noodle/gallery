package de.opennoodle.gallery.app

import de.opennoodle.gallery.feature.search.SearchSession
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import androidx.compose.runtime.LaunchedEffect
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.collections.albums.AlbumsTab
import de.opennoodle.gallery.feature.collections.spaces.SpacesTab
import de.opennoodle.gallery.feature.cleanup.cleanupRows
import de.opennoodle.gallery.feature.folders.folderRows
import de.opennoodle.gallery.feature.locked.lockedRows
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.feature.sharing.sharingRows
import de.opennoodle.gallery.feature.shell.DrawPage
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.feature.shell.placeTabs
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.feature.library.LibraryShelf
import de.opennoodle.gallery.feature.library.albumsShelf
import de.opennoodle.gallery.feature.library.collectionPins
import de.opennoodle.gallery.feature.library.spacesShelf
import de.opennoodle.gallery.feature.library.LibrarySlots
import de.opennoodle.gallery.feature.library.deviceRow
import de.opennoodle.gallery.feature.library.libraryTab
import de.opennoodle.gallery.feature.library.listRows
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.TabPage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * What the slices add to the shell, and the only place it is said. A slice replaces its line here; the shell does not change.
 * A page of the stack is a [Route], drawn in `Destination`.
 */
object Registry {
  /**
   * The tabs: Photos, Albums, Spaces and Library. The other places of the bar are their pages, which [page] draws
   * as the stack does. Built once per session.
   */
  fun tabs(core: () -> AppCore, page: DrawPage): List<TabPage> {
    val places = placeTabs(page).associateBy { it.tab }
    return Tab.entries.map { tab ->
      when (tab) {
        Tab.Photos -> TabPage(tab) {
          LaunchedEffect(core().session) { core().warmSearch() }
          AsPage(core(), Page.rootOf(Tab.Photos)) { PhotosTab(it, core().photos, core().photoPictures, hooks = core().photosHooks) }
        }
        Tab.Albums -> TabPage(tab) { AlbumsTab(it, core().albumsModel, core().collectionPictures, search = core().listSearch) }
        Tab.Spaces -> TabPage(tab) { SpacesTab(it, core().spacesModel, core().collectionPictures, search = core().listSearch) }
        Tab.Library -> libraryTab({ core().library }, { core().libraryPictures }) { librarySlots(core()) }
        else -> places.getValue(tab)
      }
    }
  }

  /**
   * Rows of Library's quiet group, in this order: archive, locked folder, trash, links and partners, folders, the phone's albums.
   * Places and memories are shelves. Cleanup and then Free up space come at the end.
   */
  fun library(core: AppCore): List<LibraryRows> = listOf(
    listRows(core.library, PhotoList.RecentlyTaken, PhotoList.Archive),
    lockedRows(core.facts.state.map { it.capabilities() }.distinctUntilChanged()),
    listRows(core.library, PhotoList.Trash),
    sharingRows(core.collections.partners, core.sharingPictures),
    folderRows(),
    deviceRow(core.library),
    cleanupRows(core.cleanup) { cleanupToday(java.time.ZoneId.systemDefault()) },
  )

  /** Shelves of Library: the one of Albums and Spaces the dock does not show, people, places, memories. */
  fun librarySlots(core: AppCore) = LibrarySlots(
    albums = albumsShelf(core.collections.albums, core.libraryPictures),
    spaces = spacesShelf(core.collections.spaces, core.libraryPictures),
    people = LibraryShelf { PeopleOnShelf(core, it) },
    places = LibraryShelf { PlacesOnShelf(core, it) },
    memories = LibraryShelf { MemoriesOnShelf(core, it) },
    rows = core.libraryRows,
    pins = listOf(collectionPins(core.collections.albums, core.collections.spaces)),
    views = collectionsViews(core),
    // A photo of a pin's mosaic: the viewer over Collections, among the pinned page's photos, without what only that page offers.
    openPhoto = { scope, row -> core.viewer?.open(scope, row, aside = true) },
  )

  /** The dock's Search searches the page shown, or the Library. */
  fun search(core: () -> AppCore, search: SearchSession): SearchPage = searchPage(core, search)

  /** Whether a link to [route] leads somewhere yet. A slice adds its pages. */
  fun canOpen(route: Route): Boolean = when (route) {
    Route.Settings, Route.PreferenceSettings, Route.BarSettings, Route.Collections, Route.PhotoGridSettings, Route.ViewerSettings, Route.LanguageSettings, Route.AdvancedSettings, Route.DeviceIndex, Route.Logs, Route.Licenses -> true
    Route.Backup, Route.BackupAlbums, Route.BackupOptions, Route.BackupVerify, is Route.BackupPhotos, is Route.BackupChecked, Route.NotificationSettings, is Route.DeviceAlbum -> true
    Route.FreeUpSpace -> DeviceDeletionSwitch.isOn
    Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew, is Route.Troubleshoot -> true
    is Route.HeaderSettings -> true
    Route.SharedLinks, is Route.SharedLink, is Route.NewLink, Route.Partners, is Route.Partner, is Route.AlbumActivity -> true
    Route.People, is Route.SpacePeople, is Route.Person -> true
    is Route.Photos, Route.DeviceAlbums -> true
    // Nobody comes here but by the Library.
    Route.LockedFolder -> false
    Route.Places, is Route.Place, is Route.Map -> true
    Route.Memories, is Route.Memory -> true
    is Route.Search -> true
    is Route.Folder -> true
    Route.Cleanup, is Route.CleanupRewind, is Route.CleanupQueue, is Route.CleanupYear -> true
    is Route.Album, is Route.Space, is Route.SpaceMembers, is Route.SpaceAlbums, is Route.SpaceAlbum, is Route.AddPhotos -> true
    is Route.Asset -> true
    // Only what another app hands over leads here (MainActivity), never a link.
    is Route.Incoming, is Route.OpenedFile -> true
    Route.Connect -> false
  }
}
