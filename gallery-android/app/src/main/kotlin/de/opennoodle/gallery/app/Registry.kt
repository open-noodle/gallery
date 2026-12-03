package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.feature.sharing.sharingRows
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.feature.library.LibraryShelf
import de.opennoodle.gallery.feature.library.LibrarySlots
import de.opennoodle.gallery.feature.library.deviceRow
import de.opennoodle.gallery.feature.library.libraryTab
import de.opennoodle.gallery.feature.library.listRows
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.shell.TabPage

/**
 * What the slices add to the shell, and the only place it is said. A slice replaces its line here; the shell does not change.
 * A page of the stack is a [Route], drawn in `Destination`.
 */
object Registry {
  /** Slice 13: Photos. 17: Albums. 18: Spaces. 20: Library. Built once per session. */
  fun tabs(core: () -> AppCore): List<TabPage> = Tab.entries.map { tab ->
    when (tab) {
      Tab.Photos -> TabPage(tab) { PhotosTab(it, core().photos, core().photoPictures, hooks = core().photosHooks) }
      Tab.Library -> libraryTab({ core().library }, { core().libraryPictures }) { librarySlots(core()) }
      else -> skeletonPage(tab)
    }
  }

  /**
   * Rows of Library's quiet group, in the order of 5.3. Places and memories are shelves. Slice 30 adds the locked folder after the archive, 36 folders after the
   * partners, 39 cleanup and 33 free up space at the end.
   */
  fun library(core: AppCore): List<LibraryRows> = listOf(
    listRows(core.library, PhotoList.RecentlyTaken, PhotoList.Archive),
    listRows(core.library, PhotoList.Trash),
    sharingRows(core.collections.partners, core.sharingPictures),
    deviceRow(core.library),
  )

  /** Shelves of Library. 17 and 18 add albums and spaces; until then they are not there. */
  fun librarySlots(core: AppCore) = LibrarySlots(
    people = LibraryShelf { PeopleOnShelf(core, it) },
    places = LibraryShelf { PlacesOnShelf(core, it) },
    memories = LibraryShelf { MemoriesOnShelf(core, it) },
    rows = core.libraryRows,
  )

  /** Slice 21. Null: no search button. */
  fun search(): SearchPage? = null

  /** Whether a link to [route] leads somewhere yet. A slice adds its pages. */
  fun canOpen(route: Route): Boolean = when (route) {
    Route.Settings, Route.PreferenceSettings, Route.PhotoGridSettings, Route.LanguageSettings, Route.AdvancedSettings, Route.DeviceIndex, Route.Logs, Route.Licenses -> true
    Route.Backup, Route.BackupAlbums, Route.BackupOptions, Route.BackupVerify, is Route.BackupPhotos, is Route.BackupChecked, Route.NotificationSettings -> true
    Route.NetworkingSettings, Route.SyncStatus, Route.WhatsNew, is Route.Troubleshoot -> true
    is Route.HeaderSettings -> true
    Route.SharedLinks, is Route.SharedLink, is Route.NewLink, Route.Partners, is Route.Partner, is Route.AlbumActivity -> true
    Route.People, is Route.SpacePeople, is Route.Person -> true
    is Route.Photos, Route.DeviceAlbums, is Route.DeviceAlbum -> true
    Route.Places, is Route.Place, is Route.Map -> true
    Route.Memories, is Route.Memory -> true
    Route.Connect, is Route.Asset, is Route.Album, is Route.Space -> false
  }
}
