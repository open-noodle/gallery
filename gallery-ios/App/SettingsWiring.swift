import CoreAPI
import CoreDB
import CoreDevice
import CoreHTTP
import CoreREST
import FeatureSettings
import Foundation
import UIKit
import UserNotifications

// What the settings of 29 act on: the system's notification permission, and the sync status page's jobs and actions.

extension NotificationAccess {
  /// With the server's half of the settings, where it has one.
  static func system(_ notices: (any NoticeSettingsPort)?) -> NotificationAccess {
    var access = system
    access.notices = notices
    return access
  }

  private static let system = NotificationAccess(
    status: { Self.permission(await UNUserNotificationCenter.current().notificationSettings().authorizationStatus) },
    request: {
      // Asks only while the system still may; afterwards it answers at once.
      _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .badge, .sound])
      return Self.permission(await UNUserNotificationCenter.current().notificationSettings().authorizationStatus)
    },
    openSettings: {
      if let url = URL(string: UIApplication.openNotificationSettingsURLString) { UIApplication.shared.open(url) }
    }
  )

  private static func permission(_ status: UNAuthorizationStatus) -> NotificationPermission {
    switch status {
    case .authorized, .ephemeral: .allowed
    case .provisional: .provisional
    case .notDetermined: .notAsked
    default: .denied
    }
  }
}

extension SyncTools {
  /// `database` is the file `db` keeps, for the export of debug builds.
  static func app(
    db: CoreDatabase, database: URL, device: DeviceIndex, sync: any SyncStatusPort, sessions: SessionManager,
    share: ShareFolder, settings: AppSettingsPort
  ) -> SyncTools {
    var tools = SyncTools(
      device: device, sync: sync, counts: { try await db.read { try $0.storedCounts() } }, clearFiles: { share.sweep() },
      signOut: { try await sessions.signOut() },
      wipe: {
        try await db.write { try $0.wipeAll() }
        settings.change { $0 = AppSettings() }
        // The photo library is read again, all of it: the change token went with the rows.
        await device.refresh()
      }
    )
    // Nil in release builds.
    tools.export = CoreDatabase.exporter(database.path, into: .temporaryDirectory)
    return tools
  }
}
