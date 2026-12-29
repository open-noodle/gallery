#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion

/// What a new snapshot took away from under the user.
public struct Vanished: Sendable {
  /// Selected photos that are gone.
  public let selected: Set<RowKey>
  /// The photo open in the viewer, when it is gone, and the one that took its place.
  public let open: RowKey?
  public let instead: RowKey?
}

/// What marks a photo, as the user chose it.
public struct BadgeRules: Hashable, Sendable {
  public var notBackedUp = true
  public var spaces = true
  public init(notBackedUp: Bool = true, spaces: Bool = true) {
    self.notBackedUp = notBackedUp
    self.spaces = spaces
  }
}

/// Where photos stand, for whoever opens one and brings it back.
@MainActor
public protocol PhotoPlaces: AnyObject {
  /// In the window. Nil when it is outside the viewport.
  func rect(_ key: RowKey) -> CGRect?
  /// Scrolls it into view.
  func reveal(_ key: RowKey)
  /// The sharpest picture of it in memory.
  func image(_ key: RowKey) -> CGImage?
  var corner: CGFloat { get }
  /// The photo that is open: its cell stays empty.
  var open: RowKey? { get set }
}

extension GridView: PhotoPlaces {
  public func image(_ key: RowKey) -> CGImage? { thumbs.best(key) ?? thumbs.placeholder(key) }
}

/// The grid. Everything it remembers about a photo is its key; positions belong to the snapshot shown now and are asked for
/// again whenever it changes, which it may do at any moment: in a scroll, a fling, a pinch or a drag.
public final class GridView: UIView, UIScrollViewDelegate, UIGestureRecognizerDelegate, ScrubOwner {
  public let scroll = UIScrollView()
  private let canvas = CALayer()
  /// Between three a row and one a row at its own shape: each photo once, stretching from one to the other.
  private let morph = MorphLayer()
  private let canvasView = UIView()
  let scrubber = Scrubber()
  public private(set) var index = TimelineIndex.empty
  public private(set) var thumbs: Thumbs
  private(set) var pageStore: Pages
  var look = Look()

  public weak var details: (any TimelineDetails)?
  /// The model it shows, for whoever is handed only the grid and opens a photo over its list (the viewer).
  public internal(set) weak var timeline: TimelineModel?
  public var strings: Strings
  public var words: DateText { didSet { reload() } }

  public var onTop: (RowKey, Int) -> Void = { _, _ in }
  public var onOpen: (RowKey, CGRect) -> Void = { _, _ in }
  public var onSelection: (Int) -> Void = { _ in }
  public var onScroll: (Double) -> Void = { _ in }
  public var onVanished: (Vanished) -> Void = { _ in }
  /// Nothing moves, and what is on screen is drawn.
  public var onRest: () -> Void = {}
  /// A finger moves the grid again: what was read for where it rested can stop.
  public var onMove: () -> Void = {}
  /// The whole pictures read for a pinch where it rests; it stops when the grid moves, or it fills the photo library's queue
  /// ahead of the squares of the next screen.
  private var preloading: Task<Void, Never>?
  /// A drag, and the coasting after it, ended.
  public var onScrollEnd: () -> Void = {}
  /// In a pinch, where the list stands as if scrolled: how far its first row has gone up from its place at the top, the
  /// banner with it. The scroll itself stays where it was until the fingers lift.
  public var onPinchScroll: (Double) -> Void = { _ in }
  /// Further actions on a photo, for VoiceOver.
  public var photoActions: (RowKey) -> [UIAccessibilityCustomAction] = { _ in [] }
  public var badges = true
  /// Which of them.
  public var badgeRules = BadgeRules() { didSet { if badgeRules != oldValue { refreshTiles() } } }
  public var selectable = true
  /// A tap selects, also the first.
  public var picking = false
  /// Shown as selected for good, see `GridSelection.locked`.
  public var locked: Set<RowKey> {
    get { selection.locked }
    set {
      if newValue == selection.locked { return }
      selection.locked = newValue
      for l in levels.values { for t in l.tiles.values { tick(t, animated: false) } }
      flip([])
    }
  }
  var density = Density()
  /// Days with headings, years with gaps, instead of one filled grid.
  public var headings: Bool {
    get { density.headings }
    set {
      if newValue == density.headings { return }
      density.headings = newValue
      relayout()
    }
  }

  /// Results ranked by relevance, not dated: the scrubber says where in them ("120 of 412"), and its track
  /// has no years. It gives their number, nil while it is not known.
  var ranked: (() -> Int?)? {
    didSet { if (ranked == nil) != (oldValue == nil) { scrubber.reset() } }
  }

  public var rtl = false { didSet { if rtl != oldValue { relayout() } } }
  public var head: Double = 60 { didSet { if head != oldValue { relayout() } } }
  var scrubTop: Double { timeline?.scrubHead ?? head }
  /// Where the month or year on the photos at the top stays once it has scrolled up to it: where the Library keeps it, as the
  /// scrubber does. A page's head is its cover and albums too, and the chip stuck below where they had been, mid-screen.
  var stickTop: Double { min(head, scrubTop) }
  /// Scrolls with the photos, above the first section.
  public var banner: UIView? {
    didSet {
      if banner === oldValue { return }
      oldValue?.removeFromSuperview()
      if let b = banner { scroll.addSubview(b) }
      relayout()
    }
  }

  public var bannerHeight: Double = 0 { didSet { if bannerHeight != oldValue { relayout() } } }
  private var padTop: Double { head + (banner == nil ? 0 : bannerHeight) }
  /// Room below the last row, for what lies over it. It only grows: the tab bar folds as the user scrolls and gives back some
  /// of its room, and taking that back moved every photo under a bar that should not touch them.
  public var foot: Double = 150 {
    didSet {
      guard foot > (given ?? -1) else { return }
      given = foot
      relayout()
    }
  }
  /// The most a page asked for; until it asks, the default.
  private var given: Double?
  private var room: Double { given ?? foot }
  public var accent = Accent.standard {
    didSet {
      tint = UIColor(accent.color)
      guard accent != oldValue, window != nil else { return }
      // The paper changes with it; pages drawn on the old one are drawn again.
      resolve()
      relayout()
    }
  }

  public var tint: UIColor = .tintColor
  /// The page takes a little of the accent, as the user chose: the grid's own paper, and the gaps drawn into its pages.
  public var colorful = false {
    didSet {
      guard colorful != oldValue, window != nil else { return }
      resolve()
      relayout()
    }
  }

  /// The photo open in the viewer: its cell stays empty.
  public var open: RowKey? {
    didSet {
      for l in levels.values {
        for t in l.tiles.values { t.isHidden = veiled(t.key) }
        l.markAll()
      }
    }
  }

  private var veil = Set<RowKey>()
  var veils: Bool { open != nil || !veil.isEmpty }
  func veiled(_ k: RowKey) -> Bool { k == open || (!veil.isEmpty && veil.contains(k)) }

  public init(_ thumbs: Thumbs, strings: Strings? = nil, words: DateText = DateText()) {
    self.thumbs = thumbs
    pageStore = Pages(thumbs)
    self.strings =
      strings ?? StringCatalog.shared.strings(AppLocale.choose(Locale.preferredLanguages, from: StringCatalog.shared.locales))
    self.words = words
    super.init(frame: .zero)
    clipsToBounds = true
    canvasView.isUserInteractionEnabled = false
    addSubview(canvasView)
    canvasView.layer.addSublayer(canvas)
    morph.anchorPoint = .zero
    morph.zPosition = 5
    canvas.addSublayer(morph)
    scroll.delegate = self
    scroll.contentInsetAdjustmentBehavior = .never
    scroll.showsVerticalScrollIndicator = false
    scroll.alwaysBounceVertical = true
    scroll.backgroundColor = .clear
    scroll.panGestureRecognizer.maximumNumberOfTouches = 1
    addSubview(scroll)
    addSubview(scrubber)
    scrubber.owner = self
    publish()
    listen()
    gestures()
    registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (v: GridView, _) in
      v.resolve()
      v.relayout()
    }
    let center = NotificationCenter.default
    for name in [UIApplication.didReceiveMemoryWarningNotification, UIApplication.didEnterBackgroundNotification] {
      center.addObserver(self, selector: #selector(lowMemory), name: name, object: nil)
    }
    isAccessibilityElement = false
    rotors()
  }

  required init?(coder: NSCoder) { nil }

  deinit { pageStore.close() }

  private func publish() {
    pageStore.publish = { [weak self] p, s in
      guard let self else { return }
      for l in levels.values { if let x = l.owner(of: p) { return x.show(s, instant: zooming || covering > 0) } }
    }
  }

  private func listen() {
    // Tiles ask with the next frame.
    thumbs.onReady(self) { [weak self] _ in self?.wake() }
    thumbs.listen(self) { [weak self] key in
      guard let self else { return }
      for l in levels.values {
        for t in l.tiles.values where t.key == key { t.show(thumbs, instant: false) }
      }
    }
  }

  /// A memory warning, or the app went to the background: no picture is kept. What is on screen comes back.
  @objc private func lowMemory() {
    thumbs.release()
    reload()
  }

  private func resolve() {
    look.resolve(traitCollection, tint: tint, paper: colorful ? accent.paper : nil)
    backgroundColor = colorful ? look.surface : nil
    pageStore.background(look.surfaceRGB)
  }

  public override func didMoveToWindow() {
    super.didMoveToWindow()
    resolve()
    link?.invalidate()
    link = nil
    guard let window else { return }
    Fingers.watch(window)
    let l = CADisplayLink(target: Proxy(self), selector: #selector(Proxy.tick(_:)))
    l.preferredFrameRateRange = CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120)
    l.add(to: .main, forMode: .common)
    l.isPaused = true
    link = l
    wake()
    claim()
  }

  /// The system's tab bar folds with the content scroll view of the page it shows.
  public func claim() { if window != nil { ScrubberView.follow(scroll, from: self) } }

  /// Only the grid in front answers a tap on the status bar.
  public var inFront = true { didSet { scroll.scrollsToTop = inFront } }

  private final class Proxy {
    weak var v: GridView?
    init(_ v: GridView) { self.v = v }
    @MainActor @objc func tick(_ l: CADisplayLink) { v?.frameTick(l) }
  }

  private var link: CADisplayLink?
  public func wake() { link?.isPaused = false }
  /// The grid draws what it shows whether or not the scrubber is held.
  func scrubbing(_ on: Bool) {}

  // MARK: levels

  private var layouts: [GridLayout?] = Array(repeating: nil, count: Density.cells.count)
  private var leads = [Int](repeating: 0, count: Density.cells.count)
  private(set) var levels: [Int: LevelLayer] = [:]
  private let last = Density.last
  /// The density the grid rests at.
  public private(set) var settled = Density.initial
  private(set) var zoom = Double(Density.initial)
  private var lastTick = Density.initial
  public private(set) var zooming = false

  /// The content stands this much lower in the scroll view than its offset says. A new snapshot moves the content under a
  /// scroll that goes on: its own offset, and with it the finger or the fling, is left alone until it rests.
  private var shift = 0.0
  public var offset: Double { Double(scroll.contentOffset.y) + shift }

  func layout(_ l: Int) -> GridLayout {
    if let g = layouts[l] { return g }
    let g = density.layout(l, index, width: bounds.width, top: padTop, bottom: room, rtl: rtl, lead: leads[l])
    layouts[l] = g
    return g
  }

  var grid: GridLayout { layout(settled) }

  private func levelLayer(_ l: Int) -> LevelLayer {
    if let x = levels[l] { return x }
    let x = LevelLayer(layout(l), l, self)
    levels[l] = x
    if zooming { x.dates(false, animated: false) }
    canvas.addSublayer(x)
    return x
  }

  private func maxScroll(_ l: Int) -> Double { max(0, layout(l).height - bounds.height) }

  func relayout() {
    guard bounds.width > 0 else { return }
    // What stands a third of the way down stays on its spot.
    let keep = index.size > 0 && offset > 30 && layouts[settled] != nil ? grid.at(0, offset + bounds.height / 3) : -1
    let keptAt = keep >= 0 ? grid.top(keep) - offset : 0
    leads = [Int](repeating: 0, count: Density.cells.count)
    layouts = Array(repeating: nil, count: Density.cells.count)
    dropLevels()
    zooming = false
    pinch = nil
    fingersOn = false
    // A pinch this interrupts must not leave scrolling off.
    scroll.isScrollEnabled = true
    dissolve.end()
    zoomSpring.snap(to: Double(settled))
    zoom = Double(settled)
    applySize()
    if keep >= 0 && keep < index.size { setOffset(grid.top(keep) - keptAt) }
    scrubber.reset()
    wake()
    render()
  }

  private func dropLevels() {
    for l in levels.values { l.clear() }
    levels = [:]
  }

  private func applySize() {
    settingOffset = true
    banner?.transform = .identity
    banner?.frame = CGRect(x: 0, y: head - shift, width: bounds.width, height: bannerHeight)
    scroll.contentInset.top = shift
    scroll.contentSize = CGSize(width: bounds.width, height: index.size == 0 ? 0 : max(0, grid.height - shift))
    settingOffset = false
  }

  private var settingOffset = false
  func setOffset(_ y: Double, clamp: Bool = true) {
    let to = clamp ? y.clamped(0, maxScroll(settled)) : y
    settingOffset = true
    if shift != 0 {
      shift = 0
      applySize()
      settingOffset = true
    }
    scroll.setContentOffset(CGPoint(x: 0, y: to), animated: false)
    settingOffset = false
  }

  /// Nothing scrolls: the scroll view's own offset is the place again.
  private func straightenShift() {
    guard shift != 0, !scroll.isTracking, !scroll.isDecelerating, !toTopping else { return }
    setOffset(offset, clamp: false)
  }

  private var sized = CGSize.zero
  public override func layoutSubviews() {
    super.layoutSubviews()
    canvasView.frame = bounds
    scroll.frame = bounds
    if scrubber.superview === self { scrubber.frame = bounds }
    if sized != bounds.size {
      sized = bounds.size
      resolve()
      relayout()
      if let p = pendingPlace {
        pendingPlace = nil
        go(to: p)
      }
    }
  }

  /// Another list: from its top, or from a place in it.
  public func show(_ new: TimelineIndex, _ t: Thumbs? = nil, at place: GridPlace? = nil, density level: Int? = nil) {
    if let t, t !== thumbs {
      thumbs.listen(self, nil)
      thumbs.onReady(self, nil)
      thumbs = t
      // Pages are drawn from them, too.
      dropLevels()
      pageStore.close()
      pageStore = Pages(t)
      lookedAt = (-1, -1)
      pageStore.background(look.surfaceRGB)
      publish()
      listen()
    }
    index = new
    let locked = selection.locked
    selection = GridSelection()
    selection.locked = locked
    onSelection(0)
    topKey = nil
    if let level { settled = level.clamped(0, last) }
    guard bounds.width > 0 else {
      pendingPlace = place
      return
    }
    layouts = Array(repeating: nil, count: Density.cells.count)
    shift = 0
    relayout()
    setOffset(0)
    if let place { go(to: place) }
  }

  private var pendingPlace: GridPlace?
  /// What the last new snapshot was held by.
  private(set) var lastHeld: RowKey?

  /// Where the grid stands, to be there again after the app was gone.
  public var place: GridPlace? { place(under: head) }

  /// The first photo under the page's bar. A page's head is its cover too, which has scrolled away from there.
  var topPlace: GridPlace? { place(under: stickTop) }

  private func place(under top: Double) -> GridPlace? {
    guard index.size > 0, bounds.width > 0, offset > 1 else { return nil }
    let i = grid.at(0, offset + top)
    return GridPlace(key: index.key(i), y: grid.top(i) - offset)
  }

  /// The photos that fill the screen, about.
  var screenful: Int {
    guard index.size > 0, bounds.height > 0 else { return 200 }
    return grid.cols * Int((bounds.height / grid.pitch).rounded(.up))
  }

  func go(to p: GridPlace) {
    guard let i = index.find(p.key), bounds.width > 0 else { return }
    setOffset(grid.top(i) - p.y)
    // Moved without a scroll of the scroll view's own: what follows the grid (a space's cover and albums, an album's cover)
    // stood where the page's top would be, over photos from further down, until the first scroll.
    onScroll(offset)
    wake()
    render()
  }

  /// The same list with photos added, removed, moved or changed. What stands on screen stays where it is.
  public func adopt(_ new: TimelineIndex) {
    let old = index
    guard bounds.width > 0, old.size > 0, new.size > 0 else {
      let sel = selection.adopt(new, from: old)
      index = new
      layouts = Array(repeating: nil, count: Density.cells.count)
      if bounds.width > 0 {
        if new.size == 0 { setOffset(0, clamp: false) }
        relayout()
      }
      report(sel.vanished, old)
      return
    }
    let height = Double(bounds.height)
    let before = (0...last).map { layouts[$0] }
    var shifts: [Int: Double] = [:]
    let was = offset
    var to = was

    let sel = selection.adopt(new, from: old)
    if zooming, var p = pinch {
      let held = p.position
      let next = p.move(to: new, from: old) { [self] in before[$0] ?? layout($0) }
      pinch = p
      index = new
      leads = next
      layouts = Array(repeating: nil, count: Density.cells.count)
      for l in levels.keys { if let b = before[l] { shifts[l] = layout(l).top(p.position) - b.top(held) } }
    } else if let g = before[settled] {
      let plan = Place.plan(g, new, offset: was, head: head, height: height, prefer: preferred) { [self] n in
        density.layout(settled, new, width: bounds.width, top: padTop, bottom: room, rtl: rtl, lead: n)
      }
      index = new
      leads = [Int](repeating: 0, count: Density.cells.count)
      leads[settled] = plan.lead
      layouts = Array(repeating: nil, count: Density.cells.count)
      to = plan.offset
      lastHeld = plan.held
      shifts[settled] = to - was
    } else {
      index = new
    }

    CATransaction.begin()
    CATransaction.setDisableActions(true)
    var flows: [(LevelLayer, LevelLayer.Flow)] = []
    for (l, x) in levels {
      guard let by = shifts[l] else { continue }
      flows.append((x, x.adopt(layout(l), shift: by, height: height)))
    }
    if !zooming {
      shift += to - was
      applySize()
      // The scroll view still reports the old place until it rests.
      drawnAt += to - was
      straightenShift()
    }
    let flipped = Set(sel.flipped)
    for x in levels.values {
      for t in x.tiles.values {
        t.badgeIfNeeded(self)
        if flipped.contains(t.key) { tick(t, animated: true) }
      }
    }
    render()
    if !MotionPolicy.grid.reduced { for (x, f) in flows { x.play(f, height: height) } }
    for l in levels.values { l.markAll() }
    CATransaction.commit()
    if selection.sweeping, let p = sweepPoint { flip(selection.stand(at: max(0, hit(p, exact: false)), index)) }
    scrubber.rebase()
    restAt = -1
    topKey = nil
    wake()
    onScroll(offset)
    report(sel.vanished, old)
    if !sel.vanished.isEmpty || !flipped.isEmpty { onSelection(chosen.count) }
    accessChanged()
  }

  /// What matters more than the photo at the top: what is open over the grid, or what VoiceOver stands on.
  private var preferred: RowKey? { open ?? focusedKey }

  private func report(_ gone: Set<RowKey>, _ old: TimelineIndex) {
    var lost: RowKey?, instead: RowKey?
    if let o = open, index.find(o) == nil {
      lost = o
      if let i = old.find(o), index.size > 0 { instead = index.key(Place.survivor(of: i, old, index).position) }
    }
    if !gone.isEmpty || lost != nil { onVanished(Vanished(selected: gone, open: lost, instead: instead)) }
  }

  /// What a tile shows beyond the snapshot has changed, or come.
  public func refreshTiles() {
    for l in levels.values {
      for t in l.tiles.values { t.badgeIfNeeded(self) }
      l.refreshHeads(self)
    }
  }

  public func reload() {
    dropLevels()
    render()
  }

  // MARK: frames

  private var lastFrame = 0.0
  private var drawnAt = 0.0
  private var pace = 0.0
  private var fast = false
  private var topKey: RowKey?
  /// While a page flies in, nothing is decoded.
  public var hold = false {
    didSet {
      pageStore.hold(hold)
      thumbs.hold = hold
      if !hold { render() }
    }
  }

  /// Above this many screens per second nobody can read the photos, so nothing is worth loading yet.
  static let readable = 5.0

  fileprivate func frameTick(_ l: CADisplayLink) {
    let dt = min(0.05, max(0.004, l.timestamp - lastFrame))
    lastFrame = l.timestamp
    var more = false
    if zooming && fingersOn { more = true } // the dissolve runs on its own clock under the fingers
    if zooming && !fingersOn {
      more = zoomSpring.step(dt, reduced: MotionPolicy.grid.reduced)
      zoom = zoomSpring.value.clamped(0, Double(last))
      if beyond > 1 {
        // Quick, so scrolling is back at once: it stays off until the zoom is over.
        beyond = 1 + (beyond - 1) * exp(-dt * 24)
        if beyond < 1.006 { beyond = 1 } else { more = true }
      }
      tick()
      if !more { finishZoom(Int(zoom.rounded())) }
    }
    if pulling != 0 {
      pullSelection(dt)
      more = true
    }
    render(dt)
    if pace > 0.05 { more = true }
    if scrubber.step(dt) { more = true }
    if !more { l.isPaused = true }
  }

  private var restAt = -1.0

  /// Nothing moves: get ready for a pinch outwards, around the middle of the screen.
  private func rest() {
    guard index.size > 0, !zooming, abs(offset - restAt) < 1, bounds.width > 0 else { return }
    straightenShift()
    if leads[settled] % grid.cols != 0 && offset + head < grid.first + grid.pitch { straighten() }
    // What is on screen comes first.
    if levels[settled]?.finished != true {
      DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.restRetry) { [weak self] in self?.rest() }
      return
    }
    onRest()
    // Three a row: a pinch in stretches the photos on screen to their whole pictures, so those are fetched first.
    if settled == 1, layout(0).shaped {
      let mid = grid.at(bounds.width / 2, offset + bounds.height * 0.45), covers = thumbs.covers
      let keys = (max(0, mid - 12)...min(index.size - 1, mid + 12)).sorted { abs($0 - mid) < abs($1 - mid) }.map { index.key($0) }
      preloading?.cancel()
      preloading = Task.detached(priority: .utility) {
        for k in keys where covers.peek(k, .large) == nil {
          if Task.isCancelled { return }
          _ = await covers.load(k, .large)
        }
      }
    }
    if settled == last { return }
    let mid = grid.at(bounds.width / 2, offset + bounds.height * 0.45), g = layout(settled + 1)
    let n = Int(bounds.height / g.pitch + 2) * g.cols
    let a = max(0, mid - n / 2), b = min(index.size, mid + n / 2)
    if a < b { thumbs.prepare((a..<b).sorted { abs($0 - mid) < abs($1 - mid) }.map { index.key($0) }) }
  }

  private func render(_ dt: Double = 1 / 60) {
    guard bounds.width > 0 else { return }
    if index.size == 0 { return dropLevels() }
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    let h = Double(bounds.height), w = Double(bounds.width)
    let speed = zooming ? 0 : abs(offset - drawnAt) / h / dt
    drawnAt = offset
    if speed == 0 && !zooming && restAt != offset {
      restAt = offset
      DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.rest) { [weak self] in self?.rest() }
    }
    pace = max(speed, pace * pow(0.6, dt * 60))
    fast = pace > GridView.readable || hold
    var want: [Page] = []
    var visible = 0
    if !zooming {
      morph.clear()
      let x = levelLayer(settled)
      x.opacity = 1
      x.pinching(false)
      x.place(0, -offset, 1, h, w)
      for (k, l) in levels where k != settled {
        l.clear()
        levels[k] = nil
      }
      want = x.wantPages
      visible = want.count
      if !fast {
        if x.paged { for p in x.margin(offset, offset + h) where !want.contains(where: { $0 === p }) { want.append(p) } }
      }
      let i = grid.at(rtl ? w - 1 : 0, max(0, offset + head + 20)), k = index.key(i)
      if k != topKey {
        topKey = k
        onTop(k, i)
      }
    } else if let p = pinch {
      let a = Int(zoom.rounded(.down)).clamped(0, last), b = min(last, a + 1), f = zoom - Double(a)
      let la = layout(a), lb = layout(b), pitch = Pinch.pitch(zoom, pitches)
      var pa = p.place(zoom, la, a, la, lb, pitch, height: h, foot: room),
        pb = p.place(zoom, lb, b, la, lb, pitch, height: h, foot: room)
      if beyond > 1 {
        // Into the photo past the nearest level: everything larger around the point the fingers went past it at.
        for k in [0, 1] {
          var q = k == 0 ? pa : pb
          q.x = beyondAt.x + (q.x - beyondAt.x) * beyond
          q.y = beyondAt.y + (q.y - beyondAt.y) * beyond
          q.scale *= beyond
          if k == 0 { pa = q } else { pb = q }
        }
      }
      if let j = jump {
        morph.clear()
        for (k, l) in levels where k != j.from && k != j.to {
          l.clear()
          levels[k] = nil
        }
        let lt = layout(j.to), lf = layout(j.from)
        let pt = p.place(zoom, lt, j.to, la, lb, pitch, height: h, foot: room),
          pf = p.place(zoom, lf, j.from, la, lb, pitch, height: h, foot: room)
        // 1 where it starts, 0 where it ends.
        let left = ((zoom - Double(j.to)) / Double(j.from - j.to)).clamped(0, 1)
        let yt = pt.y + lt.first * pt.scale, yf = pf.y + lf.first * pf.scale
        lifted(yt + (yf - yt) * left)
        let x = levelLayer(j.to)
        x.zPosition = 0
        x.opacity = 1
        x.pinching(true)
        x.place(pt.x, pt.y, pt.scale, h, w)
        // The level it leaves stays over the other until that has its pictures, then goes with the way that is left; never
        // faster than a fade.
        let goal = x.ready ? left * left * (3 - 2 * left) : 1
        let d = dt / (MotionPolicy.grid.reduced ? GridTimes.zoomFadeReduced : GridTimes.zoomFade)
        jumpCover = goal > jumpCover ? min(goal, jumpCover + d) : max(goal, jumpCover - d)
        want += x.wantPages
        if jumpCover > 0.001 {
          let y = levelLayer(j.from)
          y.zPosition = 1
          y.opacity = Float(jumpCover)
          y.pinching(true)
          y.place(pf.x, pf.y, pf.scale, h, w)
          want += y.wantPages
        }
        pageStore.want(want, want.count, fast)
        CATransaction.commit()
        tellScreen()
        for x in levels.values { x.ask() }
        return
      }
      // The banner keeps its size and rides on top of the first section, into the nearest level as well: left where it was,
      // the rows grew up behind it.
      let ya = pa.y + la.first * pa.scale, yb = pb.y + lb.first * pb.scale
      let edge = ya + (yb - ya) * f
      lifted(edge)
      if a == 0, la.shaped, f > 0.001 {
        // From three a row to one at its own shape: the three-a-row grid grows and its rows stretch (`MorphLayer`). For the
        // last of the way the nearest level is made ready, unseen: anything of it would show between the stretching photos.
        for (k, l) in levels where k != 0 || f >= MorphRows.handOver {
          l.clear()
          levels[k] = nil
        }
        var want: [Page] = []
        if f < MorphRows.handOver {
          let x = levelLayer(0)
          x.zPosition = 0
          x.opacity = 0
          x.pinching(true)
          x.place(pa.x, pa.y, pa.scale, h, w)
          want = x.wantPages
        }
        let rows = MorphRows(near: la, pa, far: lb, pb, anchor: p.position, f: f, height: h)
        morph.show(self, rows, lb, edge: edge, height: h, width: w)
        pageStore.want(want, want.count, fast)
        CATransaction.commit()
        for x in levels.values { x.ask() }
        return
      }
      morph.clear()
      for (k, l) in levels where k != a && k != b {
        l.clear()
        levels[k] = nil
      }
      if f > 0.001 {
        let x = levelLayer(b)
        x.zPosition = 0
        x.opacity = 1
        x.pinching(true)
        x.place(pb.x, pb.y, pb.scale, h, w)
        want += x.wantPages
      }
      let x = levelLayer(a)
      x.zPosition = 1
      dissolve.begin(a, f)
      dissolve.step(f, dt, reduced: MotionPolicy.grid.reduced) { incoming in incoming ? levels[b]?.ready ?? true : x.ready }
      x.opacity = Float(dissolve.opacity)
      x.pinching(true)
      x.place(pa.x, pa.y, pa.scale, h, w)
      want += x.wantPages
      visible = want.count
    }
    pageStore.want(want, visible, fast)
    CATransaction.commit()
    if zooming || !fast {
      tellScreen()
      for x in levels.values { x.ask() }
    }
    // After what is on screen was asked for.
    if !zooming, !fast, !scrubber.active, let x = levels[settled], !x.paged, x.last >= x.first { ahead(x) }
  }

  /// Counts whatever came to a level or left it.
  var turns = 0
  private var lookedAt = (0, 0)

  /// Says what is on screen when that is something else. Tiles are asked for in no order of their own.
  private func tellScreen() {
    var a = levels[zooming ? Int(zoom.rounded(.down)).clamped(0, last) : settled]
    var b = zooming ? levels[min(last, Int(zoom.rounded(.down)).clamped(0, last) + 1)] : nil
    if zooming, let j = jump {
      a = levels[j.to]
      b = levels[j.from]
    }
    let now = (a?.turn ?? 0, b === a ? 0 : b?.turn ?? 0)
    if now == lookedAt { return }
    lookedAt = now
    thumbs.look(at: (a?.reading ?? []) + (b === a ? [] : b?.reading ?? []))
  }

  private var aheadOf = (first: -1, last: -1, tier: ThumbTier.low, version: Int64(-1))

  /// The screen below and half of the one above.
  private func ahead(_ x: LevelLayer) {
    if aheadOf == (x.first, x.last, x.tier, index.snapshot.version) { return }
    aheadOf = (x.first, x.last, x.tier, index.snapshot.version)
    let n = min(160, x.last - x.first + 1)
    var keys: [RowKey] = []
    if x.last + 1 < index.size { keys += ((x.last + 1)...min(index.size - 1, x.last + n)).map { index.key($0) } }
    if x.first > 0 { keys += (max(0, x.first - n / 2)..<x.first).map { index.key($0) } }
    thumbs.prefetch(keys, x.tier)
  }

  private var pitches: [Double] { (0...last).map { layout($0).pitch } }

  /// The time on screen, where nothing in the grid says so: days, months or years, as dense as it is.
  public var timeRange: TimeRange? {
    guard !density.headings, index.size > 0, bounds.width > 0, !zooming || levels[settled] != nil else { return nil }
    let top = grid.at(rtl ? bounds.width - 1 : 0, max(0, offset + stickTop + 20))
    let z = max(top, grid.at(rtl ? 0 : bounds.width - 1, offset + bounds.height - 130))
    let r = words.range(index.day(z), index.day(top), Density.groups[settled])
    return TimeRange(main: r.main, under: r.under, whole: r.whole, day: index.day(top))
  }

  // MARK: scrolling

  public func scrollViewDidScroll(_ s: UIScrollView) {
    guard !settingOffset, !zooming else { return }
    onScroll(offset)
    scrubber.moved()
    wake()
    render()
  }

  public func scrollViewWillBeginDragging(_ s: UIScrollView) {
    preloading?.cancel()
    preloading = nil
    onMove()
  }

  public func scrollViewDidEndDragging(_ s: UIScrollView, willDecelerate: Bool) { if !willDecelerate { afterScroll() } }
  public func scrollViewDidEndDecelerating(_ s: UIScrollView) { afterScroll() }

  private func afterScroll() {
    straightenShift()
    restAt = -1
    wake()
    onScrollEnd()
  }

  /// Beyond the last row, where the list springs back by itself.
  var pastEnd: Bool {
    scroll.contentOffset.y > scroll.contentSize.height + scroll.adjustedContentInset.bottom - scroll.bounds.height + 1
  }

  public func scrollViewShouldScrollToTop(_ s: UIScrollView) -> Bool {
    toTop()
    return false
  }

  public func scrollViewDidEndScrollingAnimation(_ s: UIScrollView) {
    let again = toTopping && offset > 1
    toTopping = false
    straightenShift()
    // Photos came in above on the way up.
    if again { toTop() }
  }

  private var toTopping = false

  var fraction: Double {
    let m = maxScroll(settled)
    return m > 0 ? (offset / m).clamped(0, 1) : 0
  }

  var scrollable: Bool { index.size > 0 && bounds.width > 0 && maxScroll(settled) > bounds.height * 2 }

  public func scrub(to f: Double) {
    scroll.setContentOffset(CGPoint(x: 0, y: f * maxScroll(settled) - shift), animated: false)
  }

  /// A month at a time, as VoiceOver adjusts the scrubber. The month is the one of the photo at the top, as the scrubber
  /// says it, so each lands with its first whole row there: where a month starts part-way along a row, that row begins with
  /// the month before, which the scrubber would go on saying and the next step would start from again. A month that starts
  /// and ends inside one row has no row of its own and is stepped over.
  func scrub(by months: Int) {
    guard index.size > 0 else { return }
    let starts = index.monthStarts, now = floorIndex(starts, topPosition), step = months < 0 ? -1 : 1
    var m = now, left = abs(months), to = firstRow(of: now, starts) ?? starts[now]
    while left > 0, starts.indices.contains(m + step) {
      m += step
      guard let p = firstRow(of: m, starts) else { continue }
      to = p
      left -= 1
    }
    jump(to)
  }

  /// The month's first photo that starts a row; nil where the whole month is inside a row the month before started.
  private func firstRow(of month: Int, _ starts: [Int]) -> Int? {
    let start = starts[month], end = month + 1 < starts.count ? starts[month + 1] : index.size
    let c = grid.column(start), p = c == 0 ? start : start + grid.cols - c
    return p < end ? p : nil
  }

  var grabbable: Bool { chosen.isEmpty }

  var mark: ScrubMark {
    guard index.size > 0, bounds.width > 0 else { return .none }
    if let ranked {
      let at = topPosition
      let text = strings(S.search_relevance_position, ["index": .number(at + 1), "total": .number(max(at + 1, ranked() ?? index.size))])
      return ScrubMark(key: at, group: 0, main: text, sub: "")
    }
    let m = index.month(topPosition)
    return ScrubMark(key: m, group: m / 12, main: words.months[m % 12], sub: "\(m / 12)")
  }

  func items(_ a: Double, _ b: Double) -> Range<Int> {
    let i = grid.at(0, grid.height * a)
    return i..<max(i, grid.at(bounds.width - 1, grid.height * b)) + 1
  }

  func yearStarts() -> [(Int, Double)] {
    if ranked != nil { return [] }
    let g = grid, room = max(1, g.height - bounds.height)
    var out: [(Int, Double)] = []
    for i in g.flow ? g.marks : g.starts {
      let y = index.month(i) / 12
      if out.last?.0 != y { out.append((y, (g.flow ? g.top(i) : g.top(i) - g.header) / room)) }
    }
    return out
  }

  /// The photo under the page's header.
  public var topPosition: Int { max(0, grid.at(rtl ? bounds.width - 1 : 0, max(0, offset + head + 20))) }

  public func toTop() {
    guard index.size > 0, bounds.width > 0 else { return }
    if offset > bounds.height * 3 { setOffset(bounds.height * 3) } else { setOffset(offset, clamp: false) }
    if MotionPolicy.grid.reduced { return scroll.setContentOffset(.zero, animated: false) }
    toTopping = true
    scroll.setContentOffset(.zero, animated: true)
  }

  /// Puts a photo, with its heading when it starts a section, just under the page's header.
  public func jump(_ i: Int) { jump(i, under: head) }

  /// The same, but just under the page's bar, as `topPlace` has it.
  func jumpToTop(_ i: Int) { jump(i, under: stickTop) }

  private func jump(_ i: Int, under top: Double) {
    guard bounds.width > 0, i >= 0, i < index.size else { return }
    if zooming { finishZoom(Int(zoom.rounded())) }
    let s = grid.sectionOf(i)
    setOffset((grid.starts[s] == i ? grid.tops[s] : grid.top(i)) - top - 4)
    onScroll(offset)
    wake()
    render()
  }

  public func reveal(_ key: RowKey) {
    guard bounds.width > 0, let i = index.find(key) else { return }
    let y = grid.top(i) - offset
    if y < head || y + grid.cellHeight(i) > bounds.height - 120 {
      setOffset(grid.top(i) - bounds.height * 0.4)
      onScroll(offset)
      render()
    }
  }

  /// Where a photo is in the window now, or nil when it is outside the viewport.
  public func rect(_ key: RowKey) -> CGRect? {
    guard bounds.width > 0, let i = index.find(key) else { return nil }
    return rect(at: i).map { convert($0, to: nil) }
  }

  func rect(at i: Int) -> CGRect? {
    let y = grid.top(i) - offset, tall = grid.cellHeight(i)
    if y + tall < 0 || y > bounds.height { return nil }
    return CGRect(x: grid.left(i), y: y, width: grid.cell, height: tall)
  }

  public var corner: CGFloat { index.size == 0 || bounds.width == 0 ? 8 : levelLayer(settled).radius }

  // MARK: pinch

  private(set) var pinch: Pinch?
  private var dissolve = Dissolve()
  private var fingersOn = false
  private var cellWant = 0.0
  private var zoomSpring = SpringMotion(Motion.density, at: Double(Density.initial))
  /// Past the nearest level the fingers keep zooming into the photo, this much larger, around `beyondAt`; let go, it goes
  /// back to the nearest level.
  private var beyond = 1.0
  private var beyondAt = CGPoint.zero
  private var fingers = CGPoint.zero
  static let beyondMost = 4.0
  /// A tap's zoom across several levels: only the level it leaves and the one it goes to are drawn. Those between have no
  /// pictures yet, and each showed for a frame as a white flash.
  private var jump: (from: Int, to: Int)?
  /// How much of the level it leaves still covers the other, 0 to 1.
  private var jumpCover = 1.0

  private func tick() {
    let r = Int(zoom.rounded())
    if r != lastTick {
      lastTick = r
      Haptics.shared.play(.tick)
    }
  }

  /// Back at the top of the list, the first row starts at the edge again. A fade, and only when nothing moves.
  private func straighten() {
    guard leads[settled] != 0, !zooming, let old = levels[settled] else { return }
    leads[settled] = 0
    layouts[settled] = grid.starting(at: 0)
    levels[settled] = nil
    applySize()
    old.zPosition = 3
    covering += 1
    render()
    leave(old, for: settled, since: CACurrentMediaTime(), from: nil)
  }

  /// In a pinch the first row's top is at `y` on screen: the banner rides on it, and the page hears how far up that is.
  private func lifted(_ y: Double) {
    banner?.transform = CGAffineTransform(translationX: 0, y: y - bannerHeight - (head - offset))
    onPinchScroll(padTop - y)
  }

  func beginZoom(_ p: CGPoint) {
    straightenShift()
    if shift != 0 { setOffset(offset, clamp: false) }
    scroll.setContentOffset(scroll.contentOffset, animated: false)
    scroll.isScrollEnabled = false
    toTopping = false
    thumbs.prepare([])
    if !zooming || pinch == nil {
      let i = grid.at(p.x, offset + p.y)
      var n = Pinch(
        anchor: index.key(i), position: i, y: grid.top(i) - offset + grid.cellHeight(i) / 2, fingerX: Double(p.x),
        topShowing: offset + head < grid.first + grid.pitch
      )
      for (l, want) in n.align(settled, layout).enumerated() where layout(l).lead != want {
        leads[l] = want
        layouts[l] = layout(l).starting(at: want)
        levels[l]?.clear()
        levels[l] = nil
      }
      pinch = n
      zooming = true
    }
    fingersOn = true
    fingers = p
    cellWant = Pinch.pitch(zoom, pitches) * beyond
  }

  @objc private func pinched(_ r: UIPinchGestureRecognizer) {
    switch r.state {
    case .began:
      unpress()
      if selection.sweeping {
        flip(selection.cancel())
        endSweep()
      }
      for g in [holder, sweeper, tapper] as [UIGestureRecognizer] {
        g.isEnabled = false
        g.isEnabled = true
      }
      jump = nil
      beginZoom(r.location(in: self))
    case .changed:
      guard zooming else { return }
      if r.numberOfTouches >= 2 { fingers = r.location(in: self) }
      pinchBy(Double(r.scale))
      r.scale = 1
    case .ended, .cancelled, .failed:
      guard zooming else { return }
      endPinch(Double(r.velocity))
    default: break
    }
  }

  func pinchBy(_ scale: Double) {
    wake()
    let nearest = layout(0).pitch
    cellWant = (cellWant * scale).clamped(layout(last).pitch * 0.94, nearest * GridView.beyondMost)
    // Past the nearest level: around where the fingers were as it went past.
    if cellWant > nearest && beyond == 1 { beyondAt = fingers }
    beyond = max(1, cellWant / nearest)
    zoom = Pinch.zoom(min(cellWant, nearest), pitches)
    tick()
    render()
  }

  /// Scale velocity becomes zoom velocity through the local slope.
  private func endPinch(_ velocity: Double) {
    let speed = Pinch.speed(velocity, zoom, pitches)
    settle(Pinch.target(zoom, speed), speed)
  }

  func settle(_ t: Int, _ v: Double) {
    if MotionPolicy.grid.reduced { beyond = 1 }
    if (abs(zoom - Double(t)) < 0.002 && beyond == 1) || MotionPolicy.grid.reduced { return finishZoom(t) }
    // Past the nearest level the fingers' speed is the photo's, not the levels': it does not swing the zoom about.
    zoomSpring.hold(at: zoom, speed: beyond > 1 ? 0 : v)
    zoomSpring.target = Double(t)
    fingersOn = false
    wake()
  }

  private func finishZoom(_ l: Int) {
    guard zooming, let p = pinch else { return }
    let was = levels, shown = jump.map { j in j.to == l ? 1 - jumpCover : jumpCover } ?? dissolve.shown(l)
    jump = nil
    zoom = Double(l)
    settled = l
    zooming = false
    fingersOn = false
    pinch = nil
    dissolve.end()
    if let keep = was[l], shown < 0.999 {
      for (k, x) in was where k != l {
        levels[k] = nil
        x.zPosition = 3
        x.opacity = Float(1 - shown)
        covering += 1
        leave(x, for: l, since: CACurrentMediaTime(), from: nil)
      }
      keep.opacity = 1
    }
    applySize()
    setOffset(grid.top(p.position) + grid.cellHeight(p.position) / 2 - p.y)
    // What follows the grid (a space's cover and shelf) follows it to where the pinch left it.
    onScroll(offset)
    scroll.isScrollEnabled = true
    tick()
    scrubber.reset()
    scrubber.moved()
    topKey = nil
    drawnAt = offset
    restAt = -1
    wake()
    render()
    accessChanged()
  }

  /// Outgoing densities still on top of the settled one.
  private var covering = 0

  private func leave(_ x: LevelLayer, for l: Int, since: Double, from: Double?) {
    let at = from ?? offset
    DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.zoomCheck) { [weak self] in
      guard let self else { return x.clear() }
      let t = CACurrentMediaTime() - since
      if t < GridTimes.zoomWaitSettled && !zooming && settled == l && abs(offset - at) < 2 && levels[l]?.ready == false {
        return leave(x, for: l, since: since, from: at)
      }
      covering -= 1
      let o = x.opacity
      x.opacity = 0
      x.add(LayerMotion.fade(from: o, GridTimes.zoomFade), forKey: "out")
      DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.zoomFade + 0.01) { x.clear() }
    }
  }

  /// Where a tap zooms to from a level whose photos are too small to open: the densest goes one level in (fifteen a row on
  /// a phone), and that one to three a row. Nil where a tap opens the photo.
  static func tapZooms(from l: Int) -> Int? {
    if l == Density.last { return Density.last - 1 }
    if l == Density.last - 1 { return 1 }
    return nil
  }

  /// By itself, for the state a person left behind and for tests.
  public func zoomTo(_ l: Int) {
    guard index.size > 0, bounds.width > 0, l != settled || zooming else { return }
    beginZoom(CGPoint(x: bounds.midX, y: bounds.height * 0.45))
    settle(l.clamped(0, last), 0)
  }

  /// At once: a restored density.
  public func start(at l: Int) {
    settled = l.clamped(0, last)
    lastTick = settled
    relayout()
  }

  // MARK: selection and touches

  public var scrubbing: Bool { scrubber.active }

  var selection = GridSelection()
  public var chosen: Set<RowKey> { selection.chosen }
  /// What carries a check.
  var ticked: Set<RowKey> { locked.isEmpty ? chosen : chosen.union(locked) }

  func tick(_ t: Tile, animated: Bool) {
    let isLocked = selection.locked.contains(t.key)
    t.select(isLocked || chosen.contains(t.key), animated: animated, isLocked ? .systemGray : look.accent, look.scale)
  }

  private var pulling = 0.0
  private var sweepPoint: CGPoint?
  private let tapper = UITapGestureRecognizer()
  private let holder = UILongPressGestureRecognizer()
  private let presser = UILongPressGestureRecognizer()
  private let sweeper = UIPanGestureRecognizer()
  private let pincher = UIPinchGestureRecognizer()
  private weak var pressedTile: Tile?

  /// Near an edge a drag scrolls, this fast at most.
  static let edge = 110.0, pull = 1500.0

  private func gestures() {
    tapper.addTarget(self, action: #selector(tapped))
    holder.addTarget(self, action: #selector(held))
    holder.minimumPressDuration = GridTimes.hold
    presser.addTarget(self, action: #selector(pressed))
    presser.minimumPressDuration = GridTimes.press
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

  public func gestureRecognizer(_ a: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith b: UIGestureRecognizer) -> Bool {
    // Never with a page's pinch to close: the grid's goes first (below).
    if a === pincher && Self.isPageClose(b) || b === pincher && Self.isPageClose(a) { return false }
    // A pinch may start after one finger already began to scroll, hold or sweep; it then takes over.
    if a === pincher || b === pincher { return true }
    return a === presser || b === presser
  }

  /// A page opened with the zoom transition closes on a pinch, which would take the grid's pinch for its own: over the photos it
  /// waits for the grid's to fail, so a pinch zooms the photos as on the timeline. The edges still go back.
  public func gestureRecognizer(_ a: UIGestureRecognizer, shouldBeRequiredToFailBy b: UIGestureRecognizer) -> Bool {
    a === pincher && Self.isPageClose(b)
  }

  /// Another view's pinch, or the system's zoom transition's own recognizer: on the page it opened, a
  /// `_UITransformGestureRecognizer` (iOS 26.5 and 27), which the names below once missed.
  private static func isPageClose(_ r: UIGestureRecognizer) -> Bool {
    if r is UIScreenEdgePanGestureRecognizer { return false }
    if r is UIPinchGestureRecognizer { return true }
    let name = NSStringFromClass(type(of: r))
    return ["Zoom", "Pinch", "Transform"].contains { name.contains($0) }
  }

  public override func gestureRecognizerShouldBegin(_ r: UIGestureRecognizer) -> Bool {
    guard index.size > 0 else { return false }
    if r === sweeper {
      // While selecting, a sideways drag sweeps over photos; up and down still scrolls.
      let v = sweeper.velocity(in: self)
      return !Fingers.several && (picking || !chosen.isEmpty) && abs(v.x) > abs(v.y) * 1.4 && hit(sweeper.location(in: self)) >= 0
    }
    if r === holder { return selectable && !zooming && !Fingers.several }
    return true
  }

  public func gestureRecognizer(_ r: UIGestureRecognizer, shouldReceive t: UITouch) -> Bool {
    // The banner answers its own taps and holds.
    if let b = banner, let v = t.view, v.isDescendant(of: b) { return r === pincher }
    return true
  }

  private func hit(_ p: CGPoint, exact: Bool = true) -> Int { grid.at(p.x, offset + p.y, exact: exact) }

  private func heading(_ p: CGPoint) -> Int {
    let g = grid, y = offset + p.y
    if g.flow || y < g.tops[0] { return -1 }
    let s = g.sectionAt(y), d = y - g.tops[s]
    if g.gaps && s == 0 { return -1 }
    return d > g.header * 0.25 && d < g.header ? s : -1
  }

  @objc private func pressed(_ r: UILongPressGestureRecognizer) {
    switch r.state {
    case .began:
      guard !zooming, !picking, let l = levels[settled], chosen.isEmpty else { return }
      let i = hit(r.location(in: self))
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
    guard !zooming, !Fingers.several else { return }
    let p = r.location(in: self), i = hit(p)
    if chosen.isEmpty, !picking, let to = GridView.tapZooms(from: settled) {
      // Too small to open, as in the system's Photos: a tap zooms in where it lands.
      Haptics.shared.play(.tick)
      beginZoom(p)
      if abs(to - settled) > 1 {
        jump = (settled, to)
        jumpCover = 1
      }
      settle(to, 0)
    } else if chosen.isEmpty, !picking {
      if i >= 0 { activate(i) }
    } else if i >= 0 {
      flip(selection.toggle(index.key(i)))
      Haptics.shared.play(.toggle)
    } else if heading(p) >= 0 {
      selectSection(heading(p))
    }
  }

  /// A tap on a photo: opens it, or while selecting takes it in or out.
  func activate(_ i: Int) {
    let k = index.key(i)
    if chosen.isEmpty, !picking {
      if let f = rect(k) { onOpen(k, f) }
    } else {
      flip(selection.toggle(k))
      Haptics.shared.play(.toggle)
    }
  }

  @objc private func held(_ r: UILongPressGestureRecognizer) {
    let p = r.location(in: self)
    switch r.state {
    case .began:
      unpress()
      let i = hit(p)
      if density.chips(settled), let k = levels[settled]?.label(at: p, offset) {
        // A chip selects its month or year, as a heading does its day.
        Haptics.shared.play(.longPress)
        selectSpan(grid.span(k))
      } else if i >= 0 {
        startSweep(i, on: true, p)
        Haptics.shared.play(.longPress)
        scroll.isScrollEnabled = false
      } else if heading(p) >= 0 {
        Haptics.shared.play(.longPress)
        selectSection(heading(p))
      }
    case .changed: if selection.sweeping { sweep(p) }
    default: endSweep()
    }
  }

  @objc private func swept(_ r: UIPanGestureRecognizer) {
    let p = r.location(in: self)
    switch r.state {
    case .began:
      let i = hit(p, exact: false)
      startSweep(i, on: !chosen.contains(index.key(i)), p)
    case .changed: if selection.sweeping { sweep(p) }
    default: endSweep()
    }
  }

  private func startSweep(_ i: Int, on: Bool, _ p: CGPoint) {
    sweepPoint = p
    flip(selection.begin(i, on: on, index))
    Haptics.shared.play(.fastTick)
  }

  private func sweep(_ p: CGPoint) {
    let edge = GridView.edge
    sweepPoint = p
    pulling = p.y < edge ? -(edge - p.y) / edge : p.y > bounds.height - edge ? (p.y - bounds.height + edge) / edge : 0
    if pulling != 0 { wake() }
    sweepTo(hit(p, exact: false))
  }

  private func pullSelection(_ dt: Double) {
    guard let p = sweepPoint else { return }
    setOffset(offset + pulling * GridView.pull * dt)
    sweepTo(hit(p, exact: false))
  }

  private func endSweep() {
    selection.end()
    sweepPoint = nil
    pulling = 0
    if !zooming { scroll.isScrollEnabled = true }
  }

  private func sweepTo(_ i: Int) {
    guard i >= 0, let keys = selection.sweep(to: i, index) else { return }
    Haptics.shared.play(.fastTick)
    flip(keys)
  }

  /// What was selected or not any more, on screen and to whoever counts.
  func flip(_ keys: [RowKey]) {
    if !keys.isEmpty {
      let set = Set(keys)
      for l in levels.values {
        for t in l.tiles.values where set.contains(t.key) {
          tick(t, animated: true)
        }
      }
    }
    for l in levels.values { l.markAll() }
    onSelection(chosen.count)
  }

  func selectSection(_ s: Int) { selectSpan(grid.starts[s]..<grid.end(s)) }

  func selectSpan(_ r: Range<Int>) {
    flip(selection.toggle(r, index))
    Haptics.shared.play(.toggle)
  }

  public func clearSelection() { flip(selection.clear()) }

  public func selectAll() {
    selection.all(index)
    for l in levels.values { for t in l.tiles.values { tick(t, animated: true) } }
    flip([])
  }

  public func select(_ k: RowKey) { flip(selection.set(k, true)) }

  /// What was selected before, of what is still here.
  public func select(_ keys: some Sequence<RowKey>) {
    flip(keys.filter { index.find($0) != nil }.flatMap { selection.set($0, true) })
  }

  // MARK: flights

  public struct Copy {
    public let key: RowKey, rect: CGRect, corner: CGFloat, image: CGImage?, color: UInt32
  }

  /// Copies of the given photos as they stand on screen. At most 24, in reading order.
  public func copies(_ keys: Set<RowKey>) -> [Copy] {
    guard bounds.width > 0, index.size > 0 else { return [] }
    var out: [Copy] = []
    let a = max(0, grid.at(0, max(0, offset))), b = grid.at(bounds.width - 1, offset + bounds.height)
    for i in a...max(a, b) where keys.contains(index.key(i)) {
      let k = index.key(i)
      guard var r = rect(k) else { continue }
      if chosen.contains(k) { r = r.insetBy(dx: r.width * 0.07, dy: r.width * 0.07) }
      out.append(Copy(key: k, rect: r, corner: corner + 6, image: thumbs.best(k) ?? thumbs.placeholder(k), color: index.color(i)))
      if out.count == 24 { break }
    }
    return out
  }

  public func veil(_ keys: Set<RowKey>, _ on: Bool) {
    if on { veil.formUnion(keys) } else { veil.subtract(keys) }
    for l in levels.values {
      for t in l.tiles.values { t.isHidden = veiled(t.key) }
      l.markAll()
    }
  }

  // MARK: first content, one diagonal wave

  public func wave() {
    if MotionPolicy.grid.reduced { return }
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
    m.add(LayerMotion.wave("position.y", from: -h * 1.2, to: h * 1.2), forKey: "wave")
    CATransaction.commit()
  }

  // MARK: VoiceOver, in Access.swift

  var elements: [RowKey: PhotoElement] = [:]
  var headingElements: [Int: HeadingElement] = [:]
  var focusedKey: RowKey?
  var accessQueued = false
}

extension Tile {
  @MainActor func badgeIfNeeded(_ v: GridView) {
    if v.badges, index >= 0, index < v.index.size { badge(v.index.tile(index), v.details?.detail(key), v.badgeRules, v.look.scale) }
  }
}
#endif

