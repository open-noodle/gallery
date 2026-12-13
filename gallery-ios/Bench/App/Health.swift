import Darwin
import Foundation
import QuartzCore
import SwiftUI
import Synchronization
@_spi(Bench) import UITimeline

/// When the photos came, from the process's start (`Bench.Start`). Watches every frame from the first one of the grid's page.
@MainActor final class StartWatch: NSObject {
  private static var shared: StartWatch?
  private var link: CADisplayLink?
  private let t: Timeline
  private var out = Bench.Start()
  private var waiting: [CheckedContinuation<Bench.Start?, Never>] = []
  private var finished = false

  private init(_ t: Timeline) {
    self.t = t
    super.init()
  }

  /// Once, as early as the page is up.
  static func begin(_ t: Timeline) {
    guard shared == nil else { return }
    let w = StartWatch(t)
    shared = w
    let l = CADisplayLink(target: w, selector: #selector(tick))
    l.add(to: .main, forMode: .common)
    w.link = l
  }

  /// What it saw, once every photo is sharp or after twenty seconds.
  static func result() async -> Bench.Start? {
    guard let w = shared else { return nil }
    if w.finished { return w.out }
    return await withCheckedContinuation { w.waiting.append($0) }
  }

  @objc private func tick(_ l: CADisplayLink) {
    let now = Self.sinceStart()
    if out.frame == 0 { out.frame = now }
    if let v = t.model.view, v.window != nil {
      let spots = v.spots()
      if out.photos == 0, !spots.isEmpty, spots.allSatisfy(\.pictured) { out.photos = now }
      if out.sharp == 0, out.photos > 0, v.finished { out.sharp = now }
    }
    if out.sharp > 0 || now > 20_000 { end() }
  }

  private func end() {
    link?.invalidate()
    link = nil
    finished = true
    for w in waiting { w.resume(returning: out) }
    waiting = []
  }

  /// Milliseconds since the kernel started this process.
  nonisolated static func sinceStart() -> Double {
    var info = kinfo_proc()
    var size = MemoryLayout<kinfo_proc>.stride
    var name: [Int32] = [CTL_KERN, KERN_PROC, KERN_PROC_PID, getpid()]
    guard sysctl(&name, 4, &info, &size, nil, 0) == 0 else { return 0 }
    let s = info.kp_proc.p_starttime
    let started = Double(s.tv_sec) + Double(s.tv_usec) / 1_000_000
    return (Date().timeIntervalSince1970 - started) * 1000
  }
}

/// For the tests that run the app for long (`Bench/Drive/SoakTests.swift`): `-health 1` shows, in a label the tests read, the
/// footprint now and at most, the longest the main thread took to answer and how often that was over two seconds, and how
/// many photos on screen show a picture.
@MainActor @Observable final class Health {
  private(set) var text = "starting"
  @ObservationIgnored private let t: Timeline
  @ObservationIgnored private let watch = Watchdog()
  @ObservationIgnored private var timer: Timer?

  init(_ t: Timeline) {
    self.t = t
    watch.start()
    let timer = Timer(timeInterval: 0.5, repeats: true) { [weak self] _ in MainActor.assumeIsolated { self?.update() } }
    RunLoop.main.add(timer, forMode: .common)
    self.timer = timer
    update()
  }

  private func update() {
    let m = Bench.footprint(), w = watch.state
    let shown = t.model.view.map { v in v.window == nil ? 0 : v.spots().filter(\.pictured).count } ?? 0
    text = "mem=\(m.now) peak=\(m.peak) longest=\(String(format: "%.2f", w.longest)) hangs=\(w.hangs) shown=\(shown)"
  }

  static var isOn: Bool { UserDefaults.standard.bool(forKey: "health") }

  /// Asks the main thread something four times a second, from a thread of its own, and times the answer.
  final class Watchdog: Sendable {
    struct State { var longest = 0.0, hangs = 0 }
    private let kept = Mutex(State())
    var state: State { kept.withLock { $0 } }
    static let hang = 2.0

    /// Written from this thread, so that it goes on while the main thread is held: Documents/health.log, a line every five
    /// seconds and one every second the main thread has not answered. A simulator's is read from the Mac (tools/soak.sh).
    private static let file = URL.documentsDirectory.appendingPathComponent("health.log")

    private static func note(_ text: String) {
      let line = Data(String(format: "%.1f %@\n", StartWatch.sinceStart() / 1000, text).utf8)
      if let h = try? FileHandle(forWritingTo: file) {
        _ = try? h.seekToEnd()
        try? h.write(contentsOf: line)
        try? h.close()
      } else {
        try? line.write(to: file)
      }
    }

    func start() {
      try? FileManager.default.removeItem(at: Self.file)
      let thread = Thread { [self] in
        var noted = 0.0
        while true {
          let asked = CACurrentMediaTime()
          let answered = DispatchSemaphore(value: 0)
          DispatchQueue.main.async { answered.signal() }
          while answered.wait(timeout: .now() + 1) == .timedOut {
            Self.note(String(format: "main thread silent for %.1f s, mem=%d", CACurrentMediaTime() - asked, Bench.footprint().now))
          }
          let took = CACurrentMediaTime() - asked
          let s = kept.withLock {
            $0.longest = max($0.longest, took)
            if took > Self.hang { $0.hangs += 1 }
            return $0
          }
          if took > 1 || asked - noted > 5 {
            noted = asked
            let m = Bench.footprint()
            Self.note(String(format: "mem=%d peak=%d took=%.2f longest=%.2f hangs=%d", m.now, m.peak, took, s.longest, s.hangs))
          }
          Thread.sleep(forTimeInterval: 0.25)
        }
      }
      thread.name = "watchdog"
      thread.qualityOfService = .userInitiated
      thread.start()
    }
  }
}

struct HealthLabel: View {
  let health: Health
  var body: some View {
    Text(health.text).font(.system(size: 4)).foregroundStyle(.clear).allowsHitTesting(false).accessibilityIdentifier("health")
  }
}
