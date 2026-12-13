package de.opennoodle.gallery.feature.people

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.model.RowKey

/** Somebody's photos below their page's header: the app puts the timeline's grid here, a test something plainer. */
fun interface PersonGrid {
  /** [header] scrolls away with the photos and [onHeader] is told when it has. Another [list] starts at the top. */
  @Composable
  fun Photos(photos: PersonGridPhotos, header: @Composable () -> Unit, bottom: Dp, onHeader: (isGone: Boolean) -> Unit, modifier: Modifier)
}

/** [scope] is where the photos are listed and [source] what lists them; a page of a test may have neither. */
@Stable
class PersonGridPhotos(
  val snapshot: IndexSnapshot,
  val list: Any,
  val details: suspend (List<RowKey>) -> List<AssetDetails>,
  val scope: TimelineScope? = null,
  val source: TimelineSource? = null,
)
