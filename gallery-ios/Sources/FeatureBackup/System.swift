#if os(iOS)
import BackgroundTasks
import CoreAPI
import CoreBackup
import Foundation
import GalleryStrings
import Synchronization
import UIKit
import UserNotifications

/// The system's half of background backup: its tasks, the notice for a backup that has not finished for long, and what
/// it says about Background App Refresh, Low Power Mode and notices. The task identifiers, behind the bundle identifier, are
/// declared in project.yml (`BGTaskSchedulerPermittedIdentifiers`, with fetch and processing in `UIBackgroundModes`).
public final class SystemBackground: BackgroundSystem, BackupDevice {
  private let prefix: String
  private let strings: Strings
  private let backup = Mutex<BackgroundBackup?>(nil)
  private let early: EarlyRuns<BackgroundBackup>
  private let start = StartHook()
  public let facts = LiveValue(SystemFacts())
  private static let staleNotice = "backup.stale"
  private static let sessionNotice = "backup.session.ended"
  private static let completedNotice = "backup.completed"
  /// What the user chose to be told (Settings > Notifications, Backup): until the app says, as the defaults.
  private let choices = Mutex<@Sendable () -> AppSettings>({ AppSettings() })

  public init(strings: Strings, bundle: String = Bundle.main.bundleIdentifier ?? "gallery") {
    prefix = bundle + "."
    self.strings = strings
    early = EarlyRuns(began: { $0.began($1, $2) }, expired: { $0.expired($1) }, needed: { [start] in start.call() })
  }

  /// Where Backup failed and Backup completed are read, each time a notice would be posted.
  public func noticesFollow(_ settings: @escaping @Sendable () -> AppSettings) { choices.withLock { $0 = settings } }

  private func allows(_ notice: BackupNotice) -> Bool { notice.isAllowed(by: choices.withLock { $0 }()) }

  /// Called when the system hands over a task before the backup is there: the app builds it then, with no screen up.
  public func whenNeeded(_ call: @escaping @Sendable () -> Void) { start.set(call) }

  private func id(_ kind: RunKind) -> String {
    switch kind {
    case .processing: prefix + "backup.processing"
    case .continued: prefix + "backup.continued.now"
    default: prefix + "backup.refresh"
    }
  }

  /// Before the app has finished launching, once: the system asks for the handlers then. `backup` may come later.
  public func register() {
    for kind in [RunKind.refresh, .processing] {
      BGTaskScheduler.shared.register(forTaskWithIdentifier: id(kind), using: nil) { [weak self] task in
        self?.begin(kind, task)
      }
    }
    BGTaskScheduler.shared.register(forTaskWithIdentifier: prefix + "backup.continued.*", using: nil) { [weak self] task in
      self?.begin(.continued, task)
    }
  }

  /// Runs that began before it was there begin now.
  public func attach(_ backup: BackgroundBackup) {
    self.backup.withLock { $0 = backup }
    early.attach(backup)
  }

  /// Before the backup is there (a launch in the background, a device not unlocked since it started) the task waits for it until
  /// the system takes it back.
  private func begin(_ kind: RunKind, _ task: BGTask) {
    task.expirationHandler = early.arrived(kind, TaskExecution(task))
  }

  /// The app is left: some seconds to finish and hand over what is on its way.
  @MainActor public func left() {
    guard let backup = backup.withLock({ $0 }) else { return }
    let execution = LeftExecution()
    execution.id = UIApplication.shared.beginBackgroundTask(withName: "backup") { backup.expired(.left) }
    backup.left(execution)
  }

  // BackgroundSystem

  public func submit(_ kind: RunKind, at: Int64) -> Bool {
    let request: BGTaskRequest
    if kind == .processing {
      let processing = BGProcessingTaskRequest(identifier: id(kind))
      processing.requiresNetworkConnectivity = true
      processing.requiresExternalPower = true
      request = processing
    } else {
      request = BGAppRefreshTaskRequest(identifier: id(.refresh))
    }
    request.earliestBeginDate = Date(timeIntervalSince1970: Double(at) / 1000)
    do {
      try BGTaskScheduler.shared.submit(request)
      return true
    } catch {
      return false
    }
  }

  public func cancelAll() {
    BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: id(.refresh))
    BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: id(.processing))
  }

  public func beginContinued() -> Bool {
    let request = BGContinuedProcessingTaskRequest(
      identifier: id(.continued), title: strings(S.backup_controller_page_backup), subtitle: strings(S.backup_say_checking))
    request.strategy = .fail
    do {
      try BGTaskScheduler.shared.submit(request)
      return true
    } catch {
      return false
    }
  }

  public func remind(at: Int64?) {
    let center = UNUserNotificationCenter.current()
    center.removePendingNotificationRequests(withIdentifiers: [Self.staleNotice])
    guard let at, allows(.failed) else { return }
    let content = UNMutableNotificationContent()
    content.title = strings(S.backup_background_stale_title)
    content.body = strings(S.backup_background_stale_body)
    let seconds = max(60, Double(at) / 1000 - Date().timeIntervalSince1970)
    center.add(UNNotificationRequest(
      identifier: Self.staleNotice, content: content, trigger: UNTimeIntervalNotificationTrigger(timeInterval: seconds, repeats: false)))
  }

  /// At once, in the words of the backup page.
  public func sessionEnded(_ isShown: Bool) {
    let center = UNUserNotificationCenter.current()
    guard isShown, allows(.failed) else {
      center.removePendingNotificationRequests(withIdentifiers: [Self.sessionNotice])
      center.removeDeliveredNotifications(withIdentifiers: [Self.sessionNotice])
      return
    }
    let content = UNMutableNotificationContent()
    content.title = strings(S.backup_say_nothing)
    content.body = strings(S.backup_detail_session_ended)
    center.add(UNNotificationRequest(identifier: Self.sessionNotice, content: content, trigger: nil))
  }

  public func completed(_ uploaded: Int) {
    guard uploaded > 0, allows(.completed) else { return }
    let content = UNMutableNotificationContent()
    content.title = strings(S.notify_kind_backup_completed)
    content.threadIdentifier = "backup"
    UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: Self.completedNotice, content: content, trigger: nil))
  }

  public func conditions() -> String {
    let info = ProcessInfo.processInfo
    return "power \(info.isLowPowerModeEnabled ? "low" : "normal"), thermal \(info.thermalState.rawValue)"
  }

  // BackupDevice

  public func refresh() async {
    let refresh = await MainActor.run { UIApplication.shared.backgroundRefreshStatus == .available }
    let settings = await UNUserNotificationCenter.current().notificationSettings()
    let notices: NoticeAccess = switch settings.authorizationStatus {
    case .authorized, .provisional, .ephemeral: .allowed
    case .notDetermined: .notAsked
    default: .denied
    }
    facts.set(SystemFacts(backgroundRefresh: refresh, lowPower: ProcessInfo.processInfo.isLowPowerModeEnabled, notices: notices))
  }

  public func openSettings() {
    Task { @MainActor in
      if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
    }
  }

  public func askForNotices() async {
    if facts.value.notices == .denied { return openSettings() }
    _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .badge, .sound])
    await refresh()
  }
}

/// What builds the app's core, once the app has said how.
private final class StartHook: Sendable {
  private let hook = Mutex<(@Sendable () -> Void)?>(nil)
  func set(_ new: @escaping @Sendable () -> Void) { hook.withLock { $0 = new } }
  func call() { hook.withLock { $0 }?() }
}

/// A task of the system's. BGTask is thread safe, and is only touched under the lock.
private final class TaskExecution: Execution, @unchecked Sendable {
  private var task: BGTask?
  private let lock = NSLock()
  init(_ task: BGTask) { self.task = task }

  func finish(_ isDone: Bool) {
    lock.withLock {
      task?.setTaskCompleted(success: isDone)
      task = nil
    }
  }

  func progress(_ done: Int64, of all: Int64) {
    lock.withLock {
      guard let continued = task as? BGContinuedProcessingTask else { return }
      continued.progress.totalUnitCount = all
      continued.progress.completedUnitCount = done
    }
  }
}

/// The seconds after the app was left.
private final class LeftExecution: Execution, @unchecked Sendable {
  // Set once on the main thread before anybody can finish it.
  var id = UIBackgroundTaskIdentifier.invalid
  func finish(_: Bool) {
    let id = id
    Task { @MainActor in UIApplication.shared.endBackgroundTask(id) }
  }
  func progress(_: Int64, of _: Int64) {}
}
#endif
