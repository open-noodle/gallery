package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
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
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.dockedPhotosRoom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState

@Composable
fun PlacePage(model: PlaceModel, host: PhotosHost, onMap: (GeoPoint) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  PlaceScreen(state, host, model::details, onMap, onBack, modifier)
}

/** One place: its photos. All of it is on the phone. */
@Composable
fun PlaceScreen(
  state: PlaceState, host: PhotosHost, details: suspend (List<RowKey>) -> List<AssetDetails>, onMap: (GeoPoint) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
) {
  val grouping = rememberOverviewState()
  val photos = state.photos
  // The dock's Search searches the place.
  val dock = dockedPhotosRoom(grouping.takeIf { (photos as? PhotosState.Shown)?.photos?.snapshot?.size?.let { it > 0 } == true })
  val count = (photos as? PhotosState.Shown)?.photos?.snapshot?.size
  LargePage(
    state.city, onBack, modifier,
    actions = {
      state.at?.takeIf { !state.server.isOff }?.let { at -> RoundButton(PlacesIcons.Map, tr(S.view_in_map), "view-in-map") { onMap(at) } }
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
        // Without the keyboard: it goes as a finger throws the photos, and a grid whose room changes stops.
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        when (photos) {
          PhotosState.Loading -> Box(Modifier.fillMaxSize().testTag("photos-loading"))
          is PhotosState.Failed -> Note(Icons.Warning, tr(S.failed_to_load_assets), "photos-failed", onRetry = photos.retry)
          is PhotosState.Shown ->
            if (photos.photos.snapshot.size == 0) Note(Icons.PhotosOutline, tr(S.nothing_here_yet), "photos-empty")
            else {
              host.Photos(photos.photos, grouping, details, dock ?: (bottom + 84.dp), Modifier.fillMaxSize())
              if (dock == null) GroupingPill(grouping, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp))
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
