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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState

@Composable
fun PlacePage(model: PlaceModel, host: PhotosHost, onMap: (GeoPoint) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier, onSearch: (() -> Unit)? = null) {
  val state by model.state.collectAsStateWithLifecycle()
  PlaceScreen(state, host, model::details, onMap, onBack, modifier, onSearch)
}

/** One place: its photos. All of it is on the phone. */
@Composable
fun PlaceScreen(
  state: PlaceState, host: PhotosHost, details: suspend (List<RowKey>) -> List<AssetDetails>, onMap: (GeoPoint) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  /** Search among the place's photos (slice 21). */
  onSearch: (() -> Unit)? = null,
) {
  val grouping = rememberOverviewState()
  val photos = state.photos
  val count = (photos as? PhotosState.Shown)?.photos?.snapshot?.size
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
      Bar(
        onBack,
        actions = {
          if (onSearch != null && state.server.isOnline) BarButton(Icons.Search, tr(S.search), "place-search", onSearch)
          state.at?.takeIf { !state.server.isOff }?.let { at -> BarButton(PlacesIcons.Map, tr(S.view_in_map), "view-in-map") { onMap(at) } }
        },
      ) { BarTitle(state.city, count?.takeIf { it > 0 }?.let { tr(S.items_count, "count" to it) }) }
      Box(Modifier.weight(1f)) {
        val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
        when (photos) {
          PhotosState.Loading -> Box(Modifier.fillMaxSize().testTag("photos-loading"))
          PhotosState.Failed -> Note(Icons.Warning, tr(S.failed_to_load_assets), "photos-failed")
          is PhotosState.Shown ->
            if (photos.photos.snapshot.size == 0) Note(Icons.PhotosOutline, tr(S.nothing_here_yet), "photos-empty")
            else {
              host.Photos(photos.photos, grouping, details, bottom + 84.dp, Modifier.fillMaxSize())
              GroupingPill(grouping, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp))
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
