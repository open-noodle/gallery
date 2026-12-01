package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.photos.PhotosTab
import de.opennoodle.gallery.feature.shell.SearchPage
import de.opennoodle.gallery.feature.shell.skeletonPage
import de.opennoodle.gallery.ui.design.shell.TabPage

/**
 * What the slices add to the shell, and the only place it is said. A slice replaces its line here; the shell does not change.
 * A page of the stack is a [Route], drawn in `Destination`.
 */
object Registry {
  /** Slice 13: Photos. 17: Albums. 18: Spaces. 20: Library. Built once per session. */
  fun tabs(core: () -> AppCore): List<TabPage> = Tab.entries.map { tab ->
    if (tab == Tab.Photos) TabPage(tab) { PhotosTab(it, core().photos, core().photoPictures, hooks = core().photosHooks) } else skeletonPage(tab)
  }

  /** Slice 21. Null: no search button. */
  fun search(): SearchPage? = null

  /** Whether a link to [route] leads somewhere yet. A slice adds its pages. */
  fun canOpen(route: Route): Boolean = when (route) {
    Route.Settings, Route.PreferenceSettings, Route.PhotoGridSettings, Route.LanguageSettings, Route.AdvancedSettings, Route.DeviceIndex, Route.Logs, Route.Licenses -> true
    is Route.HeaderSettings -> true
    Route.People, is Route.SpacePeople, is Route.Person -> true
    Route.Connect, is Route.Asset, is Route.Album, is Route.AlbumActivity, is Route.Space, is Route.Memory -> false
  }
}
