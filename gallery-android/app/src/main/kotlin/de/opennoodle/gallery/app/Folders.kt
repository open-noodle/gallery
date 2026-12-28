package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.folders.FolderActions
import de.opennoodle.gallery.feature.folders.FolderModel
import de.opennoodle.gallery.feature.folders.FolderPage
import de.opennoodle.gallery.feature.folders.FolderPictures
import de.opennoodle.gallery.ui.timeline.GridPictures
import kotlinx.coroutines.flow.map

/** Back to the page of the folder at [path], which a crumb names; opened anew where there is none, as after the process ended. */
internal fun toFolder(navigation: Navigation, path: String): Navigation {
  val at = navigation.pages.indexOfLast { it.route == Route.Folder(path) }
  val above = navigation.pages.getOrNull(at + 1)
  return when {
    at < 0 -> navigation.push(Route.Folder(path))
    above == null -> navigation
    else -> navigation.leave(above.id)
  }
}

/** Folders. A photo opens in the viewer once there is one. */
@Composable
fun FolderDestination(route: Route.Folder, core: AppCore, model: MainViewModel, leave: () -> Unit) {
  val scope = rememberCoroutineScope()
  val folder = remember(core, route.path) {
    FolderModel(
      scope, core.folders, core.timelines, core.appSettings, core.connection.link.map { it?.isAvailable == true }, core.sync.status.map { it.completedAt }, route.path,
    )
  }
  val pictures = remember(core) { FolderPictures { details -> GridPictures(core.images, details) } }
  val actions = remember(model) {
    FolderActions(
      { path -> model.navigate { it.push(Route.Folder(path)) } },
      { path -> model.navigate { toFolder(it, path) } },
      { id: RemoteId -> model.navigate { it.push(Route.Asset(id)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) },
    )
  }
  FolderPage(folder, pictures, actions, leave, search = core.listSearch)
}
