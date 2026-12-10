#if canImport(UIKit)
import CoreModel
import GalleryImages
import IOSurface
import UIKit
import UIMotion

/// A block of a dense level: its colors at once, then photos dissolving in.
final class PageLayer: Still {
  private(set) var page: Page?
  private let colors = Still()
  private let gaps = Still()
  private let photo = Still()
  private var marked: [Int: Still] = [:]
  /// Which of the marked cells cover a hidden photo, as their colors were last set.
  private var markedGone: [Int: Bool] = [:]
  /// The colors the marks were set in: a mark is only colored again when one of them changes.
  private var markedColors: (accent: UIColor, surface: UIColor)?

  init(_ p: Page, gapMask: CGImage?, scale: CGFloat) {
    page = p
    super.init()
    // The page may be drawn at fewer pixels than the screen has (`Density.pageScale`); the gaps between its cells are drawn
    // at the screen's, so the grid stays sharp.
    let size = CGSize(width: Double(p.width) / p.scale, height: Double(p.height) / p.scale)
    bounds = CGRect(origin: .zero, size: size)
    anchorPoint = .zero
    colors.contents = p.tiny
    colors.magnificationFilter = .nearest
    colors.frame = bounds
    addSublayer(colors)
    if let m = gapMask {
      gaps.contents = m
      gaps.contentsRect = CGRect(x: 0, y: 0, width: 1, height: min(1, size.height / (Double(m.height) / scale)))
      gaps.frame = bounds
      addSublayer(gaps)
    }
    photo.frame = bounds
    photo.contentsGravity = .topLeft
    photo.contentsScale = p.scale
    photo.isOpaque = true
    photo.isHidden = true
    addSublayer(photo)
  }

  override init(layer: Any) { super.init(layer: layer) }
  required init?(coder: NSCoder) { nil }

  var hasPhoto: Bool { !photo.isHidden }

  func show(_ s: IOSurface, instant: Bool) {
    if instant && photo.isHidden {
      photo.isHidden = false
      photo.contents = s
      return
    }
    photo.contents = s
    if photo.isHidden {
      photo.isHidden = false
      photo.add(LayerMotion.fade(from: 0, Motion.pageFade), forKey: "in")
    } else {
      photo.add(LayerMotion.dissolve(Motion.pageFade), forKey: "fade")
    }
  }

  /// Selected cells, and the one open in the viewer, are covered on top of the page.
  @MainActor func mark(_ chosen: Set<RowKey>, _ hidden: (RowKey) -> Bool, _ any: Bool, _ look: Look) {
    guard let page, !chosen.isEmpty || any || !marked.isEmpty else { return }
    // Every selected photo marks every page again: a mark that already stands as it should is left alone, because setting a
    // layer's colors costs as much when they are the same (select z5 on a device: 100 to 175 ms on the main thread).
    let recolor = markedColors.map { $0.accent != look.accent || $0.surface != look.surface } ?? true
    if recolor { markedColors = (look.accent, look.surface) }
    var fill: CGColor?
    for (n, k) in page.keys.enumerated() {
      let gone = any && hidden(k), on = gone || chosen.contains(k)
      if on {
        let l: Still
        if let m = marked[n] {
          if !recolor, markedGone[n] == gone { continue }
          l = m
        } else {
          l = Still()
          let r = page.rect(n), ps = page.scale
          l.frame = CGRect(x: r.minX / ps, y: r.minY / ps, width: r.width / ps, height: r.height / ps)
          addSublayer(l)
          marked[n] = l
        }
        if !gone, fill == nil { fill = look.accent.withAlphaComponent(0.42).cgColor }
        l.backgroundColor = gone ? look.surface.cgColor : fill
        l.borderColor = look.accent.cgColor
        l.borderWidth = gone ? 0 : min(2, l.frame.width * 0.1)
        markedGone[n] = gone
      } else if let l = marked.removeValue(forKey: n) {
        markedGone[n] = nil
        l.removeFromSuperlayer()
      }
    }
  }
}

/// One density of the grid: the layers for what is visible, in content space, moved as a whole.
final class LevelLayer: Still {
  private(set) var g: GridLayout!
  let level: Int
  private weak var view: GridView?
  /// Content y of the layer's own origin. Positions stay small, so nothing loses precision at 200,000 photos.
  private(set) var base = 0.0
  private(set) var tiles: [Int: Tile] = [:] // position * 4 + wrap
  private(set) var heads: [Int: HeadLayer] = [:] // section
  private(set) var pages: [Int: PageLayer] = [:] // position of the first photo
  private(set) var labels: [Int: LabelLayer] = [:] // mark
  private var pool: [Tile] = []
  private var headPool: [HeadLayer] = []
  private var labelPool: [LabelLayer] = []
  private var gapMask: CGImage?
  /// Dates of either kind, shown and hidden together while pinching.
  private let over = Still()
  /// Hides the level underneath until it is this one's turn.
  private let back = Still()
  /// Pages; during a pinch repeated to both sides, where each row simply continues.
  private let pageBox = CAReplicatorLayer()
  /// Covers the row the repeats would show above the first one.
  private let lid = Still()
  let tier: ThumbTier
  let radius: CGFloat
  private(set) var first = Int.max
  private(set) var last = -1
  private(set) var wantPages: [Page] = []
  /// What is on screen, as it is read.
  private(set) var reading: [ThumbJob] = []
  /// Another one whenever that is something else.
  private(set) var turn = 0
  /// Old pictures of pages that changed, until the new ones are drawn.
  private var leaving: [CALayer] = []

  /// How far the own origin may be from the top of the screen before it follows.
  static let reach = 12000.0

  @MainActor init(_ g: GridLayout, _ level: Int, _ view: GridView) {
    self.g = g
    self.level = level
    self.view = view
    tier = ThumbTier(rawValue: Density.tier(g.cell, Double(view.look.scale))) ?? .high
    radius = CGFloat(Density.radius(g.cell))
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
    if paged { gapMask = makeGaps(view.look) }
  }

  override init(layer: Any) {
    let l = layer as? LevelLayer
    level = l?.level ?? 0
    tier = l?.tier ?? .low
    radius = l?.radius ?? 0
    super.init(layer: layer)
  }

  required init?(coder: NSCoder) { nil }

  var paged: Bool { level >= Density.paged }

  /// While pinching: its own background, rows running on past the edges, and no dates.
  @MainActor func pinching(_ on: Bool) {
    back.isHidden = !on
    lid.isHidden = !(on && (g.flow || g.gaps))
    pageBox.instanceCount = on ? 3 : 1
    pageBox.instanceTransform = CATransform3DMakeTranslation(Double(g.cols) * g.pitch, -g.pitch, 0)
    pageBox.sublayerTransform = on ? CATransform3DMakeTranslation(-Double(g.cols) * g.pitch, g.pitch, 0) : CATransform3DIdentity
    dates(!on, animated: true)
  }

  func dates(_ on: Bool, animated: Bool) {
    let v: Float = on ? 1 : 0
    if over.opacity == v { return }
    let was = over.presentation()?.opacity ?? over.opacity
    over.opacity = v
    over.add(LayerMotion.fade(from: animated ? was : over.opacity, on ? Motion.base : GridTimes.datesOut), forKey: "dates")
  }

  /// The chip at a point of the screen, for touches.
  func label(at p: CGPoint, _ offset: Double) -> Int? {
    labels.first { $0.value.frame.offsetBy(dx: 0, dy: base - offset).insetBy(dx: -4, dy: -4).contains(p) }?.key
  }

  /// Where a chip stands on screen.
  func frame(label k: Int, _ offset: Double) -> CGRect? { labels[k]?.frame.offsetBy(dx: 0, dy: base - offset) }

  /// Surface-colored lines where the photos have gaps, shared by every page of the level.
  private func makeGaps(_ look: Look) -> CGImage? {
    let s = Double(look.scale)
    let w = Int((Double(g.cols) * g.pitch * s).rounded(.up)), h = Int((Double(g.rowsPerPage) * g.pitch * s).rounded(.up))
    let f = UIGraphicsImageRendererFormat()
    f.scale = 1
    f.preferredRange = .standard
    return UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: f).image { c in
      look.surface.setFill()
      for k in 1..<max(2, g.cols) {
        c.fill(CGRect(x: (Double(k) * g.pitch - g.gap) * s, y: 0, width: g.gap * s, height: Double(h)))
      }
      for k in 1...g.rowsPerPage {
        c.fill(CGRect(x: 0, y: (Double(k) * g.pitch - g.gap) * s, width: Double(w), height: g.gap * s))
      }
    }.cgImage
  }

  /// Screen = origin + content * scale.
  @MainActor func place(_ ox: Double, _ oy: Double, _ s: Double, _ height: Double, _ width: Double) {
    guard let view else { return }
    let lo = -oy / s, hi = (height - oy) / s
    if abs(lo - base) > LevelLayer.reach { rebase(lo) }
    var y = oy + base * s
    let scale = Double(view.look.scale)
    if s == 1 { y = (y * scale).rounded() / scale }
    setAffineTransform(CGAffineTransform(a: s, b: 0, c: 0, d: s, tx: ox, ty: y))
    if !lid.isHidden {
      lid.frame = CGRect(x: -g.width * 2, y: g.first - g.pitch * 1.5 - base, width: g.width * 5, height: g.pitch * 1.5 - g.gap)
    }
    if !back.isHidden {
      back.frame = CGRect(x: -ox / s - width, y: (-y) / s - height, width: width * 3 / s + width, height: height * 3 / s)
    }
    let a = Int((-ox / s / g.pitch).rounded(.down)), b = Int(((width - ox - 0.5) / s / g.pitch).rounded(.down))
    fill(view, lo, hi, a, max(a, b))
    // From where the layer stands, which at rest is on a whole pixel: from the offset, the chip under the title moved by a
    // fraction of a pixel whenever the photos above it changed or scrolled by.
    stick((view.stickTop + LevelLayer.stickGap - y) / s + base)
  }

  /// How far under the title the chip of the year (or month) on screen stays.
  static let stickGap = 8.0

  /// The chip of what is at the top stays under the title until the next one meets it and pushes it up, as in the
  /// system's Photos. `line` is the content y it stays at.
  private func stick(_ line: Double) {
    guard !labels.isEmpty else { return }
    let ks = labels.keys.sorted()
    for (n, k) in ks.enumerated() {
      guard let l = labels[k] else { continue }
      let h = Double(l.bounds.height), own = natural(k, h)
      var y = max(own, line)
      if n + 1 < ks.count, let next = labels[ks[n + 1]] {
        y = min(y, natural(ks[n + 1], Double(next.bounds.height)) - h - 6)
      }
      y = max(own, y)
      if l.position.y != y - base { l.position.y = y - base }
      // Pushed up past its place, it fades out under the title instead of standing over it.
      let shown = Float(min(1, max(0, 1 - (line - y) / h)))
      if l.opacity != shown { l.opacity = shown }
    }
  }

  /// Where a chip stands in its own row, in content space.
  private func natural(_ k: Int, _ h: Double) -> Double { g.top(g.marks[k]) + (g.cell - h) / 2 }

  private func rebase(_ to: Double) {
    let d = base - to
    base = to
    for t in tiles.values { t.position.y += d }
    for h in heads.values { h.position.y += d }
    for p in pages.values { p.position.y += d }
    for l in labels.values { l.position.y += d }
    for l in leaving { l.position.y += d }
  }

  /// What the last fill covered. Nothing is looked at again until a row comes or goes.
  private struct Window: Equatable { var a = 0, z = -1, rowA = 0, rowZ = -1, colA = 0, colB = 0 }
  private var window = Window()
  private var stale = true

  @MainActor private func fill(_ view: GridView, _ lo: Double, _ hi: Double, _ colA: Int, _ colB: Int) {
    guard g.index.size > 0 else { return }
    var w = Window(a: g.sectionAt(lo), colA: colA, colB: colB)
    w.z = max(w.a, g.sectionAt(hi))
    w.rowA = g.row(w.a, at: lo)
    w.rowZ = g.row(w.z, at: hi)
    if stale || w != window {
      stale = false
      window = w
      refill(view, lo, hi, colA, colB)
    }
  }

  /// For what is not there yet. With every frame, and in no order: `reading` says which.
  @MainActor func ask() {
    if let view { view.thumbs.request(tiles.values.lazy.filter { !$0.complete }.map { ThumbJob(key: $0.key, side: self.tier.side) }) }
  }

  @MainActor private func refill(_ view: GridView, _ lo: Double, _ hi: Double, _ colA: Int, _ colB: Int) {
    var keepT = Set<Int>(), keepH = Set<Int>(), keepP = Set<Int>()
    first = .max
    last = -1
    wantPages.removeAll(keepingCapacity: true)
    reading.removeAll(keepingCapacity: true)
    view.turns += 1
    turn = view.turns
    var s = g.sectionAt(lo)
    while s < g.sections && g.tops[s] < hi {
      let top = g.tops[s] + g.header, start = g.starts[s], end = g.end(s)
      if top > lo && !g.flow && !(g.gaps && s == 0) {
        keepH.insert(s)
        if heads[s] == nil { addHead(view, s) }
      }
      let r0 = max(g.hidden, g.row(s, at: max(lo, top)))
      let r1 = min(g.rows(s) - 1, g.row(s, at: hi))
      if hi > top && r1 >= r0 {
        if paged {
          for b in (r0 / g.rowsPerPage)...(r1 / g.rowsPerPage) {
            let span = g.page(section: s, b)
            if span.until <= span.first { continue }
            keepP.insert(span.first)
            let l = page(view, span)
            if let p = l.page { wantPages.append(p) }
            first = min(first, span.first)
            last = max(last, span.until - 1)
          }
        } else {
          for row in r0...r1 {
            let begins = reading.count
            // One photo a row at its own shape: nothing beside it, its neighbours are not of its height.
            for col in g.shaped ? 0...0 : colA...colB {
              // Past the edges the row simply continues, so a pinch never uncovers blank margins.
              let i = start + row * g.cols + g.visual(col) - g.lead
              if i < start || i >= end { continue }
              let key = i * 4 + (col < 0 ? 1 : col >= g.cols ? 2 : 0)
              keepT.insert(key)
              if tiles[key] == nil { addTile(view, key, i, col, g.top(section: s, row: row)) }
              if col >= 0 && col < g.cols {
                first = min(first, i)
                last = max(last, i)
                reading.append(ThumbJob(key: g.index.key(i), side: tier.side))
              }
            }
            if g.rtl { reading[begins...].reverse() }
          }
        }
      }
      s += 1
    }
    for (k, t) in tiles where !keepT.contains(k) {
      view.thumbs.cancel(t.key, tier)
      t.removeFromSuperlayer()
      pool.append(t)
      tiles[k] = nil
    }
    for (k, h) in heads where !keepH.contains(k) {
      h.removeFromSuperlayer()
      headPool.append(h)
      heads[k] = nil
    }
    if g.flow && g.group != .day { label(view, lo, hi) }
    // Pages just outside stay for a moment, so turning back costs nothing.
    if pages.count > keepP.count + 6 {
      let mid = (lo + hi) / 2 - base
      for (k, p) in pages where !keepP.contains(k) && abs(p.position.y - mid) > (hi - lo) * 1.5 {
        if let x = p.page { view.pageStore.drop(x) }
        p.removeFromSuperlayer()
        pages[k] = nil
      }
    }
  }

  @MainActor private func addHead(_ view: GridView, _ s: Int) {
    let h = headPool.popLast() ?? HeadLayer()
    h.removeAllAnimations()
    h.set(g, s, view.look, view.words, view.details)
    h.position = CGPoint(x: 0, y: g.tops[s] - base)
    h.mark(g, s, view.ticked, view.look)
    over.addSublayer(h)
    heads[s] = h
  }

  /// What headings say may be known now.
  @MainActor func refreshHeads(_ view: GridView) {
    for (s, h) in heads where h.isWaiting && s < g.sections {
      h.set(g, s, view.look, view.words, view.details)
      h.mark(g, s, view.ticked, view.look)
    }
  }

  @MainActor private func addTile(_ view: GridView, _ key: Int, _ i: Int, _ col: Int, _ top: Double) {
    let t = pool.popLast() ?? Tile()
    let tall = g.cellHeight(i)
    t.begin(i, g.index, g.cell, radius, tier, height: tall, whole: g.shaped)
    t.position = CGPoint(x: Double(col) * g.pitch + g.cell / 2, y: g.top(i) + tall / 2 - base)
    t.isHidden = view.veiled(t.key)
    t.show(view.thumbs, instant: true)
    if view.chosen.contains(t.key) || view.locked.contains(t.key) { view.tick(t, animated: false) }
    if view.badges { t.badge(g.index.tile(i), view.details?.detail(t.key), view.badgeRules, view.look.scale) }
    addSublayer(t)
    tiles[key] = t
    // At its own shape the middle square is only a start: the whole picture takes over when it comes.
    if g.shaped {
      let k = t.key, covers = view.thumbs.covers
      if let whole = covers.peek(k, .large) {
        t.showWhole(whole, k, instant: true)
      } else {
        Task { @MainActor [weak t] in if let whole = await covers.load(k, .large) { t?.showWhole(whole, k) } }
      }
    }
  }

  /// The layout was stretched towards shapes or back: every tile on screen takes its new place and height.
  @MainActor func restretch() {
    guard g.shaped else { return }
    for t in tiles.values where t.index >= 0 && t.index < g.index.size {
      let tall = g.cellHeight(t.index)
      t.position.y = g.top(t.index) + tall / 2 - base
      t.stretch(to: tall)
    }
    for (s, h) in heads { h.position.y = g.tops[s] - base }
    stale = true
  }

  @MainActor private func label(_ view: GridView, _ lo: Double, _ hi: Double) {
    var keep = Set<Int>()
    if !g.marks.isEmpty {
      let a = g.markOf(g.at(0, max(0, lo))), z = g.at(g.width - 1, max(0, hi))
      var k = a
      while k < g.marks.count && g.marks[k] <= z {
        let i = g.marks[k], row = g.slot(i) / g.cols
        // Months that start in one row share its place on the edge; the rows below belong to the last of them.
        if k + 1 < g.marks.count && g.slot(g.marks[k + 1]) / g.cols == row {
          k += 1
          continue
        }
        keep.insert(k)
        if labels[k] == nil {
          let l = labelPool.popLast() ?? LabelLayer()
          l.set(g, k, view.look, view.words)
          let w = Double(l.bounds.width)
          l.position = CGPoint(x: g.rtl ? g.width - w - 14 : 14, y: natural(k, Double(l.bounds.height)) - base)
          over.addSublayer(l)
          labels[k] = l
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

  @MainActor private func page(_ view: GridView, _ span: GridLayout.PageSpan) -> PageLayer {
    if let l = pages[span.first] { return l }
    let l = PageLayer(Page(g, span, Density.pageScale(level, Double(view.look.scale))), gapMask: gapMask, scale: view.look.scale)
    l.position = CGPoint(x: 0, y: span.top - base)
    l.mark(view.ticked, view.veiled, view.veils, view.look)
    pageBox.addSublayer(l)
    pages[span.first] = l
    return l
  }

  /// The pages before and after the visible ones, ready before they are needed.
  @MainActor func margin(_ lo: Double, _ hi: Double) -> [Page] {
    guard let view else { return [] }
    var out: [Page] = []
    for y in [hi + 80, lo - 80] where y > 0 && y < g.height {
      let s = g.sectionAt(y)
      let row = g.row(s, at: max(y, g.tops[s] + g.header))
      if row >= g.rows(s) { continue }
      let span = g.page(section: s, row / g.rowsPerPage)
      if span.until > span.first, let p = page(view, span).page { out.append(p) }
    }
    return out
  }

  func owner(of p: Page) -> PageLayer? { pages.values.first { $0.page === p } }

  @MainActor func clear() {
    if let view {
      for p in pages.values { if let x = p.page { view.pageStore.drop(x) } }
      for t in tiles.values { view.thumbs.cancel(t.key, tier) }
    }
    removeFromSuperlayer()
  }

  /// Something better than colors is up.
  var ready: Bool {
    if paged { return wantPages.allSatisfy { p in owner(of: p)?.hasPhoto == true } }
    return tiles.values.filter { $0.shownTier >= -1 }.count * 10 >= tiles.count * 8
  }

  /// Everything on screen is as sharp as it gets.
  @MainActor var finished: Bool {
    paged ? wantPages.allSatisfy { view?.pageStore.done($0) ?? true } : tiles.values.allSatisfy { $0.complete }
  }

  @MainActor func markAll() {
    guard let view else { return }
    let ticked = view.ticked
    for p in pages.values { p.mark(ticked, view.veiled, view.veils, view.look) }
    for (s, h) in heads { h.mark(g, s, ticked, view.look) }
  }

  // MARK: a new snapshot

  /// What has to move after the new layout was drawn once.
  struct Flow {
    fileprivate var moved: [(Tile, CGPoint)] = []
    fileprivate var before = Set<Int>()
    fileprivate var heads: [(Int, CGFloat)] = []
  }

  /// Takes a new layout over. What a photo shows stays the photo's: layers move with their keys, pages whose cells are the
  /// same are kept as they are. `shift` is how much further down the same spot of the screen is now in the content.
  @MainActor func adopt(_ new: GridLayout, shift: Double, height: Double) -> Flow {
    guard let view, let old = g else { return Flow() }
    let index = new.index
    var flow = Flow()
    flow.heads = heads.map { (old.index.day(old.starts[$0.key]), $0.value.position.y) }
    g = new
    base += shift
    stale = true
    // The screen, in this layer.
    let t = affineTransform(), scale = max(0.001, Double(t.a))
    let lo = -Double(t.ty) / scale, hi = lo + height / scale

    // Photos keep their layers. What went fades out on top of what comes.
    var had: [RowKey: Tile] = [:]
    for (k, t) in tiles {
      // Copies past the edges, and copies of one key, are made again.
      if k % 4 == 0 && had[t.key] == nil { had[t.key] = t } else { recycle(t) }
    }
    tiles = [:]
    // One photo goes at once; when the whole screen goes it stays until the new one has had time to come.
    let gone = had.keys.filter { index.find($0) == nil }.count
    for t in had.values {
      guard let i = index.find(t.key) else {
        leave(t, Motion.base, after: gone * 2 > had.count ? GridTimes.denseKeep : 0)
        continue
      }
      let was = t.animation(forKey: "flow") == nil ? t.position : t.presentation()?.position ?? t.position
      t.index = i
      t.position = CGPoint(x: new.left(i) + new.cell / 2, y: new.top(i) + new.cellHeight(i) / 2 - base)
      t.stretch(to: new.cellHeight(i))
      t.color(index.color(i))
      tiles[i * 4] = t
      if hypot(was.x - t.position.x, was.y - t.position.y) > 0.01 { flow.moved.append((t, was)) }
    }
    flow.before = Set(tiles.keys)

    for h in heads.values {
      h.removeFromSuperlayer()
      headPool.append(h)
    }
    heads = [:]
    for l in labels.values {
      l.removeFromSuperlayer()
      labelPool.append(l)
    }
    labels = [:]

    var keep: [Int: PageLayer] = [:]
    for l in pages.values {
      guard let p = l.page, let k = p.keys.first else { continue }
      if let i = index.find(k) {
        let s = new.sectionOf(i), span = new.page(section: s, new.slot(i) / new.cols / new.rowsPerPage)
        if span.first == i, p.shows(index, span), abs(span.top - base - Double(l.position.y)) < 0.5 {
          l.position.y = span.top - base
          keep[i] = l
          continue
        }
      }
      // Dense pages keep the old picture until the new one is ready.
      let seen = Double(l.frame.maxY) > lo && Double(l.frame.minY) < hi && l.hasPhoto
      view.pageStore.drop(p)
      if seen { leave(l, Motion.pageFade, after: GridTimes.denseKeep) } else { l.removeFromSuperlayer() }
    }
    pages = keep
    return flow
  }

  /// What is on screen flows from where it was.
  @MainActor func play(_ f: Flow, height: Double) {
    let come = tiles.filter { $0.key % 4 == 0 && !f.before.contains($0.key) }
    let many = come.count * 2 > tiles.count
    for (t, was) in f.moved where t.superlayer === self {
      let dx = was.x - t.position.x, dy = was.y - t.position.y
      // A photo that changes rows fades across instead of flying the width of the screen.
      if abs(dy) > 0.5 && abs(dx) > g.cell * 1.6 || abs(dy) > height {
        t.add(LayerMotion.fade(from: 0, Motion.base), forKey: "in")
      } else {
        t.add(Motion.gentle.layer("position", from: CGPoint(x: dx, y: dy), to: CGPoint.zero, additive: true), forKey: "flow")
      }
    }
    // A whole new screen comes in under the old one; single photos pop in.
    for t in come.values where !many {
      t.add(LayerMotion.fade(from: 0, Motion.base), forKey: "in")
      t.add(Motion.snappy.layer("transform.scale", from: 0.8), forKey: "pop")
    }
    for (s, h) in heads {
      let day = g.index.day(g.starts[s])
      if let was = f.heads.first(where: { $0.0 == day })?.1 {
        let dy = was - h.position.y
        if dy != 0 { h.add(Motion.gentle.layer("position.y", from: dy, to: 0, additive: true), forKey: "flow") }
      } else {
        h.add(LayerMotion.fade(from: 0, Motion.base), forKey: "in")
      }
    }
  }

  @MainActor private func recycle(_ t: Tile) {
    view?.thumbs.cancel(t.key, tier)
    t.removeFromSuperlayer()
    pool.append(t)
  }

  /// An old picture is still over this place of the layer.
  func covered(_ p: CGPoint) -> Bool { leaving.contains { $0.opacity > 0 && $0.frame.contains(p) } }

  /// Out of use, but on screen until it has faded.
  @MainActor private func leave(_ l: CALayer, _ seconds: Double, after: Double) {
    if let t = l as? Tile { view?.thumbs.cancel(t.key, tier) }
    l.zPosition = 2
    leaving.append(l)
    if after == 0 {
      fade(l, seconds)
    } else {
      DispatchQueue.main.asyncAfter(deadline: .now() + after) { [weak self] in self?.fade(l, seconds) }
    }
  }

  private func fade(_ l: CALayer, _ long: Double) {
    let seconds = MainActor.assumeIsolated { MotionPolicy.grid.reduced } ? min(long, Motion.quick) : long
    l.opacity = 0
    l.add(LayerMotion.fade(from: 1, seconds), forKey: "out")
    DispatchQueue.main.asyncAfter(deadline: .now() + seconds) { [weak self] in
      l.removeFromSuperlayer()
      self?.leaving.removeAll { $0 === l }
    }
  }
}
#endif
