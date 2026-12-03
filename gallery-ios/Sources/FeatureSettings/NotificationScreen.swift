import GalleryStrings
import SwiftUI
import UIDesign

public enum NotificationPermission: Hashable, Sendable { case notAsked, allowed, denied }

/// The system's notification permission (29.5). Backup's notices need it (10).
public struct NotificationAccess: Sendable {
  public let status: @Sendable () async -> NotificationPermission
  /// Asks, if the system still may; otherwise answers at once.
  public let request: @Sendable () async -> NotificationPermission
  /// The app's page in the Settings app.
  public let openSettings: @MainActor @Sendable () -> Void

  public init(
    status: @escaping @Sendable () async -> NotificationPermission, request: @escaping @Sendable () async -> NotificationPermission,
    openSettings: @escaping @MainActor @Sendable () -> Void
  ) {
    self.status = status
    self.request = request
    self.openSettings = openSettings
  }
}

/// As `notification_setting.dart`: ask while not allowed; once the system no longer asks, say where it is changed.
@MainActor @Observable
final class NotificationModel {
  private(set) var permission: NotificationPermission?
  /// The system asks no more; only the Settings app can allow it.
  var isPointingToSettings = false
  @ObservationIgnored let access: NotificationAccess

  init(_ access: NotificationAccess) { self.access = access }

  func load() async { permission = await access.status() }

  func enable() async {
    let now = await access.request()
    permission = now
    if now == .denied { isPointingToSettings = true }
  }
}

struct NotificationScreen: View {
  @State private var model: NotificationModel
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  init(_ access: NotificationAccess) { _model = State(initialValue: NotificationModel(access)) }

  var body: some View {
    Form {
      Section {
        switch model.permission {
        case nil: ProgressView().frame(maxWidth: .infinity)
        case .allowed:
          line(S.notification_enabled_list_tile_title, S.notification_enabled_list_tile_content, "bell.badge")
          Button(tr(S.notification_enabled_list_tile_open_button)) { model.access.openSettings() }
            .accessibilityIdentifier("open-settings")
        case .notAsked, .denied:
          line(S.notification_permission_list_tile_title, S.notification_permission_list_tile_content, "bell")
          Button(tr(S.notification_permission_list_tile_enable_button)) { Task { await model.enable() } }
            .accessibilityIdentifier("enable-notifications")
        }
      }
    }
    .formWidth()
    .pageColor()
    .navigationTitle(tr(S.notifications))
    .inlineTitle()
    .task { await model.load() }
    // What was changed in the Settings app shows on return.
    .onChange(of: phase) { if phase == .active { Task { await model.load() } } }
    .alert(tr(S.notifications), isPresented: $model.isPointingToSettings) {
      Button(tr(S.settings)) { model.access.openSettings() }
      Button(tr(S.cancel), role: .cancel) {}
    } message: {
      Text(tr(S.notification_permission_dialog_content))
    }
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
