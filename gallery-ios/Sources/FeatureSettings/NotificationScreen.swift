import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import SwiftUI
import UIDesign

public enum NotificationPermission: Hashable, Sendable {
  case notAsked, allowed, denied
  /// Delivered quietly to the Notification Center, without having asked (iOS's provisional authorization).
  case provisional
}

/// The system's notification permission, and the server's half of the settings where there is one.
public struct NotificationAccess: Sendable {
  public let status: @Sendable () async -> NotificationPermission
  /// Asks, if the system still may; otherwise answers at once.
  public let request: @Sendable () async -> NotificationPermission
  /// The app's page in the Settings app.
  public let openSettings: @MainActor @Sendable () -> Void
  /// Nil, or not available, where the server has no Gallery notifications (older Gallery, stock Immich): only Backup's rows show.
  public var notices: (any NoticeSettingsPort)?

  public init(
    status: @escaping @Sendable () async -> NotificationPermission, request: @escaping @Sendable () async -> NotificationPermission,
    openSettings: @escaping @MainActor @Sendable () -> Void, notices: (any NoticeSettingsPort)? = nil
  ) {
    self.status = status
    self.request = request
    self.openSettings = openSettings
    self.notices = notices
  }
}

/// As `notification_setting.dart`: ask while not allowed; once the system no longer asks, say where it is changed. Below it what
/// the account is told about, kept by the server, and Backup's two of this device.
@MainActor @Observable
final class NotificationModel {
  private(set) var permission: NotificationPermission?
  /// The system asks no more; only the Settings app can allow it.
  var isPointingToSettings = false
  /// Each kind the server keeps and this version knows; nil while there is none to show.
  private(set) var kinds: [NoticeKind: NoticePreference]?
  private(set) var spaces: [SpaceNotice] = []
  @ObservationIgnored let access: NotificationAccess
  @ObservationIgnored let now: () -> Int64

  init(_ access: NotificationAccess, now: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
    self.access = access
    self.now = now
  }

  func load() async {
    permission = await access.status()
    guard let notices = access.notices, notices.isAvailable else { return kinds = nil }
    do {
      kinds = Self.known(try await notices.preferences())
      spaces = (try? await notices.spaces()) ?? spaces
    } catch {
      // Without the server's answer nothing of it is offered.
      kinds = nil
    }
  }

  private static func known(_ list: [NoticePreference]) -> [NoticeKind: NoticePreference] {
    Dictionary(list.compactMap { item in NoticeKind(rawValue: item.kind).map { ($0, item) } }, uniquingKeysWith: { first, _ in first })
  }

  func enable() async {
    let now = await access.request()
    permission = now
    if now == .denied { isPointingToSettings = true }
  }

  /// Every switch is off limits while the system refuses all of them.
  var isDenied: Bool { permission == .denied }

  func value(_ kind: NoticeKind) -> String? { kinds?[kind]?.value }

  /// At once, and back when the server refuses.
  func set(_ kind: NoticeKind, _ value: String) async {
    guard let notices = access.notices, let before = kinds?[kind], before.allowed.contains(value) else { return }
    kinds?[kind]?.value = value
    do {
      kinds = Self.known(try await notices.set(kind.rawValue, value))
    } catch {
      kinds?[kind] = before
    }
  }

  /// "New photos in a space" is the switch above every space's own.
  var spacesAreOn: Bool { kinds?[.spaceNewAssets]?.isOn ?? false }

  func setSpace(_ id: RemoteId, isOn: Bool) async { await change(id) { $0.isOn = isOn; $0.mutedUntil = nil } }

  func muteWeek(_ id: RemoteId) async {
    let until = now() + 7 * 86_400_000
    await change(id) { $0.isOn = true; $0.mutedUntil = until }
  }

  private func change(_ id: RemoteId, _ edit: (inout SpaceNotice) -> Void) async {
    guard let notices = access.notices, let at = spaces.firstIndex(where: { $0.id == id }) else { return }
    let before = spaces[at]
    edit(&spaces[at])
    let after = spaces[at]
    do {
      try await notices.setSpace(id, isOn: after.isOn, mutedUntil: after.mutedUntil)
    } catch {
      if let at = spaces.firstIndex(where: { $0.id == id }) { spaces[at] = before }
    }
  }
}

struct NotificationScreen: View {
  @State private var model: NotificationModel
  @State private var form: SettingsForm
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.locale) private var locale

  init(_ access: NotificationAccess, settings: AppSettingsPort) {
    _model = State(initialValue: NotificationModel(access))
    _form = State(initialValue: SettingsForm(settings))
  }

  var body: some View {
    Form {
      Section {
        switch model.permission {
        case nil: ProgressView().frame(maxWidth: .infinity)
        case .allowed:
          LabeledContent(tr(S.notify_this_device), value: tr(S.allowed)).accessibilityIdentifier("permission-allowed")
          Button(tr(S.notification_enabled_list_tile_open_button)) { model.access.openSettings() }
            .accessibilityIdentifier("open-settings")
        case .notAsked, .denied, .provisional:
          line(S.notification_permission_list_tile_title, S.notification_permission_list_tile_content, "bell")
          Button(tr(S.notification_permission_list_tile_enable_button)) { Task { await model.enable() } }
            .accessibilityIdentifier("enable-notifications")
        }
      }
      if model.kinds != nil { server }
      Section(tr(S.notify_section_backup_device)) {
        Toggle(tr(S.notify_kind_backup_failed), isOn: form.binding(\.backupFailedNotice)).accessibilityIdentifier("notify-backup-failed")
        Toggle(tr(S.notify_kind_backup_completed), isOn: form.binding(\.backupCompletedNotice)).accessibilityIdentifier("notify-backup-completed")
      }
      .disabled(model.isDenied)
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.notifications))
    .inlineTitle()
    .task { await model.load() }
    .task { await form.run() }
    // What was changed in the Settings app shows on return.
    .onChange(of: phase) { if phase == .active { Task { await model.load() } } }
    .alert(tr(S.notifications), isPresented: $model.isPointingToSettings) {
      Button(tr(S.settings)) { model.access.openSettings() }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.notification_permission_dialog_content))
    }
  }

  @ViewBuilder private var server: some View {
    Section {
      LabeledContent(tr(S.notify_deliver_between)) {
        HStack(spacing: 4) {
          time(\.noticeFrom).accessibilityIdentifier("deliver-from")
          Text(verbatim: "–")
          time(\.noticeUntil).accessibilityIdentifier("deliver-until")
        }
      }
    }
    .disabled(model.isDenied)
    Section(tr(S.spaces)) {
      kind(.spaceNewAssets, S.notify_kind_space_new_assets, "notify-space-new-assets")
      ForEach(model.spaces) { space in spaceRow(space) }
      kind(.spaceInvite, S.notify_kind_space_invite, "notify-space-invite")
    }
    .disabled(model.isDenied)
    if let memory = model.value(.memory) {
      Section(tr(S.memories)) {
        Picker(tr(S.notify_kind_memory), selection: Binding { memory } set: { new in Task { await model.set(.memory, new) } }) {
          Text(tr(S.notify_frequency_daily)).tag("daily")
          Text(tr(S.notify_frequency_weekly)).tag("weekly")
          Text(tr(S.notify_frequency_off)).tag("off")
        }
        .accessibilityIdentifier("notify-memory")
        LabeledContent(tr(S.notify_memory_time)) { time(\.noticeMemoryAt).accessibilityIdentifier("memory-time") }
          .disabled(memory == "off")
      }
      .disabled(model.isDenied)
    }
    if model.value(.cleanup) != nil {
      Section(tr(S.cleanup)) { kind(.cleanup, S.notify_kind_cleanup, "notify-cleanup") }.disabled(model.isDenied)
    }
  }

  @ViewBuilder private func kind(_ kind: NoticeKind, _ title: StringKey, _ id: String) -> some View {
    if let value = model.value(kind) {
      Toggle(tr(title), isOn: Binding { value != "off" } set: { on in Task { await model.set(kind, on ? "on" : "off") } })
        .accessibilityIdentifier(id)
    }
  }

  private func spaceRow(_ space: SpaceNotice) -> some View {
    let muted = space.isMuted(at: model.now())
    return Toggle(isOn: Binding { space.isOn && !muted } set: { on in Task { await model.setSpace(space.id, isOn: on) } }) {
      VStack(alignment: .leading) {
        Text(space.name.isEmpty ? tr(S.spaces) : space.name)
        if !model.spacesAreOn {
          Text(tr(S.notify_turned_off_in_settings)).font(.footnote).foregroundStyle(.secondary)
        } else if muted, let until = space.mutedUntil {
          Text(tr(S.notify_muted_until, ["date": .text(day(until))])).font(.footnote).foregroundStyle(.secondary)
        }
      }
    }
    .padding(.leading, 12)
    .disabled(!model.spacesAreOn)
    .contextMenu {
      if model.spacesAreOn {
        Button(tr(S.notify_action_mute_week), systemImage: "bell.slash") { Task { await model.muteWeek(space.id) } }
      }
    }
    .accessibilityIdentifier("notify-space-\(space.id)")
  }

  private func day(_ millis: Int64) -> String {
    Date(timeIntervalSince1970: Double(millis) / 1000).formatted(.dateTime.day().month(.abbreviated).locale(locale))
  }

  /// A minute of the day as the clock shows it.
  private func time(_ path: WritableKeyPath<AppSettings, Int> & Sendable) -> some View {
    let minutes = form.binding(path)
    let date = Binding<Date> {
      Calendar.current.date(bySettingHour: minutes.wrappedValue / 60, minute: minutes.wrappedValue % 60, second: 0, of: Date()) ?? Date()
    } set: { new in
      let parts = Calendar.current.dateComponents([.hour, .minute], from: new)
      minutes.wrappedValue = (parts.hour ?? 0) * 60 + (parts.minute ?? 0)
    }
    return DatePicker("", selection: date, displayedComponents: .hourAndMinute).labelsHidden()
  }

  private func line(_ title: StringKey, _ text: StringKey, _ symbol: String) -> some View {
    Label {
      VStack(alignment: .leading) {
        Text(tr(title))
        Text(tr(text)).font(.footnote).foregroundStyle(.secondary)
      }
    } icon: {
      Image(systemName: symbol)
    }
    .accessibilityElement(children: .combine)
  }
}
