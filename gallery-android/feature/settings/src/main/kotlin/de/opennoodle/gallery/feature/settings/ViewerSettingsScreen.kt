package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** How photos and videos are shown one at a time (`asset_viewer_settings.widget.dart`). */
@Composable
fun ViewerSettingsScreen(
  settings: ViewerSettings,
  /** The server keeps a smaller copy of each video. */
  hasDataSaver: Boolean,
  /** This phone reads what makes a photo HDR, and has a screen that shows it. */
  showsHdr: Boolean,
  onChange: ((ViewerSettings) -> ViewerSettings) -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
  /** The slideshow's own, which the viewer draws. */
  slideshow: @Composable () -> Unit = {},
) {
  FormPage(modifier, tr(S.asset_viewer_settings_title), onBack) {
    Group {
      SwitchRow(null, tr(S.setting_image_viewer_original_title), tr(S.setting_image_viewer_original_subtitle), settings.loadOriginal, "load-original") { on -> onChange { it.copy(loadOriginal = on) } }
      if (showsHdr) {
        SwitchRow(null, tr(S.viewer_hdr), tr(S.viewer_hdr_description), settings.hdr, "view-hdr") { on -> onChange { it.copy(hdr = on) } }
      }
      SwitchRow(null, tr(S.setting_image_navigation_enable_title), tr(S.setting_image_navigation_enable_subtitle), settings.tapToNavigate, "tap-to-navigate") { on -> onChange { it.copy(tapToNavigate = on) } }
    }
    Group {
      SwitchRow(null, tr(S.setting_video_viewer_auto_play_title), tr(S.setting_video_viewer_auto_play_subtitle), settings.autoplay, "autoplay") { on -> onChange { it.copy(autoplay = on) } }
      SwitchRow(null, tr(S.setting_video_viewer_looping_title), tr(S.loop_videos_description), settings.loop, "loop") { on -> onChange { it.copy(loop = on) } }
      SwitchRow(null, tr(S.setting_video_viewer_original_video_title), tr(S.setting_video_viewer_original_video_subtitle), settings.originalVideo, "original-video") { on -> onChange { it.copy(originalVideo = on) } }
      if (hasDataSaver) {
        SwitchRow(null, tr(S.setting_video_viewer_data_saver_title), tr(S.setting_video_viewer_data_saver_subtitle), settings.dataSaver, "data-saver") { on -> onChange { it.copy(dataSaver = on) } }
      }
    }
    Group {
      SwitchRow(null, tr(S.memory_collage), tr(S.memory_collage_description), settings.memoryCollages, "memory-collages") { on -> onChange { it.copy(memoryCollages = on) } }
    }
    Column { slideshow() }
  }
}
