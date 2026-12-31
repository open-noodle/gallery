package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.dockedPhotosRoom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState

/** One place: its photos. All of it is on the phone. */
@Composable
fun PlaceScreen(
  state: PlaceState, host: PhotosHost, onMap: (GeoPoint) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  val grouping = rememberOverviewState()
  val photos = state.photos
  // The dock's Search searches the place.
  val selection = host.selection
  val selected = selection?.state?.collectAsStateWithLifecycle()?.value?.size ?: 0
  val selecting = selected > 0
  OnBack(BackLayer.Selection, selecting) { selection?.clear() }
  val count = (photos as? PhotosState.Shown)?.photos?.snapshot?.size
  val dock = dockedPhotosRoom(grouping.takeIf { count != null && count > 0 }, selecting = selecting)
  LargePage(
    if (selecting) tr(S.selected_count, "count" to selected) else state.city, onBack.takeUnless { selecting }, modifier,
    actions = {
      if (selecting) RoundButton(Icons.Close, tr(S.close), "stop-selecting") { selection?.clear() }
      else state.at?.takeIf { !state.server.isOff }?.let { at -> RoundButton(PlacesIcons.Map, tr(S.view_in_map), "view-in-map") { onMap(at) } }
    },
  ) {
    Column(Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      count?.takeIf { it > 0 }?.let {
        Text(
          tr(S.items_count, "count" to it), Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
      Box(Modifier.weight(1f)) {
        val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
        when (photos) {
          PhotosState.Loading -> Box(Modifier.fillMaxSize().testTag("photos-loading"))
          is PhotosState.Failed -> Note(Icons.Warning, tr(S.failed_to_load_assets), "photos-failed", onRetry = photos.retry)
          is PhotosState.Shown ->
            if (photos.photos.snapshot.size == 0) Note(Icons.PhotosOutline, tr(S.nothing_here_yet), "photos-empty")
            else {
              host.Photos(photos.photos, grouping, if (selecting) bottom + 96.dp else dock ?: (bottom + 84.dp), Modifier.fillMaxSize())
              if (!selecting && dock == null) GroupingPill(grouping, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp))
            }
        }
      }
    }
  }
}

/** Years, Months, All. */
@Composable
internal fun GroupingPill(grouping: OverviewState, modifier: Modifier = Modifier) {
  Surface(modifier.widthIn(max = 420.dp).padding(horizontal = 24.dp), CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) {
    GroupingRow(grouping, Modifier.width(300.dp).height(52.dp))
  }
}
