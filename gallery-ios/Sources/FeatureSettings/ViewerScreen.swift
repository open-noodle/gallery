import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign

/// The viewer's settings, in the order of `asset_viewer_settings.dart` (29.1, rows of 15). The viewer reads them at every
/// photo, so a change counts from the next one. Slideshow settings come with 37.
struct ViewerScreen: View {
  /// The server makes the small copies of videos; otherwise there is nothing to save.
  let offersDataSaver: Bool
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr

  init(_ settings: AppSettingsPort, offersDataSaver: Bool) {
    self.offersDataSaver = offersDataSaver
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      Section {
        toggle(\.loadOriginal, S.setting_image_viewer_original_title, S.setting_image_viewer_original_subtitle, "load-original")
        // Not in Flutter: Apple's recognition on the photo in front (40.3).
        toggle(\.liveText, S.viewer_live_text, S.viewer_live_text_description, "live-text")
      } header: {
        Text(tr(S.photos))
      } footer: {
        Text(tr(S.setting_image_viewer_help))
      }
      Section(tr(S.setting_image_navigation_title)) {
        toggle(
          \.tapToNavigate, S.setting_image_navigation_enable_title, S.setting_image_navigation_enable_subtitle, "tap-to-navigate"
        )
      }
      Section(tr(S.videos)) {
        toggle(\.autoplay, S.setting_video_viewer_auto_play_title, S.setting_video_viewer_auto_play_subtitle, "autoplay")
        toggle(\.loopVideos, S.setting_video_viewer_looping_title, S.loop_videos_description, "loop")
        toggle(
          \.videosStartMuted, S.setting_video_viewer_start_muted_title, S.setting_video_viewer_start_muted_subtitle, "start-muted"
        )
        toggle(
          \.originalVideo, S.setting_video_viewer_original_video_title, S.setting_video_viewer_original_video_subtitle,
          "original-video"
        )
        if offersDataSaver {
          toggle(\.dataSaver, S.setting_video_viewer_data_saver_title, S.setting_video_viewer_data_saver_subtitle, "data-saver")
        }
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.asset_viewer_settings_title))
    .inlineTitle()
    .task { await form.run() }
  }

  private func toggle(
    _ path: WritableKeyPath<AppSettings, Bool> & Sendable, _ title: StringKey, _ text: StringKey, _ id: String
  ) -> some View {
    Toggle(isOn: form.binding(path)) {
      VStack(alignment: .leading) {
        Text(tr(title))
        Text(tr(text)).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .accessibilityIdentifier(id)
  }
}
