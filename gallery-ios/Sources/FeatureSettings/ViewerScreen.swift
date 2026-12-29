import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

/// The viewer's settings, in the order of `asset_viewer_settings.dart` (rows of 15). The viewer reads them at every
/// photo, so a change counts from the next one. The slideshow's rows last, as `slideshow_settings.dart`.
struct ViewerScreen: View {
  /// The server makes the small copies of videos; otherwise there is nothing to save.
  let offersDataSaver: Bool
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr
  @Environment(\.locale) private var locale

  init(_ settings: AppSettingsPort, offersDataSaver: Bool) {
    self.offersDataSaver = offersDataSaver
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      Section {
        toggle(\.loadOriginal, S.setting_image_viewer_original_title, S.setting_image_viewer_original_subtitle_ios, "load-original")
        // Not in Flutter: Apple's recognition on the photo in front.
        toggle(\.liveText, S.viewer_live_text, S.viewer_live_text_description, "live-text")
        // Not in Flutter: as the system's Photos app's View Full HDR, but off until chosen.
        toggle(\.viewsHDR, S.viewer_hdr, S.viewer_hdr_description, "view-hdr")
      } header: {
        Text(tr(S.photos))
      } footer: {
        Text(tr(S.setting_image_viewer_help_ios))
      }
      Section(tr(S.setting_image_navigation_title)) {
        toggle(
          \.tapToNavigate, S.setting_image_navigation_enable_title, S.setting_image_navigation_enable_subtitle, "tap-to-navigate"
        )
      }
      // Not in Flutter: the one button under a photo's place, named as it is there.
      Section(tr(S.location)) {
        Picker(tr(S.location), selection: form.binding(\.mapsApp)) {
          Text(tr(S.open_in_apple_maps)).tag(MapsApp.apple)
          Text(tr(S.open_in_google_maps)).tag(MapsApp.google)
        }
        .pickerStyle(.inline)
        .labelsHidden()
        .accessibilityIdentifier("maps-app")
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
      // The slideshow's own bar opens the same rows.
      Section(tr(S.slideshow)) {
        toggle(\.slideshowRepeat, S.slideshow_repeat, S.slideshow_repeat_description, "slideshow-repeat")
        Picker(tr(S.duration), selection: form.binding(\.slideshowSeconds)) {
          ForEach(SlideshowSettings.steps, id: \.self) { n in
            Text(Duration.seconds(n).formatted(.units(allowed: [.seconds], width: .abbreviated).locale(locale))).tag(n)
          }
        }
        .accessibilityIdentifier("slideshow-seconds")
        Picker(tr(S.look), selection: form.binding(\.slideshowLook)) {
          Text(tr(S.contain)).tag(SlideshowLook.contain)
          Text(tr(S.cover)).tag(SlideshowLook.cover)
          Text(tr(S.blurred_background)).tag(SlideshowLook.blurred)
        }
        .accessibilityIdentifier("slideshow-look")
        Picker(tr(S.direction), selection: form.binding(\.slideshowDirection)) {
          Text(tr(S.forward)).tag(SlideshowDirection.forward)
          Text(tr(S.backward)).tag(SlideshowDirection.backward)
          Text(tr(S.shuffle)).tag(SlideshowDirection.shuffle)
        }
        .accessibilityIdentifier("slideshow-direction")
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.asset_viewer_settings_title_ios))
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
