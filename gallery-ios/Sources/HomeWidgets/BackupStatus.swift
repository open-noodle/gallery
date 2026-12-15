import CoreModel
import Foundation

extension ShelfFolder {
  public func uploadProgress() -> UploadProgress? { read(Self.uploadProgressName).flatMap(UploadProgress.decode) }

  /// One more upload accepted at `at`, as the extension writes it.
  public func noteUploadAccepted(at: Int64) throws {
    try prepare()
    try UploadProgress.note(at, in: url)
  }
}

/// The Backup widget, from the shelf's backup and the upload extension's file.
public struct BackupPlan: Hashable, Sendable {
  public var message: WidgetMessage?
  /// `running`, `idle`, `paused`, `failed`, `off`, or `unknown` for one of a later build (drawn as idle).
  public var state = "unknown"
  public var total = 0
  public var done = 0
  public var waiting = 0
  /// When it last backed up, epoch milliseconds.
  public var time: Int64?
  /// The ring in red: paused or failed.
  public var alert = false
  /// Done over total, rounded down, 99 at most until all are done; nil when nothing is selected.
  public var percent: Int?
  /// What reads the ring.
  public var label: WidgetSaying?
  public var title: WidgetSaying?
  public var detail: WidgetSaying?
  /// Back up now, or Turn on.
  public var action: WidgetSaying?
  public var inline: WidgetSaying?
  public var link: ShelfLink?
  public var reload: WidgetTimelinePlan.Reload = .never
}

extension WidgetPlanner {
  /// Backup (`specs/2026-12-15-native-widgets-design.md`, "4. Backup"; the shared cases are `fixtures/widgets/backup.json`'s).
  /// Uploads the extension saw accepted after the shelf was written count as done. It is reloaded when the state changes, by the
  /// app and the upload extension, never on a clock.
  public static func backup(shelf contents: ShelfContents, progress: UploadProgress?, family: String, now: Date) -> BackupPlan {
    let size = PulseSize(family: family)
    var plan = BackupPlan()
    let shelf: Shelf
    switch contents {
    case .signedOut:
      plan.message = .signedOut
      return plan
    case .waiting:
      plan.message = .backupWaiting
      plan.link = .backup
      return plan
    case let .ready(ready): shelf = ready
    }
    plan.link = .backup
    guard let backup = shelf.backup else {
      plan.message = .backupWaiting
      return plan
    }
    let since = progress?.accepted.count { $0 > shelf.writtenAt } ?? 0
    plan.state = backup.state.name
    plan.total = backup.total
    plan.done = min(backup.total, backup.done + since)
    plan.waiting = max(0, backup.waiting - since)
    plan.time = [backup.lastUploadAt, progress?.lastAcceptedAt].compactMap(\.self).max()
    plan.alert = backup.state == .paused || backup.state == .failed
    if plan.total > 0 { plan.percent = plan.done >= plan.total ? 100 : min(99, plan.done * 100 / plan.total) }
    if let percent = plan.percent, [.small, .medium, .circular].contains(size) {
      plan.label = WidgetSaying("widget_backup_ring_label", ["percent": .number(percent)])
    }
    let off = backup.state == .off
    if size == .small || size == .medium {
      if off {
        plan.title = WidgetSaying("widget_backup_off")
      } else if plan.alert {
        plan.title = WidgetSaying(backup.state.name)
      } else if plan.waiting > 0 {
        plan.title = WidgetSaying(size == .small ? "widget_backup_waiting" : "widget_backup_photos_waiting", ["count": .number(plan.waiting)])
      } else {
        plan.title = WidgetSaying("widget_backup_all_done")
      }
      if plan.alert, let reason = backup.reason {
        plan.detail = WidgetSaying(said: reason)
      } else if !off, size == .small, let time = plan.time {
        plan.detail = WidgetSaying("widget_backup_backed_up_ago", ["time": .time(time)])
      } else if !off, size == .medium, plan.total > 0 {
        plan.detail = WidgetSaying("widget_backup_progress", ["done": .number(plan.done), "total": .number(plan.total)])
      }
      if size == .medium { plan.action = WidgetSaying(off ? "widget_backup_turn_on" : "widget_backup_now") }
    }
    if size == .inline || size == .rectangular {
      if off {
        plan.inline = WidgetSaying("widget_backup_off")
      } else if plan.waiting > 0 {
        plan.inline = WidgetSaying("widget_backup_waiting_inline", ["count": .number(plan.waiting)])
      } else {
        plan.inline = WidgetSaying("widget_backup_all_done")
      }
    }
    return plan
  }
}
