import AVFoundation
import SwiftUI
import UIKit

struct ViewerHost: UIViewControllerRepresentable {
  let app: Model, open: Open
  func makeUIViewController(context: Context) -> ViewerController { ViewerController(app, open) }
  func updateUIViewController(_ c: ViewerController, context: Context) { c.refresh() }
}

/// One photo, zoomable. The pager holds these.
final class PhotoPage: UIViewController, UIScrollViewDelegate {
  let uid: Int
  let src: Int
  let fx: Fx
  private let app: Model
  let zoom = UIScrollView()
  let image = UIImageView()
  private var player: AVQueuePlayer?
  private var looper: AVPlayerLooper?
  private var video: AVPlayerLayer?
  private let note = UILabel()
  var onZoom: (Bool) -> Void = { _ in }
  var shown: Int { frame < 0 ? src : fx.burst[frame] }
  var frame = -1 { didSet { if frame != oldValue { load(true) } } }

  init(_ app: Model, _ s: SurfaceState, _ i: Int) {
    self.app = app
    uid = s.lib.uid(i)
    src = s.lib.src(i)
    fx = s.lib.fx(i)
    super.init(nibName: nil, bundle: nil)
  }

  required init?(coder: NSCoder) { fatalError() }

  private var held: Int { Proto.shared.mode == .offline ? app.store.held(uid) : 3 }

  override func viewDidLoad() {
    super.viewDidLoad()
    zoom.delegate = self
    zoom.maximumZoomScale = 5
    zoom.showsHorizontalScrollIndicator = false
    zoom.showsVerticalScrollIndicator = false
    zoom.contentInsetAdjustmentBehavior = .never
    zoom.decelerationRate = .fast
    view.addSubview(zoom)
    image.contentMode = .scaleAspectFill
    image.clipsToBounds = true
    image.preferredImageDynamicRange = .high
    zoom.addSubview(image)
    note.font = .preferredFont(forTextStyle: .footnote)
    note.textColor = .white.withAlphaComponent(0.8)
    note.text = "Full size not on this iPhone"
    note.isHidden = held == 3
    note.sizeToFit()
    view.addSubview(note)
    image.image = (app.thumbs.best(uid) ?? Hashes.get(src)).map { UIImage(cgImage: $0) }
    image.isAccessibilityElement = true
    image.accessibilityLabel = [fx.video ? "Video" : "Photo", fx.city, fx.desc].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
  }

  /// Where the whole photo sits in a box.
  static func fit(_ ratio: CGFloat, _ b: CGRect) -> CGRect {
    let w = ratio > b.width / b.height ? b.width : b.height * ratio, h = w / ratio
    return CGRect(x: b.midX - w / 2, y: b.midY - h / 2, width: w, height: h)
  }

  private var sized = CGSize.zero
  override func viewDidLayoutSubviews() {
    super.viewDidLayoutSubviews()
    if sized == view.bounds.size { return }
    sized = view.bounds.size
    zoom.zoomScale = 1
    zoom.frame = view.bounds
    image.frame = PhotoPage.fit(fx.ratio, view.bounds)
    zoom.contentSize = view.bounds.size
    note.center = CGPoint(x: view.bounds.midX, y: image.frame.maxY + 18)
    video?.frame = image.bounds
  }

  private var loaded = -1
  func load(_ dissolve: Bool = true) {
    let k = shown
    if loaded == k { return }
    let h = held
    Task { @MainActor [weak self] in
      let img = await Task.detached(priority: .userInitiated) {
        switch h {
        case 3: Fixtures.image(Fixtures.url(k, big: true), short: 1440)
        case 2: Fixtures.image(Fixtures.url(k, big: true), short: 560)
        case 1: Fixtures.image(Fixtures.url(k, big: false), short: 320)
        default: Fixtures.photos[k].hash.flatMap { ThumbHash.decode($0, 32) }
        }
      }.value
      guard let self, let img, shown == k else { return }
      loaded = k
      if dissolve {
        let t = CATransition()
        t.type = .fade
        t.duration = Motion.quick
        image.layer.add(t, forKey: "fade")
      }
      image.image = UIImage(cgImage: img)
    }
  }

  func play() {
    guard fx.video, held >= 2, player == nil else { return }
    start(loop: true)
  }

  private func start(loop: Bool) {
    let url = Fixtures.clip(src)
    guard FileManager.default.fileExists(atPath: url.path) else { return }
    let p = AVQueuePlayer()
    p.isMuted = true
    looper = AVPlayerLooper(player: p, templateItem: AVPlayerItem(url: url))
    let l = AVPlayerLayer(player: p)
    l.videoGravity = .resizeAspectFill
    l.frame = image.bounds
    image.layer.addSublayer(l)
    l.add(fadeIn(from: 0, Motion.quick), forKey: "in")
    player = p
    video = l
    p.play()
  }

  func stop() {
    player?.pause()
    player = nil
    looper = nil
    video?.removeFromSuperlayer()
    video = nil
  }

  /// Motion photo: still, video while held, still again.
  func holdMotion(_ on: Bool) {
    if on && fx.motion { Haptics.longPress(); start(loop: true) } else if fx.motion { stop() }
  }

  func viewForZooming(in s: UIScrollView) -> UIView? { image }

  func scrollViewDidZoom(_ s: UIScrollView) {
    let b = s.bounds.size, f = image.frame
    s.contentInset = UIEdgeInsets(top: max(0, (b.height - f.height) / 2), left: max(0, (b.width - f.width) / 2), bottom: 0, right: 0)
    s.contentSize = f.size
    if image.frame.origin != .zero { image.frame.origin = .zero }
    onZoom(s.zoomScale > 1.01)
  }

  func scrollViewDidEndZooming(_ s: UIScrollView, with v: UIView?, atScale: CGFloat) {
    if s.zoomScale <= 1.01 { recenter() }
  }

  private func recenter() {
    zoom.contentInset = .zero
    zoom.contentSize = view.bounds.size
    zoom.contentOffset = .zero
    image.frame = PhotoPage.fit(fx.ratio, view.bounds)
  }

  var zoomed: Bool { zoom.zoomScale > 1.01 }

  func toggleZoom(_ p: CGPoint) {
    if zoomed {
      UIView.animate(springDuration: 0.35, bounce: 0.1) { self.zoom.setZoomScale(1, animated: false); self.recenter() }
      onZoom(false)
      return
    }
    let f = image.frame
    let s = max(2.5, max(view.bounds.width / f.width, view.bounds.height / f.height))
    let q = CGPoint(x: (p.x - f.minX).clamped(0, f.width), y: (p.y - f.minY).clamped(0, f.height))
    let w = view.bounds.width / s, h = view.bounds.height / s
    zoom.contentSize = f.size
    image.frame.origin = .zero
    zoom.zoom(to: CGRect(x: q.x - w / 2, y: q.y - h / 2, width: w, height: h), animated: !Policy.reduced)
  }
}

final class ViewerController: UIViewController, UIPageViewControllerDataSource, UIPageViewControllerDelegate, UIGestureRecognizerDelegate {
  private let app: Model
  private let s: SurfaceState
  private var uid: Int
  private let origin: CGRect?
  private let backdrop = UIView()
  private let pager = UIPageViewController(transitionStyle: .scroll, navigationOrientation: .horizontal, options: [.interPageSpacing: 16])
  private let flyer = UIView()
  private let flyImage = UIImageView()
  private let chrome = Chrome()
  private let strip = Filmstrip()
  private let stackStrip = UIStackView()
  private var details: UIHostingController<DetailsView>?
  private var link: CADisplayLink?
  private var last = 0.0

  // The flight: where the photo is, as five springs that can be caught at any time.
  private var cx = Spring1(Motion.flight), cy = Spring1(Motion.flight), fw = Spring1(Motion.flight), fh = Spring1(Motion.flight)
  private var round = Spring1(Motion.flight), dark = Spring1(Motion.flight)
  private var info = Spring1(Motion.photo)
  private var flying = false, closing = false, landed = false
  private var chromeOn = true

  init(_ app: Model, _ o: Open) {
    self.app = app
    s = o.state
    uid = o.uid
    origin = o.rect
    super.init(nibName: nil, bundle: nil)
  }

  required init?(coder: NSCoder) { fatalError() }

  override var prefersStatusBarHidden: Bool { !chromeOn }
  override func accessibilityPerformEscape() -> Bool {
    close()
    return true
  }

  private var index: Int { s.lib.find(uid) }
  private var page: PhotoPage? { pager.viewControllers?.first as? PhotoPage }

  override func viewDidLoad() {
    super.viewDidLoad()
    view.backgroundColor = .clear
    view.accessibilityViewIsModal = true
    backdrop.alpha = 0
    view.addSubview(backdrop)
    pager.dataSource = self
    pager.delegate = self
    addChild(pager)
    view.addSubview(pager.view)
    pager.didMove(toParent: self)
    pager.view.isHidden = true
    flyer.clipsToBounds = true
    flyer.isUserInteractionEnabled = false
    flyer.layer.cornerCurve = .continuous
    flyImage.contentMode = .scaleAspectFill
    flyer.addSubview(flyImage)
    view.addSubview(flyer)
    view.addSubview(strip)
    stackStrip.spacing = 6
    stackStrip.alignment = .center
    view.addSubview(stackStrip)
    view.addSubview(chrome)
    strip.pick = { [weak self] i in self?.turn(i) }
    chrome.back = { [weak self] in self?.close() }
    chrome.act = { [weak self] a in self?.act(a) }
    chrome.alpha = 0
    strip.alpha = 0
    stackStrip.alpha = 0

    let pan = UIPanGestureRecognizer(target: self, action: #selector(panned))
    pan.delegate = self
    pan.maximumNumberOfTouches = 1
    view.addGestureRecognizer(pan)
    self.pan = pan
    let two = UITapGestureRecognizer(target: self, action: #selector(doubled))
    two.numberOfTapsRequired = 2
    two.delegate = self
    view.addGestureRecognizer(two)
    let one = UITapGestureRecognizer(target: self, action: #selector(single))
    one.require(toFail: two)
    one.delegate = self
    view.addGestureRecognizer(one)
    let hold = UILongPressGestureRecognizer(target: self, action: #selector(held))
    hold.delegate = self
    view.addGestureRecognizer(hold)
    if let i = make(index) { pager.setViewControllers([i], direction: .forward, animated: false) }
    update()
  }

  private var pan: UIPanGestureRecognizer!

  override func viewDidLayoutSubviews() {
    super.viewDidLayoutSubviews()
    backdrop.frame = view.bounds
    let hidden = pager.view.transform
    pager.view.transform = .identity
    pager.view.frame = view.bounds
    pager.view.transform = hidden
    flyImage.frame = flyer.bounds
    let safe = view.safeAreaInsets
    chrome.frame = view.bounds
    chrome.place(safe)
    strip.frame = CGRect(x: 0, y: view.bounds.height - safe.bottom - 112, width: view.bounds.width, height: 46)
    layoutStack()
    layoutDetails()
    if landed && info.value > 0 { applyInfo() }
  }

  override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    guard link == nil else { return }
    let l = CADisplayLink(target: self, selector: #selector(tick))
    l.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
    l.add(to: .main, forMode: .common)
    link = l
    open()
  }

  override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    link?.invalidate()
    page?.stop()
    if s.view?.absent == uid { s.view?.absent = -1 }
  }

  /// The list changed underneath: follow the photo, or close when it is empty.
  func refresh() {
    guard isViewLoaded, !closing else { return }
    if index < 0 {
      if s.lib.size == 0 { finish() }
    }
    update()
  }

  // MARK: the flight

  private var full: CGRect { PhotoPage.fit(ratio, view.bounds) }
  private var ratio: CGFloat { index >= 0 ? s.lib.fx(index).ratio : 1 }

  private func set(_ r: CGRect, _ corner: Double) {
    cx.snap(r.midX)
    cy.snap(r.midY)
    fw.snap(r.width)
    fh.snap(r.height)
    round.snap(corner)
  }

  private func aim(_ r: CGRect, _ corner: Double, _ dim: Double) {
    for k in [\ViewerController.cx, \.cy, \.fw, \.fh, \.round, \.dark] as [ReferenceWritableKeyPath<ViewerController, Spring1>] { self[keyPath: k].tok = Motion.flight }
    cx.target = r.midX
    cy.target = r.midY
    fw.target = r.width
    fh.target = r.height
    round.target = corner
    dark.target = dim
  }

  private func applyFlight() {
    let w = max(4, fw.value), h = max(4, fh.value)
    flyer.bounds = CGRect(x: 0, y: 0, width: w, height: h)
    flyer.center = CGPoint(x: cx.value, y: cy.value)
    flyImage.frame = flyer.bounds
    flyer.layer.cornerRadius = CGFloat(max(0, min(round.value, min(w, h) / 2)))
    backdrop.alpha = CGFloat(dark.value.clamped(0, 1))
  }

  private func open() {
    s.view?.absent = uid
    let i = index
    // The whole photo, not the square in the grid, or the crop would jump on landing.
    let whole = Proto.shared.mode == .loading || (app.offline && app.store.held(uid) == 0) ? nil : Fixtures.image(Fixtures.url(s.lib.src(i), big: false), short: 400)
    flyImage.image = (whole ?? app.thumbs.best(uid) ?? Hashes.get(s.lib.src(i))).map { UIImage(cgImage: $0) }
    if whole != nil { page?.image.image = flyImage.image }
    if s.lib.fx(i).video { chromeOn = false } // videos open with their controls hidden
    if Policy.reduced || origin == nil {
      set(full, 0)
      dark.snap(1)
      applyFlight()
      land()
      view.alpha = 0
      UIView.animate(withDuration: Proto.shared.reducedKeepsFades || origin == nil ? Motion.quick : 0) { self.view.alpha = 1 }
      return
    }
    set(view.convert(origin!, from: nil), Double(s.view?.corner ?? 8))
    dark.snap(0)
    flying = true
    aim(full, 0, 1)
    showChrome(chromeOn, 0.1)
    applyFlight()
  }

  private func land() {
    flying = false
    landed = true
    pager.view.isHidden = false
    flyer.isHidden = true
    page?.load()
    page?.play()
    showChrome(chromeOn)
  }

  func close(_ v: CGPoint = .zero) {
    if closing { return }
    closing = true
    page?.stop()
    showChrome(false)
    let i = index
    if info.value > 0 { info.target = 0 }
    s.view?.reveal(i)
    s.view?.absent = uid
    let cell = s.mode == 2 ? s.view?.rect(i) : nil
    if Policy.reduced || cell == nil {
      UIView.animate(withDuration: Motion.quick, animations: {
        self.view.alpha = 0
        self.pager.view.transform = CGAffineTransform(scaleX: 0.92, y: 0.92)
      }, completion: { _ in self.finish() })
      return
    }
    if !flying { lift() }
    flying = true
    aim(view.convert(cell!, from: nil), Double(s.view?.corner ?? 8), 0)
    // The throw carries on while the tile pulls the photo home.
    cx.speed = Double(v.x)
    cy.speed = Double(v.y)
  }

  /// The photo leaves the pager and becomes a thing that flies.
  private func lift() {
    guard let p = page else { return }
    let r = p.image.convert(p.image.bounds, to: view)
    flyImage.image = p.image.image
    set(r, 0)
    dark.snap(Double(backdrop.alpha))
    flyer.isHidden = false
    pager.view.isHidden = true
    applyFlight()
  }

  private func finish() {
    s.view?.absent = -1
    app.viewerCovers = false
    app.viewer = nil
  }

  @objc private func tick(_ l: CADisplayLink) {
    let dt = min(0.04, max(0.004, l.timestamp - last))
    last = l.timestamp
    if flying && !dragging {
      // Every spring steps, so the order must not short-circuit.
      let a = cx.step(dt), b = cy.step(dt), c = fw.step(dt), d = fh.step(dt), e = round.step(dt), f = dark.step(dt)
      applyFlight()
      let near = abs(cx.value - cx.target) < 0.6 && abs(cy.value - cy.target) < 0.6 && abs(fw.value - fw.target) < 0.8 && abs(fh.value - fh.target) < 0.8 && abs(cx.speed) + abs(cy.speed) + abs(fw.speed) + abs(fh.speed) < 40
      if !(a || b || c || d || e || f) || near {
        if closing { finish() } else { land() }
      }
    }
    if !infoDrag && info.step(dt) { applyInfo() }
  }

  // MARK: pages

  private func make(_ i: Int) -> PhotoPage? {
    guard i >= 0, i < s.lib.size else { return nil }
    let p = PhotoPage(app, s, i)
    p.onZoom = { [weak self] z in
      guard let self, landed else { return }
      if z { showChrome(false) } else if chromeOn { showChrome(true) }
      setPaging(!z && info.value < 0.01)
    }
    return p
  }

  private func setPaging(_ on: Bool) {
    for v in pager.view.subviews { (v as? UIScrollView)?.isScrollEnabled = on }
  }

  func pageViewController(_ c: UIPageViewController, viewControllerBefore v: UIViewController) -> UIViewController? { neighbour(v, -1) }
  func pageViewController(_ c: UIPageViewController, viewControllerAfter v: UIViewController) -> UIViewController? { neighbour(v, 1) }

  private func neighbour(_ v: UIViewController, _ d: Int) -> UIViewController? {
    let i = s.lib.find((v as! PhotoPage).uid)
    let p = i < 0 ? nil : make(i + d)
    if let p { DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { p.load() } }
    return p
  }

  func pageViewController(_ c: UIPageViewController, didFinishAnimating f: Bool, previousViewControllers old: [UIViewController], transitionCompleted done: Bool) {
    guard done, let p = page else { return }
    for o in old { (o as? PhotoPage)?.stop() }
    turned(p)
  }

  private func turned(_ p: PhotoPage) {
    uid = p.uid
    s.view?.absent = uid
    s.view?.reveal(index)
    p.load()
    p.play()
    update()
  }

  private func turn(_ i: Int) {
    guard i != index, let p = make(i) else { return }
    page?.stop()
    pager.setViewControllers([p], direction: .forward, animated: false)
    uid = p.uid
    s.view?.absent = uid
    s.view?.reveal(i)
    p.load()
    p.play()
    update(strip: false)
  }

  private func update(strip moveStrip: Bool = true) {
    let i = index
    guard i >= 0 else { return }
    let c = HSV(s.lib.color[i])
    let tint = UIColor(hue: CGFloat(c.h / 6), saturation: CGFloat(c.s * 0.8), brightness: CGFloat(c.v * 0.28), alpha: 1)
    UIView.animate(withDuration: backdrop.backgroundColor == nil ? 0 : Motion.base) { self.backdrop.backgroundColor = tint }
    chrome.set(s.lib, i, s.surface, offline: app.offline)
    strip.set(s.lib, app.thumbs, i, move: moveStrip)
    let fx = s.lib.fx(i)
    stackStrip.arrangedSubviews.forEach { $0.removeFromSuperview() }
    if !fx.burst.isEmpty {
      for k in -1..<fx.burst.count {
        let b = UIButton(type: .custom)
        let img = UIImageView()
        img.contentMode = .scaleAspectFill
        img.clipsToBounds = true
        img.layer.cornerRadius = 9
        img.layer.cornerCurve = .continuous
        img.layer.borderColor = UIColor.white.cgColor
        img.layer.borderWidth = k == -1 ? 2 : 0
        img.image = Thumbs.square(k < 0 ? fx.k : fx.burst[k], 160).map { UIImage(cgImage: $0) }
        b.addSubview(img)
        b.frame = CGRect(x: 0, y: 0, width: 46, height: 46)
        img.frame = b.bounds
        b.widthAnchor.constraint(equalToConstant: 46).isActive = true
        b.heightAnchor.constraint(equalToConstant: 46).isActive = true
        b.accessibilityLabel = "Photo \(k + 2) of \(fx.burst.count + 1) in stack"
        b.addAction(UIAction { [weak self] _ in
          guard let self else { return }
          page?.frame = k
          Haptics.fastTick()
          for (n, v) in stackStrip.arrangedSubviews.enumerated() { (v.subviews.first)?.layer.borderWidth = n == k + 1 ? 2 : 0 }
        }, for: .touchUpInside)
        stackStrip.addArrangedSubview(b)
      }
    }
    layoutStack()
    details?.rootView = DetailsView(app: app, s: s, uid: uid)
  }

  private func layoutStack() {
    let n = CGFloat(stackStrip.arrangedSubviews.count)
    let w = n * 46 + max(0, n - 1) * 6
    stackStrip.frame = CGRect(x: (view.bounds.width - w) / 2, y: strip.frame.minY - 60, width: w, height: 46)
  }

  // MARK: chrome

  private func showChrome(_ on: Bool, _ delay: Double = 0) {
    let show = on && info.value < 0.4
    UIView.animate(withDuration: Motion.quick, delay: delay, options: [.beginFromCurrentState, .allowUserInteraction]) {
      for v in [self.chrome, self.strip, self.stackStrip] as [UIView] { v.alpha = show ? 1 : 0 }
    }
    chrome.isUserInteractionEnabled = show
    strip.isUserInteractionEnabled = show
    setNeedsStatusBarAppearanceUpdate()
  }

  @objc private func single(_ r: UITapGestureRecognizer) {
    guard landed, !closing, !Fingers.several else { return }
    if info.value > 0.5 {
      openInfo(false)
      return
    }
    if page?.zoomed == true { return }
    chromeOn.toggle()
    showChrome(chromeOn)
  }

  @objc private func doubled(_ r: UITapGestureRecognizer) {
    guard landed, !closing, info.value < 0.01, let p = page else { return }
    p.toggleZoom(r.location(in: p.view))
  }

  @objc private func held(_ r: UILongPressGestureRecognizer) {
    guard landed, !closing else { return }
    if r.state == .began { page?.holdMotion(true) } else if r.state == .ended || r.state == .cancelled { page?.holdMotion(false) }
  }

  func gestureRecognizer(_ r: UIGestureRecognizer, shouldReceive t: UITouch) -> Bool {
    if let v = t.view, v.isDescendant(of: strip) || v.isDescendant(of: stackStrip) { return false }
    if let d = details?.view, let v = t.view, v.isDescendant(of: d) { return r === pan }
    var v = t.view
    while let x = v {
      if x is UIControl { return false }
      v = x.superview
    }
    return true
  }

  func gestureRecognizer(_ a: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith b: UIGestureRecognizer) -> Bool {
    // The details list scrolls until it reaches its top; then the sheet follows.
    if a === pan, let sv = b.view as? UIScrollView, let d = details?.view, sv.isDescendant(of: d) { return true }
    return false
  }

  func gestureRecognizerShouldBegin(_ r: UIGestureRecognizer) -> Bool {
    guard r === pan else { return true }
    if flying { return true } // a finger on the flying photo takes it back
    let v = pan.velocity(in: view)
    return landed && page?.zoomed != true && abs(v.y) > abs(v.x) * 1.1
  }

  // MARK: drag: down closes, up opens the details

  private var dragging = false, infoDrag = false
  private var startC = CGPoint.zero, startS = CGSize.zero, startInfo = 0.0
  private var panelH: CGFloat { side ? view.bounds.height : view.bounds.height * 0.56 }
  private var side: Bool { view.bounds.width > view.bounds.height }
  private var panelW: CGFloat { side ? min(420, view.bounds.width * 0.42) : view.bounds.width }

  @objc private func panned(_ r: UIPanGestureRecognizer) {
    let t = r.translation(in: view), v = r.velocity(in: view)
    switch r.state {
    case .began:
      if !flying && (info.value > 0 || v.y < 0) {
        if let d = details?.view, info.value > 0.9, let sv = find(d), sv.contentOffset.y > 1, r.location(in: view).y > d.frame.minY { return }
        infoDrag = true
        startInfo = info.value
        buildDetails()
        return
      }
      if flying {
        closing = false
      } else { lift() }
      flying = true
      dragging = true
      page?.stop()
      for k in [\ViewerController.cx, \.cy, \.fw, \.fh, \.round, \.dark] as [ReferenceWritableKeyPath<ViewerController, Spring1>] { self[keyPath: k].speed = 0 }
      startC = CGPoint(x: cx.value, y: cy.value)
      startS = CGSize(width: fw.value, height: fh.value)
      showChrome(false)
      s.view?.absent = uid
    case .changed:
      if infoDrag {
        let was = info.value
        info.snap((startInfo - Double(t.y / (view.bounds.height * 0.45))).clamped(-0.04, 1.04))
        if (was < 0.35) != (info.value < 0.35) { Haptics.threshold() }
        applyInfo()
      } else if dragging {
        let pull = Double(max(0, t.y) / (view.bounds.height * 0.5)).clamped(0, 1)
        let k = 1 - 0.32 * pull
        cx.snap(startC.x + t.x)
        cy.snap(startC.y + t.y)
        fw.snap(startS.width * k)
        fh.snap(startS.height * k)
        round.snap(14 * min(1, pull * 3))
        dark.snap(min(dark.value, 1) * 0 + (1 - pull * 0.85))
        applyFlight()
      }
    case .ended, .cancelled:
      if infoDrag {
        infoDrag = false
        let on = v.y < -600 || (info.value > 0.35 && v.y < 600)
        info.speed = Double(-v.y / (view.bounds.height * 0.45))
        openInfo(on)
      } else if dragging {
        dragging = false
        // Commit on distance or speed.
        if r.state == .ended && (t.y > view.bounds.height * 0.12 || v.y > 900) {
          Haptics.end()
          closing = false
          close(v)
        } else {
          aim(full, 0, 1)
          cx.speed = Double(v.x)
          cy.speed = Double(v.y)
          for k in [\ViewerController.cx, \.cy, \.fw, \.fh] as [ReferenceWritableKeyPath<ViewerController, Spring1>] { self[keyPath: k].tok = Motion.recoil }
          closing = false
        }
      }
    default: break
    }
  }

  private func find(_ v: UIView) -> UIScrollView? {
    if let s = v as? UIScrollView { return s }
    for c in v.subviews { if let s = find(c) { return s } }
    return nil
  }

  // MARK: details

  private func buildDetails() {
    if details != nil { return }
    let h = UIHostingController(rootView: DetailsView(app: app, s: s, uid: uid))
    h.view.backgroundColor = .clear
    h.sizingOptions = []
    addChild(h)
    view.addSubview(h.view)
    h.didMove(toParent: self)
    details = h
    layoutDetails()
    applyInfo()
  }

  private func layoutDetails() {
    guard let d = details?.view else { return }
    d.transform = .identity
    d.frame = side ? CGRect(x: view.bounds.width - panelW, y: 0, width: panelW, height: view.bounds.height) : CGRect(x: 0, y: view.bounds.height - panelH, width: view.bounds.width, height: panelH)
    applyInfo()
  }

  private func openInfo(_ on: Bool) {
    buildDetails()
    info.tok = Motion.photo
    info.target = on ? 1 : 0
    if Policy.reduced { info.snap(info.target) }
    setPaging(!on)
    if !on && chromeOn { DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in if let self, !closing { showChrome(true) } } }
    applyInfo()
  }

  private func applyInfo() {
    let p = CGFloat(info.value)
    if p > 0.4 && chrome.alpha > 0 { showChrome(false) }
    if p <= 0.001 && info.target == 0 {
      pager.view.transform = .identity
      details?.view.transform = CGAffineTransform(translationX: 0, y: panelH * 1.1)
      return
    }
    let f = full
    if side {
      let room = view.bounds.width - panelW
      let k = 1 + (min(1, room / f.width) - 1) * p
      pager.view.transform = CGAffineTransform(translationX: -panelW / 2 * p, y: 0).scaledBy(x: k, y: k)
      details?.view.transform = CGAffineTransform(translationX: (1 - p) * panelW * 1.02, y: 0)
    } else {
      let room = view.bounds.height - panelH
      let k = 1 + (min(1, room / f.height) - 1) * p
      pager.view.transform = CGAffineTransform(translationX: 0, y: -panelH / 2 * p).scaledBy(x: k, y: k)
      details?.view.transform = CGAffineTransform(translationX: 0, y: (1 - p) * panelH * 1.05)
    }
  }

  // MARK: actions

  enum Act { case share, favorite, info, add, trash, archive, restore, erase, jump }

  private func act(_ a: Act) {
    let i = index
    guard i >= 0 else { return }
    switch a {
    case .share:
      let c = UIActivityViewController(activityItems: [Fixtures.url(s.lib.src(i), big: true)], applicationActivities: nil)
      c.popoverPresentationController?.sourceView = chrome.button(.share)
      present(c, animated: true)
    case .favorite:
      let on = !app.store.has(uid, Flags.favorite)
      app.favorite([uid])
      if on { hearts() }
      update()
    case .info: openInfo(true)
    case .add: app.picker = Picking(rows: [uid], from: s)
    case .trash: remove(.trash, "Moved to trash") { ($0 | Flags.trashed) & ~Flags.favorite }
    case .archive: remove(.trash, "Archived") { $0 | Flags.archived }
    case .restore: remove(.restore, "Restored") { $0 & ~Flags.trashed }
    case .erase: remove(.trash, "Deleted") { $0 | Flags.gone }
    case .jump:
      let at = app.photos.lib.find(uid)
      close()
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { [app] in
        app.tab = 0
        if at >= 0 { app.photos.view?.jump(at) }
      }
    }
  }

  /// A copy lifts, arcs into the button and is gone; the next photo settles underneath it.
  private func remove(_ to: Act, _ text: String, _ f: @escaping (Int) -> Int) {
    let i = index, u = uid, before = Int(app.store.flags[u])
    guard let p = page else { return }
    let r = p.image.convert(p.image.bounds, to: nil)
    let copy = TimelineView.Copy(uid: u, rect: r, corner: 0, image: p.image.image?.cgImage, color: s.lib.color[i])
    let b = chrome.button(to)
    let at = b.map { $0.convert(CGPoint(x: $0.bounds.midX, y: $0.bounds.midY), to: nil) }
    Flights.fly([copy], to: at, in: view) { Haptics.confirm() }
    app.change([u], f)
    app.say(text, cover: Int(app.store.src[u])) { [app] in
      app.store.flags[u] = Int32(before)
      app.store.touch()
      app.refreshAll()
    }
    guard s.lib.size > 0 else { return finish() }
    let n = min(i, s.lib.size - 1)
    guard s.lib.find(u) < 0, let q = make(n) else { return update() }
    pager.setViewControllers([q], direction: .forward, animated: false)
    turned(q)
    if !Policy.reduced {
      q.view.layer.add(spring("transform.scale", Motion.gentle, from: 0.9), forKey: "arrive")
      q.view.layer.add(fadeIn(from: 0, Motion.base), forKey: "in")
    }
  }

  private func hearts() {
    guard !Policy.reduced, let b = chrome.button(.favorite) else { return }
    b.layer.add(spring("transform.scale", Motion.bouncy, from: 0.6), forKey: "pop")
    let c = b.convert(CGPoint(x: b.bounds.midX, y: b.bounds.midY), to: view)
    for k in 0..<7 {
      let v = UIImageView(image: UIImage(systemName: "heart.fill"))
      v.tintColor = .systemPink
      v.center = c
      view.addSubview(v)
      let a = -CGFloat.pi / 2 + (CGFloat(k) - 3) * 0.32
      let d = CGFloat.random(in: 60...120)
      UIView.animate(withDuration: 0.78, delay: 0, options: .curveEaseOut, animations: {
        v.center = CGPoint(x: c.x + cos(a) * d, y: c.y + sin(a) * d)
        v.transform = CGAffineTransform(scaleX: 0.4, y: 0.4).rotated(by: .random(in: -0.6...0.6))
        v.alpha = 0
      }, completion: { _ in v.removeFromSuperview() })
    }
  }
}

/// The system's glass buttons around the photo.
final class Chrome: UIView {
  var back: () -> Void = {}
  var act: (ViewerController.Act) -> Void = { _ in }
  private let backButton = UIButton(configuration: .glass())
  private let menu = UIButton(configuration: .glass())
  private let title = UILabel(), sub = UILabel()
  private let titleGlass = UIVisualEffectView(effect: UIGlassEffect(style: .regular))
  private let bar = UIStackView()
  private var buttons: [ViewerController.Act: UIButton] = [:]
  private var kind: [ViewerController.Act] = []

  override init(frame: CGRect) {
    super.init(frame: frame)
    overrideUserInterfaceStyle = .dark
    backButton.configuration?.image = UIImage(systemName: "chevron.backward")
    backButton.accessibilityLabel = "Back"
    backButton.addAction(UIAction { [weak self] _ in self?.back() }, for: .touchUpInside)
    menu.configuration?.image = UIImage(systemName: "ellipsis")
    menu.accessibilityLabel = "More"
    menu.showsMenuAsPrimaryAction = true
    title.font = .systemFont(ofSize: 15, weight: .semibold)
    sub.font = .systemFont(ofSize: 12, weight: .medium)
    sub.textColor = .secondaryLabel
    for l in [title, sub] {
      l.textAlignment = .center
      titleGlass.contentView.addSubview(l)
    }
    titleGlass.cornerConfiguration = .capsule()
    for v in [backButton, menu, titleGlass] as [UIView] { addSubview(v) }
    bar.distribution = .equalSpacing
    addSubview(bar)
  }

  required init?(coder: NSCoder) { fatalError() }

  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool {
    isUserInteractionEnabled && subviews.contains { !$0.isHidden && $0.frame.contains(p) && $0 !== titleGlass }
  }

  func button(_ a: ViewerController.Act) -> UIButton? { buttons[a] }

  func set(_ lib: Library, _ i: Int, _ surface: Surface, offline: Bool) {
    let want: [ViewerController.Act] = surface == .trash ? [.restore, .info, .erase] : surface == .locked ? [.share, .info] : [.share, .favorite, .info, .add, .trash]
    if want != kind {
      kind = want
      bar.arrangedSubviews.forEach { $0.removeFromSuperview() }
      buttons = [:]
      let names: [ViewerController.Act: (String, String)] = [
        .share: ("square.and.arrow.up", "Share"), .favorite: ("heart", "Favorite"), .info: ("info.circle", "Details"), .add: ("plus.rectangle.on.rectangle", "Add to"),
        .trash: ("trash", "Move to trash"), .restore: ("arrow.uturn.backward", "Restore"), .erase: ("trash.slash", "Delete for good"),
      ]
      for a in want {
        let b = UIButton(configuration: .glass())
        b.configuration?.image = UIImage(systemName: names[a]!.0, withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold))
        b.accessibilityLabel = names[a]!.1
        b.addAction(UIAction { [weak self] _ in self?.act(a) }, for: .touchUpInside)
        b.widthAnchor.constraint(equalToConstant: 50).isActive = true
        b.heightAnchor.constraint(equalToConstant: 50).isActive = true
        b.configuration?.cornerStyle = .capsule
        bar.addArrangedSubview(b)
        buttons[a] = b
      }
    }
    let fav = lib.flags(i) & Flags.favorite != 0
    buttons[.favorite]?.configuration?.image = UIImage(systemName: fav ? "heart.fill" : "heart", withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold))
    buttons[.favorite]?.configuration?.baseForegroundColor = fav ? .systemPink : .white
    for a in [ViewerController.Act.favorite, .add, .trash, .restore, .erase] { buttons[a]?.isEnabled = !offline }
    let m = lib.minute(i)
    title.text = Day.long(Int(lib.day[i]))
    sub.text = [String(format: "%02d:%02d", m / 60, m % 60), lib.fx(i).city].compactMap { $0 }.joined(separator: "  ·  ")
    menu.menu = UIMenu(children: [
      UIAction(title: "View in Timeline", image: UIImage(systemName: "photo.on.rectangle.angled"), attributes: surface == .photos || surface == .trash || surface == .locked ? .hidden : []) { [weak self] _ in self?.act(.jump) },
      UIAction(title: "Archive", image: UIImage(systemName: "archivebox"), attributes: surface == .trash || surface == .locked ? .hidden : offline ? .disabled : []) { [weak self] _ in self?.act(.archive) },
      UIAction(title: "Details", image: UIImage(systemName: "info.circle")) { [weak self] _ in self?.act(.info) },
    ])
    place(safe)
  }

  private var safe = UIEdgeInsets.zero
  func place(_ s: UIEdgeInsets) {
    safe = s
    guard bounds.width > 0 else { return }
    let y = max(s.top, 12) + 2, left = max(16, s.left + 8), right = bounds.width - max(16, s.right + 8)
    backButton.frame = CGRect(x: left, y: y, width: 46, height: 46)
    menu.frame = CGRect(x: right - 46, y: y, width: 46, height: 46)
    title.sizeToFit()
    sub.sizeToFit()
    let w = min(bounds.width - 150, max(title.bounds.width, sub.bounds.width) + 34)
    titleGlass.frame = CGRect(x: bounds.midX - w / 2, y: y, width: w, height: 46)
    title.frame = CGRect(x: 12, y: 5, width: w - 24, height: 20)
    sub.frame = CGRect(x: 12, y: 24, width: w - 24, height: 16)
    let bw = min(bounds.width - 40, 420)
    bar.frame = CGRect(x: bounds.midX - bw / 2, y: bounds.height - max(s.bottom, 12) - 56, width: bw, height: 50)
  }
}

/// The neighbours of the open photo; the one in the middle grows.
final class Filmstrip: UIView, UICollectionViewDataSource, UICollectionViewDelegate {
  var pick: (Int) -> Void = { _ in }
  private var lib: Library?
  private var thumbs: Thumbs?
  private let layout = StripLayout()
  private lazy var list = UICollectionView(frame: .zero, collectionViewLayout: layout)
  private var current = -1

  override init(frame: CGRect) {
    super.init(frame: frame)
    list.backgroundColor = .clear
    list.showsHorizontalScrollIndicator = false
    list.dataSource = self
    list.delegate = self
    list.decelerationRate = .fast
    list.register(Cell.self, forCellWithReuseIdentifier: "c")
    list.contentInsetAdjustmentBehavior = .never
    addSubview(list)
  }

  required init?(coder: NSCoder) { fatalError() }

  override func layoutSubviews() {
    super.layoutSubviews()
    guard list.frame != bounds else { return }
    list.frame = bounds
    let side = bounds.width / 2 - StripLayout.pitch / 2
    list.contentInset = UIEdgeInsets(top: 0, left: side, bottom: 0, right: side)
    if current >= 0 { move(false) }
  }

  func set(_ l: Library, _ t: Thumbs, _ i: Int, move go: Bool) {
    thumbs = t
    let new = l !== lib
    lib = l
    if new { list.reloadData() }
    let animate = current >= 0 && !new && abs(i - current) < 12
    current = i
    if go && !list.isDragging && !list.isDecelerating { move(animate && !Policy.reduced) }
  }

  private func move(_ animated: Bool) {
    list.setContentOffset(CGPoint(x: CGFloat(current) * StripLayout.pitch - list.contentInset.left, y: 0), animated: animated)
  }

  func collectionView(_ c: UICollectionView, numberOfItemsInSection s: Int) -> Int { lib?.size ?? 0 }

  func collectionView(_ c: UICollectionView, cellForItemAt p: IndexPath) -> UICollectionViewCell {
    let x = c.dequeueReusableCell(withReuseIdentifier: "c", for: p) as! Cell
    if let lib, let thumbs {
      let u = lib.uid(p.item)
      x.contentView.backgroundColor = UIColor(rgb: lib.color[p.item])
      x.uid = u
      x.image.image = (thumbs.best(u) ?? Hashes.get(lib.src(p.item))).map { UIImage(cgImage: $0) }
      if thumbs.best(u) == nil {
        let src = lib.src(p.item)
        Task { @MainActor in
          let i = await Task.detached { Thumbs.square(src, 120) }.value
          if x.uid == u, let i { x.image.image = UIImage(cgImage: i) }
        }
      }
    }
    return x
  }

  func collectionView(_ c: UICollectionView, didSelectItemAt p: IndexPath) {
    current = p.item
    move(true)
    pick(p.item)
  }

  func scrollViewDidScroll(_ s: UIScrollView) {
    guard s.isDragging || s.isDecelerating, let lib else { return }
    let i = Int(((s.contentOffset.x + s.contentInset.left) / StripLayout.pitch).rounded()).clamped(0, lib.size - 1)
    if i != current {
      current = i
      Haptics.fastTick()
      pick(i)
    }
  }

  func scrollViewWillEndDragging(_ s: UIScrollView, withVelocity v: CGPoint, targetContentOffset t: UnsafeMutablePointer<CGPoint>) {
    let i = ((t.pointee.x + s.contentInset.left) / StripLayout.pitch).rounded()
    t.pointee.x = i * StripLayout.pitch - s.contentInset.left
  }

  final class Cell: UICollectionViewCell {
    let image = UIImageView()
    var uid = -1
    override init(frame: CGRect) {
      super.init(frame: frame)
      image.contentMode = .scaleAspectFill
      contentView.clipsToBounds = true
      contentView.layer.cornerRadius = 5
      contentView.layer.cornerCurve = .continuous
      contentView.addSubview(image)
    }

    required init?(coder: NSCoder) { fatalError() }
    override func layoutSubviews() {
      super.layoutSubviews()
      image.frame = contentView.bounds
    }
  }

  final class StripLayout: UICollectionViewLayout {
    static let pitch: CGFloat = 30
    private var n: Int { collectionView?.numberOfItems(inSection: 0) ?? 0 }
    override var collectionViewContentSize: CGSize { CGSize(width: CGFloat(n) * StripLayout.pitch, height: collectionView?.bounds.height ?? 0) }
    override func shouldInvalidateLayout(forBoundsChange b: CGRect) -> Bool { true }

    override func layoutAttributesForItem(at p: IndexPath) -> UICollectionViewLayoutAttributes? {
      guard let c = collectionView else { return nil }
      let a = UICollectionViewLayoutAttributes(forCellWith: p)
      let base = (CGFloat(p.item) + 0.5) * StripLayout.pitch
      let d = base - c.bounds.midX
      let k = min(1, abs(d) / StripLayout.pitch)
      a.bounds = CGRect(x: 0, y: 0, width: 27 + 13 * (1 - k), height: 38 + 8 * (1 - k))
      a.center = CGPoint(x: base + (d < 0 ? -1 : 1) * 11 * k, y: c.bounds.height / 2)
      return a
    }

    override func layoutAttributesForElements(in r: CGRect) -> [UICollectionViewLayoutAttributes]? {
      guard n > 0 else { return [] }
      let a = max(0, Int((r.minX - 40) / StripLayout.pitch)), b = min(n - 1, Int((r.maxX + 40) / StripLayout.pitch))
      if b < a { return [] }
      return (a...b).compactMap { layoutAttributesForItem(at: IndexPath(item: $0, section: 0)) }
    }
  }
}

struct DetailsView: View {
  let app: Model, s: SurfaceState, uid: Int

  var body: some View {
    let i = s.lib.find(uid)
    if i >= 0 {
      let fx = s.lib.fx(i), m = s.lib.minute(i)
      let space = Int(s.lib.store.space[uid])
      List {
        Section {
          VStack(alignment: .leading, spacing: 4) {
            Text("\(Day.plain(Int(s.lib.day[i]))), \(String(format: "%02d:%02d", m / 60, m % 60))").font(.title3.weight(.bold))
            if let c = fx.city { Text([c, fx.country].compactMap { $0 }.joined(separator: ", ")).foregroundStyle(.secondary) }
            if !fx.desc.isEmpty { Text(fx.desc).padding(.top, 4) }
          }
        }
        if !fx.people.isEmpty {
          Section("People") {
            ScrollView(.horizontal, showsIndicators: false) {
              HStack(spacing: 14) { ForEach(fx.people, id: \.self) { k in VStack { FaceImage(k: k).frame(width: 60, height: 60); Text(Fixtures.people[k].name).font(.caption) } } }
            }
          }
        }
        Section("Details") {
          if let c = fx.camera { row("camera", c, ([fx.lens].compactMap { $0 } + fx.shot).joined(separator: "  ·  ")) }
          row("photo", fx.file, "\(fx.w) × \(fx.h)  ·  \(fx.bytes.formatted(.byteCount(style: .file)))")
          row(app.store.has(uid, Flags.remote) ? "checkmark.icloud" : "icloud.slash", app.store.has(uid, Flags.remote) ? "Backed up" : "Not backed up yet", app.store.has(uid, Flags.local) ? "Also on this iPhone" : "Not on this iPhone")
          if space >= 0 { row("person.2", Fixtures.spaces[space].name, "Space") }
        }
      }
      .scrollContentBackground(.hidden)
      .contentMargins(.top, 22)
      .background(Color(.systemGroupedBackground))
      .overlay(alignment: .top) { Capsule().fill(.tertiary).frame(width: 36, height: 5).padding(.top, 7) }
      .clipShape(.rect(topLeadingRadius: 32, topTrailingRadius: 32, style: .continuous))
      .ignoresSafeArea()
    }
  }

  private func row(_ icon: String, _ a: String, _ b: String) -> some View {
    HStack(spacing: 14) {
      Image(systemName: icon).frame(width: 26).foregroundStyle(.tint)
      VStack(alignment: .leading) {
        Text(a).font(.body.weight(.medium))
        if !b.isEmpty { Text(b).font(.footnote).foregroundStyle(.secondary) }
      }
    }
  }
}

struct FaceImage: View {
  let k: Int
  @State private var img: CGImage?
  private static var cache: [Int: CGImage] = [:]
  var body: some View {
    ZStack {
      Circle().fill(.quaternary)
      if let i = img ?? FaceImage.cache[k] { Image(decorative: i, scale: 1).resizable().scaledToFill() }
    }
    .clipShape(.circle)
    .task {
      if FaceImage.cache[k] != nil { return }
      let i = await Task.detached { Fixtures.face(k) }.value
      FaceImage.cache[k] = i
      withAnimation(Policy.fade()) { img = i }
    }
  }
}
