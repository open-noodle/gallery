import BackgroundTasks
import Photos
import SwiftUI

@main
struct SpikeApp: App {
  @UIApplicationDelegateAdaptor(Delegate.self) var d
  var body: some Scene { WindowGroup { Home() } }
}

final class Delegate: NSObject, UIApplicationDelegate, URLSessionDataDelegate {
  static let shared = Delegate()
  static var session: URLSession!
  static func start() {
    let c = URLSessionConfiguration.background(withIdentifier: "spike.bg")
    c.sessionSendsLaunchEvents = true
    session = URLSession(configuration: c, delegate: shared, delegateQueue: nil)
  }

  func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
    Delegate.start()
    for id in ["refresh", "processing"] {
      BGTaskScheduler.shared.register(forTaskWithIdentifier: "de.opennoodle.gallery.spike.\(id)", using: nil) { t in
        t.expirationHandler = { Task { await Net.log("app", "\(id) expired") } }
        Task { await Net.log("app", "\(id) task ran"); try? await Task.sleep(for: .seconds(5)); t.setTaskCompleted(success: true) }
      }
    }
    let state = a.applicationState == .background ? "background" : "front"
    Task { await Net.log("app", "launched in \(state)") }
    return true
  }

  func application(_ a: UIApplication, handleEventsForBackgroundURLSession id: String, completionHandler: @escaping () -> Void) {
    Task { await Net.log("app", "woken for session \(id)"); completionHandler() }
  }

  func urlSession(_ s: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
    let st = (task.response as? HTTPURLResponse)?.statusCode ?? 0
    Task { await Net.log("app", "session task \(task.taskIdentifier) done \(st) \(error.map { "\($0)" } ?? "")") }
  }
}

struct Home: View {
  @Environment(\.scenePhase) var phase
  @State var text = "Starting"
  var body: some View {
    Text(text).padding().multilineTextAlignment(.center)
      .task { await run() }
      .onChange(of: phase) { _, p in Task { await Net.log("app", "phase \(p)") } }
  }

  func run() async {
    let u = UserDefaults.standard
    if u.bool(forKey: "off") {
      do { try PHPhotoLibrary.shared().disableUploadJobExtension(); await Net.log("app", "extension off") } catch { await Net.log("app", "off failed \(error)") }
    }
    if u.bool(forKey: "ext") { await ext() }
    if u.bool(forKey: "cont") { await cont() }
    if u.bool(forKey: "session") { await session() }
    if u.bool(forKey: "jobs") { await jobs() }
    let wanted: [BGTaskRequest] = [BGAppRefreshTaskRequest(identifier: "de.opennoodle.gallery.spike.refresh"), BGProcessingTaskRequest(identifier: "de.opennoodle.gallery.spike.processing")]
    for r in wanted {
      do { try BGTaskScheduler.shared.submit(r) } catch { await Net.log("app", "submit \(r.identifier) \(error)") }
    }
    text = "Ready. You can leave the app."
  }

  func ext() async {
    text = "Please allow full access to photos"
    let s = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
    await Net.log("app", "photo access \(s.rawValue) (3 = full)")
    guard s == .authorized else { text = "No full access"; return }
    do {
      if !PHPhotoLibrary.shared().uploadJobExtensionEnabled { try PHPhotoLibrary.shared().enableUploadJobExtension(with: nil) }
      await Net.log("app", "extension enabled: \(PHPhotoLibrary.shared().uploadJobExtensionEnabled)")
    } catch { await Net.log("app", "enable failed \(error)") }
  }

  /// What the app itself may see and do with the extension's jobs.
  func jobs() async {
    for a: PHAssetResourceUploadJob.Action in [.process, .acknowledge, .retry] {
      let f = PHAssetResourceUploadJob.fetchJobs(action: a, options: nil)
      await Net.log("app", "jobs with action \(a.rawValue): \(f.count)")
      if a == .process, let j = f.firstObject {
        do {
          try await PHPhotoLibrary.shared().performChanges { PHAssetResourceUploadJobChangeRequest(for: j)?.cancel() }
          await Net.log("app", "the app cancelled a job")
        } catch { await Net.log("app", "the app could not cancel: \(error)") }
      }
    }
  }

  func cont() async {
    let id = "de.opennoodle.gallery.spike.continued.\(Int(Date().timeIntervalSince1970))"
    BGTaskScheduler.shared.register(forTaskWithIdentifier: id, using: nil) { t in
      let t = t as! BGContinuedProcessingTask
      var stop = false
      t.expirationHandler = { stop = true; Task { await Net.log("app", "continued expired") } }
      t.progress.totalUnitCount = 150
      Task {
        for i in 1...150 where !stop {
          var r = URLRequest(url: URL(string: "\(Net.base)/cont?n=\(i)")!, timeoutInterval: 10)
          r.httpMethod = "POST"
          r.httpBody = Data(count: 500_000)
          do { _ = try await URLSession.shared.data(for: r) } catch { await Net.log("app", "continued request \(i) \(error)") }
          t.progress.completedUnitCount = Int64(i)
          try? await Task.sleep(for: .seconds(2))
        }
        await Net.log("app", "continued finished, stopped early: \(stop)")
        t.setTaskCompleted(success: !stop)
      }
    }
    do {
      try BGTaskScheduler.shared.submit(BGContinuedProcessingTaskRequest(identifier: id, title: "Backing up", subtitle: "Test data"))
      await Net.log("app", "continued submitted")
    } catch { await Net.log("app", "continued submit failed \(error)") }
  }

  func session() async {
    for i in 0..<30 {
      let f = FileManager.default.temporaryDirectory.appendingPathComponent("b\(i).bin")
      try? Data(count: 4_000_000).write(to: f)
      var r = URLRequest(url: URL(string: "\(Net.base)/bg?n=\(i)")!)
      r.httpMethod = "POST"
      Delegate.session.uploadTask(with: r, fromFile: f).resume()
    }
    await Net.log("app", "session: 30 files handed over")
  }
}
