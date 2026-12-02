#if os(iOS)
import BackgroundTasks
import CoreAPI
import CoreBackup
import Foundation
import GalleryStrings
import Synchronization
import UIKit
import UserNotifications

/// The system's half of background backup (9b): its tasks, the notice for a backup that has not finished for long, and what
/// it says about Background App Refresh, Low Power Mode and notices. Everything the app has to declare is in `identifiers`.
public final class SystemBackground: BackgroundSystem, BackupDevice {
  /// For `BGTaskSchedulerPermittedIdentifiers`, with the bundle identifier in front; `UIBackgroundModes` needs fetch and
  /// processing.
  public static let suffixes = ["backup.refresh", "backup.processing", "backup.continued.*"]

  private let prefix: String
  private let strings: Strings
  private let backup = Mutex<BackgroundBackup?>(nil)
  public let facts = LiveValue(SystemFacts())
  private static let staleNotice = "backup.stale"

  public init(strings: Strings, bundle: String = Bundle.main.bundleIdentifier ?? "gallery") {
    prefix = bundle + "."
    self.strings = strings
  }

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

  /// Runs that began before it was there end at once and come again.
  public func attach(_ backup: BackgroundBackup) { self.backup.withLock { $0 = backup } }

  private func begin(_ kind: RunKind, _ task: BGTask) {
    guard let backup = backup.withLock({ $0 }) else {
      // The device has not been unlocked since it started, or the app did not come up.
      task.setTaskCompleted(success: false)
      return
    }
    task.expirationHandler = { backup.expired(kind) }
    backup.began(kind, TaskExecution(task))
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
    guard let at else { return }
    let content = UNMutableNotificationContent()
    content.title = strings(S.backup_background_stale_title)
    content.body = strings(S.backup_background_stale_body)
    let seconds = max(60, Double(at) / 1000 - Date().timeIntervalSince1970)
    center.add(UNNotificationRequest(
      identifier: Self.staleNotice, content: content, trigger: UNTimeIntervalNotificationTrigger(timeInterval: seconds, repeats: false)))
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
    _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .badge])
    await refresh()
  }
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
