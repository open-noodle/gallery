import QuartzCore
import UIKit

/// `-census 1`: what is moving, for the screen tests' waits. XCTest waits after every touch until the app has no animation
/// left; this writes each change of the animations in every window to Documents, with the time since launch, the
/// view, the key and how long the animation lasts (`inf` for one that repeats for ever). Never on otherwise.
/// Each launch writes census-PID.log.
@MainActor final class Census {
  static let shared = Census()
  private var last: [String] = []
  private var timer: Timer?
  private let start = CACurrentMediaTime()
  private var file: FileHandle?

  static func startIfAsked() {
    guard UserDefaults.standard.bool(forKey: "census") else { return }
    shared.begin()
  }

  private func begin() {
    // `-censusTo DIR`: a folder of the Mac's, for the clones of a parallel run, which go with their containers.
    let dir = UserDefaults.standard.string(forKey: "censusTo").map { URL(fileURLWithPath: $0) }
      ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    let url = dir.appendingPathComponent("census-\(ProcessInfo.processInfo.processIdentifier).log")
    FileManager.default.createFile(atPath: url.path, contents: nil)
    file = try? FileHandle(forWritingTo: url)
    timer = Timer.scheduledTimer(withTimeInterval: 0.05, repeats: true) { _ in MainActor.assumeIsolated { Census.shared.look() } }
  }

  private func look() {
    var now: [String] = []
    for scene in UIApplication.shared.connectedScenes {
      guard let ws = scene as? UIWindowScene else { continue }
      for w in ws.windows { walk(w.layer, String(describing: type(of: w)), &now) }
    }
    now.sort()
    if now == last { return }
    let t = String(format: "%.2f", CACurrentMediaTime() - start)
    let line = now.isEmpty ? "\(t) none\n" : "\(t) \(now.count): " + now.joined(separator: " | ") + "\n"
    file?.write(Data(line.utf8))
    last = now
  }

  private func walk(_ layer: CALayer, _ window: String, _ out: inout [String]) {
    for key in layer.animationKeys() ?? [] {
      guard let a = layer.animation(forKey: key) else { continue }
      let owner = layer.delegate.map { String(describing: type(of: $0)) } ?? String(describing: type(of: layer))
      let path = (a as? CAPropertyAnimation)?.keyPath ?? String(describing: type(of: a))
      let forever = a.repeatCount == .infinity || a.repeatDuration == .infinity
      out.append("\(window)/\(owner).\(key)[\(path) \(forever ? "inf" : String(format: "%.2f", a.duration))]")
    }
    for s in layer.sublayers ?? [] { walk(s, window, &out) }
  }
}
