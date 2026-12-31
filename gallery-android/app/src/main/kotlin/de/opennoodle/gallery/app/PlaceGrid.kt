package de.opennoodle.gallery.app

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.GridPage
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.places.PhotosHost
import de.opennoodle.gallery.feature.places.ShownPhotos
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import kotlinx.serialization.json.Json

@Composable
internal fun rememberPlaceGrid(
  grid: PhotoGrid, photos: ShownPhotos?, readOnly: Boolean, account: AccountKey?, files: SelectionFiles?, open: (TimelineScope, RowKey) -> Unit,
): PhotosHost {
  val source = photos?.source
  val selection = if (readOnly || source == null) null else {
    val work = key(source, account) { rememberCoroutineScope() }
    rememberSaveable(
      source, account,
      saver = Saver<Selection, String>(
        save = { Json.encodeToString(it.save()) },
        restore = { saved ->
          val restored = Json.decodeFromString<SavedSelection>(saved).forWindow(source.scope)
          Selection(work, source, account, files, restored = restored)
        },
      ),
    ) { Selection(work, source, account, files) }
  }
  return remember(grid, selection, open) { PlaceTimelineGrid(grid, selection, open) }
}

private fun SavedSelection.forWindow(current: TimelineScope): SavedSelection {
  val previous = scope
  if (previous !is TimelineScope.Map || current !is TimelineScope.Map) return this
  return copy(scope = previous.copy(bounds = current.bounds))
}

private class PlaceTimelineGrid(
  private val grid: PhotoGrid, override val selection: Selection?, private val open: (TimelineScope, RowKey) -> Unit,
) : PhotosHost {
  @Composable
  override fun Photos(photos: ShownPhotos, grouping: OverviewState, bottom: Dp, modifier: Modifier) {
    val now by rememberUpdatedState(photos)
    // A map that is moved goes on being one list, whose pictures stay.
    val source = if (photos.scope is TimelineScope.Map) remember { Moved(photos.source) { now.source } } else photos.source
    Box(modifier) {
      grid.Photos(GridPage(source, photos.snapshot, selection, grouping, { row -> open(now.scope, row) }, top = 0.dp, bottom = bottom, isBelowBar = true)) {}
    }
  }

  /** Every rest of the map has a timeline of its own: [first] says what they all are, [now] knows the photos shown. */
  private class Moved(first: TimelineSource, private val now: () -> TimelineSource) : TimelineSource by first {
    override suspend fun details(rows: Collection<RowKey>) = now().details(rows)
    override fun marks(rows: List<RowKey>) = now().marks(rows)
  }
}
