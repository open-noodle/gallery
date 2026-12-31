package de.opennoodle.gallery.feature.places

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.ui.timeline.overview.OverviewState

/**
 * Photos of a place or below a map, as Years, Months and All: [grouping] is the page's own and is kept nowhere else. The app puts the
 * timeline's grid here, something plainer in tests. [bottom] is left free.
 */
@Stable
fun interface PhotosHost {
  val selection: Selection? get() = null

  @Composable
  fun Photos(photos: ShownPhotos, grouping: OverviewState, bottom: Dp, modifier: Modifier)
}

/** Opens a photo in the list it is seen in. */
fun interface OpenPhoto {
  fun open(photo: AssetRef, among: TimelineScope)
}
