package de.opennoodle.gallery.feature.places

import android.graphics.Bitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineAnchor
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.image.Tiles
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.timeline.overview.AllPhotos
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Photos of a place or below a map, as Years, Months and All: [grouping] is the page's own and is kept nowhere else. The grid of the
 * timeline (slice 13b) is put here by the app, with its selection; until then it is [PlainPhotos]. [bottom] is left free.
 */
@Stable
fun interface PhotosHost {
  @Composable
  fun Photos(photos: ShownPhotos, grouping: OverviewState, details: suspend (List<RowKey>) -> List<AssetDetails>, bottom: Dp, modifier: Modifier)
}

/** Opens a photo in the list it is seen in. */
fun interface OpenPhoto {
  fun open(photo: AssetRef, among: TimelineScope)
}

/**
 * A plain grid of squares, below Years and Months. [covers] makes their pictures, and null leaves those two out. Null [onOpen]: there
 * is no viewer yet.
 */
class PlainPhotos(
  private val pictures: PlacePictures,
  private val covers: ((details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit) -> Tiles<Bitmap>)? = null,
  private val onOpen: OpenPhoto? = null,
) : PhotosHost {
  @Composable
  override fun Photos(photos: ShownPhotos, grouping: OverviewState, details: suspend (List<RowKey>) -> List<AssetDetails>, bottom: Dp, modifier: Modifier) {
    val grid = rememberLazyGridState()
    val snapshot = photos.snapshot
    val current by rememberUpdatedState(snapshot)
    val scope = rememberCoroutineScope()
    val place = remember(grid, scope) { GridPlace(grid, scope) { current } }
    val read by rememberUpdatedState(details)
    val years = remember(covers) { covers?.let { make -> OverviewTiles { ready -> make({ read(it) }, ready) } } }
    val months = remember(covers) { covers?.let { make -> OverviewTiles { ready -> make({ read(it) }, ready) } } }
    DisposableEffect(years, months) {
      onDispose {
        years?.close()
        months?.close()
      }
    }
    if (years == null || months == null) return Grid(photos, grid, details, bottom, modifier)
    TimelineLayers(
      grouping, rememberOverviewIndex(snapshot), years, months, list(photos.scope), modifier, OverviewRoom(foot = bottom), allPhotos = place,
    ) { Grid(photos, grid, details, bottom, Modifier) }
  }

  /** A map that is moved goes on being one list, with Months where they were. */
  private fun list(scope: TimelineScope): Any = if (scope is TimelineScope.Map) "map" else scope

  @Composable
  private fun Grid(photos: ShownPhotos, grid: LazyGridState, details: suspend (List<RowKey>) -> List<AssetDetails>, bottom: Dp, modifier: Modifier) {
    val known = remember { mutableStateMapOf<RowKey, AssetDetails>() }
    val current by rememberUpdatedState(photos)
    LaunchedEffect(grid) {
      snapshotFlow { current.snapshot to grid.firstVisibleItemIndex / PAGE }.distinctUntilChanged().collect { (snapshot, page) ->
        val rows = (maxOf(0, (page - 1) * PAGE) until minOf(snapshot.size, (page + 2) * PAGE)).map(snapshot::key)
        if (rows.isNotEmpty()) for (one in details(rows)) known[one.ref.row] = one
      }
    }
    LazyVerticalGrid(
      GridCells.Adaptive(96.dp), modifier.fillMaxSize().testTag("photos"), grid, PaddingValues(bottom = bottom), horizontalArrangement = Arrangement.spacedBy(2.5.dp),
      verticalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
      items(photos.snapshot.size, { photos.snapshot.key(it).let { key -> "${key.high} ${key.low}" } }, contentType = { "photo" }) { i ->
        Tile(known[photos.snapshot.key(i)], photos.snapshot, i, photos.scope)
      }
    }
  }

  @Composable
  private fun Tile(details: AssetDetails?, snapshot: IndexSnapshot, position: Int, scope: TimelineScope) {
    val locale = LocalStrings.current.locale.locale
    val day = snapshot.days[position]
    val label = remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.ofEpochDay(day.toLong())) }
    val open = if (details != null && onOpen != null) ({ onOpen.open(details.ref, scope) }) else null
    Box(
      Modifier.aspectRatio(1f).clip(RoundedCornerShape(7.dp)).testTag("photo").then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier)
        .semantics { contentDescription = label },
    ) { Photo(details, snapshot.colors[position], pictures, Modifier.fillMaxSize()) }
  }

  private class GridPlace(private val grid: LazyGridState, private val scope: CoroutineScope, private val snapshot: () -> IndexSnapshot) : AllPhotos {
    override fun position(): TimelineAnchor? = snapshot().let { list -> grid.firstVisibleItemIndex.takeIf { it < list.size }?.let { list.anchorAt(it, 0) } }

    override fun show(row: RowKey, day: Int) {
      val to = snapshot().positionOf(TimelineAnchor(row, day, 0))
      if (to >= 0) scope.launch { grid.scrollToItem(to) }
    }
  }

  private companion object {
    const val PAGE = 60
  }
}
