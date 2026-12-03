#if canImport(UIKit)
@preconcurrency import AVFoundation
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIKit
import UIMotion
import UITimeline

/// The slideshow (37.1), as Flutter's `SlideshowPage`: full screen, one photo after another on a clock, the outgoing one
/// fading over the next, a slow zoom, videos played to their end. A tap shows the bar: pause, its settings, close.
public final class SlideshowController: UIViewController, SlideshowStage {
  private let services: SlideshowServices
  private let list: SlideshowList
  private let first: Int
  private var clock: SlideshowClock!
  private var front: Slide?
  private var leaving: [Slide] = []
  /// The slide being made ready, by the clock or by a finger.
  private var coming: Int?
  private var link: CADisplayLink?
  private var lastTick: CFTimeInterval = 0
  private var player: AVPlayer?
  private var playing: PlayableVideo?
  private var endObserver: NSObjectProtocol?
  private var ended: Set<Int> = []
  /// What paused it besides the user, and is undone by itself.
  private var holds: Set<Hold> = []
  private var heldPlaying = false
  private var barShown = false
  private let bar = UIView()
  private let titleLabel = UILabel()
  private let closeButton = UIButton(configuration: .glass())
  private let playButton = UIButton(configuration: .glass())
  private let settingsButton = UIButton(configuration: .glass())
  private let progress = UIProgressView(progressViewStyle: .bar)
  private var observers: [NSObjectProtocol] = []

  /// For tests: instead of the system's setting.
  @_spi(Bench) public static var motion: MotionPolicy?
  private var policy: MotionPolicy { Self.motion ?? .system }

  enum Hold: Hashable { case inactive, interrupted, settings }

  @MainActor final class Slide {
    let index: Int
    let row: ViewerRow?
    let view = SlideView()
    var task: Task<Void, Never>?
    init(_ index: Int, _ row: ViewerRow?) {
      self.index = index
      self.row = row
    }
    deinit { task?.cancel() }
  }

  /// `start` is the place in `list` it begins at.
  public init(_ services: SlideshowServices, list: SlideshowList, start: Int) {
    self.services = services
    self.list = list
    first = min(max(start, 0), max(list.count - 1, 0))
    super.init(nibName: nil, bundle: nil)
    // Full screen, so that the viewer under it pauses its video as for any page over it.
    modalPresentationStyle = .fullScreen
    modalTransitionStyle = .crossDissolve
    modalPresentationCapturesStatusBarAppearance = true
  }

  required init?(coder: NSCoder) { nil }

  public override var prefersStatusBarHidden: Bool { !barShown }
  public override var prefersHomeIndicatorAutoHidden: Bool { !barShown }
  public override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }
  public override var canBecomeFirstResponder: Bool { true }

  private var strings: Strings { services.strings }
  private var rtl: Bool { view.effectiveUserInterfaceLayoutDirection == .rightToLeft }

  // MARK: Building

  public override func viewDidLoad() {
    super.viewDidLoad()
    view.backgroundColor = .black
    view.overrideUserInterfaceStyle = .dark
    view.accessibilityViewIsModal = true
    buildBar()
    let tap = UITapGestureRecognizer(target: self, action: #selector(tapped))
    view.addGestureRecognizer(tap)
    for direction in [UISwipeGestureRecognizer.Direction.left, .right] {
      let swipe = UISwipeGestureRecognizer(target: self, action: #selector(swiped(_:)))
      swipe.direction = direction
      view.addGestureRecognizer(swipe)
    }
    clock = SlideshowClock(seconds: Double(services.settings.seconds), start: first, stage: self)
    clock.onChange = { [weak self] in self?.changed() }
    let center = NotificationCenter.default
    let on: (Notification.Name, @escaping @MainActor (Notification) -> Void) -> Void = { [weak self] name, run in
      let o = center.addObserver(forName: name, object: nil, queue: .main) { note in
        nonisolated(unsafe) let note = note
        MainActor.assumeIsolated { run(note) }
      }
      self?.observers.append(o)
    }
    // A call, the lock button, the app switcher: it waits, and goes on where it was when the app is back.
    on(UIApplication.willResignActiveNotification) { [weak self] _ in self?.hold(.inactive, true) }
    on(UIApplication.didBecomeActiveNotification) { [weak self] _ in self?.hold(.inactive, false) }
    on(AVAudioSession.interruptionNotification) { [weak self] note in
      let began = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.began.rawValue
      self?.hold(.interrupted, began)
    }
    // Headphones pulled out: a video does not go on aloud in a room, it stops until told.
    on(AVAudioSession.routeChangeNotification) { [weak self] note in
      let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
      if reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue, self?.clock.isPaused == false {
        self?.clock.pause()
      }
    }
    on(UIAccessibility.voiceOverStatusDidChangeNotification) { [weak self] _ in self?.showBar(self?.barShown ?? false) }
  }

  public override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    becomeFirstResponder()
    setNeedsStatusBarAppearanceUpdate()
    // Sound as in the viewer when it is not turned on: the silent switch is respected, others' music goes on.
    try? AVAudioSession.sharedInstance().setCategory(.ambient)
    guard link == nil else { return }
    let proxy = Proxy(self)
    let link = CADisplayLink(target: proxy, selector: #selector(Proxy.tick(_:)))
    // A slow zoom and a bar: no need for 120 Hz.
    link.preferredFrameRateRange = CAFrameRateRange(minimum: 30, maximum: 60, preferred: 60)
    link.add(to: .main, forMode: .common)
    self.link = link
    if list.count == 0 {
      clock.pause()
      showBar(true)
      return
    }
    clock.start()
  }

  public override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    guard isBeingDismissed || presentingViewController == nil else { return }
    finish()
  }

  private func finish() {
    link?.invalidate()
    link = nil
    player?.pause()
    player = nil
    playing = nil
    if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
    observers.forEach(NotificationCenter.default.removeObserver)
    observers = []
    front = nil
    leaving = []
    UIApplication.shared.isIdleTimerDisabled = false
    ExternalScreen.shared.clear()
    services.ended()
  }

  private func buildBar() {
    bar.alpha = 0
    bar.isHidden = true
    titleLabel.text = strings(S.slideshow)
    titleLabel.font = UIFont.preferredFont(forTextStyle: .headline)
    titleLabel.adjustsFontForContentSizeCategory = true
    titleLabel.textColor = .white
    titleLabel.accessibilityTraits = .header
    titleLabel.adjustsFontSizeToFitWidth = true
    titleLabel.minimumScaleFactor = 0.6
    button(closeButton, "xmark", strings(S.close), "slideshow-close") { [weak self] in self?.close() }
    button(playButton, "pause.fill", strings(S.pause), "slideshow-play") { [weak self] in self?.togglePause() }
    button(settingsButton, "gearshape", strings(S.slideshow_settings), "slideshow-settings") { [weak self] in self?.openSettings() }
    progress.progressTintColor = .tintColor
    progress.trackTintColor = UIColor.white.withAlphaComponent(0.2)
    progress.isAccessibilityElement = false
    let row = UIStackView(arrangedSubviews: [closeButton, titleLabel, playButton, settingsButton])
    row.spacing = 12
    row.alignment = .center
    row.translatesAutoresizingMaskIntoConstraints = false
    progress.translatesAutoresizingMaskIntoConstraints = false
    bar.translatesAutoresizingMaskIntoConstraints = false
    bar.addSubview(row)
    bar.addSubview(progress)
    view.addSubview(bar)
    let guide = view.safeAreaLayoutGuide
    NSLayoutConstraint.activate([
      bar.topAnchor.constraint(equalTo: view.topAnchor),
      bar.leadingAnchor.constraint(equalTo: view.leadingAnchor),
      bar.trailingAnchor.constraint(equalTo: view.trailingAnchor),
      row.topAnchor.constraint(equalTo: guide.topAnchor, constant: 8),
      row.leadingAnchor.constraint(equalTo: guide.leadingAnchor, constant: 16),
      row.trailingAnchor.constraint(equalTo: guide.trailingAnchor, constant: -16),
      progress.topAnchor.constraint(equalTo: row.bottomAnchor, constant: 10),
      progress.leadingAnchor.constraint(equalTo: view.leadingAnchor),
      progress.trailingAnchor.constraint(equalTo: view.trailingAnchor),
      progress.heightAnchor.constraint(equalToConstant: 4),
      progress.bottomAnchor.constraint(equalTo: bar.bottomAnchor),
    ])
    titleLabel.setContentHuggingPriority(.defaultLow, for: .horizontal)
  }

  private func button(_ b: UIButton, _ symbol: String, _ label: String, _ id: String, _ run: @escaping () -> Void) {
    let config = UIImage.SymbolConfiguration(textStyle: .body, scale: .medium)
    b.configuration?.image = UIImage(systemName: symbol, withConfiguration: config)
    b.configuration?.cornerStyle = .capsule
    b.accessibilityLabel = label
    b.accessibilityIdentifier = id
    b.showsLargeContentViewer = true
    b.largeContentTitle = label
    b.isPointerInteractionEnabled = true
    b.addAction(UIAction { _ in run() }, for: .touchUpInside)
    b.setContentHuggingPriority(.required, for: .horizontal)
  }

  // MARK: The clock's stage

  public func nextIndex(after index: Int) -> Int? {
    let next = SlideshowOrder.next(after: index, count: list.count, services.settings)
    // The next photo's row is read now, so that it is there when its turn comes.
    if let next, let key = list.key(next) { Task { _ = await services.rows(key) } }
    return next
  }

  public func videoProgress(of index: Int) -> Double? {
    guard let slide = slide(index), slide.row?.isVideo == true else { return nil }
    guard slide === front, let player else { return 0 }
    let t = player.currentTime().seconds
    return t.isFinite ? t : 0
  }

  public func isVideoCompleted(_ index: Int) -> Bool { ended.contains(index) }

  public func playbackChanged(_ index: Int, playing: Bool) {
    if front?.index == index { playing ? player?.play() : player?.pause() }
  }

  public func show(_ index: Int, from previous: Int) {
    if index == previous, let front, front.index == index {
      if ended.contains(index) {
        ended.remove(index)
        player?.seek(to: .zero)
        player?.play()
      }
      clock.didShow(index)
      return
    }
    arrive(index, from: previous)
  }

  private func slide(_ index: Int) -> Slide? {
    if front?.index == index { return front }
    return nil
  }

  // MARK: Slides

  /// Shows `index` once its first picture is there, or after a while with a spinner: the slide before stays meanwhile.
  private func arrive(_ index: Int, from previous: Int) {
    coming = index
    Task { [weak self] in
      guard let self, let key = list.key(index) else { return }
      let row = await services.rows(key)
      guard coming == index else { return }
      let slide = make(index, row)
      for _ in 0..<40 where slide.view.image == nil && slide.view.isLoading {
        try? await Task.sleep(for: .milliseconds(75))
        if coming != index { return }
      }
      // A finger chose another one while this one loaded (Flutter: "an async load the user navigated away from").
      guard coming == index, clock.current == previous else { return }
      coming = nil
      place(slide)
    }
  }

  private func make(_ index: Int, _ row: ViewerRow?) -> Slide {
    let slide = Slide(index, row)
    slide.view.frame = view.bounds
    slide.view.set(services.settings.look)
    slide.view.isLoading = true
    slide.view.accessibilityLabel = row.map(label) ?? strings(S.loading)
    guard let row else {
      slide.view.isLoading = false
      return slide
    }
    let box = CGSize(width: view.bounds.width * view.contentScaleFactor, height: view.bounds.height * view.contentScaleFactor)
    let pictures = services.pictures
    slide.task = Task { [weak self, weak slide] in
      for await step in pictures.pictures(row, box: box) {
        guard let slide, !Task.isCancelled else { return }
        switch step {
        case let .picture(image, _, _):
          slide.view.show(image)
          if self?.front === slide { self?.mirror() }
        case .missing: slide.view.isLoading = false
        case .animation, .progress: break
        }
      }
      slide?.view.isLoading = false
    }
    return slide
  }

  private func place(_ slide: Slide) {
    let old = front
    stopVideo()
    view.insertSubview(slide.view, at: 0)
    if let old {
      // The outgoing photo, frozen where it was, fades over the new one.
      leaving.append(old)
      view.insertSubview(old.view, aboveSubview: slide.view)
      UIView.animate(withDuration: SlideshowMotion.fade(reduced: policy.reduced), delay: 0, options: [.curveEaseInOut]) {
        old.view.alpha = 0
      } completion: { [weak self] _ in
        old.view.removeFromSuperview()
        self?.leaving.removeAll { $0 === old }
      }
    }
    front = slide
    ended.remove(slide.index)
    if let row = slide.row {
      if row.isVideo { startVideo(row, on: slide) }
      services.shown(row)
    }
    clock.didShow(slide.index)
    mirror()
    if !barShown { UIAccessibility.post(notification: .layoutChanged, argument: slide.view) }
  }

  private func label(_ row: ViewerRow) -> String {
    let millis = row.localDateTime ?? row.createdAt
    // Days before 1970 count down, as the viewer's do.
    let day = Int(millis >= 0 ? millis / 86_400_000 : (millis + 1) / 86_400_000 - 1)
    return services.words.long(day)
  }

  // MARK: Videos

  private func startVideo(_ row: ViewerRow, on slide: Slide) {
    let videos = services.videos, muted = services.startsMuted
    Task { [weak self, weak slide] in
      let video = await videos.video(row)
      guard let self, let slide, front === slide, let video else { return }
      let item = AVPlayerItem(asset: video.asset)
      let player = AVPlayer(playerItem: item)
      player.isMuted = muted
      player.preventsDisplaySleepDuringVideoPlayback = false
      self.player = player
      playing = video
      slide.view.attach(player)
      endObserver = NotificationCenter.default.addObserver(
        forName: AVPlayerItem.didPlayToEndTimeNotification, object: item, queue: .main
      ) { [weak self] _ in
        MainActor.assumeIsolated { self?.videoEnded(slide.index) }
      }
      if !clock.isPaused { player.play() }
      mirror()
    }
  }

  private func videoEnded(_ index: Int) {
    guard front?.index == index else { return }
    ended.insert(index)
    clock.didCompleteVideo()
  }

  private func stopVideo() {
    player?.pause()
    front?.view.attach(nil)
    player = nil
    playing = nil
    if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
    endObserver = nil
  }

  // MARK: Time

  private final class Proxy {
    weak var v: SlideshowController?
    init(_ v: SlideshowController) { self.v = v }
    @MainActor @objc func tick(_ l: CADisplayLink) {
      guard let v else { return l.invalidate() }
      v.tick(l)
    }
  }

  private func tick(_ l: CADisplayLink) {
    let now = l.timestamp
    let dt = lastTick == 0 ? 0 : now - lastTick
    lastTick = now
    clock.step(dt)
    drawProgress()
  }

  private func drawProgress() {
    let scale = SlideshowMotion.scale(progress: clock.progress, zoomsOut: clock.zoomsOut, reduced: policy.reduced)
    // Photos zoom, as in Flutter; a video stays as it is filmed.
    if front?.row?.isVideo != true {
      front?.view.zoom(scale)
      ExternalScreen.shared.zoom(scale)
    }
    if barShown {
      if front?.row?.isVideo == true, let player, let d = player.currentItem?.duration.seconds, d.isFinite, d > 0 {
        progress.progress = Float(player.currentTime().seconds / d)
      } else {
        progress.progress = Float(clock.progress)
      }
    }
  }

  private func changed() {
    let paused = clock.isPaused
    let symbol = paused ? "play.fill" : "pause.fill"
    playButton.configuration?.image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(textStyle: .body))
    playButton.accessibilityLabel = strings(paused ? S.play : S.pause)
    playButton.largeContentTitle = playButton.accessibilityLabel
    // The screen stays on while it plays, and may sleep while it waits.
    UIApplication.shared.isIdleTimerDisabled = !paused && view.window != nil
    // At its end it stops where it is, with its bar.
    if paused, clock.next == nil, holds.isEmpty { showBar(true) }
  }

  private func hold(_ reason: Hold, _ on: Bool) {
    if on {
      if holds.isEmpty { heldPlaying = !clock.isPaused }
      holds.insert(reason)
      if !clock.isPaused { clock.pause() }
    } else {
      guard holds.remove(reason) != nil, holds.isEmpty else { return }
      if heldPlaying { clock.resume() }
      heldPlaying = false
    }
  }

  // MARK: The television

  /// The slide on a screen of its own, if there is one.
  private func mirror() {
    guard let front else { return }
    ExternalScreen.shared.show(
      front.view.image, look: services.settings.look, player: player, label: front.row.map(label) ?? strings(S.slideshow)
    )
  }

  // MARK: Gestures and keys

  @objc private func tapped() { showBar(!barShown) }

  @objc private func swiped(_ r: UISwipeGestureRecognizer) {
    let forward = (r.direction == .left) != rtl
    go(forward ? 1 : -1)
  }

  /// A finger moves through the list in its order, whatever the direction of the slideshow, and stops at its ends.
  private func go(_ by: Int) {
    let target = (coming ?? clock.current) + by
    guard list.key(target) != nil else { return }
    arrive(target, from: clock.current)
  }

  private func togglePause() {
    holds = []
    clock.isPaused ? clock.resume() : clock.pause()
  }

  private func showBar(_ on: Bool) {
    let on = on || UIAccessibility.isVoiceOverRunning
    barShown = on
    if on { bar.isHidden = false }
    UIView.animate(withDuration: SlideshowMotion.controls) {
      self.bar.alpha = on ? 1 : 0
    } completion: { _ in
      if !self.barShown { self.bar.isHidden = true }
    }
    setNeedsStatusBarAppearanceUpdate()
    setNeedsUpdateOfHomeIndicatorAutoHidden()
    drawProgress()
  }

  private func openSettings() {
    hold(.settings, true)
    // The user's own pause, as in Flutter: coming back does not start it again.
    heldPlaying = false
    let port = services.settingsPort, strings = strings
    weak var sheet: UIViewController?
    let form = SlideshowSettingsForm(port) { [weak self] in sheet?.dismiss(animated: true) { self?.settingsClosed() } }
    let host = UIHostingController(rootView: AnyView(
      NavigationStack { form }.environment(\.strings, strings).environment(\.locale, strings.locale.locale)
    ))
    sheet = host
    host.presentationController?.delegate = settingsWatcher
    settingsWatcher.closed = { [weak self] in self?.settingsClosed() }
    present(host, animated: true)
  }

  private let settingsWatcher = SheetWatcher()

  private func settingsClosed() {
    let settings = services.settings
    clock.seconds = Double(settings.seconds)
    clock.recalculateNext()
    front?.view.set(settings.look)
    mirror()
    hold(.settings, false)
  }

  public func close() {
    stopVideo()
    dismiss(animated: true)
  }

  public override func accessibilityPerformEscape() -> Bool {
    close()
    return true
  }

  public override func accessibilityPerformMagicTap() -> Bool {
    togglePause()
    return true
  }

  public override var keyCommands: [UIKeyCommand]? {
    [
      UIKeyCommand(input: UIKeyCommand.inputLeftArrow, modifierFlags: [], action: #selector(leftKey)),
      UIKeyCommand(input: UIKeyCommand.inputRightArrow, modifierFlags: [], action: #selector(rightKey)),
      UIKeyCommand(input: " ", modifierFlags: [], action: #selector(spaceKey)),
      UIKeyCommand(input: UIKeyCommand.inputEscape, modifierFlags: [], action: #selector(escapeKey)),
    ]
  }

  @objc private func leftKey() { go(rtl ? 1 : -1) }
  @objc private func rightKey() { go(rtl ? -1 : 1) }
  @objc private func spaceKey() { togglePause() }
  @objc private func escapeKey() { close() }

  /// Over whatever is on top.
  public static func present(_ slideshow: SlideshowController, in window: UIWindow) {
    var top = window.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    top?.present(slideshow, animated: true)
  }
}

/// Told when a sheet is pulled away rather than closed with its button.
final class SheetWatcher: NSObject, UIAdaptivePresentationControllerDelegate {
  var closed: () -> Void = {}
  func presentationControllerDidDismiss(_ presentationController: UIPresentationController) { closed() }
}
#endif
