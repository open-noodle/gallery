import CoreAPI
import FeatureBackup
import Testing

/// Settings > Notifications, Backup (this device): "Backup failed" on and "Backup completed" off until the user says otherwise.
struct BackupNoticeTests {
  @Test func eachNoticeFollowsItsOwnSwitch() {
    var settings = AppSettings()
    #expect(BackupNotice.failed.isAllowed(by: settings) && !BackupNotice.completed.isAllowed(by: settings))
    settings.backupFailedNotice = false
    settings.backupCompletedNotice = true
    #expect(!BackupNotice.failed.isAllowed(by: settings) && BackupNotice.completed.isAllowed(by: settings))
  }
}
