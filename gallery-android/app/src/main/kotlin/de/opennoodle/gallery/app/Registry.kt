package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.collections.albums.AlbumsTab
import de.opennoodle.gallery.feature.collections.spaces.SpacesTab
import de.opennoodle.gallery.feature.cleanup.cleanupRows
import de.opennoodle.gallery.feature.folders.folderRows
import de.opennoodle.gallery.feature.locked.lockedRows
import de.opennoodle.gallery.feature.memories.memoryRows
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.feature.places.placesRows
import de.opennoodle.gallery.feature.sharing.sharingRows
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.TabPage
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * What the slices add to the shell, and the only place it is said. A slice replaces its line here; the shell does not change.
 * A page of the stack is a [Route], drawn in `Destination`.
 */
object Registry {
  /** Slice 13: Photos. 17: Albums. 18: Spaces. 20: Library. Built once per session. */
  fun tabs(core: () -> AppCore): List<TabPage> = Tab.entries.map { tab ->
    when (tab) {
      Tab.Photos -> TabPage(tab) { PhotosTab(it, core().photos, core().photoPictures, hooks = core().photosHooks) }
      Tab.Albums -> TabPage(tab) { AlbumsTab(it, core().albumsModel, core().collectionPictures) }
      Tab.Spaces -> TabPage(tab) { SpacesTab(it, core().spacesModel, core().collectionPictures) }
      Tab.Library -> libraryTab { core().libraryRows }
    }
  }

  /** Rows of Library's quiet group, in their order. */
  fun library(core: AppCore): List<LibraryRows> = listOf(
    lockedRows(core.facts.state.map { it.capabilities() }.distinctUntilChanged()), placesRows(core.mapServer), memoryRows(core.collections.memories), sharingRows(core.collections.partners, core.sharingPictures),
    folderRows(), cleanupRows(core.cleanup) { cleanupToday(java.time.ZoneId.systemDefault()) },
  )

  /** Slice 21. Null: no search button. */
  fun search(): SearchPage? = null

  /** Whether a link to [route] leads somewhere yet. A slice adds its pages. */
  fun canOpen(route: Route): Boolean = when (route) {
    Route.Settings, Route.PreferenceSettings, Route.PhotoGridSettings, Route.ViewerSettings, Route.LanguageSettings, Route.AdvancedSettings, Route.DeviceIndex, Route.Logs, Route.Licenses -> true
    Route.Backup, Route.BackupAlbums, Route.BackupOptions, Route.BackupVerify, is Route.BackupPhotos, is Route.BackupChecked, Route.NotificationSettings, is Route.DeviceAlbum -> true
    Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew, is Route.Troubleshoot -> true
    is Route.HeaderSettings -> true
    Route.SharedLinks, is Route.SharedLink, is Route.NewLink, Route.Partners, is Route.Partner, is Route.AlbumActivity -> true
    Route.People, is Route.SpacePeople, is Route.Person -> true
    // Nobody comes here but by the Library.
    Route.LockedFolder -> false
    Route.Places, is Route.Place, is Route.Map -> true
    Route.Memories, is Route.Memory -> true
    is Route.Folder -> true
    Route.Cleanup, is Route.CleanupRewind, is Route.CleanupQueue, is Route.CleanupYear -> true
    is Route.Album, is Route.Space, is Route.SpaceMembers, is Route.SpaceAlbums, is Route.SpaceAlbum, is Route.AddPhotos -> true
    is Route.Asset -> true
    // Only what another app hands over leads here (MainActivity), never a link.
    is Route.Incoming, is Route.OpenedFile -> true
    Route.Connect -> false
  }
}
