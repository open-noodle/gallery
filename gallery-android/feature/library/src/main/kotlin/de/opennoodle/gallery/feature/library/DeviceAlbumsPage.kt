package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.StateFlow

/**
 * On this device: every album of the phone with photos, backed up or not, the camera first (`local_album.page.dart`). Works
 * without a server and without an account. [askAccess] where the phone's photos may not be read.
 */
@Composable
fun DeviceAlbumsPage(model: LibraryModel, access: StateFlow<DeviceAccess>, pictures: LibraryPictures, open: (Route) -> Unit, askAccess: () -> Unit, onBack: () -> Unit) {
  val albums by model.deviceAlbums.collectAsStateWithLifecycle()
  val allowed by access.collectAsStateWithLifecycle()
  Surface(Modifier.fillMaxSize().testTag("device-albums"), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
      Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack, Modifier.size(48.dp).testTag("back")) { Icon(Icons.Back, tr(S.back)) }
        Text(tr(S.on_this_device), Modifier.padding(start = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
      }
      val shown = albums
      when {
        allowed.media == MediaAccess.None -> Centered {
          Text(tr(S.permission), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
          Button(askAccess, Modifier.testTag("grant")) { Text(tr(S.grant_permission)) }
        }
        shown == null -> Unit
        shown.isEmpty() -> Centered { Text(tr(S.no_albums_found), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        else -> LazyVerticalGrid(
          GridCells.Adaptive(150.dp), Modifier.fillMaxSize().testTag("device-album-grid"),
          contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          items(shown, { "${it.id.volume}/${it.id.bucketId}" }) { album -> AlbumCard(model, album, pictures) { open(Route.DeviceAlbum(album.id.volume, album.id.bucketId)) } }
        }
      }
    }
  }
}

@Composable
private fun Centered(content: @Composable () -> Unit) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) {
  Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) { content() }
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
      Modifier.fillMaxWidth().aspectRatio(1f).pressed(source, Press.Card).focusRing(source, RoundedCornerShape(26.dp)).clip(RoundedCornerShape(26.dp)),
    )
    Text(name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(count(album.count), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
