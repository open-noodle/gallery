#if canImport(UIKit)
import GalleryStrings
import UIKit
import UIMotion

/// What the drop says at one place: a month and its year, or a year alone.
struct ScrubMark: Equatable {
  let key: Int, group: Int, main: String, sub: String
  static let none = ScrubMark(key: 0, group: 0, main: "", sub: "")
}

/// Something that scrolls through time: the grid, or the cards of Months and Years.
@MainActor protocol ScrubOwner: AnyObject {
  var head: Double { get }
  /// Where the scrubber's track starts: where the list does, or higher on a page with a cover over its top.
  var scrubTop: Double { get }
  var rtl: Bool { get }
  var look: Look { get }
  var index: TimelineIndex { get }
  var strings: Strings { get }
  var scrollable: Bool { get }
  var grabbable: Bool { get }
  var fraction: Double { get }
  var mark: ScrubMark { get }
  func scrub(to f: Double)
  /// One month on or back, for VoiceOver.
  func scrub(by months: Int)
  func wake()
  /// A finger took the scrubber, or let it go.
  func scrubbing(_ on: Bool)
  /// The items around a place in the whole height, 0 to 1.
  func items(_ a: Double, _ b: Double) -> Range<Int>
  /// Where each year starts, 0 to 1.
  func yearStarts() -> [(Int, Double)]
}

/// The library as a ribbon of its own colors. At rest a sliver of glass on the edge. Held, it swells into a lens over the
/// ribbon and the month pulls out of it like a drop, trails the finger, and melts back on release.
final class Scrubber: UIView, UIGestureRecognizerDelegate {
  weak var owner: (any ScrubOwner)?
  private let ribbon = CALayer()
  private let scrim = CAGradientLayer()
  private var bars: [CALayer] = []
  private var swell: [SpringMotion] = []
  private var colors: [UIColor] = []
  private var years: [(CATextLayer, Double)] = []

  // Shapes in one container merge and part like liquid.
  private let liquid = UIVisualEffectView(
    effect: {
      let e = UIGlassContainerEffect()
      e.spacing = 26
      return e
    }())
  private let lens = UIVisualEffectView(effect: UIGlassEffect(style: .clear))
  private let drop = UIVisualEffectView(effect: UIGlassEffect(style: .regular))
  private let monthLabel = UILabel(), yearLabel = UILabel()
  private let line = UIView() // a roll is clipped by its parent, not by the label
  private let grip = UIView() // what makes the sliver visible on a white page; gone once it is a lens

  private let count = 120
  private var built = false
  private var shown = SpringMotion(Motion.snappy), grab = SpringMotion(Motion.scrubPull)
  private var trail = SpringMotion(Motion.scrubDrag), pop = SpringMotion(Motion.bouncy)
  private var lastMove = 0.0
  private var spot = ScrubMark.none
  private var seen: ScrubMark?
  private var rolledAt = 0.0
  private var grabAt = 0.0
  private(set) var fingerY = 0.0
  private var tinted = -1
  private(set) var active = false
  private let press = UILongPressGestureRecognizer()

  override init(frame: CGRect) {
    super.init(frame: frame)
    scrim.startPoint = CGPoint(x: 0, y: 0.5)
    scrim.endPoint = CGPoint(x: 1, y: 0.5)
    layer.addSublayer(scrim)
    layer.addSublayer(ribbon)
    scrim.opacity = 0
    ribbon.opacity = 0
    liquid.isUserInteractionEnabled = false
    addSubview(liquid)
    for v in [lens, drop] {
      v.cornerConfiguration = .capsule()
      liquid.contentView.addSubview(v)
    }
    monthLabel.font = .systemFont(ofSize: 21, weight: .bold)
    yearLabel.font = .monospacedDigitSystemFont(ofSize: 21, weight: .medium)
    line.clipsToBounds = true
    drop.contentView.addSubview(line)
    for l in [monthLabel, yearLabel] { line.addSubview(l) }
    grip.layer.cornerCurve = .continuous
    lens.contentView.addSubview(grip)
    drop.contentView.clipsToBounds = true
    drop.isHidden = true
    lens.isHidden = true
    press.minimumPressDuration = 0
    press.addTarget(self, action: #selector(dragged))
    press.delegate = self
    addGestureRecognizer(press)
    isAccessibilityElement = true
    accessibilityTraits = .adjustable
  }

  required init?(coder: NSCoder) { nil }

  private var top: Double { (owner?.scrubTop ?? 100) + 24 }
  private var bottom: Double { bounds.height - 190 }
  private var rtl: Bool { owner?.rtl ?? false }
  private var handleY: Double { top + (bottom - top) * (owner?.fraction ?? 0) }
  private func x(_ fromEdge: Double) -> Double { rtl ? fromEdge : Double(bounds.width) - fromEdge }

  override func point(inside p: CGPoint, with event: UIEvent?) -> Bool {
    active
      || (shown.value > 0.3 && (owner?.grabbable ?? false) && (rtl ? p.x < 44 : p.x > bounds.width - 44)
        && abs(p.y - handleY) < 40)
  }

  func moved() { lastMove = CACurrentMediaTime() }
  func reset() { built = false }

  /// The list changed while it may be held: the handle stays under the finger.
  func rebase() {
    built = false
    if active { grabAt = handleY - fingerY }
  }

  @objc private func dragged(_ r: UILongPressGestureRecognizer) { finger(r.state, Double(r.location(in: self).y)) }

  /// As a finger would, for the benchmark.
  func force(_ on: Bool, at f: Double) {
    if on != active { finger(on ? .began : .ended, handleY) }
    if on { finger(.changed, top + (bottom - top) * f - grabAt) }
  }

  func finger(_ state: UIGestureRecognizer.State, _ y: Double) {
    guard let o = owner else { return }
    switch state {
    case .began:
      active = true
      fingerY = y
      grabAt = handleY - y // keep the handle where it was grabbed
      build()
      spot = o.mark
      roll(force: true)
      trail.snap(to: handleY)
      Haptics.shared.play(.dragStart)
      o.scrubbing(true)
      o.wake()
    case .changed:
      fingerY = y
      o.scrub(to: ((y + grabAt - top) / (bottom - top)).clamped(0, 1))
      let m = o.mark
      if m != spot {
        if m.group != spot.group {
          // A new year kicks the drop.
          pop.speed += 5
          Haptics.shared.play(.tick)
        } else {
          Haptics.shared.play(.fastTick)
        }
        spot = m
        roll(force: false)
      }
      o.wake()
    default:
      active = false
      moved()
      Haptics.shared.play(.end)
      o.scrubbing(false)
      o.wake()
    }
  }

  /// The text rolls in the direction of travel, at most ten times a second.
  private func roll(force: Bool) {
    let t = CACurrentMediaTime()
    if !force && t - rolledAt < GridTimes.rollEvery {
      DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.rollEvery + 0.01) { [weak self] in
        if let self, active, seen != spot { roll(force: false) }
      }
      return
    }
    if seen == spot && !force { return }
    let older = spot.key < (seen?.key ?? spot.key), changed = spot.sub != seen?.sub
    rolledAt = t
    seen = spot
    func set(_ l: UILabel, _ text: String, _ move: Bool) {
      if move && !force && !MotionPolicy.grid.reduced { l.layer.add(LayerMotion.roll(down: older), forKey: "roll") }
      l.text = text
    }
    set(monthLabel, spot.main, true)
    set(yearLabel, spot.sub, changed)
  }

  private func build() {
    guard let o = owner, !built, o.index.size > 0 else { return }
    let index = o.index
    built = true
    ribbon.sublayers?.forEach { $0.removeFromSuperlayer() }
    bars = []
    colors = []
    if swell.count != count { swell = Array(repeating: SpringMotion(Motion.scrubWake), count: count) }
    for k in 0..<count {
      let r = o.items(Double(k) / Double(count), Double(k + 1) / Double(count))
      var best = index.color(r.lowerBound), score: Float = -1
      for i in stride(from: r.lowerBound, to: r.upperBound, by: max(1, r.count / 24)) {
        let c = HSV(index.color(i))
        let s = c.s * 0.8 + c.v * 0.2
        if s > score {
          score = s
          best = index.color(i)
        }
      }
      var c = HSV(best)
      c.s = min(c.s * 1.35, 0.9)
      c.v = c.v.clamped(0.45, 0.92)
      let l = Still()
      l.backgroundColor = c.ui.cgColor
      ribbon.addSublayer(l)
      bars.append(l)
      colors.append(c.ui)
    }
    years = []
    var prevY = -1e9
    for (yr, f) in o.yearStarts() {
      let y = top + (bottom - top) * f.clamped(0, 1)
      if y - prevY < 26 { continue }
      prevY = y
      let t = CATextLayer()
      t.string = NSAttributedString(
        string: "\(yr)", attributes: [.font: UIFont.systemFont(ofSize: 13, weight: .semibold), .foregroundColor: o.look.ink])
      t.contentsScale = o.look.scale
      t.bounds = CGRect(x: 0, y: 0, width: 40, height: 17)
      t.alignmentMode = rtl ? .left : .right
      t.actions = ["position": NSNull(), "opacity": NSNull()]
      ribbon.addSublayer(t)
      years.append((t, y))
    }
  }

  private func bulge(_ y: Double, _ at: Double, _ width: Double) -> Double {
    let d = (y - at) / width
    return exp(-d * d)
  }

  /// The glass takes the color of the photos going by.
  private func tint(_ k: Int) {
    if k == tinted || k < 0 || k >= colors.count { return }
    let first = tinted < 0
    tinted = k
    let e = UIGlassEffect(style: .regular)
    e.tintColor = colors[k].withAlphaComponent(0.5)
    if first { drop.effect = e } else { Haptics.tint { self.drop.effect = e } }
  }

  /// True while something still moves.
  func step(_ dt: Double) -> Bool {
    guard let o = owner, bounds.width > 0 else { return false }
    let now = CACurrentMediaTime(), still = MotionPolicy.grid.reduced
    shown.target = o.scrollable && (active || now - lastMove < GridTimes.scrubHide) ? 1 : 0
    grab.target = active ? 1 : 0
    let hy = handleY
    trail.target = hy
    // Every spring steps, so nothing short-circuits.
    let m1 = shown.step(dt, reduced: still), m2 = grab.step(dt, reduced: still)
    let m3 = trail.step(dt, reduced: still), m4 = pop.step(dt, reduced: still)
    let g = max(0, grab.value), solid = g.clamped(0, 1), s = shown.value
    var moving = m1 || m2 || m3 || m4
    // Fast travel makes the bulge taller, narrower and lopsided; the bars behind it are still settling.
    let speed = (trail.speed / 2200).clamped(-1, 1)
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    scrim.opacity = Float(solid)
    ribbon.opacity = Float(min(1, solid * 1.4))
    if g > 0.01 || swell.contains(where: { abs($0.value) > 0.01 }) {
      build()
      scrim.frame = CGRect(x: rtl ? 0 : bounds.width - 260, y: 0, width: 260, height: bounds.height)
      let c = [o.look.surface.withAlphaComponent(0).cgColor, o.look.surface.withAlphaComponent(0.9).cgColor]
      scrim.colors = rtl ? c.reversed() : c
      let h = (bottom - top) / Double(count)
      for k in 0..<bars.count {
        let y = top + (Double(k) + 0.5) * h
        let to = active ? bulge(y, hy, 58 - 12 * abs(speed)) * (1 + 0.25 * abs(speed)) : 0
        swell[k].target = to
        // Rises with the finger, falls in its own time: a wake.
        if to > swell[k].value {
          swell[k].hold(at: swell[k].value + (to - swell[k].value) * (1 - pow(0.55, dt * 60)))
          swell[k].target = to
        } else if swell[k].step(dt, reduced: still) {
          moving = true
        }
        let w = max(2, 3 + 9 * g + 48 * swell[k].value)
        bars[k].frame = CGRect(x: rtl ? 6 : bounds.width - 6 - w, y: y - h / 2 + 0.5, width: w, height: h - 1)
        bars[k].cornerRadius = (h - 1) / 2
      }
      for (t, y) in years {
        let b = bulge(y, hy, 64), off = (26 + 48 * b) * g
        t.position = CGPoint(x: rtl ? off + 26 : bounds.width - off - 26, y: y)
        t.opacity = Float((1 - b * 1.5).clamped(0, 1))
      }
    }
    CATransaction.commit()

    // The lens: a sliver at the edge that swells to a circle over the bulge.
    liquid.frame = bounds
    let visible = s > 0.02
    lens.isHidden = !visible
    let lw = 9 + 47 * g, lh = 50 + 8 * g + 10 * abs(speed) * g
    let restX = 9 - 26 * (1 - s)
    if visible {
      lens.bounds = CGRect(x: 0, y: 0, width: max(6, lw), height: max(20, lh))
      lens.center = CGPoint(x: x(restX + 30 * g), y: hy)
      grip.backgroundColor = o.look.accent
      grip.frame = lens.contentView.bounds.insetBy(dx: 1.5, dy: 1.5)
      grip.layer.cornerRadius = min(grip.bounds.width, grip.bounds.height) / 2
      grip.alpha = (1 - solid * 3).clamped(0, 1)
    }

    // The drop: starts inside the lens, springs out, trails and stretches.
    let out = g > 0.015
    drop.isHidden = !out || !visible
    if out {
      tint(Int((hy - top) / (bottom - top) * Double(count)).clamped(0, count - 1))
      monthLabel.textColor = o.look.ink
      yearLabel.textColor = o.look.ink.withAlphaComponent(0.65)
      monthLabel.sizeToFit()
      yearLabel.sizeToFit()
      let space: CGFloat = spot.sub.isEmpty ? 0 : 7
      let text = Double(monthLabel.bounds.width + space + yearLabel.bounds.width)
      let full = text + 44
      dropWidth += (full - dropWidth) * (1 - pow(0.7, dt * 60))
      if abs(full - dropWidth) > 0.5 { moving = true }
      let w = 40 + (dropWidth - 40) * solid
      let stretch = 1 + pop.value * 0.12
      drop.bounds = CGRect(
        x: 0, y: 0, width: w * (1 - 0.05 * abs(speed)) * stretch, height: (44 + 10 * solid) * (1 + 0.16 * abs(speed)) * stretch
      )
      // From the middle of the lens out to the left of it.
      let near = 39.0, far = 88 + w / 2
      drop.center = CGPoint(x: x(near + (far - near) * g), y: trail.value)
      let start = (Double(drop.bounds.width) - text) / 2, mid = Double(drop.bounds.height) / 2
      let mw = Double(monthLabel.bounds.width), yw = Double(yearLabel.bounds.width)
      line.frame = CGRect(x: start, y: mid - 14, width: text, height: 28)
      monthLabel.center = CGPoint(x: rtl ? yw + Double(space) + mw / 2 : mw / 2, y: 14)
      yearLabel.center = CGPoint(x: rtl ? yw / 2 : mw + Double(space) + yw / 2, y: 14)
      let a = ((solid - 0.35) / 0.4).clamped(0, 1)
      monthLabel.alpha = a
      yearLabel.alpha = a
    } else {
      dropWidth = 120
      tinted = -1
    }
    return moving || active || shown.target == 1
  }

  private var dropWidth = 120.0

  // MARK: VoiceOver

  override var isAccessibilityElement: Bool {
    get { owner?.scrollable == true && owner?.grabbable == true }
    set {}
  }

  override var accessibilityLabel: String? {
    get { owner.map { $0.strings(S.timeline) } }
    set {}
  }

  override var accessibilityValue: String? {
    get { owner.map { o in [o.mark.main, o.mark.sub].filter { !$0.isEmpty }.joined(separator: " ") } }
    set {}
  }

  override var accessibilityFrame: CGRect {
    get {
      guard bounds.width > 0 else { return .zero }
      let r = CGRect(x: rtl ? 0 : bounds.width - 24, y: handleY - 40, width: 24, height: 80)
      return UIAccessibility.convertToScreenCoordinates(r, in: self)
    }
    set {}
  }

  override func accessibilityIncrement() { owner?.scrub(by: 1) }
  override func accessibilityDecrement() { owner?.scrub(by: -1) }
}

extension HSV {
  var ui: UIColor { UIColor(hue: CGFloat(h / 6), saturation: CGFloat(s), brightness: CGFloat(v), alpha: 1) }
}

/// The scrubber over a SwiftUI scroll view, with a clock of its own.
final class ScrubberView: UIView {
  let scrubber = Scrubber()
  private var link: CADisplayLink?
  private var last = 0.0

  override init(frame: CGRect) {
    super.init(frame: frame)
    addSubview(scrubber)
  }

  required init?(coder: NSCoder) { nil }

  private final class Proxy {
    weak var v: ScrubberView?
    init(_ v: ScrubberView) { self.v = v }
    @MainActor @objc func tick(_ l: CADisplayLink) { v?.tick(l) }
  }

  override func didMoveToWindow() {
    super.didMoveToWindow()
    link?.invalidate()
    link = nil
    guard window != nil else { return }
    let l = CADisplayLink(target: Proxy(self), selector: #selector(Proxy.tick(_:)))
    l.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
    l.add(to: .main, forMode: .common)
    l.isPaused = true
    link = l
  }

  func wake() { link?.isPaused = false }

  /// The system's tab bar folds with the scroll view this lies over.
  func claim() {
    guard window != nil else { return }
    var v: UIView? = superview
    while let x = v {
      if let s = ScrubberView.find(x, 3) {
        ScrubberView.follow(s, from: self)
        return
      }
      v = x.superview
    }
  }

  private static func find(_ v: UIView, _ depth: Int) -> UIScrollView? {
    for c in v.subviews {
      if let s = c as? UIScrollView, !(s.superview is GridView), s.bounds.height > 300 { return s }
      if depth > 0, !(c is GridView), let s = find(c, depth - 1) { return s }
    }
    return nil
  }

  static func follow(_ s: UIScrollView, from v: UIView) {
    var r: UIResponder? = v
    while let n = r?.next {
      (n as? UIViewController)?.setContentScrollView(s, for: .bottom)
      r = n
    }
  }

  private func tick(_ l: CADisplayLink) {
    let dt = min(0.05, max(0.004, l.timestamp - last))
    last = l.timestamp
    if !scrubber.step(dt) { l.isPaused = true }
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    if scrubber.frame != bounds {
      scrubber.frame = bounds
      scrubber.reset()
    }
  }

  /// Only the handle takes touches; everything else belongs to the list underneath.
  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool { scrubber.point(inside: p, with: e) }
}
#endif
