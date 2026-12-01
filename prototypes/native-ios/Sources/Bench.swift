import SwiftUI
import UIKit

/// Scripted scenes over 200,000 photos: -big 1 -bench 1. Moves the content itself, so it measures our work and the
/// compositor's, not touch handling. Simulator numbers say nothing about a device.
@MainActor enum Bench {
  private final class Probe: NSObject {
    var gaps: [Double] = []
    var each: (Double) -> Void = { _ in }
    private var last = 0.0, start = 0.0
    private var link: CADisplayLink?

    func run(_ s: Double, _ f: @escaping (Double) -> Void) async {
      gaps = []
      each = f
      last = 0
      start = 0
      let l = CADisplayLink(target: self, selector: #selector(tick))
      l.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
      l.add(to: .main, forMode: .common)
      link = l
      try? await Task.sleep(for: .seconds(s))
      l.invalidate()
    }

    @objc func tick(_ l: CADisplayLink) {
      if start == 0 { start = l.timestamp }
      if last > 0 { gaps.append(l.timestamp - last) }
      last = l.timestamp
      each(l.timestamp - start)
    }
  }

  static func run(_ app: Model) async {
    UIApplication.shared.isIdleTimerDisabled = true
    defer { UIApplication.shared.isIdleTimerDisabled = false }
    try? await Task.sleep(for: .seconds(2.5))
    guard let v = app.photos.view else { return }
    let p = Probe()
    var out: [String] = ["\(UIDevice.current.model) ios \(UIDevice.current.systemVersion) photos \(app.photos.lib.size) max \(UIScreen.main.maximumFramesPerSecond) Hz thermal \(ProcessInfo.processInfo.thermalState.rawValue) low power \(ProcessInfo.processInfo.isLowPowerModeEnabled)"]
    let collection = UserDefaults.standard.bool(forKey: "collection")
    func save() { try? out.joined(separator: "\n").write(to: URL.documentsDirectory.appendingPathComponent(collection ? "bench-collection.txt" : "bench.txt"), atomically: true, encoding: .utf8) }
    save()
    func scene(_ name: String, _ s: Double, _ f: @escaping (Double) -> Void) async {
      await p.run(s, f)
      let g = p.gaps.sorted()
      guard !g.isEmpty else { return }
      let n = Double(g.count), total = g.reduce(0, +)
      let line = String(format: "%-22@ %5.0f fps  p99 %5.1f ms  gap %5.1f ms  >33 %4.1f%%  mem %d MB", name as NSString, n / total, g[Int(n * 0.99)] * 1000, g.last! * 1000, 100 * Double(g.filter { $0 > 0.033 }.count) / n, memory())
      out.append(line)
      save()
      if UIApplication.shared.applicationState != .active { out.append("^ not in front") }
      try? await Task.sleep(for: .seconds(0.6))
    }
    for pass in 1...2 where collection {
      for z in [2, 0, 3, 5] {
        let c = CollectionGrid(v.layout(z), app.thumbs, v.bounds.size, scale: v.look.scale)
        v.addSubview(c)
        try? await Task.sleep(for: .seconds(1))
        let l = c.list, far = l.contentSize.height - l.bounds.height
        await scene("\(pass) coll scroll z\(z)", 3) { _ in l.contentOffset.y += 30 }
        await scene("\(pass) coll fling z\(z)", 3) { t in l.contentOffset.y += 220 * exp(-t * 1.1) }
        await scene("\(pass) coll scrub z\(z)", 3) { t in l.contentOffset.y = far * (0.5 - 0.5 * cos(t * 2.2)) }
        c.end()
      }
    }
    for pass in 1...2 where !collection {
      for z in [2, 0, 3, 5] {
        v.zoomTo(z)
        try? await Task.sleep(for: .seconds(1))
        v.jump(0)
        await scene("\(pass) scroll z\(z)", 3) { _ in v.scroll.contentOffset.y += 30 }
        await scene("\(pass) fling z\(z)", 3) { t in v.scroll.contentOffset.y += 220 * exp(-t * 1.1) }
        await scene("\(pass) scrub z\(z)", 3) { t in v.scrub(to: 0.5 - 0.5 * cos(t * 2.2)) }
      }
      await scene("\(pass) zoom in and out", 4) { t in
        if Int(t * 2) % 2 == 0 { v.zoomTo(2) } else { v.zoomTo(5) }
      }
    }
    out.append("thermal \(ProcessInfo.processInfo.thermalState.rawValue)")
    out.append("done")
    save()
  }

  private static func memory() -> Int {
    var info = task_vm_info_data_t()
    var n = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
    let r = withUnsafeMutablePointer(to: &info) { $0.withMemoryRebound(to: integer_t.self, capacity: Int(n)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &n) } }
    return r == KERN_SUCCESS ? Int(info.phys_footprint >> 20) : -1
  }
}
