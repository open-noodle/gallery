package de.opennoodle.gallery.feature.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** The photos of one folder, to see what is in it. The grid of the timeline takes its place when there is one (slice 13b). */
@Composable
fun AlbumPhotosScreen(album: DeviceAlbum?, source: TimelineSource, onBack: () -> Unit, modifier: Modifier = Modifier) {
  val state by source.state.collectAsStateWithLifecycle()
  LargePage(album?.title().orEmpty(), onBack, modifier) {
    LazyVerticalGrid(
      GridCells.Adaptive(104.dp), Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("album-photos"),
      contentPadding = PaddingValues(14.dp, largePageTop(), 14.dp, largePageBottom()), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
      when (val now = state) {
        TimelineState.Loading -> Unit
        is TimelineState.Failed -> item(span = { GridItemSpan(maxLineSpan) }) {
          EmptyState(Icons.Warning, tr(S.backup_say_index_failed), null, Modifier.testTag("failed"))
        }
        is TimelineState.Ready -> {
          if (now.snapshot.size == 0) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyState(StatusIcons.PhotoAlbum, tr(S.backup_detail_empty), null)
          }
          items(now.snapshot.size, key = { now.snapshot.key(it).let { key -> "${key.high}/${key.low}" } }) { position ->
            val row = now.snapshot.key(position)
            Thumb(rememberPicture(source, row), Modifier.aspectRatio(1f).clip(MaterialTheme.shapes.small))
          }
        }
      }
    }
  }
}

@Composable
private fun rememberPicture(source: TimelineSource, row: RowKey): Picture? {
  val picture by produceState<Picture?>(null, source, row) {
    val details = source.details(listOf(row)).firstOrNull()
    value = details?.ref?.device?.let { Picture(it, details.kind == AssetKind.Video) }
  }
  return remember(picture) { picture }
}
