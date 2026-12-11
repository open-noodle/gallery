package de.opennoodle.gallery.feature.sharing.partners

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.sharing.SharingPictures
import de.opennoodle.gallery.feature.sharing.Thumbnail
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Draws a page's photos. The app hands one in: until the grid is there [PlainTimeline], then the grid, with its selection and scrubber,
 * and the page does not change. [snapshot] is never empty; [header] is above the first photo and scrolls with them; [bottom] is left free.
 */
@Stable
fun interface TimelineHost {
  @Composable
  fun Photos(source: TimelineSource, snapshot: IndexSnapshot, bottom: Dp, header: @Composable () -> Unit)
}

/** Photos in rows, by the order of the index: where a grid is missing. Null [onOpen]: there is no viewer either. */
class PlainTimeline(private val pictures: SharingPictures, private val onOpen: ((AssetRef) -> Unit)? = null) : TimelineHost {
  @Composable
  override fun Photos(source: TimelineSource, snapshot: IndexSnapshot, bottom: Dp, header: @Composable () -> Unit) {
    LazyVerticalGrid(
      GridCells.Adaptive(96.dp), Modifier.fillMaxSize().testTag("grid"), rememberLazyGridState(), PaddingValues(bottom = bottom),
      horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      item("header", span = { GridItemSpan(maxLineSpan) }) { header() }
      items(snapshot.size, { i -> "${snapshot.keyHigh(i)}:${snapshot.keyLow(i)}" }) { i -> Tile(source, snapshot.key(i), snapshot.days[i], snapshot.colors[i]) }
    }
  }

  @Composable
  private fun Tile(source: TimelineSource, row: RowKey, day: Int, color: Int) {
    val ref by produceState<AssetRef?>(null, source, row) { value = source.details(listOf(row)).firstOrNull()?.ref }
    val locale = LocalStrings.current.locale.locale
    val date = remember(day, locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(LocalDate.ofEpochDay(day.toLong())) }
    val label = date
    val open = ref?.let { photo -> onOpen?.let { { it(photo) } } }
    Box(
      Modifier.aspectRatio(1f).background(if (color == 0) Color.Transparent else Color(color)).testTag("tile")
        .then(if (open != null) Modifier.clickable(role = Role.Button, onClick = open) else Modifier).semantics { contentDescription = label },
    ) { ref?.remote?.let { Thumbnail(it, pictures, RectangleShape, Modifier.fillMaxSize()) } }
  }
}
