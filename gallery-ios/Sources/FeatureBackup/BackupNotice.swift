import CoreAPI

/// Backup's notices of this device, each behind its switch (Settings > Notifications, Backup). They stay on the device and never
/// make a row on the server.
public enum BackupNotice: Sendable {
  /// It has not finished for long, or the server ended the session: nothing is backed up until the user acts.
  case failed
  /// A run while the app was not in front sent photos.
  case completed

  public func isAllowed(by settings: AppSettings) -> Bool {
    switch self {
    case .failed: settings.backupFailedNotice
    case .completed: settings.backupCompletedNotice
    }
  }
}
