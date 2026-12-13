import CoreModel
import SwiftUI
import UIKit
@_spi(Bench) import UITimeline

/// Changes the list again and again while somebody touches it, and watches what that does to the screen: the held photo,
/// the scroll, the layers, the selection. `swift test` proves the arithmetic; this proves the app.
@MainActor @Observable final class Monitor {
  struct Report: Codable {
    var moves = 0
    /// The most the held photo moved on screen, in points, in one change.
    var jump = 0.0
    /// Photos on screen that lost their picture in a change.
    var blank = 0
    /// Flings a change stopped: the scroll view no longer coasting once it is in, or three frames later while it would still go.
    var stopped = 0
    /// Flings fast enough to tell.
    var flingsWatched = 0
    var scrolling = 0, flinging = 0, pinching = 0, dragging = 0, selecting = 0, open = 0, scrubbing = 0
    /// Selected photos that went, as the grid said and as they were.
    var vanished = 0, vanishedTrue = 0
    /// Selected photos that are still there and are not selected any more.
    var lost = 0
    var longest = 0.0
    var density = -1
    /// Which changes lost them, and how far they were from the photo the sweep had reached.
    var why: [String] = []
    var done = false
  }

  var report = Report()
  private static let stall = UserDefaults.standard.double(forKey: "stall")
  weak var t: Timeline?
  private let pace = Pace()

  /// How fast the scroll view itself goes, in points per second over the last few frames: single ones are late on a busy Mac.
  @MainActor private final class Pace: NSObject {
    private var link: CADisplayLink?
    weak var scroll: UIScrollView?
    private var seen: [(t: Double, y: Double)] = []
    /// Frames drawn since `forget`.
    private(set) var frames = 0
    /// How fast over the frames it holds, and the middle of their time.
    var window: (speed: Double, at: Double) {
      guard let a = seen.first, let b = seen.last, b.t > a.t else { return (0, seen.last?.t ?? CACurrentMediaTime()) }
      return ((b.y - a.y) / (b.t - a.t), (a.t + b.t) / 2)
    }

    var speed: Double { window.speed }

    func forget() {
      seen = []
      frames = 0
    }

    func start(_ s: UIScrollView) {
      if scroll === s { return }
      scroll = s
      link?.invalidate()
      let l = CADisplayLink(target: self, selector: #selector(tick))
      l.add(to: .main, forMode: .common)
      link = l
    }

    @objc func tick(_ l: CADisplayLink) {
      guard let scroll else { return l.invalidate() }
      seen.append((l.timestamp, Double(scroll.contentOffset.y)))
      frames += 1
      if seen.count > 5 { seen.removeFirst() }
    }
  }

  func run(_ moves: [Move], every: Double, open: @escaping () -> RowKey?) async {
    var k = 0
    while k < 400 {
      try? await Task.sleep(for: .seconds(every))
      guard let t, let v = t.model.view, v.bounds.width > 0 else { continue }
      await step(t, v, moves[k % moves.count], open())
      k += 1
    }
    report.done = true
  }

  private func step(_ t: Timeline, _ v: GridView, _ move: Move, _ open: RowKey?) async {
    let next = t.after(move)
    let s = v.scroll
    pace.start(s)
    let speed = pace.speed
    if s.isDecelerating { report.flinging += 1 } else if s.isDragging { report.scrolling += 1 }
    if v.zooming { report.pinching += 1 }
    if v.sweeping { report.dragging += 1 }
    if v.scrubbing { report.scrubbing += 1 }
    if !v.chosen.isEmpty { report.selecting += 1 }
    if open != nil { report.open += 1 }

    // As they stand now, and in the very same turn after the change.
    let sweep = v.sweepNow
    let before = v.spots(), chosen = v.chosen, flying = s.isDecelerating && abs(speed) > 400
    let previous = t.model.onVanished
    var said = Set<RowKey>()
    t.model.onVanished = { x in
      said.formUnion(x.selected)
      previous(x)
    }
    let clock = CACurrentMediaTime()
    t.model.update(next)
    // Whether the scroll view still coasts once the change is in: what stopping a fling is.
    let coasting = s.isDecelerating
    // -stall S: the main thread busy for S seconds right after each change, while what it changed is drawn, as on a Mac
    // running four simulators and more: no frame comes meanwhile.
    if Self.stall > 0 { DispatchQueue.main.async { Thread.sleep(forTimeInterval: Self.stall) } }
    report.longest = max(report.longest, CACurrentMediaTime() - clock)
    t.model.onVanished = previous
    let after = v.spots()
    report.moves += 1
    report.density = v.settled
    if let held = v.heldKey ?? before.first?.key, let a = before.first(where: { $0.key == held }),
      let b = after.first(where: { $0.key == held })
    {
      report.jump = max(report.jump, Double(hypot(a.center.x - b.center.x, a.center.y - b.center.y)))
    }
    let pictured = Set(before.filter(\.pictured).map(\.key))
    report.blank += after.filter { pictured.contains($0.key) && !$0.pictured }.count
    let gone = chosen.filter { t.index.find($0) == nil }
    report.vanished += said.count
    report.vanishedTrue += gone.count
    let lost = chosen.subtracting(gone).subtracting(v.chosen)
    report.lost += lost.count
    if !lost.isEmpty {
      report.why.append(
        "\(move) \(lost.compactMap { t.index.find($0) }.sorted()) of \(chosen.count), \(sweep) then \(v.sweepNow)")
    }
    if flying {
      // A fling that was going must still be, unless it reached an end or a finger: what stops one ends the scroll view's
      // coasting, at once or over the next frames (three, however late a busy Mac draws them). Speeds read from the frames
      // said nothing reliable there: a fixed 90 ms wait saw none or one and read a speed of 0, and a main thread stalled
      // between frames moves the scroll view by frames, not by time, so a fling that went on read as half as fast.
      let before = pace.window
      pace.forget()
      let deadline = CACurrentMediaTime() + 2
      while pace.frames < 3 && CACurrentMediaTime() < deadline { try? await Task.sleep(for: .milliseconds(8)) }
      let after = pace.window
      // How fast an undisturbed fling would go by now (`decelerationRate` every millisecond): one this slow ends by itself.
      let undisturbed = before.speed * pow(Double(s.decelerationRate.rawValue), (after.at - before.at) * 1000)
      let end = v.offset < 4 || v.offset > Double(s.contentSize.height) + Double(s.contentInset.top) - Double(s.bounds.height) - 4
      guard !s.isTracking, !v.scrubbing, !end else { return }
      report.flingsWatched += 1
      if !coasting || (!s.isDecelerating && abs(undisturbed) > 400) {
        report.stopped += 1
        report.why.append(
          "stopped \(move): \(Int(before.speed)) pt/s, \(coasting ? "coasting" : "not coasting") after the change, \(s.isDecelerating ? "coasting" : "not coasting") \(Int((after.at - before.at) * 1000)) ms later where it would go \(Int(undisturbed))")
      }
    }
  }
}

struct MonitorLabel: View {
  let m: Monitor
  var body: some View {
    // Somewhere to put two fingers: across the whole screen one would land on the tab bar, and a small photo has no room.
    Color.clear.frame(width: 300, height: 360).accessibilityElement().accessibilityIdentifier("middle").allowsHitTesting(false)
    VStack {
      Spacer()
      Text(json).font(.system(size: 4)).foregroundStyle(.clear).accessibilityIdentifier("monitor").allowsHitTesting(false)
    }
  }

  private var json: String { (try? JSONEncoder().encode(m.report)).flatMap { String(data: $0, encoding: .utf8) } ?? "{}" }
}
