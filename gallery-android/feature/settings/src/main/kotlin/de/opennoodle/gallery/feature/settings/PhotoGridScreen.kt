package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlin.math.roundToInt

/** How photos are laid out and marked (appendix C, Photo grid). Two fingers on the grid change the size any time. */
@Composable
fun PhotoGridScreen(
  settings: PhotoGridSettings,
  hasSpaces: Boolean,
  onChange: ((PhotoGridSettings) -> PhotoGridSettings) -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val haptics = LocalHaptics.current
  FormPage(modifier, tr(S.photo_grid), onBack) {
    Column {
      val label = tr(S.theme_setting_asset_list_tiles_per_row_title, "count" to settings.tilesPerRow)
      Text(label, style = MaterialTheme.typography.bodyLarge)
      Text(tr(S.photo_grid_tiles_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      val tiles = PhotoGridSettings.TILES
      Slider(
        settings.tilesPerRow.toFloat(),
        { value ->
          val count = value.roundToInt()
          if (count != settings.tilesPerRow) {
            haptics.play(Haptic.Tick)
            onChange { it.withTilesPerRow(count) }
          }
        },
        Modifier.padding(top = 4.dp).testTag("tiles-per-row").semantics { contentDescription = label },
        valueRange = tiles.first.toFloat()..tiles.last.toFloat(), steps = tiles.last - tiles.first - 1,
      )
    }
    Column {
      Toggle(tr(S.timeline_day_headings), settings.dayHeadings, "day-headings") { on -> onChange { it.copy(dayHeadings = on) } }
      Toggle(tr(S.theme_setting_asset_list_storage_indicator_title), settings.storageIndicator, "storage-indicator") { on -> onChange { it.copy(storageIndicator = on) } }
      if (hasSpaces) Toggle(tr(S.show_space_badges), settings.spaceBadges, "space-badges", tr(S.show_space_badges_description)) { on -> onChange { it.copy(spaceBadges = on) } }
      Toggle(
        tr(S.theme_setting_asset_list_smooth_scrubbing_title), settings.smoothScrubbing, "smooth-scrubbing", tr(S.theme_setting_asset_list_smooth_scrubbing_subtitle),
      ) { on -> onChange { it.copy(smoothScrubbing = on) } }
    }
  }
}
