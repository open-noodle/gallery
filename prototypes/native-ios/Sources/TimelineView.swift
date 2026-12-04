import SwiftUI
import UIKit

/// From this level on, whole blocks of rows are one surface.
private let PAGED = 3

/// One density of the grid: the layers for what is visible, in content space, moved as a whole.
final class LevelLayer: Still {
  let g: GridLayout, level: Int
  private unowned let view: TimelineView
  private var base = 0.0
  private(set) var tiles: [Int: Tile] = [:] // index * 4 + wrap
  private(set) var heads: [Int: HeadLayer] = [:]
  private(set) var pages: [Int: PageLayer] = [:] // first index
  private var pool: [Tile] = []
  private var headPool: [HeadLayer] = []
  private var gapMask: CGImage?
  private(set) var labels: [Int: LabelLayer] = [:]
  private var labelPool: [LabelLayer] = []
  /// Dates of either kind, shown and hidden together while pinching.
  private let over = Still()
  /// Hides the level underneath until it is this one's turn.
  private let back = Still()
  /// Pages; during a pinch repeated to both sides, where each row simply continues.
  private let pageBox = CAReplicatorLayer()
  /// Covers the row the repeats would show above the first one.
  private let lid = Still()
  let tier: Int
  let radius: CGFloat
  private(set) var first = Int.max
  private(set) var last = -1
  private(set) var wantPages: [Page] = []

  init(_ g: GridLayout, _ level: Int, _ view: TimelineView) {
    self.g = g
    self.level = level
    self.view = view
    let px = g.cell * view.look.scale
    tier = px <= 130 ? 0 : px <= 400 ? 1 : 2
    radius = CGFloat(((g.cell - 48) / 60).clamped(0, 1) * 8)
    super.init()
    anchorPoint = .zero
    back.anchorPoint = .zero
    back.zPosition = -2
    back.isHidden = true
    back.backgroundColor = view.look.surface.cgColor
    addSublayer(back)
    pageBox.anchorPoint = .zero
    pageBox.zPosition = -1
    pageBox.actions = ["sublayerTransform": NSNull(), "instanceCount": NSNull(), "instanceTransform": NSNull()]
    addSublayer(pageBox)
    lid.zPosition = -0.5
    lid.isHidden = true
    lid.backgroundColor = view.look.surface.cgColor
    addSublayer(lid)
    over.zPosition = 6
    over.anchorPoint = .zero
    addSublayer(over)
    if level >= PAGED { gapMask = makeGaps() }
  }

  override init(layer: Any) {
    let l = layer as! LevelLayer
    g = l.g
    level = l.level
    view = l.view
    tier = l.tier
    radius = l.radius
    super.init(layer: layer)
  }

  required init?(coder: NSCoder) { fatalError() }

  /// While pinching: its own background, rows running on past the edges, and no dates.
  func pinching(_ on: Bool, calm: Bool) {
    back.isHidden = !(on && calm)
    lid.isHidden = !(on && (g.flow || g.gaps))
    pageBox.instanceCount = on ? 3 : 1
    pageBox.instanceTransform = CATransform3DMakeTranslation(Double(g.cols) * g.pitch, -g.pitch, 0)
    pageBox.sublayerTransform = on ? CATransform3DMakeTranslation(-Double(g.cols) * g.pitch, g.pitch, 0) : CATransform3DIdentity
    if calm { dates(!on, animated: true) }
  }

  func dates(_ on: Bool, animated: Bool) {
    let v: Float = on ? 1 : 0
    if over.opacity == v { return }
    let was = over.presentation()?.opacity ?? over.opacity
    over.opacity = v
    over.add(fadeIn(from: animated ? was : over.opacity, on ? Motion.base : 0.1), forKey: "dates")
  }

  /// Where a label is on screen, for touches.
  func label(at p: CGPoint, _ offset: Double) -> Int? {
    for (k, l) in labels where l.frame.offsetBy(dx: 0, dy: base - offset).insetBy(dx: -4, dy: -4).contains(p) { return k }
    return nil
  }

  /// Surface-coloured lines where the photos have gaps, shared by every page of the level.
  private func makeGaps() -> CGImage? {
    let s = view.look.scale
    let w = Int((Double(g.cols) * g.pitch * s).rounded(.up)), h = Int((Double(Pages.rowsPerPage(g)) * g.pitch * s).rounded(.up))
    let f = UIGraphicsImageRendererFormat()
    f.scale = 1
    f.preferredRange = .standard
    return UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: f).image { c in
      view.look.surface.setFill()
      for k in 1..<max(2, g.cols) { c.fill(CGRect(x: (Double(k) * g.pitch - g.gap) * s, y: 0, width: g.gap * s, height: Double(h))) }
      for k in 1...Pages.rowsPerPage(g) { c.fill(CGRect(x: 0, y: (Double(k) * g.pitch - g.gap) * s, width: Double(w), height: g.gap * s)) }
    }.cgImage
  }

  /// Screen = origin + content * scale. Content positions stay small, so nothing loses precision at 200,000 photos.
  func place(_ ox: Double, _ oy: Double, _ s: Double, _ height: Double, _ width: Double, fast: Bool) {
    let lo = -oy / s, hi = (height - oy) / s
    if abs(lo - base) > 12000 { rebase(lo) }
    var y = oy + base * s
    if s == 1 { y = (y * view.look.scale).rounded() / view.look.scale }
    setAffineTransform(CGAffineTransform(a: s, b: 0, c: 0, d: s, tx: ox, ty: y))
    if !lid.isHidden {
      let t = g.first
      lid.frame = CGRect(x: -g.width * 2, y: t - g.pitch * 1.5 - base, width: g.width * 5, height: g.pitch * 1.5 - g.gap) }
    if !back.isHidden { back.frame = CGRect(x: -ox / s - width, y: (-y) / s - height, width: width * 3 / s + width, height: height * 3 / s) }
    fill(lo, hi, Int((-ox / s / g.pitch).rounded(.down)), Int(((width - ox - 0.5) / s / g.pitch).rounded(.down)), fast)
  }

  private func rebase(_ to: Double) {
    let d = base - to
    base = to
    for t in tiles.values { t.position.y += d }
    for h in heads.values { h.position.y += d }
    for p in pages.values { p.position.y += d }
    for l in labels.values { l.position.y += d }
  }

  private func fill(_ lo: Double, _ hi: Double, _ colA: Int, _ colB: Int, _ fast: Bool) {
    let lib = g.lib
    guard lib.size > 0 else { return }
    var keepT = Set<Int>(), keepH = Set<Int>(), keepP = Set<Int>()
    first = .max
    last = -1
    wantPages.removeAll(keepingCapacity: true)
    var s = g.sectionAt(lo)
    while s < g.sections && g.tops[s] < hi {
      let top = g.tops[s] + g.header, start = g.starts[s], end = g.end(s)
      if top > lo && !g.flow && !(g.gaps && s == 0) {
        keepH.insert(s)
        if heads[s] == nil {
          let h = headPool.popLast() ?? HeadLayer()
          h.set(g, s, view.look)
          h.position = CGPoint(x: 0, y: g.tops[s] - base)
          h.mark(g, view.chosen, view.look)
          over.addSublayer(h)
          heads[s] = h
        }
      }
      let r0 = max(0, Int((lo - top) / g.pitch)), r1 = min(g.rows(s) - 1, Int((hi - top) / g.pitch))
      if hi > top && r1 >= r0 {
        if level >= PAGED {
          let n = Pages.rowsPerPage(g)
          for b in (r0 / n)...(r1 / n) {
            let f = max(start, start + b * n * g.cols - g.lead)
            keepP.insert(f)
            let l = page(f, min(end, start + (b + 1) * n * g.cols - g.lead), top + Double(b * n) * g.pitch, b == 0 ? g.lead : 0)
            wantPages.append(l.page)
            first = min(first, f)
            last = max(last, l.page.until - 1)
          }
        } else {
          for row in r0...r1 {
            for col in colA...max(colA, colB) {
              // Past the edges the row simply continues, so a pinch never uncovers blank margins.
              let i = start + row * g.cols + (g.rtl ? g.cols - 1 - col : col) - g.lead
              if i < start || i >= end { continue }
              let key = i * 4 + (col < 0 ? 1 : col >= g.cols ? 2 : 0)
              keepT.insert(key)
              if tiles[key] == nil {
                let t = pool.popLast() ?? Tile()
                t.begin(lib.uid(i), i, lib, g.cell, radius, tier)
                t.position = CGPoint(x: Double(col) * g.pitch + g.cell / 2, y: top + Double(row) * g.pitch + g.cell / 2 - base)
                t.isHidden = view.veiled(t.uid)
                t.show(view.thumbs, instant: true)
                if view.chosen.contains(t.uid) { t.select(true, animated: false, view.look.accent, view.look.scale) }
                if view.badges { t.badge(lib, view.look.scale) }
                addSublayer(t)
                tiles[key] = t
              }
              if col >= 0 && col < g.cols {
                first = min(first, i)
                last = max(last, i)
              }
            }
          }
        }
      }
      s += 1
    }
    for (k, t) in tiles where !keepT.contains(k) {
      view.thumbs.cancel(t.uid, tier)
      t.removeFromSuperlayer()
      pool.append(t)
      tiles[k] = nil
    }
    for (k, h) in heads where !keepH.contains(k) {
      h.removeFromSuperlayer()
      headPool.append(h)
      heads[k] = nil
    }
    if g.flow && !(g.group == .day && view.dates == 2) { label(lo, hi) }
    // Pages just outside stay for a moment, so turning back costs nothing.
    if pages.count > keepP.count + 6 {
      let mid = (lo + hi) / 2 - base
      for (k, p) in pages where !keepP.contains(k) && abs(p.position.y - mid) > (hi - lo) * 1.5 {
        view.pageStore.drop(p.page)
        p.removeFromSuperlayer()
        pages[k] = nil
      }
    }
    if !fast {
      for t in tiles.values where !t.complete { view.thumbs.request(t.uid, tier) }
    }
  }

  private func label(_ lo: Double, _ hi: Double) {
    var keep = Set<Int>()
    if !g.marks.isEmpty {
      let a = g.markOf(g.at(0, max(0, lo))), z = g.at(g.width - 1, max(0, hi))
      var k = a, lastRow = -1, end = 0.0
      while k < g.marks.count && g.marks[k] <= z {
        let i = g.marks[k], row = g.slot(i) / g.cols
        let column = g.group != .day
        // Months that start in one row share its place on the edge; the rows below belong to the last of them.
        if column && k + 1 < g.marks.count && g.slot(g.marks[k + 1]) / g.cols == row {
          k += 1
          continue
        }
        let l = labels[k] ?? {
          let n = labelPool.popLast() ?? LabelLayer()
          n.set(g, k, view.look)
          return n
        }()
        let w = Double(l.bounds.width), inset = g.cell > 50 ? 4.0 : 2.0
        var x = g.left(i) + inset
        if g.rtl { x = g.left(i) + g.cell - inset - w }
        x = column ? (g.rtl ? g.width - w - 14 : 14) : x.clamped(2, g.width - w - 2)
        // Two that would touch: the newer one stays.
        let hit = !column && row == lastRow && (g.rtl ? x + w > end - 4 : x < end + 4)
        if hit {
          if labels[k] == nil { labelPool.append(l) }
        } else {
          keep.insert(k)
          lastRow = row
          end = g.rtl ? x : x + w
          if labels[k] == nil {
            l.position = CGPoint(x: x, y: g.top(i) + (column ? (g.cell - Double(l.bounds.height)) / 2 : inset) - base)
            over.addSublayer(l)
            labels[k] = l
          }
        }
        k += 1
      }
    }
    for (k, l) in labels where !keep.contains(k) {
      l.removeFromSuperlayer()
      labelPool.append(l)
      labels[k] = nil
    }
  }

  func page(_ f: Int, _ until: Int, _ y: Double, _ skip: Int) -> PageLayer {
    if let l = pages[f] { return l }
    let l = PageLayer(Page(g, f, until, view.look.scale, skip: skip), gapMask: gapMask, scale: view.look.scale)
    l.position = CGPoint(x: 0, y: y - base)
    l.mark(view.chosen, hidden: view.absent, view.look)
    pageBox.addSublayer(l)
    pages[f] = l
    return l
  }

  /// The pages before and after the visible ones, ready before they are needed.
  func margin(_ lo: Double, _ hi: Double) -> [Page] {
    var out: [Page] = []
    for y in [hi + 80, lo - 80] where y > 0 && y < g.height {
      let s = g.sectionAt(y), n = Pages.rowsPerPage(g)
      let b = Int(max(0, y - g.tops[s] - g.header) / g.pitch) / n
      if b * n >= g.rows(s) { continue }
      let f = max(g.starts[s], g.starts[s] + b * n * g.cols - g.lead)
      out.append(page(f, min(g.end(s), g.starts[s] + (b + 1) * n * g.cols - g.lead), g.tops[s] + g.header + Double(b * n) * g.pitch, b == 0 ? g.lead : 0).page)
    }
    return out
  }

  func clear() {
    for p in pages.values { view.pageStore.drop(p.page) }
    for t in tiles.values { view.thumbs.cancel(t.uid, tier) }
    removeFromSuperlayer()
  }

  /// Something better than colours is up.
  var ready: Bool {
    if level >= PAGED { return wantPages.allSatisfy { pages[$0.first]?.hasPhoto == true } }
    return tiles.values.filter { $0.shownTier >= -1 }.count * 10 >= tiles.count * 8
  }

  /// Everything on screen is as sharp as it gets.
  var finished: Bool { level >= PAGED ? wantPages.allSatisfy { $0.complete } : tiles.values.allSatisfy { $0.complete } }

  func markAll() {
    for p in pages.values { p.mark(view.chosen, hidden: view.absent, view.look) }
    for h in heads.values { h.mark(g, view.chosen, view.look) }
  }
}

final class TimelineView: UIView, UIScrollViewDelegate, UIGestureRecognizerDelegate, ScrubOwner {
  let scroll = UIScrollView()
  private let canvas = CALayer()
  private let canvasView = UIView()
  private let scrubber = Scrubber()
  private(set) var lib: Library?
  private(set) var thumbs: Thumbs
  let pageStore = Pages()
  var look = Look()

  var onTop: (Int) -> Void = { _ in }
  var onOpen: (Int, CGRect) -> Void = { _, _ in }
  var onSelection: (Int) -> Void = { _ in }
  var onScrollY: (Double) -> Void = { _ in }
  var badges = true
  var selectable = true
  var always = false
  /// 0 headings, 1 labels when dense, 2 no headings at all.
  var dates = 2
  private var calm: Bool { dates > 0 }
  func flows(_ l: Int) -> Bool { dates == 2 || (dates == 1 && l >= 3 && l < last) }
  /// The furthest out, years are blocks with a gap between them: a label would turn up anywhere.
  func gaps(_ l: Int) -> Bool { dates == 1 && l == last }
  /// The time on screen, where nothing in the grid says so: days, months or years, as dense as it is.
  var timeRange: (String, String, Int)? {
    guard dates == 2, let lib, lib.size > 0, bounds.width > 0, topIndex >= 0, topIndex < lib.size else { return nil }
    let z = layout(settled).at(rtl ? 0 : bounds.width - 1, offset + bounds.height - 130)
    let r = Day.range(Int(lib.day[max(topIndex, z)]), Int(lib.day[topIndex]), always ? .day : mixed[settled])
    return (r.0, r.1, Int(lib.day[topIndex]))
  }
  var rtl = false
  var head: Double = 60 { didSet { if head != oldValue { relayout() } } }
  /// Scrolls with the photos, above the first section.
  var banner: UIView? {
    didSet {
      if banner === oldValue { return }
      oldValue?.removeFromSuperview()
      if let b = banner { scroll.addSubview(b) }
      relayout()
    }
  }
  var bannerHeight: Double = 0 { didSet { if bannerHeight != oldValue { relayout() } } }
  private var padTop: Double { head + (banner == nil ? 0 : bannerHeight) }
  var foot: Double = 150 { didSet { if foot != oldValue { relayout() } } }
  var tint: UIColor = .tintColor

  /// The row open in the viewer: its cell stays empty.
  var absent = -1 {
    didSet {
      for l in levels.values {
        for t in l.tiles.values { t.isHidden = veiled(t.uid) }
        l.markAll()
      }
    }
  }
  private var veil = Set<Int>()
  func veiled(_ u: Int) -> Bool { u == absent || (!veil.isEmpty && veil.contains(u)) }

  init(_ thumbs: Thumbs) {
    self.thumbs = thumbs
    super.init(frame: .zero)
    clipsToBounds = true
    canvasView.isUserInteractionEnabled = false
    addSubview(canvasView)
    canvasView.layer.addSublayer(canvas)
    scroll.delegate = self
    scroll.contentInsetAdjustmentBehavior = .never
    scroll.showsVerticalScrollIndicator = false
    scroll.alwaysBounceVertical = true
    scroll.backgroundColor = .clear
    scroll.panGestureRecognizer.maximumNumberOfTouches = 1
    addSubview(scroll)
    addSubview(scrubber)
    scrubber.owner = self
    pageStore.publish = { [weak self] p, s in
      self?.levels.values.first { $0.g === p.g }?.pages[p.first]?.show(s, instant: self!.calm && (self!.zooming || self!.covering > 0))
    }
    listen()
    gestures()
    registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (v: TimelineView, _) in
      v.resolve()
      v.relayout()
    }
    isAccessibilityElement = false
  }

  required init?(coder: NSCoder) { fatalError() }

  private func listen() {
    thumbs.listen(self) { [weak self] uid in
      guard let self else { return }
      for l in levels.values {
        for t in l.tiles.values where t.uid == uid { t.show(thumbs, instant: false) }
      }
    }
  }

  private func resolve() {
    look.resolve(traitCollection, tint: tint)
    pageStore.background = look.surfaceRGB
  }

  override func didMoveToWindow() {
    super.didMoveToWindow()
    resolve()
    link?.invalidate()
    link = nil
    guard window != nil else { return }
    let l = CADisplayLink(target: Proxy(self), selector: #selector(Proxy.tick(_:)))
    l.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
    l.add(to: .main, forMode: .common)
    l.isPaused = true
    link = l
    wake()
    // The system's tab bar folds with the content scroll view of the page it shows.
    claim()
  }

  func claim() { if window != nil { ScrubberView.follow(scroll, from: self) } }

  private final class Proxy {
    weak var v: TimelineView?
    init(_ v: TimelineView) { self.v = v }
    @objc func tick(_ l: CADisplayLink) { v?.frameTick(l) }
  }

  private var link: CADisplayLink?
  func wake() { link?.isPaused = false }

  // MARK: levels

  private let cells: [Double] = [400, 132, 80, 57, 36, 27, 11]
  private let mixed: [Group] = [.day, .day, .day, .month, .month, .year, .year]
  private var layouts: [GridLayout?] = Array(repeating: nil, count: 7)
  private var leads = [Int](repeating: 0, count: 7)
  private var cellCol = [Double](repeating: 0, count: 7)
  private var levels: [Int: LevelLayer] = [:]
  private let last = 6
  private(set) var settled = 2
  private var zoom = 2.0
  private var lastTick = 2
  private var zooming = false
  private var slip = 0.0
  private var offset: Double { Double(scroll.contentOffset.y) }

  func layout(_ l: Int) -> GridLayout {
    if let g = layouts[l] { return g }
    let group: Group = gaps(l) ? .year : always ? .day : mixed[l]
    let g = GridLayout(
      lib!, width: bounds.width, cols: max(l == 0 ? 1 : 3, 2 * Int(((bounds.width / cells[l] - 1) / 2).rounded()) + 1), gap: l >= 4 ? 1 : 2, group: group,
      header: flows(l) ? 0 : gaps(l) ? 68 : group == .day ? 54 : group == .month ? 62 : 88, top: padTop, bottom: foot, rtl: rtl, flow: flows(l), gaps: gaps(l), lead: leads[l]
    )
    layouts[l] = g
    return g
  }

  private func levelLayer(_ l: Int) -> LevelLayer {
    if let x = levels[l] { return x }
    let x = LevelLayer(layout(l), l, self)
    levels[l] = x
    if zooming && calm { x.dates(false, animated: false) }
    canvas.addSublayer(x)
    return x
  }

  private func maxScroll(_ l: Int) -> Double { max(0, layout(l).height - bounds.height) }

  func relayout() {
    guard let lib, bounds.width > 0 else { return }
    leads = [Int](repeating: 0, count: 7)
    let keep = lib.size > 0 && offset > 30 && layouts[settled] != nil ? layout(settled).at(0, offset + bounds.height / 3) : -1
    layouts = Array(repeating: nil, count: 7)
    for l in levels.values { l.clear() }
    levels = [:]
    zooming = false
    // A pinch this interrupts must not leave scrolling off.
    scroll.isScrollEnabled = true
    pair = -1
    zoomSpring.snap(Double(settled))
    zoom = Double(settled)
    slip = 0
    applySize()
    if keep >= 0 && keep < lib.size { setOffset(layout(settled).top(keep) - bounds.height / 3) }
    scrubber.reset()
    wake()
    render()
  }

  private func applySize() {
    banner?.transform = .identity
    banner?.frame = CGRect(x: 0, y: head, width: bounds.width, height: bannerHeight)
    scroll.contentSize = CGSize(width: bounds.width, height: lib!.size == 0 ? 0 : layout(settled).height)
  }

  private var settingOffset = false
  private func setOffset(_ y: Double, clamp: Bool = true) {
    settingOffset = true
    scroll.setContentOffset(CGPoint(x: 0, y: clamp ? y.clamped(0, maxScroll(settled)) : y), animated: false)
    settingOffset = false
  }

  private var sized = CGSize.zero
  override func layoutSubviews() {
    super.layoutSubviews()
    canvasView.frame = bounds
    scroll.frame = bounds
    scrubber.frame = bounds
    if sized != bounds.size {
      sized = bounds.size
      resolve()
      relayout()
    }
  }

  func setData(_ l: Library, _ t: Thumbs) {
    if t !== thumbs {
      thumbs.listen(self, nil)
      thumbs = t
      listen()
    }
    lib = l
    chosen = []
    onSelection(0)
    topIndex = -1
    if bounds.width > 0 {
      relayout()
      setOffset(0)
    }
  }

  /// The same list with rows added or removed. The scroll position and everything on screen stay put.
  func swap(_ l: Library) {
    guard let old = lib, bounds.width > 0, old.size > 0, l.size > 0, !zooming else {
      lib = l
      if bounds.width > 0 { relayout() }
      return
    }
    scroll.setContentOffset(scroll.contentOffset, animated: false)
    let g = layout(settled), was = levelLayer(settled), off = offset
    var from: [Int: CGRect] = [:]
    for (k, t) in was.tiles where k % 4 == 0 {
      let i = t.index
      from[t.uid] = CGRect(x: g.left(i), y: g.top(i) - off, width: g.cell, height: g.cell)
    }
    var headFrom: [Int: Double] = [:]
    for (s, _) in was.heads { headFrom[Int(old.day[g.starts[s]])] = g.tops[s] - off }
    // Hold the first photo below the header that survives; at the very top, stay at the top.
    var hold = -1, holdY = 0.0
    if off > 1 {
      let t = g.at(0, off + head)
      for k in t..<min(old.size, t + 400) where l.find(old.uid(k)) >= 0 {
        hold = old.uid(k)
        holdY = min(g.top(k) - off, g.top(t) - off)
        break
      }
    }
    lib = l
    layouts = Array(repeating: nil, count: 7)
    for (k, x) in levels where k != settled { x.clear() }
    levels = [:]
    applySize()
    setOffset(hold >= 0 ? layout(settled).top(l.find(hold)) - holdY : off)
    let n = chosen.count
    chosen = chosen.filter { l.find($0) >= 0 }
    if chosen.count != n { onSelection(chosen.count) }
    topIndex = -1
    scrubber.reset()
    render()
    let now = levelLayer(settled), ng = layout(settled), noff = offset
    if settled < PAGED {
      was.clear()
      guard !Policy.reduced else { return }
      for (k, t) in now.tiles where k % 4 == 0 {
        if let f = from[t.uid] {
          let y = ng.top(t.index) - noff, x = ng.left(t.index)
          let dx = f.minX - x, dy = f.minY - y
          if dx == 0 && dy == 0 { continue }
          // A photo that changes rows fades across instead of flying the width of the screen.
          if abs(dy) > 0.5 && abs(dx) > g.cell * 1.6 {
            t.add(fadeIn(from: 0, Motion.base), forKey: "in")
          } else {
            t.add(spring("position", Motion.gentle, from: CGPoint(x: dx, y: dy), to: CGPoint.zero, additive: true), forKey: "flow")
          }
        } else {
          t.add(fadeIn(from: 0, Motion.base), forKey: "in")
          t.add(spring("transform.scale", Motion.snappy, from: 0.8), forKey: "pop")
        }
      }
      for (s, h) in now.heads {
        if let y = headFrom[Int(l.day[ng.starts[s]])] {
          let dy = y - (ng.tops[s] - noff)
          if dy != 0 { h.add(spring("position.y", Motion.gentle, from: dy, to: 0, additive: true), forKey: "flow") }
        } else { h.add(fadeIn(from: 0, Motion.base), forKey: "in") }
      }
    } else {
      // Dense pages keep the old picture until the new one is ready.
      canvas.addSublayer(was)
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) {
        was.opacity = 0
        was.add(fadeIn(from: 1, Motion.pageFade), forKey: "out")
        DispatchQueue.main.asyncAfter(deadline: .now() + Motion.pageFade) { was.clear() }
      }
    }
  }

  /// Badges of photos already on screen, after flags changed.
  func refreshBadges() {
    guard let lib, badges else { return }
    for l in levels.values { for t in l.tiles.values where t.index < lib.size { t.badge(lib, look.scale) } }
  }

  func reload() {
    for l in levels.values { l.clear() }
    levels = [:]
    render()
  }

  // MARK: frames

  private var lastFrame = 0.0
  private var drawnAt = 0.0
  private var pace = 0.0
  private var fast = false
  private var topIndex = -1
  var hold = false {
    didSet {
      pageStore.hold = hold
      if !hold { render() }
    }
  }

  fileprivate func frameTick(_ l: CADisplayLink) {
    let dt = min(0.05, max(0.004, l.timestamp - lastFrame))
    lastFrame = l.timestamp
    var more = false
    if zooming && zoomSpring.target == -1 { more = calm } // the dissolve runs on its own clock under the fingers
    if zooming && zoomSpring.target != -1 {
      more = zoomSpring.step(dt)
      zoom = zoomSpring.value.clamped(0, Double(last))
      tick()
      if !more { finishZoom(Int(zoom.rounded())) }
    }
    if slip != 0 {
      slip = abs(slip) < 0.4 ? 0 : slip * pow(0.82, dt * 60)
      more = true
    }
    if pulling != 0 {
      pullSelection(dt)
      more = true
    }
    render(dt)
    if pace > 0.05 { more = true }
    if scrubber.step(dt) { more = true }
    if !more {
      l.isPaused = true
    }
  }

  private var restAt = -1.0

  /// Nothing moves: get ready for a pinch outwards, around the middle of the screen.
  private func rest() {
    guard let lib, lib.size > 0, !zooming, abs(offset - restAt) < 1, bounds.width > 0 else { return }
    if leads[settled] != 0 && offset + head < layout(settled).first + layout(settled).pitch { straighten() }
    // What is on screen comes first.
    if levels[settled]?.finished != true {
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in self?.rest() }
      return
    }
    if settled == last { return }
    let mid = layout(settled).at(bounds.width / 2, offset + bounds.height * 0.45), g = layout(settled + 1)
    let n = Int(bounds.height / g.pitch + 2) * g.cols
    let a = max(0, mid - n / 2), b = min(lib.size, mid + n / 2)
    if a < b { thumbs.prepare((a..<b).sorted { abs($0 - mid) < abs($1 - mid) }.map { lib.uid($0) }) }
  }

  private func render(_ dt: Double = 1 / 60) {
    guard let lib, bounds.width > 0 else { return }
    if lib.size == 0 {
      for l in levels.values { l.clear() }
      levels = [:]
      return
    }
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    let h = Double(bounds.height), w = Double(bounds.width)
    // Screens per second. Above a few, nobody can read the photos, so nothing is worth loading yet.
    let speed = zooming ? 0 : abs(offset - drawnAt) / h / dt
    drawnAt = offset
    if speed == 0 && !zooming && restAt != offset {
      restAt = offset
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.12) { [weak self] in self?.rest() }
    }
    pace = max(speed, pace * pow(0.6, dt * 60))
    fast = pace > 5 || hold
    var want: [Page] = []
    var visible = 0
    if !zooming {
      let x = levelLayer(settled)
      x.opacity = 1
      x.pinching(false, calm: calm)
      x.place(0, -offset - slip, 1, h, w, fast: fast)
      for (k, l) in levels where k != settled {
        l.clear()
        levels[k] = nil
      }
      want = x.wantPages
      visible = want.count
      if !fast {
        if settled >= PAGED {
          for p in x.margin(offset, offset + h) where !want.contains(where: { $0 === p }) { want.append(p) }
        } else if x.last >= x.first && !scrubber.active {
          let n = min(160, x.last - x.first + 1)
          var ahead: [Int] = []
          if x.last + 1 < lib.size { ahead += ((x.last + 1)...min(lib.size - 1, x.last + n)).map { lib.uid($0) } }
          if x.first > 0 { ahead += (max(0, x.first - n / 2)..<x.first).map { lib.uid($0) } }
          if ahead != lastAhead {
            lastAhead = ahead
            thumbs.prefetch(ahead, x.tier)
          }
        }
      }
      let i = layout(settled).at(rtl ? w - 1 : 0, max(0, offset + head + 20))
      if i != topIndex {
        topIndex = i
        onTop(i)
      }
    } else {
      // Two layouts, both scaled so the pinched photo has the same size and place in each, cross-faded.
      let a = Int(zoom.rounded(.down)).clamped(0, last), b = min(last, a + 1), f = zoom - Double(a)
      let la = layout(a), lb = layout(b), pitch = pitchAt(zoom)
      // Every cell of one grid lies on a cell of the other (align), so photos fade in place and nothing slides.
      var ca = 0.0, cb = 0.0, px = 0.0
      if calm {
        ca = cellCol[a]
        cb = cellCol[b]
        px = ca * la.pitch + (cb * lb.pitch - ca * la.pitch) * f
      } else {
        let ax = la.left(anchor) + la.cell / 2, bx = lb.left(anchor) + lb.cell / 2
        ca = ax / la.pitch
        cb = bx / lb.pitch
        px = ax + (bx - ax) * f
      }
      let sa = pitch / la.pitch, sb = pitch / lb.pitch
      // Neither end of the list comes away from the edge of the screen, so nothing has to snap back afterwards.
      func pin(_ g: GridLayout, _ s: Double) -> Double {
        let oy = anchorY - (g.top(anchor) + g.cell / 2) * s
        let top = g.first * (1 - s)
        return oy.clamped(min(top, h - foot * (1 - s) - g.height * s), top) - oy
      }
      let shiftA = calm ? pin(la, sa) : 0, shiftB = calm ? pin(lb, sb) : 0
      // The banner keeps its size and rides on top of the first section.
      if let n = banner {
        let ya = anchorY + (la.first - la.top(anchor) - la.cell / 2) * sa, yb = anchorY + (lb.first - lb.top(anchor) - lb.cell / 2) * sb
        n.transform = CGAffineTransform(translationX: 0, y: ya + shiftA + (yb + shiftB - ya - shiftA) * f - bannerHeight - (head - offset))
      }
      for (k, l) in levels where k != a && k != b {
        l.clear()
        levels[k] = nil
      }
      if f > 0.001 {
        let x = levelLayer(b)
        x.zPosition = 0
        x.opacity = 1
        x.pinching(true, calm: calm)
        x.place(px - cb * pitch, anchorY - (lb.top(anchor) + lb.cell / 2) * sb + shiftB, sb, h, w, fast: false)
        want += x.wantPages
      }
      let x = levelLayer(a)
      x.zPosition = 1
      // A short dissolve past the middle, once the other level has its pictures. Or the old blend all the way.
      if calm {
        if pair != a {
          pair = a
          blend = f > 0.5 ? 1 : 0
          waited = 0
        }
        // Follows the fingers, but never faster than a fade, and not before the other level has its pictures.
        let t = ((f - 0.18) / 0.64).clamped(0, 1), want = t
        if blend != want {
          if (blend > 0.02 && blend < 0.98) || waited > 0.45 || (want > blend ? levels[b]?.ready ?? true : x.ready) {
            let d = dt / (Policy.reduced ? 0.02 : 0.24)
            blend = want > blend ? min(want, blend + d) : max(want, blend - d)
          } else { waited += dt }
        } else { waited = 0 }
      }
      let q = calm ? blend : f
      x.opacity = Float(1 - q * q * (3 - 2 * q))
      x.pinching(true, calm: calm)
      x.place(px - ca * pitch, anchorY - (la.top(anchor) + la.cell / 2) * sa + shiftA, sa, h, w, fast: false)
      want += x.wantPages
      visible = want.count
    }
    pageStore.want(want, visible, fast)
    CATransaction.commit()
  }

  private var lastAhead: [Int] = []
  private var pair = -1, blend = 0.0, waited = 0.0

  // MARK: scrolling

  func scrollViewDidScroll(_ s: UIScrollView) {
    guard !settingOffset, lib != nil else { return }
    if zooming { return }
    onScrollY(offset)
    scrubber.moved()
    wake()
    render()
  }

  func scrollViewShouldScrollToTop(_ s: UIScrollView) -> Bool {
    toTop()
    return false
  }

  var fraction: Double {
    let m = maxScroll(settled)
    return m > 0 ? (offset / m).clamped(0, 1) : 0
  }

  var scrollable: Bool { lib != nil && lib!.size > 0 && bounds.width > 0 && maxScroll(settled) > bounds.height * 2 }

  func scrub(to f: Double) {
    scroll.setContentOffset(CGPoint(x: 0, y: f * maxScroll(settled)), animated: false)
  }

  var grabbable: Bool { chosen.isEmpty }

  var mark: ScrubMark {
    let m = monthAtTop
    return ScrubMark(key: m, group: m / 12, main: Day.months[m % 12], sub: "\(m / 12)")
  }

  func items(_ a: Double, _ b: Double) -> Range<Int> {
    let g = layout(settled), i = g.at(0, g.height * a)
    return i..<max(i, g.at(bounds.width - 1, g.height * b)) + 1
  }

  func yearStarts() -> [(Int, Double)] {
    let g = layout(settled), room = max(1, g.height - bounds.height)
    var out: [(Int, Double)] = []
    for i in g.flow ? g.marks : g.starts {
      let y = Int(lib!.month[i]) / 12
      if out.last?.0 != y { out.append((y, (g.flow ? g.top(i) : g.top(i) - g.header) / room)) }
    }
    return out
  }

  var monthAtTop: Int { Int(lib!.month[layout(settled).at(rtl ? bounds.width - 1 : 0, offset + head + 20)]) }

  func toTop() {
    guard lib != nil, lib!.size > 0 else { return }
    if offset > bounds.height * 3 { setOffset(bounds.height * 3) }
    scroll.setContentOffset(.zero, animated: !Policy.reduced)
  }

  /// Puts an item, with its heading when it starts a section, just under the app header.
  func jump(_ i: Int) {
    guard let lib, bounds.width > 0, i >= 0, i < lib.size else { return }
    if zooming { finishZoom(Int(zoom.rounded())) }
    slip = 0
    let g = layout(settled), s = g.sectionOf(i)
    setOffset((g.starts[s] == i ? g.tops[s] : g.top(i)) - head - 4)
    onScrollY(offset)
    wake()
    render()
  }

  func reveal(_ i: Int) {
    guard let lib, bounds.width > 0, i >= 0, i < lib.size else { return }
    let g = layout(settled), y = g.top(i) - offset
    if y < head || y + g.cell > bounds.height - 120 {
      setOffset(g.top(i) - bounds.height * 0.4)
      onScrollY(offset)
      render()
    }
  }

  /// Where an item sits in the window now, or nil when it is outside the viewport.
  func rect(_ i: Int) -> CGRect? {
    guard let lib, bounds.width > 0, i >= 0, i < lib.size else { return nil }
    let g = layout(settled), y = g.top(i) - offset - slip
    if y + g.cell < 0 || y > bounds.height { return nil }
    return convert(CGRect(x: g.left(i), y: y, width: g.cell, height: g.cell), to: nil)
  }

  var corner: CGFloat { lib == nil || bounds.width == 0 ? 8 : levelLayer(settled).radius }

  // MARK: pinch

  private var anchor = 0
  private var anchorY = 0.0
  private var fingerX = 0.0
  private var cellWant = 0.0
  private var zoomSpring = Spring1(Motion.density, 2)

  private func pitchAt(_ z: Double) -> Double {
    let a = Int(z.rounded(.down)).clamped(0, last), b = min(last, a + 1), f = z - Double(a)
    return exp(log(layout(a).pitch) * (1 - f) + log(layout(b).pitch) * f)
  }

  private func zoomFor(_ pitch: Double) -> Double {
    if pitch >= layout(0).pitch { return 0 }
    for a in 0..<last {
      let pa = layout(a).pitch, pb = layout(a + 1).pitch
      if pitch >= pb && pitch <= pa { return Double(a) + (pa == pb ? 0 : (log(pa) - log(pitch)) / (log(pa) - log(pb))) }
    }
    return Double(last)
  }

  private func tick() {
    let r = Int(zoom.rounded())
    if r != lastTick {
      lastTick = r
      Haptics.tick()
    }
  }

  /// Before a pinch: every other density is made to start where it must for the photo under the fingers to have the same
  /// neighbours in the same cells. The row under the fingers then never changes; the other rows only fade.
  private func align() {
    let g = layout(settled), c = g.slot(anchor) % g.cols
    let v = g.rtl ? g.cols - 1 - c : c
    let phase = (fingerX / g.pitch - Double(v)).clamped(0, 1)
    // With the top of the list on screen, a first row that starts half-way would be seen.
    let top = offset + head < g.first + g.pitch
    for l in 0...last {
      if l == settled {
        cellCol[l] = Double(v)
        continue
      }
      let o = layout(l)
      let n = Int((fingerX / o.pitch - phase).rounded()).clamped(0, o.cols - 1)
      cellCol[l] = Double(n)
      let want = top || !o.flow ? 0 : (((o.rtl ? o.cols - 1 - n : n) - anchor) % o.cols + o.cols) % o.cols
      if o.lead != want {
        leads[l] = want
        layouts[l] = o.starting(at: want)
        levels[l]?.clear()
        levels[l] = nil
      }
    }
  }

  /// Back at the top of the list, the first row starts at the edge again. A fade, and only when nothing moves.
  private func straighten() {
    guard settled <= last, leads[settled] != 0, !zooming, let old = levels[settled] else { return }
    leads[settled] = 0
    layouts[settled] = layout(settled).starting(at: 0)
    levels[settled] = nil
    applySize()
    old.zPosition = 3
    covering += 1
    render()
    leave(old, for: settled, since: CACurrentMediaTime(), from: nil)
  }

  private func beginZoom(_ p: CGPoint) {
    scroll.setContentOffset(scroll.contentOffset, animated: false)
    scroll.isScrollEnabled = false
    thumbs.prepare([])
    if !zooming {
      let g = layout(settled)
      anchor = g.at(p.x, offset + p.y)
      fingerX = Double(p.x)
      anchorY = g.top(anchor) - offset - slip + g.cell / 2
      slip = 0
      zooming = true
      if calm { align() }
    }
    zoomSpring.target = -1
    cellWant = pitchAt(zoom)
  }

  @objc private func pinched(_ r: UIPinchGestureRecognizer) {
    switch r.state {
    case .began:
      unpress()
      if selFrom >= 0 {
        // What the first finger started to select was not meant.
        for u in chosen.symmetricDifference(selBase) { set(u, selBase.contains(u)) }
        changed()
        endSweep()
      }
      for g in [holder, sweeper, tapper] as [UIGestureRecognizer] {
        g.isEnabled = false
        g.isEnabled = true
      }
      beginZoom(r.location(in: self))
    case .changed:
      guard zooming else { return }
      wake()
      cellWant = (cellWant * r.scale).clamped(layout(last).pitch * 0.94, layout(0).pitch * 1.06)
      r.scale = 1
      zoom = zoomFor(cellWant)
      tick()
      render()
    case .ended, .cancelled, .failed:
      guard zooming else { return }
      // Scale velocity to zoom velocity through the local slope.
      let a = Int(zoom.rounded(.down)).clamped(0, last - 1)
      let slope = log(layout(a).pitch) - log(layout(a + 1).pitch)
      let v = slope > 0 ? -Double(r.velocity) / slope : 0
      let speed = v.isFinite ? v.clamped(-12, 12) : 0
      let t = Int((zoom + speed * 0.12).rounded()).clamped(Int(zoom.rounded(.down)), Int(zoom.rounded(.up)))
      settle(t.clamped(0, last), speed)
    default: break
    }
  }

  private func settle(_ t: Int, _ v: Double) {
    if abs(zoom - Double(t)) < 0.002 || Policy.reduced { return finishZoom(t) }
    zoomSpring.value = zoom
    zoomSpring.speed = v
    zoomSpring.target = Double(t)
    wake()
  }

  private func finishZoom(_ l: Int) {
    guard zooming else { return }
    let was = levels, shown = settledLook(l)
    zoom = Double(l)
    settled = l
    zooming = false
    pair = -1
    if calm, let keep = was[l], shown < 0.999 {
      for (k, x) in was where k != l {
        levels[k] = nil
        x.zPosition = 3
        let o = k < l ? Float(1 - shown) : Float(1 - shown)
        x.opacity = o
        covering += 1
        leave(x, for: l, since: CACurrentMediaTime(), from: nil)
      }
      keep.opacity = 1
    }
    let g = layout(l)
    let want = g.top(anchor) + g.cell / 2 - anchorY
    applySize()
    setOffset(want)
    slip = calm ? 0 : want - offset
    scroll.isScrollEnabled = true
    tick()
    scrubber.reset()
    scrubber.moved()
    topIndex = -1
    drawnAt = offset
    wake()
    render()
  }

  /// Outgoing densities still on top of the settled one.
  private var covering = 0

  private func leave(_ x: LevelLayer, for l: Int, since: Double, from: Double?) {
    let at = from ?? offset
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.03) { [weak self] in
      guard let self else { return x.clear() }
      let t = CACurrentMediaTime() - since
      if t < 0.5 && !zooming && settled == l && abs(offset - at) < 2 && levels[l]?.ready == false { return leave(x, for: l, since: since, from: at) }
      covering -= 1
      let o = x.opacity
      x.opacity = 0
      x.add(fadeIn(from: o, 0.24), forKey: "out")
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { x.clear() }
    }
  }

  /// How much of level l can be seen, 0 to 1, in the middle of a pinch.
  private func settledLook(_ l: Int) -> Double {
    guard calm, pair >= 0 else { return 1 }
    return l == pair ? 1 - blend : l == pair + 1 ? blend : 1
  }

  func zoomTo(_ l: Int) {
    guard lib != nil, lib!.size > 0, bounds.width > 0, l != settled || zooming else { return }
    beginZoom(CGPoint(x: bounds.midX, y: bounds.height * 0.45))
    settle(l, 0)
  }

  // MARK: selection and touches

  var scrubbing: Bool { scrubber.active }

  private(set) var chosen = Set<Int>()
  private var selFrom = -1, selTo = -1
  private var selBase = Set<Int>()
  private var selOn = true
  private var pulling = 0.0
  private var pullAt = CGPoint.zero
  private let tapper = UITapGestureRecognizer()
  private let holder = UILongPressGestureRecognizer()
  private let presser = UILongPressGestureRecognizer()
  private let sweeper = UIPanGestureRecognizer()
  private let pincher = UIPinchGestureRecognizer()
  private weak var pressedTile: Tile?

  private func gestures() {
    tapper.addTarget(self, action: #selector(tapped))
    holder.addTarget(self, action: #selector(held))
    holder.minimumPressDuration = 0.38
    presser.addTarget(self, action: #selector(pressed))
    presser.minimumPressDuration = 0.07
    presser.cancelsTouchesInView = false
    sweeper.addTarget(self, action: #selector(swept))
    sweeper.maximumNumberOfTouches = 1
    pincher.addTarget(self, action: #selector(pinched))
    for r in [tapper, holder, presser, sweeper, pincher] as [UIGestureRecognizer] {
      r.delegate = self
      scroll.addGestureRecognizer(r)
    }
    scroll.panGestureRecognizer.require(toFail: sweeper)
  }

  func gestureRecognizer(_ a: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith b: UIGestureRecognizer) -> Bool {
    // A pinch may start after one finger already began to scroll, hold or sweep; it then takes over.
    if a === pincher || b === pincher { return true }
    return a === presser || b === presser
  }

  override func gestureRecognizerShouldBegin(_ r: UIGestureRecognizer) -> Bool {
    guard let lib, lib.size > 0 else { return false }
    if r === sweeper {
      // While selecting, a sideways drag sweeps over photos; up and down still scrolls.
      let v = sweeper.velocity(in: self)
      return !chosen.isEmpty && abs(v.x) > abs(v.y) * 1.4 && index(sweeper.location(in: self)) >= 0
    }
    if r === holder || r === sweeper { if Fingers.several { return false } }
    if r === holder { return selectable && !zooming }
    return true
  }

  func gestureRecognizer(_ r: UIGestureRecognizer, shouldReceive t: UITouch) -> Bool {
    // The banner answers its own taps and holds.
    if let b = banner, let v = t.view, v.isDescendant(of: b) { return r === pincher }
    return true
  }

  private func index(_ p: CGPoint, exact: Bool = true) -> Int { layout(settled).at(p.x, offset + slip + p.y, exact: exact) }

  private func heading(_ p: CGPoint) -> Int {
    let g = layout(settled), y = offset + slip + p.y
    if g.flow || y < g.tops[0] { return -1 }
    let s = g.sectionAt(y), d = y - g.tops[s]
    if g.gaps && s == 0 { return -1 }
    return d > g.header * 0.25 && d < g.header ? s : -1
  }

  @objc private func pressed(_ r: UILongPressGestureRecognizer) {
    switch r.state {
    case .began:
      guard !zooming, let l = levels[settled], chosen.isEmpty else { return }
      let i = index(r.location(in: self))
      if i >= 0, let t = l.tiles[i * 4] {
        t.press(true)
        pressedTile = t
        pressPoint = r.location(in: self)
      }
    case .changed:
      let p = r.location(in: self)
      if hypot(p.x - pressPoint.x, p.y - pressPoint.y) > 10 { unpress() }
    default: unpress()
    }
  }

  private var pressPoint = CGPoint.zero
  private func unpress() {
    pressedTile?.press(false)
    pressedTile = nil
  }

  @objc private func tapped(_ r: UITapGestureRecognizer) {
    guard !zooming, !Fingers.several, let lib else { return }
    let p = r.location(in: self), i = index(p)
    if chosen.isEmpty {
      if i >= 0, let f = rect(i) { onOpen(i, f) }
      return
    }
    if i >= 0 {
      set(lib.uid(i), !chosen.contains(lib.uid(i)))
      Haptics.toggle()
      changed()
    } else if heading(p) >= 0 { selectSection(heading(p)) }
  }

  @objc private func held(_ r: UILongPressGestureRecognizer) {
    let p = r.location(in: self)
    switch r.state {
    case .began:
      unpress()
      let i = index(p)
      if let k = levels[settled]?.label(at: p, offset + slip), flows(settled) {
        // A label selects its day, as a heading does.
        Haptics.longPress()
        selectSpan(layout(settled).span(k))
      } else if i >= 0 {
        startSweep(i, on: true)
        Haptics.longPress()
        scroll.isScrollEnabled = false
      } else if heading(p) >= 0 {
        Haptics.longPress()
        selectSection(heading(p))
      }
    case .changed: if selFrom >= 0 { sweep(p) }
    default: endSweep()
    }
  }

  @objc private func swept(_ r: UIPanGestureRecognizer) {
    let p = r.location(in: self)
    switch r.state {
    case .began:
      let i = index(p, exact: false)
      startSweep(i, on: !chosen.contains(lib!.uid(i)))
    case .changed: sweep(p)
    default: endSweep()
    }
  }

  private func startSweep(_ i: Int, on: Bool) {
    selFrom = i
    selTo = -1
    selOn = on
    selBase = chosen
    sweepTo(i)
  }

  private func sweep(_ p: CGPoint) {
    let edge = 110.0
    pullAt = p
    pulling = p.y < edge ? -(edge - p.y) / edge : p.y > bounds.height - edge ? (p.y - bounds.height + edge) / edge : 0
    if pulling != 0 { wake() }
    sweepTo(index(p, exact: false))
  }

  private func pullSelection(_ dt: Double) {
    setOffset(offset + pulling * 1500 * dt)
    sweepTo(index(pullAt, exact: false))
  }

  private func endSweep() {
    selFrom = -1
    pulling = 0
    if !zooming { scroll.isScrollEnabled = true }
  }

  private func sweepTo(_ i: Int) {
    guard let lib, i >= 0, i != selTo else { return }
    selTo = i
    var want = selBase
    for k in min(selFrom, i)...max(selFrom, i) {
      if selOn { want.insert(lib.uid(k)) } else { want.remove(lib.uid(k)) }
    }
    for u in chosen.subtracting(want) { set(u, false) }
    for u in want.subtracting(chosen) { set(u, true) }
    Haptics.fastTick()
    changed()
  }

  private func set(_ u: Int, _ on: Bool) {
    if on { chosen.insert(u) } else { chosen.remove(u) }
    for l in levels.values {
      for t in l.tiles.values where t.uid == u { t.select(on, animated: true, look.accent, look.scale) }
    }
  }

  private func changed() {
    for l in levels.values { l.markAll() }
    onSelection(chosen.count)
  }

  private func selectSection(_ s: Int) { selectSpan(layout(settled).starts[s]..<layout(settled).end(s)) }

  private func selectSpan(_ r: Range<Int>) {
    guard let lib else { return }
    let all = r.map { lib.uid($0) }
    let on = !all.allSatisfy { chosen.contains($0) }
    for u in all { if chosen.contains(u) != on { set(u, on) } }
    Haptics.toggle()
    changed()
  }

  func clearSelection() {
    for u in chosen { set(u, false) }
    changed()
  }

  func selectAll() {
    guard let lib else { return }
    let all = Set(lib.rows.prefix(5000).map { Int($0) })
    for l in levels.values { for t in l.tiles.values where all.contains(t.uid) { t.select(true, animated: true, look.accent, look.scale) } }
    chosen = all
    changed()
  }

  func select(_ u: Int) {
    set(u, true)
    changed()
  }

  // MARK: flights

  struct Copy { let uid: Int, rect: CGRect, corner: CGFloat, image: CGImage?, color: RGB }

  /// Copies of the given rows as they stand on screen. At most 24, in reading order.
  func copies(_ uids: Set<Int>) -> [Copy] {
    guard let lib, bounds.width > 0, lib.size > 0 else { return [] }
    let g = layout(settled)
    var out: [Copy] = []
    let a = max(0, g.at(0, max(0, offset))), b = g.at(bounds.width - 1, offset + bounds.height)
    for i in a...max(a, b) where uids.contains(lib.uid(i)) {
      guard var r = rect(i) else { continue }
      let u = lib.uid(i)
      if chosen.contains(u) { r = r.insetBy(dx: r.width * 0.07, dy: r.width * 0.07) }
      out.append(Copy(uid: u, rect: r, corner: corner + 6, image: thumbs.best(u) ?? Hashes.get(lib.src(i)), color: lib.color[i]))
      if out.count == 24 { break }
    }
    return out
  }

  func veil(_ u: Set<Int>, _ on: Bool) {
    if on { veil.formUnion(u) } else { veil.subtract(u) }
    for l in levels.values { for t in l.tiles.values { t.isHidden = veiled(t.uid) } }
  }

  // MARK: first content, one diagonal wave

  func wave() {
    if Policy.reduced { return }
    let m = CAGradientLayer()
    m.colors = [UIColor.black.cgColor, UIColor.black.cgColor, UIColor.clear.cgColor]
    m.locations = [0, 0.5, 1]
    m.startPoint = CGPoint(x: 0, y: 0)
    m.endPoint = CGPoint(x: 0.35, y: 1)
    let h = bounds.height
    m.frame = CGRect(x: 0, y: 0, width: bounds.width, height: h * 2.4)
    canvasView.layer.mask = m
    CATransaction.begin()
    CATransaction.setCompletionBlock { [weak self] in self?.canvasView.layer.mask = nil }
    let a = CABasicAnimation(keyPath: "position.y")
    a.fromValue = -h * 1.2
    a.toValue = h * 1.2
    a.duration = Motion.wave
    a.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
    m.add(a, forKey: "wave")
    CATransaction.commit()
  }

  // MARK: accessibility

  override var accessibilityElements: [Any]? {
    get {
      guard let lib, lib.size > 0, let l = levels[settled], settled < PAGED else { return [] }
      return l.tiles.values.filter { $0.index < lib.size }.sorted { $0.index < $1.index }.compactMap { t in
        guard let r = rect(t.index) else { return nil }
        let e = UIAccessibilityElement(accessibilityContainer: self)
        let fx = lib.fx(t.index)
        e.accessibilityLabel = [fx.video ? "Video" : "Photo", Day.long(Int(lib.day[t.index])), fx.city].compactMap { $0 }.joined(separator: ", ")
        e.accessibilityTraits = chosen.contains(t.uid) ? [.image, .button, .selected] : [.image, .button]
        e.accessibilityFrame = r
        return e
      }
    }
    set {}
  }
}
