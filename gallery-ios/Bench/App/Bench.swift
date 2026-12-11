import CoreModel
@_spi(Bench) import FeatureMemories
@_spi(Bench) import FeatureViewer
import os
import SwiftUI
import UIDesign
import UIKit
@_spi(Bench) import UITimeline

/// Scripted scenes over the library: -big 1 -bench LABEL. Moves the content itself, so it measures our work and the
/// compositor's, not touch handling. Simulator numbers say nothing about a device, and say so in the file.
@MainActor @Observable final class Bench {
  struct Scene: Codable {
    let name: String
    let frames: Int
    let seconds, fps, p50, p95, p99, gap: Double
    /// Share of frames, in percent.
    let over33, over16: Double
    let stalls: Int
    /// The app's footprint in MB (`phys_footprint`, what the system's memory limit counts): at the end of the scene, and the
    /// most it was while the scene ran.
    let memory: Int
    var peak = 0
  }

  /// From the process's start, in ms: the first frame, every photo on screen showing a picture rather than a color, and every
  /// one as sharp as it gets. A launch by the runner is a new process, but not a cold one in the system's sense: the files are
  /// in its cache.
  struct Start: Codable {
    var frame = 0.0, photos = 0.0, sharp = 0.0
  }

  struct Result: Codable {
    var format = 2
    var label = ""
    var device = "", os = "", hz = 0, simulator = false, build = "", slowed = false
    var photos = 0, lowPower = false, thermalStart = 0, thermalEnd = 0
    /// How busy the machine was with everything else, and how many processors it has. A simulator shares the Mac's.
    var load = 0.0, cores = 0
    var width = 0.0, height = 0.0
    var started = "", seconds = 0.0
    var scenes: [Scene] = []
    var start: Start?
    /// The most the footprint has been since the process started, MB.
    var peak = 0
    var done = false
    /// Why nothing here may be used.
    var refused: String?
  }

  @ObservationIgnored let t: Timeline
  @ObservationIgnored private let only: [String]
  /// What it does now, for whoever drives it.
  private(set) var state = "starting"
  @ObservationIgnored private var out = Result()
  @ObservationIgnored private let probe = Probe()
  @ObservationIgnored private let signposts = OSSignposter(subsystem: "de.opennoodle.gallery.bench", category: "scenes")
  private var view: GridView? { t.model.view }

  /// The app's places as the shell wires them (`BenchShell`): the bench moves them as a user would.
  struct Reach {
    /// Opens the viewer on a photo of the grid; the one open.
    var openViewer: (RowKey, CGRect?) -> Void = { _, _ in }
    var viewer: () -> ViewerController? = { nil }
    /// Search where the user is, and ✕; what it asks; the field's keyboard and what is typed in it.
    var startSearch: () -> Void = {}
    var endSearch: () -> Void = {}
    var changeSearch: (@escaping (inout SearchState) -> Void) -> Void = { _ in }
    var typing: (Bool) -> Void = { _ in }
    var type: (String) -> Void = { _ in }
    /// Keystrokes: the letters go into the field that has the keyboard as the keyboard puts them there (`insertText`). Setting
    /// the field's text instead, as `type` does, makes UIKit resync the keyboard on every letter, which a real keystroke does
    /// not. Empty: only finds the field.
    var key: (String) -> Void = { _ in }
    /// Today's memories over the grid.
    var lane: () -> MemoryLaneView? = { nil }
    /// A tab of the bar, by its place's name (`ShellPlace`).
    var tab: (String) -> Void = { _ in }
  }

  @ObservationIgnored var reach = Reach()
  /// The scene running now is on the grid: it is to be on screen.
  @ObservationIgnored private var onGrid = true

  init(_ t: Timeline, label: String, only: String?) {
    self.t = t
    self.only = only.map { $0.split(separator: ",").map(String.init) } ?? []
    out.label = label
  }

  private var file: URL { URL.documentsDirectory.appendingPathComponent("bench-\(out.label).json") }

  private func save() {
    let e = JSONEncoder()
    e.outputFormatting = [.prettyPrinted, .sortedKeys]
    try? e.encode(out).write(to: file, options: .atomic)
  }

  /// Why this screen cannot be measured now: what is drawn on a locked or covered one costs nothing.
  private func covered() -> String? {
    if !UIApplication.shared.isProtectedDataAvailable { return "the device is locked" }
    if UIApplication.shared.applicationState != .active { return "the app is not in front" }
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    guard scenes.contains(where: { $0.activationState == .foregroundActive }) else { return "no window is in front" }
    if !onGrid { return nil }
    guard let w = view?.window, let v = view else { return "the grid is in no window" }
    // Something of the app's own over it would be measured too.
    let at = w.convert(CGPoint(x: v.bounds.midX, y: v.bounds.midY), from: v)
    if w.bounds.contains(at) == false { return "the grid is off the screen" }
    if w.screen.brightness == 0 && !out.simulator { return "the screen is dark" }
    return nil
  }

  func run() async {
    #if targetEnvironment(simulator)
    out.simulator = true
    #endif
    #if DEBUG
    out.build = "debug"
    #else
    out.build = "release"
    #endif
    #if BENCH_SLOW
    out.slowed = true
    let drag = Drag()
    defer { drag.end() }
    #endif
    let p = ProcessInfo.processInfo
    out.device = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] ?? Bench.model
    out.os = UIDevice.current.systemVersion
    out.hz = view?.window?.screen.maximumFramesPerSecond ?? 0
    out.photos = t.index.size
    out.lowPower = p.isLowPowerModeEnabled
    out.thermalStart = p.thermalState.rawValue
    out.cores = p.activeProcessorCount
    out.load = Bench.load()
    out.started = ISO8601DateFormatter().string(from: Date())
    KeepAwake.set(true, by: self)
    defer { KeepAwake.set(false, by: self) }
    // A call, a sheet of the system, another app: the display link may not tick again before it is all over.
    let seen = NotificationCenter.default.addObserver(
      forName: UIApplication.willResignActiveNotification, object: nil, queue: .main
    ) { [probe] _ in
      MainActor.assumeIsolated { probe.interrupted = "the app was covered" }
    }
    defer { NotificationCenter.default.removeObserver(seen) }
    let began = CACurrentMediaTime()
    save()
    try? await Task.sleep(for: .seconds(2.5))
    out.start = await StartWatch.result()
    out.width = Double(view?.bounds.width ?? 0)
    out.height = Double(view?.bounds.height ?? 0)
    if let why = covered() { return refuse(why) }
    let made = scenes.map(\.name)
    if made != Bench.names { return refuse("the scenes are not those of Bench.names: \(made)") }
    for pass in 1...2 {
      for s in scenes {
        if !only.isEmpty && !only.contains(where: { s.name.hasPrefix($0) }) { continue }
        onGrid = true
        await s.prepare()
        onGrid = s.onGrid
        guard await measure("\(pass) \(s.name)", s.seconds, s.frame) else { return }
        s.end()
        onGrid = true
        try? await Task.sleep(for: .seconds(0.6))
      }
    }
    out.peak = Bench.footprint().peak
    out.thermalEnd = p.thermalState.rawValue
    out.load = max(out.load, Bench.load())
    out.seconds = CACurrentMediaTime() - began
    out.done = true
    save()
    state = "done"
  }

  private func refuse(_ why: String) {
    out.refused = why
    out.scenes = []
    save()
    state = "refused: \(why)"
  }

  private func measure(_ name: String, _ seconds: Double, _ frame: @escaping (Double) -> Void) async -> Bool {
    if let why = covered() {
      refuse(why)
      return false
    }
    state = "measuring"
    let id = signposts.beginInterval("scene", id: signposts.makeSignpostID(), "\(name)")
    await probe.run(seconds) { [weak self] time in
      frame(time)
      if let why = self?.covered() { self?.probe.interrupted = why }
    }
    signposts.endInterval("scene", id)
    if let why = probe.interrupted {
      refuse("\(name): \(why)")
      return false
    }
    let g = probe.gaps.sorted()
    // A screen that is off gets no frames at all.
    guard g.count > Int(seconds * 5) else {
      refuse("\(name): only \(g.count) frames in \(seconds) s")
      return false
    }
    let n = Double(g.count), total = g.reduce(0, +)
    func at(_ q: Double) -> Double { g[min(g.count - 1, Int(n * q))] * 1000 }
    func share(_ ms: Double) -> Double { 100 * Double(g.filter { $0 * 1000 > ms }.count) / n }
    out.scenes.append(
      Scene(
        name: name, frames: g.count, seconds: total, fps: n / total, p50: at(0.5), p95: at(0.95), p99: at(0.99),
        gap: (g.last ?? 0) * 1000,
        over33: share(33.5), over16: share(17.2), stalls: g.filter { $0 > 0.1 }.count, memory: Bench.footprint().now,
        peak: probe.peak
      ))
    save()
    return true
  }

  // MARK: scenes

  /// Every scene, in the order they run. `Bench/budgets.toml` gives each a kind and says which paths need which
  /// (`tools/compare.test.mjs` reads this list); a run whose scenes are not these refuses.
  static let names = [
    "scroll z2", "fling z2", "scrub z2", "scroll z0", "fling z0", "scrub z0", "scroll z3", "fling z3", "scrub z3", "scroll z5", "fling z5",
    "scrub z5", "zoom in and out", "moving list z2", "moving list z5", "scrubber glass z2", "pinch z2 to z5", "select z5",
    "months scroll", "months scrub", "years scroll", "years scrub", "years months all", "rest all", "rest months", "rest years",
    "rest viewer", "select z2", "pinch z2 to z0", "remove 24", "viewer open and close", "viewer page", "viewer zoom",
    "search open and close", "search type", "search results", "search filters", "search fling", "memory lane", "memory open",
    "memory play", "memory back", "tab cycle",
  ]

  struct Step {
    let name: String
    let seconds: Double
    var prepare: () async -> Void = {}
    let frame: (Double) -> Void
    var end: () -> Void = {}
    /// Off the grid: another tab is in front.
    var onGrid = true
  }

  func pause(_ s: Double) async { try? await Task.sleep(for: .seconds(s)) }

  func density(_ z: Int) async {
    t.model.go(.all)
    view?.zoomTo(z)
    await pause(1)
    view?.jump(0)
  }

  func far(_ z: Int) async {
    await density(z)
    view?.jump(t.index.size / 2)
    await pause(0.5)
  }

  private var scenes: [Step] {
    guard let v = view else { return [] }
    var all: [Step] = []
    for z in [2, 0, 3, 5] {
      all.append(
        Step(name: "scroll z\(z)", seconds: 3, prepare: { await self.density(z) }) { _ in v.scroll.contentOffset.y += 30 })
      all.append(Step(name: "fling z\(z)", seconds: 3) { s in v.scroll.contentOffset.y += 220 * exp(-s * 1.1) })
      all.append(Step(name: "scrub z\(z)", seconds: 3) { s in v.scrub(to: 0.5 - 0.5 * cos(s * 2.2)) })
    }
    all.append(
      Step(name: "zoom in and out", seconds: 4, prepare: { await self.pause(0.5) }) { s in v.zoomTo(Int(s * 2) % 2 == 0 ? 2 : 5) }
    )

    // The list changes while it moves.
    for z in [2, 5] {
      var next = 0.0
      var k = 0
      let moves: [Move] = [.insertOne, .merge, .deleteAbove, .insertMany, .deleteOnScreen, .reorder]
      let t = t
      all.append(
        Step(
          name: "moving list z\(z)", seconds: 3,
          prepare: {
            await self.far(z)
            next = 0
          },
          frame: { s in
            v.scroll.contentOffset.y += 30
            if s >= next {
              next = s + 0.5
              t.apply(moves[k % moves.count])
              k += 1
            }
          }))
    }
    // The finger in the list, and the glass.
    all.append(
      Step(
        name: "scrubber glass z2", seconds: 3, prepare: { await self.density(2) },
        frame: { s in
          v.hold(scrubber: true, at: 0.5 - 0.5 * cos(s * 2.2))
        }, end: { v.hold(scrubber: false) }))
    var width = 0
    all.append(
      Step(
        name: "pinch z2 to z5", seconds: 4,
        prepare: {
          await self.far(2)
          v.begin(pinchAt: CGPoint(x: v.bounds.midX, y: v.bounds.midY))
        }, frame: { s in v.pinch(by: cos(s * 3) > 0 ? 0.97 : 1.031) }, end: { v.endPinch() }))
    all.append(
      Step(
        name: "select z5", seconds: 2,
        prepare: {
          await self.far(5)
          width = 0
        },
        frame: { _ in
          let at = v.topPosition
          for i in 0..<12 { v.select(self.t.index.key(min(self.t.index.size - 1, at + width + i))) }
          width += 12
        }, end: { v.clearSelection() }))
    let m = t.model
    for mode in [TimelineMode.months, .years] {
      all.append(
        Step(
          name: "\(mode) scroll", seconds: 3,
          prepare: {
            m.go(mode)
            await self.pause(1)
          }, frame: { s in m.scrub(cards: 0.02 + 0.02 * s) }))
      // A finger on the scrubber, as the grid's "scrubber glass": its bubble, and the cards it moves.
      all.append(
        Step(
          name: "\(mode) scrub", seconds: 3, frame: { s in m.hold(cards: true, at: 0.5 - 0.5 * cos(s * 2.2)) },
          end: { m.hold(cards: false) }))
    }
    var turn = -1
    all.append(
      Step(
        name: "years months all", seconds: 4,
        prepare: {
          m.go(.all)
          await self.pause(1)
          turn = -1
        },
        frame: { s in
          let n = Int(s / 0.8)
          if n != turn {
            turn = n
            m.go([TimelineMode.months, .years, .months, .all][n % 4])
          }
        }, end: { m.go(.all) }))
    // Memory at rest in each view: nothing moves for a while after the view has come up.
    for (name, mode) in [("all", TimelineMode.all), ("months", .months), ("years", .years)] {
      all.append(
        Step(
          name: "rest \(name)", seconds: 3,
          prepare: {
            m.go(mode)
            if mode == .all { v.jump(self.t.index.size / 3) }
            await self.pause(2)
          }, frame: { _ in }))
    }
    all.append(
      Step(
        name: "rest viewer", seconds: 3,
        prepare: {
          m.go(.all)
          await self.pause(1)
          let key = self.t.index.key(v.topPosition + 4)
          self.reach.openViewer(key, v.rect(key))
          await self.pause(2.5)
        }, frame: { _ in },
        end: {
          self.reach.viewer()?.close()
        }))
    all += app(v)
    return all
  }

  // MARK: numbers

  @MainActor private final class Probe: NSObject {
    var gaps: [Double] = []
    var interrupted: String?
    /// The most the footprint was, MB, read every eighth frame.
    var peak = 0
    private var each: (Double) -> Void = { _ in }
    private var last = 0.0, start = 0.0, length = 0.0
    private var link: CADisplayLink?
    private var done: CheckedContinuation<Void, Never>?
    private var clock: Task<Void, Never>?

    /// Ends when the frames have covered `s` seconds. A sleep on the main actor would not: it wakes only when the main thread
    /// is free, seconds late in a scene that keeps it busy, and the scene ran on past its length.
    func run(_ s: Double, _ f: @escaping (Double) -> Void) async {
      gaps = []
      gaps.reserveCapacity(2000)
      peak = Bench.footprint().now
      each = f
      last = 0
      start = 0
      length = s
      let l = CADisplayLink(target: self, selector: #selector(tick))
      l.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
      link = l
      await withCheckedContinuation { c in
        done = c
        l.add(to: .main, forMode: .common)
        // A screen that is off or covered draws no frames: the clock ends the scene then, and `measure` refuses it.
        clock = Task { [weak self] in
          do {
            try await Task.sleep(for: .seconds(s + 2))
            self?.finish()
          } catch {}
        }
      }
    }

    private func finish() {
      link?.invalidate()
      link = nil
      clock?.cancel()
      clock = nil
      done?.resume()
      done = nil
    }

    @objc func tick(_ l: CADisplayLink) {
      guard done != nil else { return }
      if start == 0 { start = l.timestamp }
      if last > 0 { gaps.append(l.timestamp - last) }
      if gaps.count % 8 == 0 { peak = max(peak, Bench.footprint().now) }
      last = l.timestamp
      if l.timestamp - start >= length { return finish() }
      each(l.timestamp - start)
    }
  }

  #if BENCH_SLOW
  /// Costs every frame what a slip in the drawing code would.
  private final class Drag: NSObject {
    private var link: CADisplayLink?
    override init() {
      super.init()
      let l = CADisplayLink(target: self, selector: #selector(tick))
      l.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
      l.add(to: .main, forMode: .common)
      link = l
    }

    func end() { link?.invalidate() }
    @objc func tick(_ l: CADisplayLink) {
      let end = CACurrentMediaTime() + 0.022
      while CACurrentMediaTime() < end {}
    }
  }
  #endif

  private static func load() -> Double {
    var l = [0.0, 0, 0]
    return getloadavg(&l, 3) > 0 ? l[0] : 0
  }

  private static var model: String {
    var s = utsname()
    uname(&s)
    return withUnsafeBytes(of: &s.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
  }

  /// The footprint now and the most it has been since the process started, MB: what Xcode's memory gauge and the system's
  /// limit count.
  nonisolated static func footprint() -> (now: Int, peak: Int) {
    var info = task_vm_info_data_t()
    var n = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<integer_t>.size)
    let r = withUnsafeMutablePointer(to: &info) {
      $0.withMemoryRebound(to: integer_t.self, capacity: Int(n)) {
        task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &n)
      }
    }
    guard r == KERN_SUCCESS else { return (-1, -1) }
    return (Int(info.phys_footprint >> 20), Int(info.ledger_phys_footprint_peak >> 20))
  }
}
