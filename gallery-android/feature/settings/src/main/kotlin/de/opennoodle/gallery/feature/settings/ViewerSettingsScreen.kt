package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import de.opennoodle.gallery.core.api.ViewerSettings
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** How photos and videos are shown one at a time (appendix C, Viewer; `asset_viewer_settings.widget.dart`). */
@Composable
fun ViewerSettingsScreen(
  settings: ViewerSettings,
  /** The server keeps a smaller copy of each video. */
  hasDataSaver: Boolean,
  onChange: ((ViewerSettings) -> ViewerSettings) -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
  /** The slideshow's own, which the viewer draws (slice 37). */
  slideshow: @Composable () -> Unit = {},
) {
  FormPage(modifier, tr(S.asset_viewer_settings_title), onBack) {
    Column {
      Toggle(
        tr(S.setting_image_viewer_original_title), settings.loadOriginal, "load-original", tr(S.setting_image_viewer_original_subtitle),
      ) { on -> onChange { it.copy(loadOriginal = on) } }
      Toggle(
        tr(S.setting_image_navigation_enable_title), settings.tapToNavigate, "tap-to-navigate", tr(S.setting_image_navigation_enable_subtitle),
      ) { on -> onChange { it.copy(tapToNavigate = on) } }
    }
    Column {
      Toggle(
        tr(S.setting_video_viewer_auto_play_title), settings.autoplay, "autoplay", tr(S.setting_video_viewer_auto_play_subtitle),
      ) { on -> onChange { it.copy(autoplay = on) } }
      Toggle(tr(S.setting_video_viewer_looping_title), settings.loop, "loop", tr(S.loop_videos_description)) { on -> onChange { it.copy(loop = on) } }
      Toggle(
        tr(S.setting_video_viewer_original_video_title), settings.originalVideo, "original-video", tr(S.setting_video_viewer_original_video_subtitle),
      ) { on -> onChange { it.copy(originalVideo = on) } }
      if (hasDataSaver) {
        Toggle(
          tr(S.setting_video_viewer_data_saver_title), settings.dataSaver, "data-saver", tr(S.setting_video_viewer_data_saver_subtitle),
        ) { on -> onChange { it.copy(dataSaver = on) } }
      }
    }
    Column { slideshow() }
  }
}
