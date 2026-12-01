import SwiftUI
import UIKit

enum Route: Hashable {
  case grid(Surface)
  case albums, people, places, memories, map
  case soon(String, String)
}

struct Toast: Identifiable {
  let id = UUID()
  let text: String
  var cover = -1
  var undo: (() -> Void)?
}

/// A timeline somewhere in the app: Photos, an album, the trash.
@Observable final class SurfaceState: Identifiable {
  @ObservationIgnored unowned let app: Model
  let surface: Surface
  private(set) var lib: Library
  private(set) var periods: Periods?
  @ObservationIgnored var view: TimelineView?
  var mode = 2 // 0 years, 1 months, 2 all
  var depth = 2.0
  /// The layers that exist now: the one shown, and during a change the one it comes from.
  var live: Set<Int> = [2]
  var focus = UnitPoint.center
  @ObservationIgnored var top = 0
  /// The scrubber of Months or Years is held.
  @ObservationIgnored var scrubbing = false
  var titleMonth = -1
  /// The day at the top, when days are labels and there is no heading to read it from.
  var titleRange: String?
  var titleUnder = ""
  /// The newest day on screen: which way the title rolls.
  var titleDay = 0
  @ObservationIgnored private var rangeAt = 0.0
  var selected = 0
  var scrollY = 0.0
  var yearColumns = 0
  /// Bumped when a card view that already exists must move to `top`.
  var jumps = 0
  /// A card, and where it stood, while the number of columns changes.
  @ObservationIgnored var hold: (Int, CGFloat)?
  var monthColumns = 1
  /// Keeps the action bar up while photos fly into it.
  var barHeld = false
  @ObservationIgnored private var titleAt = 0.0
  @ObservationIgnored private var rangeTurn = 0
  @ObservationIgnored private var rangeSeen: String?

  init(_ app: Model, _ surface: Surface) {
    self.app = app
    self.surface = surface
    lib = Library(app.store, [])
    apply(compute())
  }

  /// Years, Months and All apply here, now.
  var grouped: Bool { !selecting && lib.size > 0 && surface != .trash && surface != .locked }
  var selecting: Bool { selected > 0 || barHeld }

  private func compute() -> Library {
    let m = Proto.shared.mode
    return m == .empty || m == .firstRun ? Library(app.store, []) : app.store.view(surface, shownAs: surface == .photos ? Proto.shared.shown : 0)
  }

  func refresh() { apply(compute()) }

  private func apply(_ new: Library) {
    if new.store === lib.store && new.rows == lib.rows && periods != nil {
      view?.refreshBadges()
      return
    }
    let jump = new.store !== lib.store || lib.size == 0
    lib = new
    periods = new.size > 0 ? Periods(new) : nil
    top = min(top, max(0, new.size - 1))
    if let v = view { if jump { v.setData(new, app.thumbs) } else { v.swap(new) } }
    setTitle(force: true)
  }

  func reached(_ i: Int) {
    if mode == 2 { top = i }
    setTitle(force: false)
  }

  /// At most eight titles a second, or a scrub stacks up dozens of running title animations.
  func setTitle(force: Bool) {
    guard lib.size > 0 else {
      titleMonth = -1
      return
    }
    let t = top.clamped(0, lib.size - 1), m = Int(lib.month[t])
    range(force)
    if m == titleMonth { return }
    let now = CACurrentMediaTime()
    if !force && now - titleAt < 0.12 {
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.13) { [weak self] in self?.setTitle(force: false) }
      return
    }
    titleAt = now
    // While scrubbing the drop rolls; the title just follows.
    if view?.scrubbing == true || scrubbing { titleMonth = m } else { withAnimation(Policy.move(Motion.snappy)) { titleMonth = m } }
  }

  /// The time on screen rolls to its new value once it has held still for a moment; in a long scroll, now and then.
  func range(_ force: Bool) {
    let r = mode == 2 ? view?.timeRange : nil
    let seen = r.map { $0.0 + $0.1 }
    if !force && seen == rangeSeen { return } // the same as a moment ago: whatever is due stays due
    rangeSeen = seen
    rangeTurn += 1
    if r?.0 == titleRange && (r?.1 ?? "") == titleUnder { return }
    if force || titleRange == nil || r == nil || CACurrentMediaTime() - rangeAt > 1.4 { return show(r) }
    let turn = rangeTurn
    // Held still for a third of a second, and never twice within one.
    DispatchQueue.main.asyncAfter(deadline: .now() + max(0.32, 1 - (CACurrentMediaTime() - rangeAt))) { [weak self] in
      guard let self, rangeTurn == turn else { return }
      show(mode == 2 ? view?.timeRange : nil)
    }
  }

  private func show(_ r: (String, String, Int)?) {
    rangeAt = CACurrentMediaTime()
    withAnimation(titleRange == nil ? nil : Policy.reduced ? Policy.fade() : Motion.gentle.anim) {
      titleRange = r?.0
      titleUnder = r?.1 ?? ""
      titleDay = r?.2 ?? 0
    }
  }

  func go(_ to: Int, at: UnitPoint = .center) {
    if to == mode || lib.size == 0 { return }
    focus = at
    if to == 2 {
      view?.jump(top)
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [self] in if mode == 2 { view?.claim() } }
    }
    if live.contains(to) { jumps += 1 } else { live.insert(to) }
    let from = mode
    withAnimation(Policy.move(Motion.snappy)) { mode = to }
    live.insert(from)
    // The new layer has to exist at its resting place before it can move.
    DispatchQueue.main.async { [self] in
      withAnimation(Policy.move(Motion.depth)) { depth = Double(to) } completion: { [self] in if mode == to { live = [to] } }
    }
    setTitle(force: true)
  }
}

/// A memory on screen, and how to find the card it came from, now.
struct OpenMemory {
  let list: [Memory], index: Int
  let rect: (Int) -> CGRect?
  var hide: (Int?) -> Void = { _ in }
}

struct Open: Equatable {
  let state: SurfaceState
  let uid: Int
  let rect: CGRect?
  static func == (a: Open, b: Open) -> Bool { a.state === b.state && a.uid == b.uid }
}

@Observable final class Model {
  static let uploadTime = 1.6
  private(set) var store: Store
  @ObservationIgnored private(set) var thumbs: Thumbs
  private(set) var photos: SurfaceState!
  var tab = 0
  var paths: [Int: NavigationPath] = [:]
  /// The grids on screen, newest last, per tab. The row above the tab bar steers the last one.
  var grids: [Int: [SurfaceState]] = [:]
  var viewer: Open?
  var viewerCovers = false
  var memory: OpenMemory?
  var panel = false
  var account = false
  var picker: Picking?
  var toast: Toast?
  var query = ""
  @ObservationIgnored var anchors: [String: CGPoint] = [:]
  @ObservationIgnored weak var overlay: UIView?

  init() {
    let s = Model.make()
    store = s
    thumbs = Thumbs(s)
    photos = SurfaceState(self, .photos)
    let d = UserDefaults.standard
    tab = d.integer(forKey: "tab")
    panel = d.bool(forKey: "panel")
  }

  private static func make() -> Store { Proto.shared.big ? .big(200_000) : .normal(6_000) }

  func rebuild() {
    thumbs.close()
    Smalls.clear()
    viewer = nil
    paths = [:]
    grids = [:]
    store = Model.make()
    thumbs = Thumbs(store)
    photos.refresh()
  }

  var grid: SurfaceState? { tab == 0 && (grids[0] ?? []).isEmpty ? photos : grids[tab]?.last }
  var offline: Bool { Proto.shared.mode == .offline }

  func refreshAll() {
    photos.refresh()
    for g in grids.values.flatMap({ $0 }) { g.refresh() }
  }

  func push(_ r: Route) {
    var p = paths[tab] ?? NavigationPath()
    p.append(r)
    paths[tab] = p
  }

  func say(_ text: String, cover: Int = -1, undo: (() -> Void)? = nil) {
    withAnimation(Policy.move(Motion.snappy)) { toast = Toast(text: text, cover: cover, undo: undo) }
  }

  func open(_ s: SurfaceState, _ uid: Int, _ rect: CGRect?) {
    viewer = Open(state: s, uid: uid, rect: rect)
  }

  func change(_ rows: some Sequence<Int>, _ f: (Int) -> Int) {
    store.change(rows, f)
    refreshAll()
  }

  // MARK: the offline day

  func take(_ n: Int = 1) {
    for _ in 0..<n { if store.take() < 0 { break } }
    Haptics.tick()
    refreshAll()
  }

  @ObservationIgnored private var uploading: Task<Void, Never>?

  /// Back online: what was taken meanwhile uploads in place, a few at a time.
  func reconnect() {
    Proto.shared.mode = .syncing
    photos.view?.reload()
    uploading?.cancel()
    uploading = Task { @MainActor in
      try? await Task.sleep(for: .seconds(0.7))
      await upload(store.waiting().sorted(by: >))
      try? await Task.sleep(for: .seconds(0.3))
      if Proto.shared.mode == .syncing { Proto.shared.mode = .normal }
    }
  }

  @MainActor func upload(_ rows: [Int]) async {
    for at in stride(from: 0, to: rows.count, by: 3) {
      let batch = rows[at..<min(rows.count, at + 3)]
      for (k, r) in batch.enumerated() { store.uploadAt[r] = CACurrentMediaTime() + Double(k) * 0.16 }
      refreshAll()
      try? await Task.sleep(for: .seconds(Model.uploadTime + Double(batch.count) * 0.16))
      let end = CACurrentMediaTime()
      for r in batch {
        store.uploadAt[r] = nil
        store.uploadedAt[r] = end
      }
      change(batch) { $0 | Flags.remote }
    }
  }

  // MARK: actions

  func favorite(_ rows: Set<Int>) {
    let mine = rows.filter { store.has($0, Flags.remote) }
    if mine.isEmpty { return say("Not on the server yet") }
    let on = !mine.allSatisfy { store.has($0, Flags.favorite) }
    Haptics.toggle()
    change(mine) { on ? $0 | Flags.favorite : $0 & ~Flags.favorite }
  }

  /// Photos lift and arc into a button, then the rows leave and the grid closes up.
  func send(_ s: SurfaceState, _ rows: Set<Int>, to anchor: String, text: String, _ f: @escaping (Int) -> Int) {
    let before = rows.map { ($0, Int(store.flags[$0])) }
    let copies = s.view?.copies(rows) ?? []
    s.barHeld = true
    s.view?.veil(rows, true)
    s.view?.clearSelection()
    Flights.fly(copies, to: anchors[anchor], in: overlay) { [weak self] in
      guard let self else { return }
      s.view?.veil(rows, false)
      change(rows, f)
      Haptics.confirm()
      withAnimation(Policy.move(Motion.snappy)) { s.barHeld = false }
      say(text, cover: rows.first.map { Int(self.store.src[$0]) } ?? -1) { [weak self] in
        guard let self else { return }
        for (r, v) in before { store.flags[r] = Int32(v) }
        store.touch()
        refreshAll()
        Haptics.tick()
      }
    }
  }

  func count(_ n: Int) -> String { n == 1 ? "1 photo" : "\(n) photos" }
}

struct Picking: Identifiable {
  let id = UUID()
  let rows: Set<Int>
  weak var from: SurfaceState?
}

enum Flights {
  static func fly(_ copies: [TimelineView.Copy], to: CGPoint?, in overlay: UIView?, done: @escaping () -> Void) {
    guard let overlay, let to, !copies.isEmpty, !Policy.reduced else {
      DispatchQueue.main.async(execute: done)
      return
    }
    CATransaction.begin()
    CATransaction.setCompletionBlock(done)
    for (k, c) in copies.enumerated() {
      let l = CALayer()
      l.frame = overlay.convert(c.rect, from: nil)
      l.contents = c.image
      l.contentsGravity = .resizeAspectFill
      l.backgroundColor = UIColor(rgb: c.color).cgColor
      l.masksToBounds = true
      l.cornerRadius = c.corner
      overlay.layer.addSublayer(l)
      let a = l.position, b = overlay.convert(to, from: nil)
      let path = CGMutablePath()
      path.move(to: a)
      path.addQuadCurve(to: b, control: CGPoint(x: a.x + (b.x - a.x) * 0.15, y: min(a.y, b.y) - 70 + (b.y - a.y) * 0.3))
      let move = CAKeyframeAnimation(keyPath: "position")
      move.path = path
      let size = CAKeyframeAnimation(keyPath: "transform.scale")
      size.values = [1, 1.06, 0.12]
      size.keyTimes = [0, 0.18, 1]
      let gone = CAKeyframeAnimation(keyPath: "opacity")
      gone.values = [1, 1, 0]
      gone.keyTimes = [0, 0.82, 1]
      let g = CAAnimationGroup()
      g.animations = [move, size, gone]
      g.duration = Motion.send
      g.beginTime = CACurrentMediaTime() + Double(k) * Motion.stagger
      g.fillMode = .both
      g.isRemovedOnCompletion = false
      g.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.6, 1)
      l.add(g, forKey: "fly")
      DispatchQueue.main.asyncAfter(deadline: .now() + Motion.send + Double(k) * Motion.stagger + 0.05) { l.removeFromSuperlayer() }
    }
    CATransaction.commit()
  }
}
