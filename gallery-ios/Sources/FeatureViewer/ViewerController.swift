#if canImport(UIKit)
import AVFoundation
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIKit
import UIMotion
import UITimeline

/// The photo open over its list.
public final class ViewerController: UIViewController, UIGestureRecognizerDelegate, ViewerStage {
  public let services: ViewerServices
  let surface: any ViewerSurface
  public private(set) var key: RowKey
  private let origin: CGRect?
  private let kind: ViewerSurfaceKind
  private let startsWithDetails: Bool
  /// It is gone from the screen.
  public var onClosed: (ViewerController) -> Void = { _ in }

  let backdrop = UIView()
  private(set) var pager: Pager!
  let flyer = UIView()
  private let flyImage = UIImageView(), flyOver = UIImageView()
  let chrome: Chrome
  let strip: Filmstrip
  let stackStrip: StackStrip
  let videoControls: VideoControls
  private let facts: DetailsModel
  /// Lists of details no page has now: made again for each opening, the first frame of the swipe would be late.
  private var spare: [PageDetails] = []
  private let text: DetailsText
  let detailsBars: DetailsBars
  private var link: CADisplayLink?
  private var last = 0.0
  private var index: TimelineIndex

  private(set) var flight = Flight()
  /// How far the page is scrolled into its details.
  private(set) var info = DetailsMotion(DetailsPage(window: 1, picture: 1))
  private(set) var controls = ViewerControls()
  private var opened = false, landed = false, closing = false, finished = false
  private var landings = 0
  private var stack: [ViewerRow] = []
  private var stackOf: RemoteId?
  private var stackTask: Task<Void, Never>?
  private var timers: [String: () -> Void] = [:]
  /// Live Text's readings of the photos seen while it is open, in memory only.
  let liveTextMemory = LiveTextMemory()

  /// For tests and slow recordings: seconds of the clock for a second of the motion.
  @_spi(Bench) public static var slowness = 1.0
  /// Instead of the system's setting.
  @_spi(Bench) public static var motion: MotionPolicy?
  private var policy: MotionPolicy { Self.motion ?? .system }

  /// `rect` is where the photo's tile is in the window; nil when it has none.
  public init(
    _ services: ViewerServices, over surface: any ViewerSurface, at key: RowKey, from rect: CGRect?,
    kind: ViewerSurfaceKind = .normal,
    details: Bool = false
  ) {
    self.services = services
    self.surface = surface
    self.key = key
    self.kind = kind
    origin = rect
    startsWithDetails = details
    index = surface.index
    chrome = Chrome(services.strings, services.items)
    strip = Filmstrip(services.strings)
    stackStrip = StackStrip(services.strings)
    videoControls = VideoControls(services.strings)
    detailsBars = DetailsBars(services.strings(S.back))
    facts = DetailsModel(services.library)
    text = DetailsText(services.strings)
    super.init(nibName: nil, bundle: nil)
    modalPresentationStyle = .overFullScreen
    modalPresentationCapturesStatusBarAppearance = true
  }

  required init?(coder: NSCoder) { nil }

  /// Only what the user chose hides it: zoom does not. Over open details it is always there, as they scroll beneath it.
  public override var prefersStatusBarHidden: Bool { opened && !closing && !controls.wanted && !controls.assisted && !info.isOpen }
  /// On its way home the grid's own comes back.
  public override var preferredStatusBarStyle: UIStatusBarStyle { closing ? .default : .lightContent }
  public override var preferredStatusBarUpdateAnimation: UIStatusBarAnimation { .fade }
  public override var prefersHomeIndicatorAutoHidden: Bool { !controls.visible }
  public override var canBecomeFirstResponder: Bool { true }

  /// What is open, to be open again.
  public var place: ViewerPlace { ViewerPlace(key: key, details: info.isOpen) }

  private var position: Int? { index.find(key) }
  var page: PhotoPage? { pager.page }
  private var rtl: Bool { view.effectiveUserInterfaceLayoutDirection == .rightToLeft }

  // MARK: building

  public override func viewDidLoad() {
    super.viewDidLoad()
    view.backgroundColor = .clear
    view.accessibilityViewIsModal = true
    backdrop.alpha = 0
    view.addSubview(backdrop)
    let services = services, thumbs = surface.thumbs, readings = liveTextMemory, locked = kind == .locked
    pager = Pager(index, at: key, rtl: rtl) { [weak self] k in
      let p = PhotoPage(k, services, thumbs)
      p.useLiveText(readings, lockedView: locked)
      p.onZoom = { [weak self, weak p] z in self?.zoomed(p, z) }
      p.onShape = { [weak self, weak p] in self?.shaped(p) }
      p.onRow = { [weak self, weak p] in self?.read(p) }
      self?.speak(p)
      return p
    }
    pager.onTurn = { [weak self] p in self?.turned(p) }
    pager.onSeen = { [weak self] p in
      // Swiped to before its turn came: a page never shows without its details while they are open.
      guard let self, info.isOpen, p !== page, p.details == nil else { return }
      details(of: p)
    }
    pager.onGone = { [weak self] p in self?.shut(p) }
    view.addSubview(pager)
    pager.isHidden = true
    flyer.clipsToBounds = true
    flyer.isUserInteractionEnabled = false
    flyer.layer.cornerCurve = .continuous
    flyer.isHidden = true
    for i in [flyImage, flyOver] {
      i.contentMode = .scaleAspectFill
      i.clipsToBounds = true
      i.preferredImageDynamicRange = services.settings().hdr ? .high : .standard
      flyer.addSubview(i)
    }
    view.addSubview(flyer)
    for v in [strip, stackStrip, videoControls, chrome] as [UIView] {
      v.alpha = 0
      view.addSubview(v)
    }
    detailsBars.back = { [weak self] in self?.openInfo(false) }
    view.addSubview(detailsBars)
    strip.rtl = rtl
    strip.pick = { [weak self] k in self?.turn(to: k, strip: false) }
    stackStrip.pick = { [weak self] n in self?.choose(n) }
    chrome.back = { [weak self] in self?.close() }
    chrome.info = { [weak self] in self?.showDetails() }
    chrome.perform = { [weak self] id in self?.perform(id, held: false) }
    chrome.held = { [weak self] id in self?.perform(id, held: true) }
    chrome.motion = { [weak self] in self?.toggleMotion() }
    videoControls.onUse = { [weak self] in self?.stayAWhile() }
    videoControls.onSound = { services.sound = $0 }
    facts.onFacts = { [weak self] in self?.update(strip: false) }
    surface.onChange = { [weak self] in self?.refresh() }
    gestures()
    let center = NotificationCenter.default
    center.addObserver(
      self, selector: #selector(assistanceChanged), name: UIAccessibility.voiceOverStatusDidChangeNotification, object: nil)
    center.addObserver(
      self, selector: #selector(assistanceChanged), name: UIAccessibility.switchControlStatusDidChangeNotification, object: nil)
    center.addObserver(self, selector: #selector(wentAway), name: UIApplication.willResignActiveNotification, object: nil)
    center.addObserver(self, selector: #selector(cameBack), name: UIApplication.didBecomeActiveNotification, object: nil)
    center.addObserver(self, selector: #selector(memory), name: UIApplication.didReceiveMemoryWarningNotification, object: nil)
    assistanceChanged()
    registerForTraitChanges([UITraitLayoutDirection.self]) { (c: ViewerController, _) in c.view.setNeedsLayout() }
  }

  var pan: UIPanGestureRecognizer!
  var edge: UIScreenEdgePanGestureRecognizer!
  private var catcher: UILongPressGestureRecognizer!
  private var tapper: UITapGestureRecognizer!

  private func gestures() {
    pan = UIPanGestureRecognizer(target: self, action: #selector(panned))
    pan.maximumNumberOfTouches = 1
    // Two fingers on a trackpad pull as one on the screen does.
    pan.allowedScrollTypesMask = .continuous
    edge = UIScreenEdgePanGestureRecognizer(target: self, action: #selector(edged))
    edge.edges = rtl ? .right : .left
    catcher = UILongPressGestureRecognizer(target: self, action: #selector(caught))
    catcher.minimumPressDuration = 0
    catcher.cancelsTouchesInView = false
    let two = UITapGestureRecognizer(target: self, action: #selector(doubled))
    two.numberOfTapsRequired = 2
    let one = UITapGestureRecognizer(target: self, action: #selector(single))
    one.require(toFail: two)
    tapper = one
    let hold = UILongPressGestureRecognizer(target: self, action: #selector(held))
    for r in [pan, edge, catcher, two, one, hold] as [UIGestureRecognizer] {
      r.delegate = self
      view.addGestureRecognizer(r)
    }
    pager.scroll.panGestureRecognizer.require(toFail: edge)
  }

  // MARK: layout

  private var sized = CGSize.zero
  public override func viewDidLayoutSubviews() {
    super.viewDidLayoutSubviews()
    let size = view.bounds.size
    backdrop.frame = view.bounds
    pager.rtl = rtl
    strip.rtl = rtl
    if edge.edges != (rtl ? .right : .left) { edge.edges = rtl ? .right : .left }
    let moved = pager.transform
    pager.transform = .identity
    pager.frame = view.bounds
    pager.layoutIfNeeded()
    pager.transform = moved
    fitInfo()
    let safe = view.safeAreaInsets
    chrome.frame = view.bounds
    chrome.place(safe)
    detailsBars.frame = view.bounds
    detailsBars.strip.frame = CGRect(x: 0, y: 0, width: size.width, height: safe.top)
    detailsBars.button.frame = chrome.convert(chrome.backButton.frame, to: view)
    for p in pager.pages.values { p.details?.keepClear(leading: rtl ? safe.right : safe.left, trailing: rtl ? safe.left : safe.right) }
    let stripTop = size.height - max(safe.bottom, 12) - 112
    strip.frame = CGRect(x: 0, y: stripTop, width: size.width, height: 46)
    let w = min(size.width - 40, 520)
    videoControls.frame = CGRect(x: (size.width - w) / 2, y: stripTop - 58, width: w, height: 46)
    placeStack()
    if sized != size {
      let old = sized
      sized = size
      if old != .zero { resized(from: old, to: size) }
    }
    if opened { placeLiveText(shown: controls.visible && !flight.isMoving) }
  }

  private func placeStack() {
    let over = videoControls.isHidden ? strip.frame.minY : videoControls.frame.minY
    stackStrip.frame = CGRect(x: 0, y: over - 60, width: view.bounds.width, height: 46)
  }

  public override func viewWillTransition(to size: CGSize, with coordinator: any UIViewControllerTransitionCoordinator) {
    super.viewWillTransition(to: size, with: coordinator)
    // A window that is resized by hand keeps its rows, and so does VoiceOver, which would lose its place in them.
    guard info.isUp, !coordinator.targetTransform.isIdentity, !UIAccessibility.isVoiceOverRunning else { return }
    let turned = pager.pages.values.compactMap { $0.details }
    for d in turned { d.hideRows(true) }
    coordinator.animate(alongsideTransition: nil) { _ in for d in turned { d.hideRows(false) } }
  }

  /// Turned, or another window size. What flies goes on from the same place of the new screen; the gesture that held it is over.
  private func resized(from old: CGSize, to new: CGSize) {
    flight.turn(from: old, to: new)
    if flight.phase == .opening { flight.retarget(full) }
    if flight.phase == .closing, let cell = home { flight.retarget(cell) }
    applyFlight()
    wake()
    endSooner()
  }

  /// Read to their end, the details may end sooner in another window. Their rows get their heights one after the other: the end is known
  /// once it stays where it was.
  private func endSooner(_ was: Double? = nil) {
    after(ViewerTimes.settle, "end") { [weak self] in
      guard let self, let d = page?.details, !d.isWriting, let last = d.last else { return }
      guard last == was else { return endSooner(last) }
      if info.at > last + 0.5 {
        showInfo(last)
      } else if !info.isMoving, !infoDrag, !d.isBusy {
        // It may have moved once more on its own, with nothing after it that would put it back.
        d.place(info.at)
      }
    }
  }

  // MARK: appearing

  public override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    // For the keys (keyCommands), a turn after the frame the opening draws: taking it reloads the keyboard's input views,
    // a third of that frame. Not once it is closing, gone, or under something presented.
    DispatchQueue.main.async { [weak self] in
      guard let self, self.view.window != nil, !self.closing, !self.finished, !self.isBeingDismissed,
        self.presentedViewController == nil else { return }
      self.becomeFirstResponder()
    }
    if link == nil {
      let l = CADisplayLink(target: Proxy(self), selector: #selector(Proxy.tick(_:)))
      l.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
      l.add(to: .main, forMode: .common)
      link = l
    }
    if !opened {
      opened = true
      hideBehind(true)
      open()
    } else {
      session?.release(.hidden)
    }
  }

  public override func viewWillDisappear(_ animated: Bool) {
    super.viewWillDisappear(animated)
    if presentedViewController != nil { session?.hold(.hidden) }
  }

  public override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    guard isBeingDismissed || finished else { return }
    end()
  }

  private final class Proxy {
    weak var v: ViewerController?
    init(_ v: ViewerController) { self.v = v }
    @MainActor @objc func tick(_ l: CADisplayLink) {
      guard let v else { return l.invalidate() }
      v.tick(l)
    }
  }

  private func wake() { link?.isPaused = false }

  // MARK: the flight

  /// Where the whole photo belongs.
  private var full: CGRect { page?.fit ?? view.bounds }
  /// Its tile now, here.
  private var home: CGRect? { surface.rect(key).map { view.convert($0, from: nil) } }

  private func applyFlight() {
    guard flight.isMoving else { return }
    let size = flight.size
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    flyer.bounds = CGRect(origin: .zero, size: size)
    flyer.center = flight.center
    flyImage.frame = flyer.bounds
    flyOver.frame = flyer.bounds
    for l in flyer.layer.sublayers ?? [] where l is AVPlayerLayer { l.frame = flyer.bounds }
    flyer.layer.cornerRadius = flight.corner
    backdrop.alpha = CGFloat(flight.dark)
    CATransaction.commit()
  }

  private func open() {
    surface.veil(key)
    update()
    if let i = position { controls.opened(video: index.tile(i).contains(.video) || page?.row?.isVideo == true) }
    guard let origin, !policy.reduced, page != nil else {
      backdrop.alpha = 1
      land()
      view.alpha = 0
      UIView.animate(withDuration: Motion.quick) { self.view.alpha = 1 }
      if self.origin == nil, !policy.reduced {
        // Nowhere to come from: it settles.
        pager.transform = CGAffineTransform(scaleX: ViewerShape.sourceless, y: ViewerShape.sourceless)
        Motion.photo.animator { self.pager.transform = .identity }.startAnimation()
      }
      return
    }
    pack()
    flight.put(view.convert(origin, from: nil), corner: Double(surface.corner), dark: 0)
    flight.open(to: full)
    surface.hold(true)
    applyFlight()
    flyer.isHidden = false
    showChrome(after: ViewerTimes.chromeAfter)
    wake()
  }

  /// What flies is what the page shows.
  private func pack() {
    guard let p = page else { return }
    flyOver.alpha = 0
    flyOver.image = nil
    flyImage.image = p.flying.image
    p.lend(to: flyer.layer)
  }

  /// A better picture came while it flies: it fades in over the square.
  private func shaped(_ p: PhotoPage?) {
    fitInfo()
    guard p === page, flight.phase == .opening else { return }
    flight.retarget(full)
    guard let better = p?.flying.image, flyImage.image !== better, flyOver.image == nil else { return }
    flyOver.image = better
    UIView.animate(withDuration: Motion.quick) { self.flyOver.alpha = 1 }
  }

  private func land() {
    landings += 1
    landed = true
    flight.rest()
    surface.hold(false)
    page?.takeBack()
    pager.isHidden = false
    flyer.isHidden = true
    pager.page?.wake()
    frontText()
    if landings == 1 {
      activate(after: 0)
      neighbors()
      if startsWithDetails { showDetails() }
      UIAccessibility.post(notification: .screenChanged, argument: page?.image)
    } else {
      session?.release(.hidden)
    }
    controls.away = false
    showChrome()
  }

  /// The photo leaves the pager and becomes a thing that flies.
  private func lift() {
    guard let p = page else { return }
    let r = p.stage.convert(p.stage.bounds, to: view)
    pack()
    flight.put(r, dark: Double(backdrop.alpha))
    flyer.isHidden = false
    pager.isHidden = true
  }

  public func close() { close(thrown: nil) }

  func close(thrown: CGVector?) {
    if closing { return }
    closing = true
    controls.away = true
    session?.hold(.hidden)
    showChrome()
    endWriting()
    surface.reveal(key)
    surface.veil(key)
    guard !policy.reduced, let cell = home else { return leaveWithoutTile() }
    // The details stay behind and fade, while the photo flies from where it is seen.
    let left = info.isUp ? page?.details?.snapshotView(afterScreenUpdates: false) : nil
    // Closed while they are on their way in, they are not all there.
    left?.alpha = page?.details?.alpha ?? 1
    if !flight.isMoving { lift() }
    if let left {
      view.insertSubview(left, belowSubview: flyer)
      UIView.animate(withDuration: Motion.quick, animations: { left.alpha = 0 }, completion: { _ in left.removeFromSuperview() })
    }
    shutInfo()
    surface.hold(true)
    flight.close(to: cell, corner: Double(surface.corner), thrown: thrown)
    // Where the page was scrolled to, and not where the last flight ended.
    applyFlight()
    wake()
  }

  /// No tile to fly to: smaller and gone. Reduced, only gone.
  private func leaveWithoutTile() {
    let reduced = policy.reduced
    flight.rest()
    if !reduced {
      let k = ViewerShape.sourceless
      Motion.photo.animator {
        self.pager.transform = self.pager.transform.scaledBy(x: k, y: k)
        self.flyer.transform = CGAffineTransform(scaleX: k, y: k)
      }.startAnimation()
    }
    UIView.animate(withDuration: Motion.quick, animations: { self.view.alpha = 0 }, completion: { _ in self.finish() })
  }

  private func finish() {
    guard !finished else { return }
    finished = true
    surface.veil(nil)
    surface.hold(false)
    let key = key
    if presentingViewController != nil {
      dismiss(animated: false) { [self] in
        end()
        surface.returned(to: key)
      }
    } else {
      end()
    }
  }

  /// What it was presented over, kept out of VoiceOver, Voice Control and Switch Control while it is up.
  private var behind: [(view: UIView, was: Bool)] = []

  /// Over the full screen the list stays in the window, beside the viewer's container rather than inside it, so the
  /// modal flag of the viewer's view does not reach it: without this its tiles, bar and scrubber come after the controls.
  /// A sheet it was opened from is hidden, and so is everything under that sheet.
  private func hideBehind(_ on: Bool) {
    if on {
      guard behind.isEmpty else { return }
      var under = presentingViewController
      while let c = under {
        if let v = c.viewIfLoaded {
          behind.append((v, v.accessibilityElementsHidden))
          v.accessibilityElementsHidden = true
        }
        under = c.presentingViewController
      }
    } else {
      for (v, was) in behind { v.accessibilityElementsHidden = was }
      behind = []
    }
    UIAccessibility.post(notification: .layoutChanged, argument: nil)
  }

  private var isOver = false
  private func end() {
    guard !isOver else { return }
    isOver = true
    hideBehind(false)
    link?.invalidate()
    link = nil
    timers.values.forEach { $0() }
    timers = [:]
    stackTask?.cancel()
    for p in pager.pages.values { p.rest() }
    surface.onChange = {}
    surface.veil(nil)
    surface.hold(false)
    onClosed(self)
  }

  private func tick(_ l: CADisplayLink) {
    let raw = min(0.04, max(0.004, l.timestamp - last))
    last = l.timestamp
    if step(raw / Self.slowness) == false { l.isPaused = true }
  }

  /// The next photo (or the one before), as a swipe brings it: the pages move to it and settle there.
  @_spi(Bench) public func benchTurn(forward: Bool = true) { pager?.turn(forward: forward) }

  /// The photo shown, zoomed to `scale` around its middle, as two fingers would.
  @_spi(Bench) public func benchZoom(_ scale: Double) { page?.zoom.setZoomScale(scale, animated: false) }

  /// False when nothing moves any more.
  @_spi(Bench) @discardableResult public func step(_ dt: Double) -> Bool {
    var more = false
    if flight.isFlying {
      if flight.phase == .closing {
        if let cell = home {
          flight.retarget(cell)
        } else if index.find(key) == nil || surface.index.find(key) == nil {
          // Its photo went while it was on its way.
          leaveWithoutTile()
          return info.isMoving
        }
      } else {
        flight.retarget(full)
      }
      let arrival = flight.step(dt)
      if arrival == nil {
        applyFlight()
        more = true
      } else {
        place(at: arrival)
      }
    }
    if info.isMoving {
      _ = info.step(dt, most: page?.details?.most ?? 0, reduced: policy.reduced)
      applyInfo()
      if !info.isMoving { page?.details?.followField() }
      more = true
    }
    return more
  }

  private func place(at arrival: Flight.Arrival?) {
    let r = flight.rect
    flyer.bounds = CGRect(origin: .zero, size: r.size)
    flyer.center = flight.center
    backdrop.alpha = CGFloat(flight.dark)
    if arrival == .home { finish() } else { land() }
  }

  // MARK: pages

  /// The list changed underneath: follow the photo, or close when nothing is left.
  public func refresh() {
    guard isViewLoaded, !finished else { return }
    let old = index, new = surface.index
    // Its order, and which one is on top.
    stackOf = nil
    guard new !== old else { return update(strip: false) }
    index = new
    let shown = page?.chosen?.ref.row
    switch Follow.after(key, old, new, shown: shown) {
    case .stay:
      pager.adopt(new)
      update(strip: false, list: true)
    case .turn(let to):
      if closing { return }
      cancelHand()
      // The same photo, listed for its stack now: it does not arrive, it is there.
      turn(to: to, arrive: to != shown, keepsStack: to == shown)
    case .close:
      if closing { return }
      cancelHand()
      closing = true
      leaveWithoutTile()
    }
  }

  /// A hand on a photo that is not there any more holds nothing.
  private func cancelHand() {
    for r in [pan, edge, catcher] as [UIGestureRecognizer] where r.state == .began || r.state == .changed {
      r.isEnabled = false
      r.isEnabled = true
    }
    if flight.isMoving {
      flight.rest()
      backdrop.alpha = 1
      land()
    }
  }

  private func turned(_ p: PhotoPage) {
    let old = key
    leave()
    key = p.key
    turnInfo(from: old)
    surface.veil(key)
    surface.reveal(key)
    stack = []
    stackOf = nil
    p.wake()
    frontText()
    activate(after: ViewerTimes.settle)
    neighbors()
    update()
  }

  private func leave() {
    endWriting()
    session?.close()
    for (k, p) in pager.pages where k != pager.key { p.rest() }
    videoControls.set(nil)
    motionOn = false
    controls.zoomed = false
    pager.scroll.isScrollEnabled = true
    timers.removeValue(forKey: "controls")?()
    timers.removeValue(forKey: "play")?()
  }

  func turn(to k: RowKey, strip: Bool = true, arrive: Bool = false, keepsStack: Bool = false) {
    guard k != key || arrive, index.find(k) != nil else { return }
    page?.stopMoving()
    let old = key, before = page
    leave()
    key = k
    pager.show(k, in: index)
    pager.layoutIfNeeded()
    if keepsStack, let before { page?.begin(as: before) }
    turnInfo(from: old)
    surface.veil(key)
    surface.reveal(key)
    if !keepsStack { stack = [] }
    stackOf = nil
    if landed, let p = page {
      p.wake()
      frontText()
      // A finger on the filmstrip passes many.
      activate(after: ViewerTimes.settle)
      neighbors()
      if arrive, !policy.reduced {
        p.layer.add(Motion.gentle.layer("transform.scale", from: 0.9, to: 1), forKey: "arrive")
        p.layer.add(LayerMotion.fade(from: 0, Motion.base), forKey: "in")
      }
    }
    update(strip: strip)
  }

  /// The photos beside it, when it has had its turn.
  private func neighbors() {
    after(ViewerTimes.neighbors, "neighbors") { [weak self] in
      guard let self, !closing else { return }
      for (k, p) in pager.pages where k != key { p.wake() }
      // Their details are made once nothing moves.
      guard info.isOpen else { return }
      if pager.isMoving || info.isMoving || page?.details?.isBusy == true { return neighbors() }
      for (k, p) in pager.pages where k != key { details(of: p) }
    }
  }

  private func after(_ seconds: Double, _ name: String, _ work: @escaping @MainActor () -> Void) {
    timers.removeValue(forKey: name)?()
    timers[name] = services.clock.after(seconds) { [weak self] in
      self?.timers[name] = nil
      work()
    }
  }

  private func read(_ p: PhotoPage?) {
    guard let p, p === page, opened else { return }
    update(strip: false)
    if p.shown?.isVideo == true, session == nil, landed, !closing, timers["play"] == nil { activate(after: 0) }
  }

  private var subject: ViewerSubject {
    let tile = position.map { index.tile($0) } ?? []
    let row = page?.row, shown = page?.shown
    return ViewerSubject(key: shown?.ref.row ?? key, row: row, shown: shown, context: services.context(shown, tile))
  }

  private func update(strip moveStrip: Bool = true, list: Bool = false) {
    guard let i = position, pager != nil else { return }
    let tint = UIColor.backdrop(index.snapshot.colors[i])
    UIView.animate(withDuration: backdrop.backgroundColor == nil ? 0 : Motion.base) { self.backdrop.backgroundColor = tint }
    let s = subject, shown = s.shown
    facts.show(shown)
    services.shown?(shown)
    var c = ChromeState()
    c.offline = services.isOffline()
    c.readOnly = services.isReadOnly()
    c.bars = ViewerBars(kind, s.context, readOnly: c.readOnly) { id in
      id == .action(.openInfo) || services.items.contains { $0.id == id && $0.shows(s) }
    }
    c.isOn = Set(services.items.filter { $0.isOn(s) }.map(\.id))
    for item in services.items { c.titles[item.id] = item.titled?(s) }
    let f = facts.row == shown ? facts.facts : nil
    if let shown {
      let m = DetailsText.moment(shown, f)
      // The details' style: the title is the first part of their date line.
      c.title = text.day(m)
      c.subtitle = [text.time(m), f?.city].compactMap { $0?.isEmpty == false ? $0 : nil }.joined(separator: DetailsText.separator)
      c.motion = shown.isMotion ? motionOn : nil
    } else {
      c.title = text.day(index.day(i))
    }
    chrome.set(c)
    strip.set(index, surface.thumbs, i, move: moveStrip || list, policy)
    loadStack()
    placeStack()
    setNeedsStatusBarAppearanceUpdate()
  }

  // MARK: the stack

  private func loadStack() {
    guard kind != .trash, let row = page?.row, let id = row.stack else {
      stack = []
      stackOf = nil
      stackStrip.set([], chosen: 0, surface.thumbs)
      return
    }
    showStack()
    guard stackOf != id else { return }
    stackOf = id
    stackTask?.cancel()
    let get = services.stack, rows = services.rows
    stackTask = Task { [weak self] in
      let found = await get(row)
      guard let self, !Task.isCancelled, stackOf == id else { return }
      found.forEach(rows.keep)
      stack = found
      page?.renew(found)
      update(strip: false)
    }
  }

  private func showStack() {
    let shown = page?.shown?.ref.row
    stackStrip.set(stack.map(\.ref.row), chosen: stack.firstIndex { $0.ref.row == shown } ?? 0, surface.thumbs)
  }

  private func choose(_ n: Int) {
    guard stack.indices.contains(n), let p = page, p.shown?.ref.row != stack[n].ref.row else { return }
    leave()
    p.choose(stack[n])
    Haptics.shared.play(.fastTick)
    activate(after: 0)
    update(strip: false)
  }

  // MARK: video and what moves

  var session: VideoSession? { page?.session }
  var motionOn = false

  /// Plays what is in front, if it plays by itself.
  private func activate(after seconds: Double) {
    page?.resumeMoving()
    // A video that plays on a television is not played here as well.
    guard !services.playsElsewhere() else { return }
    guard page?.shown?.isVideo == true || (page?.shown == nil && position.map { index.tile($0).contains(.video) } == true) else {
      return
    }
    after(max(seconds, 0.001), "play") { [weak self] in
      guard let self, let p = page, let row = p.shown, row.isVideo, p.session == nil, !closing else { return }
      let s = services.settings()
      let session = start(row, on: p, autoplay: s.autoplay, loops: s.loop)
      videoControls.set(session)
      placeStack()
      stayAWhile()
    }
  }

  private func start(_ row: ViewerRow, on p: PhotoPage, autoplay: Bool, loops: Bool) -> VideoSession {
    let player = services.player()
    let session = VideoSession(
      player, services.surroundings, clock: services.clock, autoplay: autoplay, loops: loops,
      sound: .starting(services.sound, services.settings()))
    p.attach(session, (player as? SystemPlayer)?.layer)
    if info.isOpen { session.hold(.details) }
    if flight.isMoving || presentedViewController != nil || UIApplication.shared.applicationState == .background {
      session.hold(.hidden)
    }
    let videos = services.videos
    Task { [weak session] in
      let video = await videos.video(row)
      guard let session else { return }
      if let video { session.load(video) } else { session.fail() }
    }
    return session
  }

  private func toggleMotion() {
    if motionOn { stopMotion() } else { playMotion() }
  }

  /// A photo's moving part, once, from the start.
  private func playMotion() {
    guard landed, !closing, let p = page, let row = p.shown, row.isMotion, !motionOn else { return }
    motionOn = true
    update(strip: false)
    guard let live = services.livePhoto, row.isDeviceLive, row.ref.device != nil, !row.isInCloud else {
      return playMotionVideo(row, p)
    }
    let k = traitCollection.displayScale, box = CGSize(width: view.bounds.width * k, height: view.bounds.height * k)
    Task { [weak self, weak p] in
      let photo = await live(row, box)
      guard let self, let p, p === page, motionOn, p.shown?.ref.row == row.ref.row else { return }
      if let photo { p.play(photo) { [weak self] in self?.stopMotion() } } else { playMotionVideo(row, p) }
    }
  }

  private func playMotionVideo(_ row: ViewerRow, _ p: PhotoPage) {
    let session = start(row, on: p, autoplay: true, loops: false)
    watchEnd(session)
  }

  private func watchEnd(_ s: VideoSession) {
    withObservationTracking {
      _ = s.status
    } onChange: { [weak self] in
      DispatchQueue.main.async {
        MainActor.assumeIsolated {
          guard let self, self.session === s, self.motionOn else { return }
          if s.status == .completed || s.status == .failed { self.stopMotion() } else { self.watchEnd(s) }
        }
      }
    }
  }

  private func stopMotion() {
    guard motionOn else { return }
    motionOn = false
    page?.stopMoving()
    update(strip: false)
  }

  // MARK: controls

  private func zoomed(_ p: PhotoPage?, _ z: Bool) {
    guard let p, p === page, landed else { return }
    speak(p)
    controls.zoomed = z
    pager.scroll.isScrollEnabled = !z
    showChrome()
  }

  /// How much of the controls is there while the page moves: gone when they are hidden, or they would lie on the details.
  private var beside: CGFloat { CGFloat(max(0, 1 - info.openness / ViewerControls.under)) }

  private func showChrome(after delay: Double = 0) {
    controls.details = info.openness
    let show = controls.visible && !services.isReadOnly() || controls.visible
    UIView.animate(withDuration: Motion.quick, delay: delay, options: [.beginFromCurrentState, .allowUserInteraction]) {
      for v in [self.chrome, self.strip, self.stackStrip, self.videoControls] as [UIView] { v.alpha = show ? self.beside : 0 }
    }
    for v in [chrome, strip, stackStrip, videoControls] as [UIView] {
      v.isUserInteractionEnabled = show
      v.accessibilityElementsHidden = !show
    }
    if show { stayAWhile() }
    placeLiveText(shown: show && !flight.isMoving)
    setNeedsStatusBarAppearanceUpdate()
    setNeedsUpdateOfHomeIndicatorAutoHidden()
  }

  /// Controls over a video that plays leave by themselves.
  private func stayAWhile() {
    guard session != nil, !motionOn, controls.visible else { return }
    after(ViewerTimes.controls, "controls") { [weak self] in
      guard let self else { return }
      controls.timedOut(playing: session?.plays == true && !strip.isMoving)
      showChrome()
    }
  }

  @objc private func assistanceChanged() {
    controls.assisted = UIAccessibility.isVoiceOverRunning || UIAccessibility.isSwitchControlRunning
    if opened { showChrome() }
  }

  @objc func wentAway() { session?.hold(.hidden) }
  @objc func cameBack() { if presentedViewController == nil, !flight.isMoving { session?.release(.hidden) } }
  @objc private func memory() {
    for p in pager.pages.values { p.release() }
    spare = []
    liveTextMemory.clear()
  }

  @objc func single(_ r: UITapGestureRecognizer) {
    guard landed, !closing, !flight.isMoving, !Fingers.several else { return }
    controls.details = info.openness
    let navigates = services.settings().tapToNavigate
    switch controls.tap(x: r.location(in: view).x, width: view.bounds.width, navigates: navigates, rtl: rtl) {
    case .nothing: break
    case .toggled: showChrome()
    case .closeDetails: openInfo(false)
    case .next: step(1, animated: false)
    case .previous: step(-1, animated: false)
    }
  }

  private func step(_ by: Int, animated: Bool) {
    guard landed, !closing, page?.zoomed != true else { return }
    _ = pager.step(by, animated: animated && !policy.reduced)
  }

  @objc func doubled(_ r: UITapGestureRecognizer) {
    guard landed, !closing, !info.isUp, let p = page else { return }
    p.toggleZoom(r.location(in: p), policy)
  }

  @objc func held(_ r: UILongPressGestureRecognizer) {
    guard landed, !closing, page?.shown?.isMotion == true else { return }
    if r.state == .began {
      Haptics.shared.play(.longPress)
      playMotion()
    } else if r.state == .ended || r.state == .cancelled {
      stopMotion()
    }
  }

  public func gestureRecognizer(_ r: UIGestureRecognizer, shouldReceive t: UITouch) -> Bool {
    if let v = t.view, [strip, stackStrip, videoControls].contains(where: { v.isDescendant(of: $0) }) { return false }
    // The list has its own touches. Its room above the details is the picture: a tap on it goes back there.
    if let d = details(under: t.view) {
      return r === edge || r === catcher && info.isMoving || r === tapper && d.isPicture(t.location(in: d))
    }
    if liveTextClaims(r, t) { return false }
    var v = t.view
    while let x = v {
      if x is UIControl { return false }
      v = x.superview
    }
    return true
  }

  public func gestureRecognizer(_ a: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith b: UIGestureRecognizer) -> Bool {
    a === catcher || b === catcher
  }

  public func gestureRecognizerShouldBegin(_ r: UIGestureRecognizer) -> Bool {
    if r === catcher { return flight.isFlying || info.isMoving }
    if r === edge { return landed && !closing && !flight.isMoving }
    guard r === pan else { return true }
    if flight.isMoving { return true }  // a finger on the flying photo takes it back
    let v = pan.velocity(in: view)
    // Over open details a trackpad's scrolling is the list's.
    if info.openness > 0.01 { return false }
    return landed && !closing && page?.zoomed != true && !pager.isSwiping && abs(v.y) > abs(v.x) * 1.1
  }

  // MARK: drag: down closes, up opens the details

  private var dragging = false, infoDrag = false
  private var startInfo = 0.0

  /// A finger on a photo that flies: it stays where it is, until the finger moves it or lets go.
  @objc func caught(_ r: UILongPressGestureRecognizer) {
    switch r.state {
    case .began:
      if flight.isFlying {
        grab()
      } else if info.isMoving {
        // It stands still under the finger at once, as a list does, and does not wait for it to move.
        info.hold()
        applyInfo()
      }
    case .ended, .cancelled:
      if let p = page, p.details != nil, !infoDrag, !info.isMoving, !flight.isMoving, p.details?.isBusy != true { release(p, 0) }
      // Dragging goes on with the pan, which tells its own end.
      if flight.phase == .held, !dragging { letGo(CGVector.zero) }
    default: break
    }
  }

  private func grab() {
    closing = false
    surface.hold(false)
    surface.veil(key)
    flight.hold()
    applyFlight()
    controls.away = true
    session?.hold(.hidden)
    showChrome()
  }

  private func letGo(_ v: CGVector) {
    flight.release(to: full, thrown: v)
    wake()
  }

  private func pull(_ t: CGPoint, _ pull: Double) {
    flight.pull(by: t, pull)
    applyFlight()
  }

  @objc func panned(_ r: UIPanGestureRecognizer) {
    let t = r.translation(in: view), v = r.velocity(in: view)
    let height = Double(view.bounds.height)
    switch r.state {
    case .began:
      if !flight.isMoving, v.y < 0, let p = page {
        infoDrag = true
        page?.details?.held()
        info.hold()
        startInfo = info.at
        details(of: p)
        session?.hold(.details)
        return
      }
      if !flight.isMoving { lift() }
      dragging = true
      grab()
    case .changed:
      if infoDrag {
        info.move(to: min(startInfo - Double(t.y), page?.details?.most ?? .infinity))
        applyInfo()
      } else if dragging {
        pull(t, Flight.pulled(Double(t.y), of: height))
      }
    case .ended, .cancelled, .failed:
      if infoDrag {
        infoDrag = false
        let was = info.isOpen
        if r.state != .ended {
          // The system took the touch away.
          info.go(open: false)
        } else if !info.letGo(-Double(v.y)) {
          info.run(-Double(v.y))
        }
        told(was)
        wake()
      } else if dragging {
        dragging = false
        // Commit on distance or speed.
        let far = Double(t.y) > height * Approved.Viewer.closeAt || Double(v.y) > Approved.Viewer.closeSpeed
        end(far && r.state == .ended, CGVector(dx: v.x, dy: v.y))
      }
    default: break
    }
  }

  /// Back, from the leading edge: what a pull down does, sideways.
  @objc func edged(_ r: UIScreenEdgePanGestureRecognizer) {
    let t = r.translation(in: view), v = r.velocity(in: view)
    let width = Double(view.bounds.width), along = Double(rtl ? -t.x : t.x), speed = Double(rtl ? -v.x : v.x)
    switch r.state {
    case .began:
      switch BackStep.next(zoomed: page?.zoomed == true, details: info.isOpen) {
      case .close:
        lift()
        dragging = true
        grab()
      default:
        back()
      }
    case .changed:
      guard dragging else { return }
      pull(t, min(max(along / width, 0), 1))
    case .ended, .cancelled, .failed:
      guard dragging else { return }
      dragging = false
      end(
        r.state == .ended && (along > width * ViewerShape.edgeAt || speed > Approved.Viewer.closeSpeed),
        CGVector(dx: v.x, dy: v.y))
    default: break
    }
  }

  private func end(_ commits: Bool, _ v: CGVector) {
    if commits {
      Haptics.shared.play(.end)
      close(thrown: v)
    } else {
      letGo(v)
    }
  }

  // MARK: details

  public func showDetails() {
    guard landed, !closing else { return }
    page?.unzoom(policy)
    openInfo(true)
  }

  /// Those of a page, made now if they are not there, and scrolled to where it stands.
  @discardableResult private func details(of p: PhotoPage) -> PageDetails {
    if let d = p.details { return d }
    let d = spare.popLast() ?? PageDetails(DetailsModel(services.library), p.stops) { [services, text] model, room, changed in
      DetailsView(
        model: model, text: text, more: services.details, editDate: services.editDate, shown: services.detailsShown, room: room,
        changed: changed
      ) { [weak self] in self?.openInfo(false) }
    }
    d.isReduced = policy.reduced
    d.begin(p.shown, p.stops)
    let safe = view.safeAreaInsets
    d.keepClear(leading: rtl ? safe.right : safe.left, trailing: rtl ? safe.left : safe.right)
    d.onScroll = { [weak self, weak p] y in if let self, let p, p === page { scrolled(p, y) } }
    d.onTouch = { [weak self, weak p] t in if let self, let p, p === page { touched(p, t) } }
    d.onShow = { [weak self, weak p] y in if let self, let p { if p === page { showInfo(y) } else { place(p) } } }
    for h in [d.ground, d.host] as [UIViewController] { addChild(h) }
    p.open(d)
    for h in [d.ground, d.host] as [UIViewController] { h.didMove(toParent: self) }
    if p === page {
      d.place(info.at)
      p.scrolled(info.at)
    } else {
      place(p)
    }
    offerPages()
    return d
  }

  /// A page beside the one in front: at its stop, or where it was left.
  private func place(_ p: PhotoPage) {
    // It may have been left with the keyboard under it, further up than its details go without one.
    let y = min(info.place(of: p.key, p.stops), p.details?.last ?? .infinity)
    p.details?.place(y)
    p.scrolled(y)
  }

  /// VoiceOver finds the photos, or while the details are open those of the one in front, and nothing of the pages beside it.
  private func offerPages() {
    for p in pager.pages.values {
      p.hidePicture(info.isOpen)
      p.details?.accessibilityElementsHidden = !info.isOpen || p !== page
    }
  }

  private func details(under v: UIView?) -> PageDetails? {
    var v = v
    while let x = v {
      if let d = x as? PageDetails { return d }
      v = x.superview
    }
    return nil
  }

  private func shut(_ p: PhotoPage) {
    guard let d = p.details else { return }
    // Taken away, a list may tell where it stands once more. That would close it again, and it would then be used for two pages.
    d.onScroll = { _ in }
    d.onTouch = { _ in }
    d.onShow = { _ in }
    for h in [d.ground, d.host] as [UIViewController] { h.willMove(toParent: nil) }
    p.closeDetails()
    for h in [d.ground, d.host] as [UIViewController] { h.removeFromParent() }
    if spare.count < 3 { spare.append(d) }
    p.scrolled(0)
    p.hidePicture(false)
  }

  /// What was written is saved with the photo it was written for, now: the list may be gone before its field hears that it lost the focus.
  private func endWriting() {
    let written = pager.pages.values.compactMap { $0.details }.filter { $0.isWriting }
    view.endEditing(true)
    // The keyboard may have corrected the last word just now.
    for d in written { d.update() }
    services.detailsLeft?()
  }

  private func openInfo(_ on: Bool) {
    guard let p = page else { return }
    if on { details(of: p) }
    p.details?.stop()
    let was = info.isOpen
    info.go(open: on)
    if policy.reduced { _ = info.step(0, most: 0, reduced: true) }
    told(was)
    applyInfo()
    wake()
  }

  /// It is known whether the page goes to its details or back to the picture, before it is there.
  private func told(_ was: Bool) {
    let on = info.isOpen
    if on {
      session?.hold(.details)
    } else {
      session?.release(.details)
      after(ViewerTimes.chromeBack, "chrome") { [weak self] in if let self, !closing { showChrome() } }
    }
    guard on != was else { return }
    if !on { endWriting() }
    offerPages()
    UIAccessibility.post(notification: .screenChanged, argument: on ? page?.details : page?.image)
    setNeedsStatusBarAppearanceUpdate()
    if on { neighbors() } else { for p in pager.pages.values where p !== page { shut(p) } }
  }

  private func applyInfo(list: Bool = true) {
    let seen = controls.visible
    controls.details = info.openness
    if seen != controls.visible { showChrome() }
    // Before it has landed they come with the photo (`open`).
    if landed, controls.visible, chrome.isUserInteractionEnabled {
      for v in [chrome, strip, stackStrip, videoControls] as [UIView] { v.alpha = beside }
    }
    detailsBars.show(info.openness)
    guard let p = page else { return }
    p.details?.isTaken = info.isMoving || infoDrag
    if list { p.details?.place(info.at) }
    p.scrolled(info.at)
    // Back at the picture they are gone.
    if !info.isUp, !info.isMoving, !infoDrag, p.details?.isBusy != true { shut(p) }
  }

  /// The list scrolled itself: under a finger, running out, or for VoiceOver and the keyboard.
  private func scrolled(_ p: PhotoPage, _ y: Double) {
    info.move(to: y)
    applyInfo(list: false)
    guard p.details?.isBusy != true else { return }
    // It does not stay between its stops.
    after(ViewerTimes.neighbors, "between") { [weak self, weak p] in
      guard let self, let p, p === page, !closing, !infoDrag, !info.isMoving, p.details?.isBusy == false else { return }
      if !info.shape.isOpen(info.at), info.at > 0 || info.isOpen { release(p, 0) }
    }
  }

  /// For the keyboard, unless a finger has the page.
  private func showInfo(_ y: Double) {
    guard info.isOpen, !infoDrag, let d = page?.details else { return }
    // The tap on the field itself may still count as a touch on the list.
    if d.isBusy { return after(ViewerTimes.neighbors, "field") { [weak self, weak d] in if let d, d === self?.page?.details { d.fitKeyboard() } } }
    info.show(y)
    if policy.reduced { _ = info.step(0, most: 0, reduced: true) }
    applyInfo()
    wake()
  }

  private func touched(_ p: PhotoPage, _ t: PageDetails.Touch) {
    switch t {
    case .down: info.hold()
    case .up(let speed): release(p, speed)
    }
  }

  private func release(_ p: PhotoPage, _ speed: Double) {
    let was = info.isOpen
    if info.letGo(speed) { p.details?.stop() }
    told(was)
    wake()
  }

  /// Another photo is in front: its details are open as well, or closed as well.
  private func turnInfo(from old: RowKey) {
    guard let p = page else { return }
    info.turn(from: old, to: p.key, p.stops)
    if info.isOpen {
      if let last = p.details?.last, info.at > last { info.move(to: last) }
      details(of: p)
    }
    // Left while it was still on its way.
    if let left = pager.pages[old], left !== p {
      if info.isOpen { place(left) } else { shut(left) }
    }
    offerPages()
    applyInfo()
  }

  /// The window, or the shape of a photo, is another.
  private func fitInfo() {
    guard let p = page, p.bounds.height > 0 else { return }
    for q in pager.pages.values where q !== p && q.details.map({ $0.page != q.stops }) == true {
      q.details?.page = q.stops
      place(q)
    }
    guard p.stops != info.shape else { return }
    info.fits(p.stops)
    p.details?.page = p.stops
    applyInfo()
  }

  /// At once, where nobody sees it: the photo flies.
  private func shutInfo() {
    guard info.isUp || page?.details != nil else { return }
    info.go(open: false)
    _ = info.step(0, most: 0, reduced: true)
    for p in pager.pages.values { shut(p) }
    session?.release(.details)
    applyInfo()
  }

  // MARK: back, keys, VoiceOver

  /// One step: zoom, details, viewer.
  public func back() {
    switch BackStep.next(zoomed: page?.zoomed == true, details: info.isOpen) {
    case .unzoom: page?.unzoom(policy)
    case .closeDetails: openInfo(false)
    case .close: close()
    }
  }

  public override func accessibilityPerformEscape() -> Bool {
    back()
    return true
  }

  public override func accessibilityPerformMagicTap() -> Bool {
    guard let s = session else { return false }
    s.toggle()
    return true
  }

  public override func accessibilityScroll(_ d: UIAccessibilityScrollDirection) -> Bool {
    let by: Int
    switch d {
    case .right: by = rtl ? 1 : -1
    case .left: by = rtl ? -1 : 1
    case .next: by = 1
    case .previous: by = -1
    default: return false
    }
    guard landed, !closing, let i = position, i + by >= 0, i + by < index.size else { return false }
    turn(to: index.key(i + by))
    UIAccessibility.post(notification: .pageScrolled, argument: page?.image.accessibilityLabel)
    return true
  }

  /// The actions of the photo itself: VoiceOver offers those of the element in focus, not of the controller around it.
  func speak(_ p: PhotoPage) {
    let s = services.strings
    func action(_ key: StringKey, _ act: @escaping (ViewerController) -> Bool) -> UIAccessibilityCustomAction {
      UIAccessibilityCustomAction(name: s(key)) { [weak self] _ in self.map(act) ?? false }
    }
    p.viewerActions = [
      action(S.memories_next_photo) { $0.accessibilityScroll(.next) },
      action(S.memories_previous_photo) { $0.accessibilityScroll(.previous) },
      action(p.zoomed ? S.viewer_zoom_out : S.viewer_zoom_in) { [weak p] v in
        guard let p, p === v.page, v.landed else { return false }
        p.toggleZoom(CGPoint(x: p.bounds.midX, y: p.bounds.midY), v.policy)
        return true
      },
      action(S.details) { v in
        v.showDetails()
        return v.info.isOpen
      },
      action(S.close) { v in
        v.close()
        return true
      },
    ]
  }

  public override var keyCommands: [UIKeyCommand]? {
    func key(_ input: String, _ action: Selector) -> UIKeyCommand {
      let c = UIKeyCommand(input: input, modifierFlags: [], action: action)
      c.wantsPriorityOverSystemBehavior = true
      return c
    }
    return [
      key(UIKeyCommand.inputLeftArrow, #selector(leftKey)), key(UIKeyCommand.inputRightArrow, #selector(rightKey)),
      key(UIKeyCommand.inputUpArrow, #selector(upKey)), key(UIKeyCommand.inputDownArrow, #selector(downKey)),
      key(UIKeyCommand.inputEscape, #selector(escapeKey)), key(" ", #selector(spaceKey))
    ]
  }

  @objc func leftKey() { step(rtl ? 1 : -1, animated: true) }
  @objc func rightKey() { step(rtl ? -1 : 1, animated: true) }
  @objc func upKey() { showDetails() }
  @objc func downKey() { back() }
  @objc func escapeKey() { back() }
  @objc func spaceKey() {
    guard landed, !closing else { return }
    if page?.shown?.isMotion == true {
      toggleMotion()
    } else if let s = session {
      s.toggle()
      stayAWhile()
    } else {
      controls.show(!controls.wanted)
      showChrome()
    }
  }

  // MARK: actions

  private func perform(_ id: ViewerItemID, held: Bool) {
    guard landed, !closing, let item = services.items.first(where: { $0.id == id }) else { return }
    if held { item.held?(subject, self) } else { item.perform(subject, self) }
  }

  public func send(to id: ViewerItemID) {
    guard !policy.reduced, let p = page, let b = chrome.button(id) else { return }
    let r = p.stage.convert(p.stage.bounds, to: view)
    let copy = CALayer()
    copy.frame = r
    copy.contents = p.image.image?.cgImage
    copy.contentsGravity = .resizeAspectFill
    copy.masksToBounds = true
    view.layer.addSublayer(copy)
    CATransaction.begin()
    CATransaction.setCompletionBlock { copy.removeFromSuperlayer() }
    let to = b.convert(CGPoint(x: b.bounds.midX, y: b.bounds.midY), to: view)
    copy.add(LayerMotion.send(from: copy.position, to: to), forKey: "send")
    CATransaction.commit()
  }

  public func celebrate() {
    guard !policy.reduced, let b = chrome.button(.favorite) else { return }
    b.layer.add(Motion.bouncy.layer("transform.scale", from: 0.6, to: 1), forKey: "pop")
    let c = b.convert(CGPoint(x: b.bounds.midX, y: b.bounds.midY), to: view)
    for k in 0..<7 {
      let heart = UIImageView(image: UIImage(systemName: "heart.fill"))
      heart.tintColor = .systemPink
      heart.center = c
      view.addSubview(heart)
      let a = -CGFloat.pi / 2 + (CGFloat(k) - 3) * 0.32, d = CGFloat.random(in: 60...120)
      CATransaction.begin()
      CATransaction.setCompletionBlock { heart.removeFromSuperview() }
      heart.layer.add(
        LayerMotion.heart(to: CGPoint(x: c.x + cos(a) * d, y: c.y + sin(a) * d), turn: .random(in: -0.6...0.6)), forKey: "fly")
      CATransaction.commit()
    }
  }
}

/// Presents the viewer over whatever is on screen.
@MainActor public enum ViewerPresenter {
  public static func present(_ viewer: ViewerController, in window: UIWindow) {
    var top = window.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    top?.present(viewer, animated: false)
  }
}
#endif
