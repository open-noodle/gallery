import BackgroundTasks
import Flutter
import Network
import UIKit

/// Gallery: keeps the app's own upload running after the user leaves the app, through iOS 26's
/// BGContinuedProcessingTask, and ends it when Wi-Fi goes away. The uploads themselves stay in Dart
/// (lib/gallery/backup/continued_backup.provider.dart); this class owns the task and the Wi-Fi watch.
final class ContinuedBackupApiImpl: ContinuedBackupHostApi {
  /// True from a successful submit until the task ends. BackgroundWorkerApiImpl reads it so a scheduled
  /// background run doesn't upload the same files alongside this one.
  private(set) static var isRunning = false

  // Wi-Fi can drop for a moment while roaming between access points
  private static let wifiLossGrace: TimeInterval = 5
  private static let launchTimeout: TimeInterval = 10
  // How long Dart gets to stop its uploads before the task is ended without it
  private static let stopTimeout: TimeInterval = 3

  private let flutterApi: ContinuedBackupFlutterApi
  // Scoped to Wi-Fi so a VPN (which owns the default route) can't hide that Wi-Fi went away
  private let wifiMonitor = NWPathMonitor(requiredInterfaceType: .wifi)
  private var onWifi = false
  private var task: BGTask?
  private var stopRequested = false
  private var stopReason = ContinuedBackupStopReason.expired
  private var pendingWifiStop: DispatchWorkItem?
  private var pendingForcedFinish: DispatchWorkItem?
  private var observers: [NSObjectProtocol] = []

  private init(messenger: FlutterBinaryMessenger) {
    flutterApi = ContinuedBackupFlutterApi(binaryMessenger: messenger)
    wifiMonitor.pathUpdateHandler = { [weak self] path in
      // A phone's personal hotspot arrives as Wi-Fi but is mobile data, which isExpensive reports
      let usable = path.status == .satisfied && !path.isExpensive
      DispatchQueue.main.async { self?.wifiChanged(usable) }
    }
    wifiMonitor.start(queue: DispatchQueue(label: "ContinuedBackupWifiMonitor"))

    let center = NotificationCenter.default
    observers = [
      center.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main) {
        [weak self] _ in
        if self?.task != nil {
          ContinuedBackupJournal.record("memory warning")
        }
      },
      center.addObserver(forName: UIApplication.willTerminateNotification, object: nil, queue: .main) { [weak self] _ in
        if self?.task != nil {
          ContinuedBackupJournal.runEnded("the app was terminated")
        }
      },
    ]
  }

  deinit {
    wifiMonitor.cancel()
    observers.forEach(NotificationCenter.default.removeObserver)
  }

  /// Main engine only: the background engines must not answer for this API
  static func register(messenger: FlutterBinaryMessenger) {
    ContinuedBackupHostApiSetup.setUp(binaryMessenger: messenger, api: ContinuedBackupApiImpl(messenger: messenger))
  }

  func isSupported() throws -> Bool {
    #if compiler(>=6.2)
    if #available(iOS 26.0, *) {
      return true
    }
    #endif
    return false
  }

  func start(title: String, subtitle: String) throws -> ContinuedBackupStartResult {
    guard try isSupported() else {
      return .unsupported
    }
    guard onWifi else {
      return .noWifi
    }
    guard !Self.isRunning else {
      return .refused
    }
    #if compiler(>=6.2)
    if #available(iOS 26.0, *) {
      return submit(title: title, subtitle: subtitle)
    }
    #endif
    return .unsupported
  }

  func updateProgress(completed: Int64, total: Int64, subtitle: String) throws {
    #if compiler(>=6.2)
    if #available(iOS 26.0, *), let task = task as? BGContinuedProcessingTask {
      task.progress.totalUnitCount = max(total, 1)
      task.progress.completedUnitCount = min(completed, max(total, 1))
      task.updateTitle(task.title, subtitle: subtitle)
    }
    #endif
    if task != nil {
      ContinuedBackupJournal.progress(subtitle)
    }
  }

  func finish(success: Bool, outcome: String) throws {
    end(success: success, how: stopRequested ? "stopped (\(stopReason)): \(outcome)" : outcome)
  }

  func takeEndedRuns() throws -> [String] {
    ContinuedBackupJournal.take(running: task != nil)
  }

  #if compiler(>=6.2)
  @available(iOS 26.0, *)
  private func submit(title: String, subtitle: String) -> ContinuedBackupStartResult {
    guard let bundleId = Bundle.main.bundleIdentifier else {
      return .refused
    }

    // A launch handler can only be registered once per identifier, so each run gets its own
    let identifier = "\(bundleId).continuedBackup.\(UUID().uuidString)"
    let registered = BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: nil) { [weak self] task in
      DispatchQueue.main.async { self?.launched(task) }
    }
    guard registered else {
      return .refused
    }

    let request = BGContinuedProcessingTaskRequest(identifier: identifier, title: title, subtitle: subtitle)
    // Fail now rather than queue: the user is waiting for this to start
    request.strategy = .fail
    do {
      try BGTaskScheduler.shared.submit(request)
    } catch {
      print("ContinuedBackupApiImpl: could not submit the task: \(error.localizedDescription)")
      return .refused
    }

    Self.isRunning = true
    stopRequested = false
    DispatchQueue.main.asyncAfter(deadline: .now() + Self.launchTimeout) { [weak self] in
      guard let self, Self.isRunning, self.task == nil else {
        return
      }
      Self.isRunning = false
      ContinuedBackupJournal.record("iOS accepted the task but did not launch it within \(Int(Self.launchTimeout)) s")
      self.flutterApi.onStop(reason: .expired) { _ in }
    }
    return .started
  }
  #endif

  private func launched(_ task: BGTask) {
    guard Self.isRunning, self.task == nil else {
      task.setTaskCompleted(success: false)
      return
    }

    self.task = task
    ContinuedBackupJournal.runStarted()
    task.expirationHandler = { [weak self] in
      ContinuedBackupJournal.record("iOS expired the task")
      DispatchQueue.main.async { self?.requestStop(.expired) }
    }
    #if compiler(>=6.2)
    if #available(iOS 26.0, *), let task = task as? BGContinuedProcessingTask {
      // iOS expires a task that reports no progress, and Dart takes a moment to send its first figures
      task.progress.totalUnitCount = 1000
      task.progress.completedUnitCount = 1
    }
    #endif
    flutterApi.onStarted { _ in }
    if !onWifi {
      scheduleWifiStop()
    }
  }

  private func wifiChanged(_ usable: Bool) {
    onWifi = usable
    if usable {
      pendingWifiStop?.cancel()
      pendingWifiStop = nil
    } else if task != nil {
      scheduleWifiStop()
    }
  }

  private func scheduleWifiStop() {
    guard pendingWifiStop == nil else {
      return
    }
    let stop = DispatchWorkItem { [weak self] in
      self?.pendingWifiStop = nil
      self?.requestStop(.wifiLost)
    }
    pendingWifiStop = stop
    DispatchQueue.main.asyncAfter(deadline: .now() + Self.wifiLossGrace, execute: stop)
  }

  /// Asks Dart to stop its uploads. Dart answers with finish(success:); if it doesn't, the task ends anyway.
  private func requestStop(_ reason: ContinuedBackupStopReason) {
    guard task != nil, !stopRequested else {
      return
    }
    stopRequested = true
    stopReason = reason
    flutterApi.onStop(reason: reason) { _ in }

    let forcedFinish = DispatchWorkItem { [weak self] in
      guard let self else {
        return
      }
      self.end(success: false, how: "stopped (\(reason)), ended without waiting for the uploads to stop")
    }
    pendingForcedFinish = forcedFinish
    DispatchQueue.main.asyncAfter(deadline: .now() + Self.stopTimeout, execute: forcedFinish)
  }

  private func end(success: Bool, how: String) {
    if task != nil {
      ContinuedBackupJournal.runEnded(success ? how : "\(how), marked failed")
    }
    pendingWifiStop?.cancel()
    pendingWifiStop = nil
    pendingForcedFinish?.cancel()
    pendingForcedFinish = nil
    task?.setTaskCompleted(success: success)
    task = nil
    stopRequested = false
    Self.isRunning = false
  }
}
