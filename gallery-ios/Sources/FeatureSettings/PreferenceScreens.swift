import CoreAPI
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The app's settings as a form has them.
@MainActor @Observable
final class SettingsForm {
  private(set) var value: AppSettings
  @ObservationIgnored private let port: AppSettingsPort

  init(_ port: AppSettingsPort) {
    self.port = port
    value = port.value
  }

  func run() async { for await now in port.state.values() { value = now } }

  func binding<T: Equatable>(_ path: WritableKeyPath<AppSettings, T> & Sendable) -> Binding<T> {
    Binding { self.value[keyPath: path] } set: { new in
      self.value[keyPath: path] = new
      self.port.change { $0[keyPath: path] = new }
    }
  }
}

/// How the app looks and feels.
struct PreferencesScreen: View {
  let bar: (@MainActor () -> AnyView)?
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr
  @Environment(\.colorScheme) private var scheme

  init(_ settings: AppSettingsPort, bar: (@MainActor () -> AnyView)?) {
    self.bar = bar
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      Section(tr(S.theme)) {
        Picker(tr(S.theme), selection: form.binding(\.theme)) {
          Text(tr(S.theme_setting_system_theme_switch)).tag(AppTheme.system)
          Text(tr(S.light)).tag(AppTheme.light)
          Text(tr(S.dark)).tag(AppTheme.dark)
        }
        .pickerStyle(.inline)
        .labelsHidden()
      }
      Section {
        colors
        Toggle(isOn: form.binding(\.colorful)) { line(S.theme_setting_colorful_interface_title, S.theme_setting_colorful_interface_subtitle) }
          .accessibilityIdentifier("colorful")
      } header: {
        Text(tr(S.theme_setting_primary_color_title))
      } footer: {
        Text(tr(S.theme_setting_primary_color_subtitle))
      }
      // Only while somebody is signed in: the bar is theirs.
      if let bar {
        Section(tr(S.setting_nav_title)) {
          NavigationLink { bar() } label: { line(S.setting_nav_bar, S.setting_nav_bar_subtitle) }
            .accessibilityIdentifier("bar-settings")
        }
      }
      Section(tr(S.haptic_feedback_title)) {
        Toggle(tr(S.haptic_feedback_switch), isOn: form.binding(\.haptics)).accessibilityIdentifier("haptics")
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.preferences_settings_title))
    .inlineTitle()
    .task { await form.run() }
  }

  private func line(_ title: StringKey, _ text: StringKey) -> some View {
    VStack(alignment: .leading) {
      Text(tr(title))
      Text(tr(text)).font(.footnote).foregroundStyle(.secondary)
    }
  }

  private var colors: some View {
    LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 10)], spacing: 10) {
      ForEach(AppAccent.allCases, id: \.self) { color in
        let accent = Accent.named(color.rawValue), isChosen = form.value.accent == color
        Button {
          form.binding(\.accent).wrappedValue = color
        } label: {
          Circle().fill(Color(rgb: accent.rgb(scheme)).gradient)
            .overlay {
              if isChosen { Image(systemName: "checkmark").font(.system(size: 18, weight: .bold)).foregroundStyle(Color.on(rgb: accent.rgb(scheme))) }
            }
            .frame(width: 44, height: 44)
            .contentShape(.circle)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(color.name))
        .accessibilityAddTraits(isChosen ? .isSelected : [])
        .accessibilityIdentifier("accent-\(color.rawValue)")
      }
    }
    .padding(.vertical, 6)
  }
}

extension AppAccent {
  var name: StringKey {
    switch self {
    case .indigo: S.primary_color_indigo
    case .deepPurple: S.primary_color_deep_purple
    case .pink: S.primary_color_pink
    case .red: S.primary_color_red
    case .orange: S.primary_color_orange
    case .yellow: S.primary_color_yellow
    case .lime: S.primary_color_lime
    case .green: S.primary_color_green
    case .cyan: S.primary_color_cyan
    case .slateGray: S.primary_color_slate_gray
    }
  }
}

/// What tiles show. How many are in a row is for two fingers.
struct GridScreen: View {
  let hasSpaces: Bool
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr

  init(_ settings: AppSettingsPort, hasSpaces: Bool) {
    self.hasSpaces = hasSpaces
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      Section {
        Toggle(tr(S.theme_setting_asset_list_storage_indicator_title), isOn: form.binding(\.storageIndicator))
          .accessibilityIdentifier("storage-indicator")
        if hasSpaces {
          Toggle(isOn: form.binding(\.spaceBadges)) {
            VStack(alignment: .leading) {
              Text(tr(S.show_space_badges))
              Text(tr(S.show_space_badges_description)).font(.footnote).foregroundStyle(.secondary)
            }
          }
          .accessibilityIdentifier("space-badges")
        }
        Toggle(tr(S.timeline_day_headings), isOn: form.binding(\.dayHeadings)).accessibilityIdentifier("day-headings")
        Toggle(tr(S.remember_position_in_albums_and_spaces), isOn: form.binding(\.rememberPlaces))
          .accessibilityIdentifier("remember-places")
        Toggle(tr(S.timeline_show_memories), isOn: form.binding(\.memoryLane)).accessibilityIdentifier("memory-lane")
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.asset_list_settings_title))
    .inlineTitle()
    .task { await form.run() }
  }
}

/// Of the advanced page: what concerns the app and no server.
struct AdvancedSwitches: View {
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr

  init(_ settings: AppSettingsPort) { _form = State(initialValue: SettingsForm(settings)) }

  var body: some View {
    Section {
      // The photo's troubleshooting page in the viewer's menu and its details (23.5).
      toggle(
        \.troubleshooting, S.advanced_settings_troubleshooting_title, S.advanced_settings_troubleshooting_subtitle,
        "troubleshooting"
      )
      toggle(\.preferRemote, S.advanced_settings_prefer_remote_title, S.advanced_settings_prefer_remote_subtitle, "prefer-remote")
      toggle(\.readOnly, S.advanced_settings_readonly_mode_title, S.advanced_settings_readonly_mode_subtitle, "read-only")
    }
    .task { await form.run() }
  }

  private func toggle(_ path: WritableKeyPath<AppSettings, Bool> & Sendable, _ title: StringKey, _ text: StringKey, _ id: String) -> some View {
    Toggle(isOn: form.binding(path)) {
      VStack(alignment: .leading) {
        Text(tr(title))
        Text(tr(text)).font(.footnote).foregroundStyle(.secondary)
      }
    }
    .accessibilityIdentifier(id)
  }
}
