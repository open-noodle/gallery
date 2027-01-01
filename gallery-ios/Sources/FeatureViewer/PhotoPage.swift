#if canImport(UIKit)
import AVFoundation
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import Observation
import PhotosUI
import UIKit
import UIMotion

/// One photo, zoomable. The pager holds the one in front and those beside it.
final class PhotoPage: UIView, UIScrollViewDelegate {
  let key: RowKey
  /// Of the list.
  private(set) var row: ViewerRow?
  /// Of a stack, the one chosen.
  private(set) var chosen: ViewerRow?
  var shown: ViewerRow? { chosen ?? row }

  /// The picture and what belongs to it, which moves up with the page.
  private let sheet = UIView()
  let zoom = UIScrollView()
  /// What is shown, in one box: the picture, and over it what moves.
  let stage = UIView()
  let image = UIImageView()
  private let note = UILabel()
  private let wheel = UIActivityIndicatorView(style: .medium)
  private let services: ViewerServices
  private let thumbs: Thumbs

  var onZoom: (Bool) -> Void = { _ in }
  /// Its shape became known, or another.
  var onShape: () -> Void = {}
  var onRow: () -> Void = {}

  private var ratio = 1.0
  private var loading: Task<Void, Never>?
  private var following: Task<Void, Never>?
  private var loaded: RowKey?
  private var file: PictureFile?
  private var fitted: CGImage?
  private var sharp: Task<Void, Never>?
  private var isSharp = false
  private var moving: Task<Void, Never>?
  private(set) var missing: PictureMissing?

  init(_ key: RowKey, _ services: ViewerServices, _ thumbs: Thumbs) {
    self.key = key
    self.services = services
    self.thumbs = thumbs
    row = services.rows.peek(key)
    super.init(frame: .zero)
    zoom.delegate = self
    zoom.maximumZoomScale = Approved.Viewer.zoom
    zoom.showsHorizontalScrollIndicator = false
    zoom.showsVerticalScrollIndicator = false
    zoom.contentInsetAdjustmentBehavior = .never
    zoom.decelerationRate = .fast
    zoom.isScrollEnabled = false
    zoom.scrollsToTop = false
    addSubview(sheet)
    sheet.addSubview(zoom)
    zoom.addSubview(stage)
    image.contentMode = .scaleAspectFill
    image.clipsToBounds = true
    image.preferredImageDynamicRange = services.settings().hdr ? .high : .standard
    stage.addSubview(image)
    note.font = .preferredFont(forTextStyle: .footnote)
    note.adjustsFontForContentSizeCategory = true
    note.textColor = .white.withAlphaComponent(0.8)
    note.textAlignment = .center
    note.numberOfLines = 0
    note.isHidden = true
    sheet.addSubview(note)
    wheel.color = .white
    wheel.hidesWhenStopped = true
    sheet.addSubview(wheel)
    placeholder()
    image.isAccessibilityElement = true
    image.accessibilityTraits = .image
    describe()
    follow()
  }

  required init?(coder: NSCoder) { nil }

  deinit {
    loading?.cancel()
    following?.cancel()
    sharp?.cancel()
    moving?.cancel()
  }

  // MARK: what is known of it

  private func follow() {
    let rows = services.rows, key = key
    following = Task { [weak self] in
      await rows.follow(key) { row in self?.take(row) }
    }
  }

  private func take(_ new: ViewerRow) {
    let old = row
    row = new
    dress()
    details?.model.show(shown)
    // Locked while open: its reading goes now, not when the list lets it go.
    if new.visibility == .locked, old?.visibility != .locked {
      forgetText()
      reads?.memory.forget(new.ref)
    }
    if chosen == nil, old?.ratio != new.ratio { shape() }
    describe()
    // Another version of it, or it came to be somewhere else.
    if isAwake, chosen == nil,
      old == nil || old?.thumbHash != new.thumbHash || old?.ref.remote != new.ref.remote
        || old?.isInCloud != new.isInCloud || (missing != nil && old?.ref.device != new.ref.device)
    {
      loaded = nil
      load()
    }
    onRow()
  }

  /// What another slice lays over the photo, in the stage, so that it zooms with it.
  private var overlay: (id: RemoteId, view: UIView)?

  private func dress() {
    dressScene()
    let id = shown?.ref.remote
    guard overlay?.id != id else { return }
    overlay?.view.removeFromSuperview()
    overlay = nil
    guard let row = shown, let id, let view = services.overlay?(row) else { return }
    view.frame = stage.bounds
    stage.addSubview(view)
    overlay = (id, view)
    if let scene = scene?.view { stage.bringSubviewToFront(scene) }
    giveWay()
  }

  /// What draws the photo in its place on request; it shows itself when asked.
  private var scene: (id: RemoteId, view: UIView)?

  private func dressScene() {
    let id = shown?.ref.remote
    guard scene?.id != id else { return }
    scene?.view.removeFromSuperview()
    scene = nil
    guard let row = shown, let id, let view = services.scene?(row) else { return }
    view.frame = stage.bounds
    stage.addSubview(view)
    scene = (id, view)
  }

  /// Another photo of the stack, or nil for the one the stack stands for.
  func choose(_ member: ViewerRow?) {
    let to = member.flatMap { $0.ref.row == key ? nil : $0 }
    guard to?.ref.row != chosen?.ref.row else { return }
    reset()
    stopMoving()
    forgetText()
    chosen = to
    dress()
    details?.model.show(shown)
    loaded = nil
    shape()
    describe()
    load()
  }

  /// The one chosen, as it was read again.
  func renew(_ stack: [ViewerRow]) {
    guard let new = stack.first(where: { $0.ref.row == chosen?.ref.row }), new != chosen else { return }
    chosen = new
    details?.model.show(shown)
  }

  /// Begins with what `other` shows, which is the same photo, so that nothing blinks.
  func begin(as other: PhotoPage) {
    guard let i = other.image.image else { return }
    image.image = i
    ratio = other.ratio
    layoutStage()
    onShape()
  }

  private func shape() {
    let r = shown?.ratio ?? whole?.ratio ?? ratio
    guard r != ratio else { return }
    ratio = r
    layoutStage()
    onShape()
  }

  private func describe() {
    let i = services.strings, r = shown
    let text = DetailsText(i)
    let day = r.map { services.words.long(Int(($0.localDateTime ?? $0.createdAt).floorDiv(86_400_000))) } ?? ""
    image.accessibilityLabel = text.label(
      r, video: r?.isVideo ?? false, motion: r?.isMotion ?? false, animated: r?.isAnimated ?? false, day: day, place: nil)
  }

  // MARK: the picture

  /// The small whole picture, if it is in memory.
  private var whole: CGImage? {
    let k = shown?.ref.row ?? key
    return thumbs.covers.peek(k, .large) ?? thumbs.covers.peek(k, .small)
  }

  private func placeholder() {
    let k = shown?.ref.row ?? key
    if let w = whole {
      ratio = shown?.ratio ?? w.ratio
      image.image = UIImage(cgImage: w)
    } else {
      let hash = shown?.thumbHash.map { [UInt8]($0) } ?? thumbs.source.hash(k)
      let blur = hash.flatMap { ThumbHash.decode($0, 32) }
      ratio = shown?.ratio ?? blur?.ratio ?? 1
      // Cut to a square, it is still sharper than the hash.
      image.image = (thumbs.best(k) ?? blur).map { UIImage(cgImage: $0) }
    }
  }

  /// What flies: the best whole picture, or the square of the tile.
  var flying: (image: UIImage?, isWhole: Bool) { (image.image, loaded != nil || whole != nil) }

  /// Only the one in front, and after it those beside it.
  private(set) var isAwake = false

  func wake() {
    isAwake = true
    load()
  }

  private func load() {
    guard let row = shown, loaded != row.ref.row, bounds.width > 0 || window != nil else { return }
    let box = pixels
    guard box.width > 0 else { return }
    loaded = row.ref.row
    missing = nil
    file = nil
    forgetText()
    loading?.cancel()
    sleepMoving()
    let pictures = services.pictures
    loading = Task { [weak self] in
      for await step in pictures.pictures(row, box: box) {
        guard let self, !Task.isCancelled, shown?.ref.row == row.ref.row else { return }
        take(step)
      }
      self?.wheel.stopAnimating()
    }
  }

  private var pixels: CGSize {
    let k = window?.screen.nativeScale ?? traitCollection.displayScale
    return CGSize(width: bounds.width * max(1, k), height: bounds.height * max(1, k))
  }

  private func take(_ step: PictureStep) {
    switch step {
    case .progress(let p): if p < 1 { wheel.startAnimating() } else { wheel.stopAnimating() }
    case .picture(let i, let f, _):
      wheel.stopAnimating()
      file = f
      fitted = i
      if abs(i.ratio - ratio) > 0.02 {
        ratio = i.ratio
        layoutStage()
        onShape()
      }
      show(UIImage(cgImage: i))
      textPicture = i
      readText()
      if zoomed { sharpen() }
    case .animation(let a):
      wheel.stopAnimating()
      run(a)
    case .missing(let m):
      wheel.stopAnimating()
      missing = m
      if image.image == nil || whole == nil { coverInstead() }
    }
    showNote()
  }

  /// What the grid has is better than nothing.
  private func coverInstead() {
    let k = shown?.ref.row ?? key, covers = thumbs.covers
    Task { [weak self] in
      guard let i = await covers.load(k, .small), let self, shown?.ref.row == k, fitted == nil else { return }
      show(UIImage(cgImage: i))
    }
  }

  private func show(_ i: UIImage) {
    if window != nil, superview?.isHidden == false { image.layer.add(LayerMotion.dissolve(Motion.quick), forKey: "fade") }
    image.image = i
  }

  private func showNote() {
    let s = services.strings
    note.text =
      switch missing {
      case .notHere: s(S.viewer_full_size_not_here)
      case .inICloud: s(S.viewer_in_icloud)
      case .unreadable: s(S.viewer_photo_unreadable)
      case nil: nil
      }
    note.isHidden = missing == nil
    image.accessibilityValue = note.text
    layoutNote()
  }

  // MARK: a picture that moves by itself

  private var animation: PictureAnimation?

  private func run(_ a: PictureAnimation) {
    animation = a
    resumeMoving()
  }

  func resumeMoving() {
    guard let a = animation, moving == nil, isAwake else { return }
    moving = Task { [weak self] in
      var frame = 0, round = 0
      var due = ContinuousClock.now
      while !Task.isCancelled {
        let at = frame
        let (picture, delay) = await Task.detached(priority: .userInitiated) {
          (a.image(at).map { UIImage(cgImage: $0) }, a.delay(at))
        }.value
        try? await Task.sleep(until: due, clock: .continuous)
        guard let self, !Task.isCancelled else { return }
        if let picture { image.image = picture }
        // After a pause, or a decode that took too long, it goes on from now instead of catching up.
        due = max(due, ContinuousClock.now - .milliseconds(100)) + .seconds(delay)
        frame += 1
        if frame == a.frames {
          frame = 0
          round += 1
          if let loops = a.loops, round >= loops { return }
        }
      }
    }
  }

  private func sleepMoving() {
    moving?.cancel()
    moving = nil
    animation = nil
  }

  /// Not in front any more.
  func rest() {
    readsText = false
    moving?.cancel()
    moving = nil
    stopMoving()
    reset()
  }

  /// A memory warning.
  func release() {
    guard isSharp else { return }
    blunt()
  }

  // MARK: layout

  private var sized = CGSize.zero
  override func layoutSubviews() {
    super.layoutSubviews()
    if sheet.bounds.size != bounds.size {
      sheet.bounds.size = bounds.size
      sheet.center = CGPoint(x: bounds.midX, y: bounds.midY)
    }
    if let details, details.frame != bounds { details.frame = bounds }
    wheel.center = CGPoint(x: bounds.midX, y: bounds.midY)
    if sized == bounds.size { return }
    sized = bounds.size
    layoutStage()
    if isAwake { load() }
  }

  var fit: CGRect { Flight.fit(ratio, bounds) }

  // MARK: its details

  /// While they are open or on their way.
  private(set) var details: PageDetails?

  /// Where it stops, for this window and picture.
  var stops: DetailsPage { DetailsPage(window: Double(bounds.height), picture: Double(fit.height)) }

  func open(_ d: PageDetails) {
    details = d
    d.frame = bounds
    addSubview(d)
    d.layoutIfNeeded()
  }

  func closeDetails() {
    let d = details
    details = nil
    d?.removeFromSuperview()
  }

  /// The page is scrolled this far.
  func scrolled(_ y: Double) { sheet.bounds.origin.y = CGFloat(y) }

  /// Under its details it is nothing to look at.
  func hidePicture(_ on: Bool) { sheet.accessibilityElementsHidden = on }

  private func layoutStage() {
    guard bounds.width > 0 else { return }
    zoom.zoomScale = 1
    zoom.frame = bounds
    stage.transform = .identity
    stage.frame = CGRect(origin: .zero, size: fit.size)
    image.frame = stage.bounds
    for s in stage.subviews where s !== image { s.frame = stage.bounds }
    video?.frame = stage.bounds
    zoom.contentSize = fit.size
    center()
    zoom.contentOffset = CGPoint(x: -zoom.contentInset.left, y: -zoom.contentInset.top)
    layoutNote()
  }

  private func center() {
    let b = zoom.bounds.size, f = stage.frame.size
    let x = max(0, (b.width - f.width) / 2), y = max(0, (b.height - f.height) / 2)
    zoom.contentInset = UIEdgeInsets(top: y, left: x, bottom: y, right: x)
  }

  private func layoutNote() {
    guard !note.isHidden else { return }
    let size = note.sizeThatFits(CGSize(width: bounds.width - 40, height: .greatestFiniteMagnitude))
    note.bounds = CGRect(origin: .zero, size: size)
    note.center = CGPoint(x: bounds.midX, y: min(fit.maxY + 8 + size.height / 2, bounds.height - 180))
  }

  // MARK: zoom

  func viewForZooming(in s: UIScrollView) -> UIView? { stage }

  func scrollViewWillBeginZooming(_ s: UIScrollView, with v: UIView?) { liveText?.pinching(true) }

  func scrollViewDidZoom(_ s: UIScrollView) {
    center()
    onZoom(abs(s.zoomScale - 1) > 0.01)
  }

  func scrollViewDidEndZooming(_ s: UIScrollView, with v: UIView?, atScale: CGFloat) {
    s.isScrollEnabled = zoomed
    liveText?.pinching(false)
    onZoom(zoomed)
    if zoomed { sharpen() } else { blunt() }
  }

  var zoomed: Bool { zoom.zoomScale > 1.01 }

  /// 2.5 times, or as much as fills the screen.
  func toggleZoom(_ p: CGPoint, _ policy: MotionPolicy) {
    if zoomed { return unzoom(policy) }
    let f = fit
    guard f.width > 0 else { return }
    let s = min(zoom.maximumZoomScale, max(Approved.Viewer.doubleTap, bounds.width / f.width, bounds.height / f.height))
    let q = CGPoint(x: min(max(p.x - f.minX, 0), f.width), y: min(max(p.y - f.minY, 0), f.height))
    let w = bounds.width / s, h = bounds.height / s
    zoom.isScrollEnabled = true
    zoom.zoom(to: CGRect(x: q.x - w / 2, y: q.y - h / 2, width: w, height: h), animated: !policy.reduced)
    if policy.reduced { onZoom(true) }
  }

  func unzoom(_ policy: MotionPolicy) {
    let back = { [self] in
      zoom.setZoomScale(1, animated: false)
      center()
      zoom.contentOffset = CGPoint(x: -zoom.contentInset.left, y: -zoom.contentInset.top)
    }
    if policy.reduced { back() } else { Motion.photo.animator(back).startAnimation() }
    zoom.isScrollEnabled = false
    onZoom(false)
    blunt()
  }

  /// At once, where nobody sees it.
  private func reset() {
    if zoom.zoomScale != 1 {
      layoutStage()
      zoom.isScrollEnabled = false
      onZoom(false)
    }
    blunt()
  }

  /// As many pixels as the zoom can show, decoded off the main thread; gone with the zoom.
  private func sharpen() {
    guard let file, let fitted, sharp == nil, !isSharp, animation == nil else { return }
    let wanted = Int(Double(max(fitted.width, fitted.height)) * Double(zoom.maximumZoomScale)), hdr = services.settings().hdr
    sharp = Task { [weak self] in
      let decoded = await Task.detached(priority: .userInitiated) { file.decode(long: wanted, hdr: hdr) }.value
      guard let self, !Task.isCancelled, let decoded, zoomed else { return }
      sharp = nil
      isSharp = true
      image.image = UIImage(cgImage: decoded)
      sharpPicture = decoded
      readText()
    }
  }

  private func blunt() {
    sharp?.cancel()
    sharp = nil
    sharpPicture = nil
    guard isSharp else { return }
    isSharp = false
    if let fitted { image.image = UIImage(cgImage: fitted) }
  }

  // MARK: what moves

  private(set) var video: AVPlayerLayer?
  private var live: PHLivePhotoView?
  private(set) var session: VideoSession?

  /// Its video, over the picture once there is one to show.
  func attach(_ s: VideoSession, _ layer: AVPlayerLayer?) {
    session = s
    guard let layer else { return }
    layer.frame = stage.bounds
    layer.opacity = 0
    stage.layer.addSublayer(layer)
    video = layer
    unveil()
  }

  /// The poster flies; the video fades in at rest.
  private var waiting: NSKeyValueObservation?
  private func unveil() {
    guard let layer = video else { return }
    if layer.isReadyForDisplay { return showVideo() }
    waiting = layer.observe(\.isReadyForDisplay) { [weak self] layer, _ in
      let ready = layer.isReadyForDisplay
      Task { @MainActor in if ready { self?.showVideo() } }
    }
  }

  private func showVideo() {
    waiting = nil
    guard let video, video.opacity == 0 else { return }
    video.opacity = 1
    video.add(LayerMotion.fade(from: 0, Motion.quick), forKey: "in")
  }

  /// The layer of a video goes along with the photo that flies.
  func lend(to other: CALayer) {
    guard let video else { return }
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    other.addSublayer(video)
    video.frame = other.bounds
    CATransaction.commit()
  }

  func takeBack() {
    guard let video, video.superlayer !== stage.layer else { return }
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    stage.layer.addSublayer(video)
    video.frame = stage.bounds
    CATransaction.commit()
  }

  func stopMoving() {
    waiting = nil
    session?.close()
    session = nil
    clearMark()
    if let v = video {
      video = nil
      v.removeFromSuperlayer()
    }
    live?.stopPlayback()
    live?.removeFromSuperview()
    live = nil
  }

  func play(_ box: LivePhotoBox, ended: @escaping () -> Void) {
    stopMoving()
    let v = PHLivePhotoView(frame: stage.bounds)
    v.livePhoto = box.photo
    v.contentMode = .scaleAspectFill
    v.isUserInteractionEnabled = false
    let d = LiveDelegate(ended)
    v.delegate = d
    liveDelegate = d
    stage.addSubview(v)
    live = v
    v.startPlayback(with: .full)
  }

  private var liveDelegate: LiveDelegate?

  // MARK: Live Text

  private(set) var liveText: LiveTextLayer?
  private var reads: LiveTextReads?
  private var lockedView = false
  /// The fitted picture of the version shown, and what the zoom decoded, read in its place while it is there.
  private var textPicture: CGImage?
  private var sharpPicture: CGImage?
  private var textFound: LiveTextFound = []

  /// Only the photo in front reads its text; the ones beside it wait their turn.
  var readsText = false {
    didSet {
      guard readsText != oldValue else { return }
      if readsText { readText() } else { reads?.stop() }
    }
  }

  func useLiveText(_ memory: LiveTextMemory, lockedView: Bool) {
    self.lockedView = lockedView
    // In the locked folder nothing is read, so nothing of it is kept.
    guard let reader = services.liveText, !lockedView else { return }
    let layer = LiveTextLayer(on: stage, content: image)
    let reads = LiveTextReads(reader, memory: memory)
    reads.onReading = { [weak self] r in self?.textRead(r) }
    liveText = layer
    self.reads = reads
    followServerText()
  }

  /// The best picture there is, once it is the photo's own; the small cover and the square are not read.
  private func readText() {
    guard readsText, let reads, let row = shown, let picture = sharpPicture ?? textPicture else { return }
    reads.picture(picture, of: row, settings: services.settings(), lockedView: lockedView)
  }

  private func forgetText() {
    textPicture = nil
    sharpPicture = nil
    reads?.stop()
  }

  private func textRead(_ r: LiveTextReading?) {
    liveText?.show(r, motion: shown?.isMotion == true)
    textFound = liveText?.scene.found ?? []
    if textFound.contains(.text), services.showsServerText?() == true { liveText?.highlight(true) }
    giveWay()
    describeText()
  }

  /// The server's boxes only where Apple's recognition is off, unavailable or reads no text.
  private func giveWay() {
    guard let view = overlay?.view else { return }
    let gives = !LiveTextScene(found: textFound).serverBoxes
    view.alpha = gives ? 0 : 1
    view.accessibilityElementsHidden = gives
  }

  /// The details' switch marks Live Text's lines where Live Text owns the photo.
  private func followServerText() {
    guard let wanted = services.showsServerText else { return }
    withObservationTracking { _ = wanted() } onChange: { [weak self] in
      Task { @MainActor [weak self] in
        guard let self else { return }
        if textFound.contains(.text) { liveText?.highlight(wanted()) }
        followServerText()
      }
    }
  }

  /// The viewer's own actions on the photo (next, previous, zoom, details, close); Live Text's come after them. Each side sets
  /// only its own, so neither takes the other's away.
  var viewerActions: [UIAccessibilityCustomAction] = [] { didSet { offerActions() } }
  private var textActions: [UIAccessibilityCustomAction] = [] { didSet { offerActions() } }

  private func offerActions() { image.accessibilityCustomActions = viewerActions + textActions }

  /// VoiceOver reaches the system's button among the photo's elements; this is another way to it.
  private func describeText() {
    let s = services.strings
    textActions =
      textFound.contains(.text)
      ? [UIAccessibilityCustomAction(name: s(S.viewer_live_text)) { [weak self] _ in
          guard let text = self?.liveText else { return false }
          text.highlight(!text.scene.highlighted)
          return true
        }]
      : []
  }

  /// The viewer's controls show or not, and the photo is at rest or lifted; `bottom` is how much of the screen's bottom
  /// they cover.
  func liveTextStage(controls: Bool, away: Bool, bottom: CGFloat) {
    guard let liveText else { return }
    liveText.update(controls: controls, away: away)
    let f = stage.convert(stage.bounds, to: self)
    let trailing = effectiveUserInterfaceLayoutDirection == .rightToLeft ? f.minX : bounds.width - f.maxX
    liveText.keepClear(bottom: f.maxY - (bounds.height - bottom), trailing: max(0, safeAreaInsets.right - trailing))
  }

  func liveTextClaims(_ g: LiveTextScene.Gesture, at p: CGPoint, in view: UIView) -> Bool {
    liveText?.claims(g, at: p, in: view) ?? false
  }

  private final class LiveDelegate: NSObject, PHLivePhotoViewDelegate {
    let ended: () -> Void
    init(_ ended: @escaping () -> Void) { self.ended = ended }
    func livePhotoView(_ v: PHLivePhotoView, didEndPlaybackWith style: PHLivePhotoViewPlaybackStyle) { ended() }
  }
}

extension CGImage {
  var ratio: Double { Double(width) / Double(max(1, height)) }
}

extension Int64 {
  func floorDiv(_ b: Int64) -> Int64 {
    let q = self / b
    return self % b < 0 ? q - 1 : q
  }
}
#endif
