package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Somebody's photos below their page's header. The grid of the timeline (slice 13b) is put here by the app; until then it is
 * [PlainGrid], which has neither levels nor a selection.
 */
fun interface PersonGrid {
  /** [header] scrolls away with the photos and [onHeader] is told when it has. Another [list] starts at the top. */
  @Composable
  fun Photos(photos: PersonGridPhotos, header: @Composable () -> Unit, bottom: Dp, onHeader: (isGone: Boolean) -> Unit, modifier: Modifier)
}

@Stable
class PersonGridPhotos(val snapshot: IndexSnapshot, val list: Any, val details: suspend (List<RowKey>) -> List<AssetDetails>)

/** A plain grid of squares. [picture] fails with an [ImageError]. */
class PlainGrid(private val picture: suspend (ImageRequest) -> Bitmap) : PersonGrid {
  constructor(loader: ImageLoader<Bitmap>) : this({ loader.load(it).picture })

  @Composable
  override fun Photos(photos: PersonGridPhotos, header: @Composable () -> Unit, bottom: Dp, onHeader: (isGone: Boolean) -> Unit, modifier: Modifier) {
    val state = rememberLazyGridState()
    val details = remember(photos.list) { mutableStateMapOf<RowKey, AssetDetails>() }
    val current by rememberUpdatedState(photos)
    val gone by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
    LaunchedEffect(gone) { onHeader(gone) }
    LaunchedEffect(photos.list) {
      // A page of them at a time, and those of a snapshot that changed again.
      snapshotFlow { Triple(current.snapshot, state.firstVisibleItemIndex / PAGE, state.layoutInfo.visibleItemsInfo.size) }.distinctUntilChanged().collect { (snapshot, page) ->
        val range = maxOf(0, (page - 1) * PAGE) until minOf(snapshot.size, (page + 2) * PAGE)
        val rows = range.map(snapshot::key)
        if (rows.isNotEmpty()) for (one in current.details(rows)) details[one.ref.row] = one
      }
    }
    LazyVerticalGrid(
      GridCells.Adaptive(96.dp), modifier.fillMaxSize().testTag("person-photos"), state, contentPadding = PaddingValues(bottom = bottom),
      horizontalArrangement = Arrangement.spacedBy(2.5.dp), verticalArrangement = Arrangement.spacedBy(2.5.dp),
    ) {
      item("header", { GridItemSpan(maxLineSpan) }) { header() }
      items(photos.snapshot.size, { photos.snapshot.key(it).let { key -> "${key.high} ${key.low}" } }, contentType = { "photo" }) { i ->
        Tile(details[photos.snapshot.key(i)], photos.snapshot.colors[i], photos.snapshot.days[i])
      }
    }
  }

  @Composable
  private fun Tile(details: AssetDetails?, color: Int, day: Int) {
    val subject = details?.let(ImageSubject.Photo::of)
    var side by remember { mutableStateOf(0) }
    var bitmap by remember(subject?.key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(subject, side) {
      if (subject == null || side == 0) return@LaunchedEffect
      try {
        bitmap = picture(ImageRequest(subject, ImagePurpose.Cell, side)).asImageBitmap()
      } catch (e: CancellationException) {
        throw e
      } catch (_: ImageError) {
        // The color stays.
      }
    }
    val locale = LocalStrings.current.locale.locale
    val label = remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.ofEpochDay(day.toLong())) }
    Box(
      Modifier.aspectRatio(1f).clip(RoundedCornerShape(7.dp)).background(Color(color)).onSizeChanged { side = it.width }.semantics { contentDescription = label },
    ) { bitmap?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
  }

  private companion object {
    const val PAGE = 60
  }
}
