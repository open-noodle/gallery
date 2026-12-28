package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.StateFlow

/**
 * On this device: every album of the phone with photos, backed up or not, the camera first (`local_album.page.dart`). Works
 * without a server and without an account. [askAccess] where the phone's photos may not be read. [search]: the dock's
 * Search, which narrows them by name.
 */
@Composable
fun DeviceAlbumsPage(model: LibraryModel, access: StateFlow<DeviceAccess>, pictures: LibraryPictures, open: (Route) -> Unit, askAccess: () -> Unit, onBack: () -> Unit, search: ListSearch? = null) {
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.DeviceAlbums }?.query?.text
  val room = dockedListRoom(searched != null)
  val unnamed = tr(S.on_this_device)
  val albums by model.deviceAlbums.collectAsStateWithLifecycle()
  val allowed by access.collectAsStateWithLifecycle()
  LargePage(tr(S.on_this_device), onBack, Modifier.testTag("device-albums")) {
    // By the name a card shows, in the list's order.
    val shown = remember(albums, searched, unnamed) { albums?.let { all -> ListMatch.kept(all, searched.orEmpty()) { listOf(it.name ?: unnamed) } } }
    when {
      allowed.media == MediaAccess.None -> EmptyState(
        LibraryIcons.Phone, tr(S.permission), null, action = tr(S.grant_permission), actionTag = "grant", onAction = askAccess,
      )
      shown == null -> Unit
      shown.isEmpty() -> EmptyState(if (searched.isNullOrBlank()) Icons.PhotosOutline else Icons.Search, tr(S.no_albums_found), null, Modifier.aboveDock(room))
      else -> LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.fillMaxSize().testTag("device-album-grid").windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = largePageTop(), bottom = largePageBottom() + room),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        items(shown, { "${it.id.volume}/${it.id.bucketId}" }) { album -> AlbumCard(model, album, pictures) { open(Route.DeviceAlbum(album.id.volume, album.id.bucketId)) } }
      }
    }
  }
}

@Composable
private fun AlbumCard(model: LibraryModel, album: DeviceAlbum, pictures: LibraryPictures, onOpen: () -> Unit) {
  val summary by model.summary(TimelineScope.DeviceAlbum(album.id.volume, album.id.bucketId)).collectAsStateWithLifecycle()
  val source = remember { MutableInteractionSource() }
  val name = album.name ?: tr(S.on_this_device)
  Column(
    Modifier.testTag("device-album:${album.id.bucketId}").clickable(source, null, role = Role.Button, onClick = onOpen).semantics(mergeDescendants = true) { },
  ) {
    Cover(
      summary?.cover, pictures,
      Modifier.fillMaxWidth().aspectRatio(1f).pressed(source, Press.Card).focusRing(source, MaterialTheme.shapes.medium).clip(MaterialTheme.shapes.medium),
    )
    Text(name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(count(album.count), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
