#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIKit
import UIMotion
import UIMusic
import UITimeline

/// The memory that is open, over everything. Nothing when none is.
public struct MemoryOverlay: View {
  private let model: MemoriesModel
  @Environment(\.accent) private var accent
  @Environment(\.layoutDirection) private var direction

  public init(_ model: MemoriesModel) { self.model = model }

  public var body: some View {
    if let open = model.open {
      MemoryHost(model: model, open: open, tint: UIColor(accent.color), isRightToLeft: direction == .rightToLeft)
        .id(ObjectIdentifier(open))
        .ignoresSafeArea()
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .environment(\.colorScheme, .dark)
    }
  }
}

private struct MemoryHost: UIViewControllerRepresentable {
  let model: MemoriesModel, open: OpenMemories, tint: UIColor, isRightToLeft: Bool
  @Environment(\.scenePhase) private var phase

  func makeUIViewController(context: Context) -> MemoryViewController {
    MemoryViewController(model, open, tint: tint, isRightToLeft: isRightToLeft)
  }

  func updateUIViewController(_ controller: MemoryViewController, context: Context) { controller.isInFront = phase == .active }
}

/// What stands at the bottom: whose digits roll, so it is SwiftUI's.
@MainActor @Observable
private final class MemoryCaptionText {
  var title = ""
  var date = ""
  var city = ""
  var note = ""
}

private struct MemoryCaption: View {
  let text: MemoryCaptionText

  var body: some View {
    VStack(alignment: .leading, spacing: 1) {
      if !text.note.isEmpty { Text(text.note).font(.footnote).foregroundStyle(.white.opacity(0.75)) }
      Text(text.title).font(.footnote.weight(.medium)).foregroundStyle(.white.opacity(0.75)).lineLimit(3)
      Text(text.date).font(.subheadline.weight(.semibold)).contentTransition(.numericText())
      if !text.city.isEmpty { Text(text.city).font(.footnote).foregroundStyle(.white.opacity(0.75)).lineLimit(1) }
    }
    .foregroundStyle(.white)
    .shadow(color: .black.opacity(0.5), radius: 6)
    .dynamicTypeSize(...DynamicTypeSize.accessibility2)
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
  }
}

private struct MemoryButton: View {
  let symbol: String, size: CGFloat, label: String, identifier: String
  let act: () -> Void

  var body: some View {
    Button(action: act) { Image(systemName: symbol).font(.body.weight(.semibold)).frame(width: size, height: size).contentShape(.circle) }
      .glassEffect(.regular.interactive(), in: .circle)
      .dynamicTypeSize(.large)
      .accessibilityLabel(label)
      .accessibilityIdentifier(identifier)
      .tint(.white)
      .environment(\.colorScheme, .dark)
  }
}

/// Which music plays, and what plays it.
private struct MemoryMusicButton: View {
  let music: RecapMusic, tr: Strings
  let choosing: (Bool) -> Void
  @State private var isOpen = false

  var body: some View {
    MemoryButton(symbol: music.chosen == nil ? "speaker.slash.fill" : "music.note", size: 44, label: tr(S.recap_music), identifier: "memory-music") {
      isOpen = true
    }
    .task(id: music.chosen) { await music.play() }
    .onChange(of: isOpen) { choosing(isOpen) }
    .sheet(isPresented: $isOpen) { RecapMusicSheet(music: music).environment(\.strings, tr) }
  }
}

/// Fingers on the screen, one at a time, from the moment they land.
private final class MemoryFinger: UIGestureRecognizer {
  var down: () -> Void = {}
  var moved: (_ translation: CGSize) -> Void = { _ in }
  var up: (_ translation: CGSize, _ speed: CGSize, _ at: CGPoint, _ seconds: Double) -> Void = { _, _, _, _ in }
  var lost: () -> Void = {}
  private var start = CGPoint.zero, startedAt = 0.0
  private var last: [(place: CGPoint, at: Double)] = []
  private weak var finger: UITouch?

  override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
    guard finger == nil, let touch = touches.first else { return touches.forEach { ignore($0, for: event) } }
    for other in touches where other !== touch { ignore(other, for: event) }
    finger = touch
    start = touch.location(in: view)
    startedAt = touch.timestamp
    last = [(start, startedAt)]
    state = .began
    down()
  }

  private func translation(_ place: CGPoint) -> CGSize { CGSize(width: place.x - start.x, height: place.y - start.y) }

  override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) {
    guard let finger, touches.contains(finger) else { return }
    let place = finger.location(in: view)
    last.append((place, finger.timestamp))
    // What it did before it slowed down says nothing about how fast it left.
    last.removeAll { finger.timestamp - $0.at > 0.08 }
    state = .changed
    moved(translation(place))
  }

  override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
    guard let finger, touches.contains(finger) else { return }
    let place = finger.location(in: view), now = finger.timestamp
    last.removeAll { now - $0.at > 0.08 }
    var speed = CGSize.zero
    if let first = last.first, now - first.at > 0.001 {
      speed = CGSize(width: (place.x - first.place.x) / (now - first.at), height: (place.y - first.place.y) / (now - first.at))
    }
    up(translation(place), speed, place, now - startedAt)
    state = .ended
  }

  override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) {
    guard let finger, touches.contains(finger) else { return }
    lost()
    state = .cancelled
  }

  override func reset() {
    super.reset()
    finger = nil
    last = []
  }
}

private final class PassThrough: UIView {
  override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
    let hit = super.hitTest(point, with: event)
    return hit === self ? nil : hit
  }
}

/// What VoiceOver reads of the photo. Swiping up and down changes it, since it does not change by itself.
private final class MemoryElement: UIAccessibilityElement {
  var step: (Int) -> Void = { _ in }
  override func accessibilityIncrement() { step(1) }
  override func accessibilityDecrement() { step(-1) }
}

/// Draws an open memory and runs it: everything that moves is stepped here, once a frame.
public final class MemoryViewController: UIViewController, UIGestureRecognizerDelegate {
  private let model: MemoriesModel
  private let places: (any MemoryPlaces)?
  private let play: MemoryPlay
  private let words: MemoryWords
  private let strings: Strings
  private let pictures: MemoryPictures
  private let isRightToLeft: Bool
  private(set) var stage = MemoryStage()
  private var card = CGRect.zero
  private var isUnderWay = false, isLeaving = false
  private var after: () -> Void = {}

  private let backdrop = UIView(), frame = UIView(), content = UIView()
  private var pages: [Int: UIView] = [:]
  private let chromeFade = PassThrough(), chrome = PassThrough(), ticks = MemoryTicks()
  private let pauseMark = UIImageView(image: UIImage(systemName: "pause.fill"))
  private let caption = MemoryCaptionText()
  private var captionHost: UIHostingController<MemoryCaption>?
  private var closeHost: UIHostingController<MemoryButton>?
  private var timelineHost: UIHostingController<MemoryButton>?
  private var shareHost: UIHostingController<MemoryButton>?
  private var heartHost: UIHostingController<MemoryButton>?
  private var musicHost: UIHostingController<MemoryMusicButton>?
  private let music = RecapMusic(key: "memory.music", picks: true)
  private var isChoosing = false
  /// The heart of the photo on screen: nil while unknown or not to be had, and then no heart is shown.
  private var heart: (photo: MemoryPhoto, isOn: Bool?)?
  private let finger = MemoryFinger()
  private var link: CADisplayLink?
  private var lastFrame = 0.0
  private var element: MemoryElement?
  /// Whether something moved with the last frame, so that the screen's rate follows.
  private var isFast = false
  /// Where what comes next was last asked for.
  private var warmed: MemoryStage.Open?

  public var isInFront = true {
    didSet {
      guard isInFront != oldValue else { return }
      cover()
    }
  }

  /// It stands still while something lies over it, and while one chooses the music.
  private func cover() {
    play.isCovered = !isInFront || isChoosing
    updateVideo()
  }

  init(_ model: MemoriesModel, _ open: OpenMemories, tint: UIColor, isRightToLeft: Bool) {
    self.model = model
    self.isRightToLeft = isRightToLeft
    places = open.places
    play = open.play
    words = model.words
    strings = model.ports.strings
    pictures = model.ports.pictures
    super.init(nibName: nil, bundle: nil)
    view.tintColor = tint
  }

  required init?(coder: NSCoder) { nil }

  /// Set where the system's cannot be: in the bench app and in tests.
  public static var motion: MotionPolicy?
  private var policy: MotionPolicy { Self.motion ?? .system }
  private var opened: MemoryStage.Open {
    let joined = play.isJoined
    return MemoryStage.Open(
      memory: play.memory, count: play.memories.count, photo: play.photo, photos: play.current?.photos.count ?? 0, joinsNext: joined.next,
      joinsPrevious: joined.previous
    )
  }

  // MARK: What there is

  public override func viewDidLoad() {
    super.viewDidLoad()
    overrideUserInterfaceStyle = .dark
    view.backgroundColor = .clear
    view.clipsToBounds = true
    view.accessibilityViewIsModal = true
    // Right to left is ours: places are worked out, not laid out.
    view.semanticContentAttribute = isRightToLeft ? .forceRightToLeft : .forceLeftToRight
    backdrop.backgroundColor = .black
    frame.clipsToBounds = true
    frame.layer.cornerCurve = .continuous
    view.addSubview(backdrop)
    view.addSubview(frame)
    frame.addSubview(content)
    chromeFade.alpha = 0
    view.addSubview(chromeFade)
    chromeFade.addSubview(chrome)
    ticks.isRightToLeft = isRightToLeft
    chrome.addSubview(ticks)
    pauseMark.tintColor = UIColor(white: 1, alpha: 0.8)
    pauseMark.preferredSymbolConfiguration = UIImage.SymbolConfiguration(textStyle: .footnote)
    pauseMark.contentMode = .center
    pauseMark.alpha = 0
    chrome.addSubview(pauseMark)
    closeHost = host(MemoryButton(symbol: "xmark", size: 44, label: strings(S.close), identifier: "memory-close") { [weak self] in self?.leave() })
    musicHost = host(
      MemoryMusicButton(music: music, tr: strings) { [weak self] in
        self?.isChoosing = $0
        self?.cover()
      })
    play.stay = { [music] in music.stay($0) }
    suggest()
    let text = host(MemoryCaption(text: caption))
    text.view.isUserInteractionEnabled = false
    captionHost = text
    if model.ports.share != nil {
      shareHost = host(
        MemoryButton(symbol: "square.and.arrow.up", size: 48, label: strings(S.share), identifier: "memory-share") {
          [weak self] in self?.share()
        })
    }
    if model.ports.isFavorite != nil, model.ports.setFavorite != nil {
      heartHost = host(heartButton(false))
      heartHost?.view.isHidden = true
    }
    if model.ports.showInTimeline != nil {
      timelineHost = host(
        MemoryButton(symbol: "photo.on.rectangle.angled", size: 48, label: strings(S.view_in_timeline), identifier: "memory-timeline") {
          [weak self] in self?.showInTimeline()
        })
    }
    touches()
    let center = NotificationCenter.default
    for name in [UIApplication.didReceiveMemoryWarningNotification, UIApplication.didEnterBackgroundNotification] {
      center.addObserver(self, selector: #selector(releasePictures), name: name, object: nil)
    }
    center.addObserver(self, selector: #selector(loadPictures), name: UIApplication.willEnterForegroundNotification, object: nil)
    center.addObserver(self, selector: #selector(listened), name: UIAccessibility.voiceOverStatusDidChangeNotification, object: nil)
    play.isHeard = UIAccessibility.isVoiceOverRunning
  }

  private func host<Content: View>(_ content: Content) -> UIHostingController<Content> {
    let host = UIHostingController(rootView: content)
    host.view.backgroundColor = .clear
    host.safeAreaRegions = []
    addChild(host)
    chrome.addSubview(host.view)
    host.didMove(toParent: self)
    return host
  }

  private func touches() {
    finger.delegate = self
    finger.cancelsTouchesInView = false
    finger.delaysTouchesEnded = false
    finger.down = { [weak self] in self?.landed() }
    finger.moved = { [weak self] in self?.moved($0) }
    finger.up = { [weak self] in self?.lifted($0, $1, $2, $3) }
    finger.lost = { [weak self] in
      self?.hold(false)
      self?.stage.cancel()
    }
    view.addGestureRecognizer(finger)
  }

  /// Not what a button answers.
  public func gestureRecognizer(_: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
    guard let hit = touch.view else { return true }
    if hit is UIControl { return false }
    return [closeHost?.view, musicHost?.view, timelineHost?.view, shareHost?.view, heartHost?.view].allSatisfy { host in host.map { !hit.isDescendant(of: $0) } ?? true }
  }

  public override var prefersStatusBarHidden: Bool { true }
  public override var prefersHomeIndicatorAutoHidden: Bool { true }
  public override var canBecomeFirstResponder: Bool { true }

  /// The one on screen, for the bench to drive.
  @_spi(Bench) public private(set) static weak var shown: MemoryViewController?
  /// As the arrow keys: the next photo, or the next memory.
  @_spi(Bench) public func benchNext(memory: Bool) {
    guard !isLeaving else { return }
    if memory { return turn(to: play.memory + 1) }
    if !play.hasEnded { take(play.next(), byItself: false) }
  }
  /// As Escape: back into its card.
  @_spi(Bench) public func benchLeave() { if !isLeaving { leave() } }

  public override func viewDidAppear(_ animated: Bool) {
    super.viewDidAppear(animated)
    Self.shown = self
    // For the keys (keyCommands), a turn after the frame the opening draws: taking it reloads the keyboard's input views,
    // a quarter of that frame. Not once it is leaving or gone.
    DispatchQueue.main.async { [weak self] in
      guard let self, self.view.window != nil, !self.isLeaving, !self.isBeingDismissed,
        self.presentedViewController == nil else { return }
      self.becomeFirstResponder()
    }
    KeepAwake.set(true, by: self)
    if link == nil { start() }
  }

  public override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    KeepAwake.set(false, by: self)
    stop()
    music.close()
    if !isLeaving { places?.hide(nil) }
    shots.forEach { $0.set(up: false, reduced: true) }
  }

  public override func viewDidLayoutSubviews() {
    super.viewDidLayoutSubviews()
    let size = view.bounds.size
    guard size.width > 0, size.height > 0 else { return }
    stage.size = size
    stage.isRightToLeft = isRightToLeft
    if !isUnderWay { enter() }
    layoutChrome()
    render()
  }

  private func layoutChrome() {
    let size = view.bounds.size, inset = view.safeAreaInsets
    // The bottom ones lie over the home indicator, which is hidden here; the top ones below the island (the prototype the owner
    // approved had them beside it, where the island cut through the ticks). Sideways they stay clear of a notch.
    let safe = UIEdgeInsets(top: 0, left: inset.left, bottom: 0, right: inset.right)
    backdrop.frame = view.bounds
    chromeFade.frame = view.bounds
    chrome.bounds.size = size
    chrome.center = CGPoint(x: size.width / 2, y: size.height / 2)
    func mirrored(_ frame: CGRect) -> CGRect {
      isRightToLeft ? CGRect(x: size.width - frame.maxX, y: frame.minY, width: frame.width, height: frame.height) : frame
    }
    // The photo's ticks go below the top safe area, not beside the island: there they ran through it.
    let left = safe.left + 16, right = safe.right + 16, top = max(inset.top, 14) + 2
    ticks.frame = CGRect(x: left, y: top, width: size.width - left - right, height: 3)
    let line = top + 3 + 12
    closeHost?.view.frame = mirrored(CGRect(x: (isRightToLeft ? right : left), y: line, width: 44, height: 44))
    pauseMark.frame = mirrored(CGRect(x: size.width - (isRightToLeft ? left : right) - 44 - 12 - 24, y: line, width: 24, height: 44))
    musicHost?.view.frame = mirrored(CGRect(x: size.width - (isRightToLeft ? left : right) - 44, y: line, width: 44, height: 44))
    let bottom = size.height - max(safe.bottom, 16) - 4, edge = 20.0
    let start = (isRightToLeft ? safe.right : safe.left) + edge, end = (isRightToLeft ? safe.left : safe.right) + edge
    // From the trailing edge: in the timeline, the heart, share; the caption takes what is left.
    let buttons = [timelineHost, heartHost, shareHost].compactMap { $0?.view }
    for (k, button) in buttons.enumerated() {
      button.frame = mirrored(CGRect(x: size.width - end - 48 - Double(k) * 60, y: bottom - 48, width: 48, height: 48))
    }
    let button = Double(buttons.count) * 60
    let height = min(220, size.height * 0.4)
    captionHost?.view.frame = mirrored(CGRect(x: start, y: bottom - height, width: size.width - start - end - button, height: height))
  }

  // MARK: In and out

  private func enter() {
    isUnderWay = true
    let size = view.bounds.size, share = MemoryShape.sourceless
    card = play.current.flatMap { places?.rect($0.id) }.map { view.convert($0, from: nil) }
      ?? CGRect(x: size.width * (1 - share) / 2, y: size.height * (1 - share) / 2, width: size.width * share, height: size.height * share)
    if let memory = play.current { places?.hide(memory.id) }
    stage.shot.snap(to: Double(play.page(of: play.photo, in: play.memory)))
    stage.open()
    updateCaption(animated: false)
    if policy.reduced {
      stage.grow.snap(to: 1)
      view.alpha = 0
      LayerMotion.fade { self.view.alpha = 1 }
    }
    LayerMotion.chrome(true) { self.chromeFade.alpha = 1 }
    start()
  }

  private func start() {
    guard link == nil else { return }
    let new = CADisplayLink(target: self, selector: #selector(tick))
    new.add(to: .main, forMode: .common)
    link = new
    lastFrame = 0
    setRate(fast: true)
  }

  private func stop() {
    link?.invalidate()
    link = nil
  }

  /// `then`: when it has gone.
  func leave(then: @escaping () -> Void = {}) {
    if isLeaving { return }
    isLeaving = true
    after = then
    play.isReady = false
    updateMusic()
    let memory = play.memories.indices.contains(play.card) ? play.memories[play.card].id : nil
    places?.hide(memory)
    if let rect = memory.flatMap({ places?.rect($0) }) {
      card = view.convert(rect, from: nil)
    } else {
      let side = MemoryShape.vanishing
      card = CGRect(x: card.midX, y: card.midY, width: side, height: side)
    }
    LayerMotion.chrome(false) { self.chromeFade.alpha = 0 }
    if policy.reduced {
      LayerMotion.fade({ self.view.alpha = 0 }, then: { self.gone() })
    } else {
      stage.leave()
      setRate(fast: true)
    }
  }

  private func gone() {
    guard link != nil || policy.reduced else { return }
    stop()
    places?.hide(nil)
    model.closed()
    after()
    after = {}
  }

  private func share() {
    guard !isLeaving, let photo = play.shown else { return }
    model.ports.share?(photo)
  }

  private func heartButton(_ isOn: Bool) -> MemoryButton {
    MemoryButton(
      symbol: isOn ? "heart.fill" : "heart", size: 48, label: strings(isOn ? S.unfavorite : S.to_favorite), identifier: "memory-favorite"
    ) { [weak self] in self?.toggleHeart() }
  }

  /// The photo on screen changed, or what is known of it: its heart, once known, and none for one that cannot have one.
  private func updateHeart(_ photo: MemoryPhoto) {
    guard let heartHost, let isFavorite = model.ports.isFavorite else { return }
    if heart?.photo == photo {
      heartHost.view.isHidden = play.hasEnded || heart?.isOn == nil
      return
    }
    heart = (photo, nil)
    heartHost.view.isHidden = true
    Task { [weak self] in
      let isOn = await isFavorite(photo)
      guard let self, heart?.photo == photo else { return }
      showHeart(photo, isOn)
    }
  }

  private func showHeart(_ photo: MemoryPhoto, _ isOn: Bool?) {
    heart = (photo, isOn)
    heartHost?.rootView = heartButton(isOn ?? false)
    heartHost?.view.isHidden = play.hasEnded || isOn == nil
    updateElements()
  }

  /// At once on screen, and back if it did not happen.
  private func toggleHeart() {
    guard !isLeaving, let heart, let was = heart.isOn, let set = model.ports.setFavorite else { return }
    let photo = heart.photo
    showHeart(photo, !was)
    Task { [weak self] in
      let done = await set(photo, !was)
      guard let self, !done, self.heart?.photo == photo else { return }
      showHeart(photo, was)
    }
  }

  private func showInTimeline() {
    guard !isLeaving, let photo = play.shown else { return }
    play.isCovered = true
    Task {
      // Found before anything closes.
      let found = await model.destination(of: photo)
      play.isCovered = !isInFront
      guard let found else { return model.ports.say(strings(S.memories_not_in_timeline)) }
      leave { [model] in model.ports.showInTimeline?(found) }
    }
  }

  // MARK: Time

  private func setRate(fast: Bool) {
    isFast = fast
    // The marks fill slowly; 120 Hz only while something moves.
    link?.preferredFrameRateRange = fast
      ? CAFrameRateRange(minimum: 60, maximum: 120, preferred: 120) : CAFrameRateRange(minimum: 20, maximum: 60, preferred: 60)
  }

  @objc private func tick(_ link: CADisplayLink) {
    let seconds = lastFrame == 0 ? 0 : link.targetTimestamp - lastFrame
    lastFrame = link.targetTimestamp
    advance(seconds)
  }

  /// One frame. The clock is whoever calls it.
  func advance(_ seconds: Double) {
    let moves = stage.step(seconds, reduced: policy.reduced)
    if isLeaving, !policy.reduced, stage.grow.isResting {
      render()
      return gone()
    }
    if !isLeaving, !play.isReady, stage.grow.isResting {
      play.isReady = true
      updateVideo()
    }
    if let step = play.tick(seconds) { take(step, byItself: true) }
    if moves != isFast { setRate(fast: moves) }
    if moves || stage.grow.value != 1 { render() } else { showTicks() }
  }

  /// A change of photo or memory. What moves on by itself does not tick.
  private func take(_ step: MemoryPlay.Step, byItself: Bool) {
    switch step {
    case .again: break
    case let .photo(photo):
      if !byItself { Haptics.shared.play(.fastTick) }
      if policy.reduced { dissolve() }
      stage.show(page: play.page(of: photo, in: play.memory))
      updateCaption(animated: true)
      render()
    case .done:
      // A finger that holds something decides first.
      if stage.axis == .none { turn(to: play.memory + 1, byItself: byItself) }
    }
  }

  private func turn(to memory: Int, byItself: Bool = false) {
    guard !isLeaving, memory != play.memory, (0...play.memories.count).contains(memory) else { return }
    if !byItself { Haptics.shared.play(.longPress) }
    if policy.reduced { dissolve() }
    stage.turn(from: play.memory, to: memory)
    play.turn(to: memory)
    suggest()
    updateCaption(animated: false)
    render()
    if play.hasEnded { (pages[memory] as? MemoryEpilogue)?.bounce() }
    UIAccessibility.post(notification: .screenChanged, argument: play.hasEnded ? pages[memory] : element)
  }

  private func dissolve() { content.layer.add(LayerMotion.dissolve(Motion.quick), forKey: "in") }

  // MARK: Fingers

  private func landed() {
    guard !isLeaving else { return }
    hold(true)
    stage.down()
  }

  private func moved(_ translation: CGSize) {
    stage.drag(translation, opened)
    render()
  }

  private func lifted(_ translation: CGSize, _ speed: CGSize, _ at: CGPoint, _ seconds: Double) {
    hold(false)
    let isTap = seconds < MemoryTimes.tap && !Fingers.several
    switch stage.up(translation, speed: speed, at: at.x, isTap: isTap, opened) {
    case .none: break
    case .next: take(play.next(), byItself: false)
    case .previous: take(play.previous(), byItself: false)
    case .leave: leave()
    case let .memory(memory): turn(to: memory)
    }
    setRate(fast: true)
  }

  private func hold(_ on: Bool) {
    guard play.isHeld != on else { return }
    play.isHeld = on
    LayerMotion.fade { self.pauseMark.alpha = on ? 1 : 0 }
    updateVideo()
  }

  // MARK: Drawing

  private func render() {
    let open = opened, closing = stage.closing(open), size = stage.size
    let grown = min(max(stage.grow.value, 0), 1)
    backdrop.alpha = grown * (1 - MemoryShape.closeFade * closing)
    let outer = stage.frame(from: card)
    frame.bounds.size = outer.size
    frame.center = CGPoint(x: outer.midX, y: outer.midY)
    frame.layer.cornerRadius = stage.corner
    content.bounds.size = outer.size
    let shift = stage.closingShift(open), scale = 1 - MemoryShape.closeShrink * closing
    content.center = CGPoint(x: outer.width / 2 + shift.width, y: outer.height / 2 + shift.height)
    content.transform = CGAffineTransform(scaleX: scale, y: scale)
    chrome.alpha = max(0, 1 - 2 * closing)
    let visible = stage.places(open)
    for (memory, page) in pages where !visible.contains(where: { $0.memory == memory }) {
      (page as? MemoryPageView)?.all.forEach { $0.set(up: false, reduced: true) }
      page.removeFromSuperview()
      pages[memory] = nil
    }
    for (memory, offset) in visible {
      let page = pages[memory] ?? make(memory), away = min(1, abs(offset))
      page.transform = .identity
      page.bounds.size = outer.size
      page.center = CGPoint(x: outer.width / 2, y: outer.height / 2 + offset * size.height)
      let smaller = 1 - MemoryShape.awayShrink * away
      page.transform = CGAffineTransform(scaleX: smaller, y: smaller)
      page.layer.cornerRadius = away > 0.001 ? MemoryShape.awayCorner : 0
      guard let page = page as? MemoryPageView else { continue }
      let isOpen = memory == play.memory, photo = play.photo(of: memory), at = play.page(of: photo, in: memory)
      page.place(
        photo: photo, offset: { isOpen ? stage.offset(page: $0) : Double($0 - at) }, screen: size,
        titleAlpha: grown * (isOpen ? 1 - min(abs(stage.shot.value), 1) : photo == 0 ? 1 : 0), titleShift: isOpen ? stage.pullX.value : 0,
        reduced: policy.reduced
      )
      for shot in page.all {
        shot.set(up: isOpen && !isLeaving && shot === page.shot(photo), reduced: policy.reduced)
        shot.loadPicture(side: pictureSide)
      }
    }
    showTicks()
    settled()
  }

  private var pictureSide: Int { Int(min(stage.size.width, stage.size.height) * max(1, traitCollection.displayScale)) }

  private func make(_ memory: Int) -> UIView {
    let page: UIView
    if memory < play.memories.count {
      let shown = play.memories[memory]
      page = MemoryPageView(shown, play.pages(memory), title: words.title(shown), isRightToLeft: isRightToLeft) { [weak self, pictures, model, isRightToLeft] photo, k in
        let shot = MemoryShot(photo, isOdd: k % 2 == 1, isRightToLeft: isRightToLeft, pictures, video: model.ports.video)
        shot.onChange = { self?.settled() }
        return shot
      }
    } else {
      page = MemoryEpilogue(strings, isReduced: policy.reduced) { [weak self] in self?.turn(to: 0) }
    }
    pages[memory] = page
    content.addSubview(page)
    return page
  }

  private var shots: [MemoryShot] { pages.values.compactMap { $0 as? MemoryPageView }.flatMap(\.all) }
  private var upShot: MemoryShot? { (pages[play.memory] as? MemoryPageView)?.shot(play.photo) }

  /// The photo that is up has come, or will not.
  private func settled() {
    let shot = upShot
    if !play.hasEnded { play.wait(shot?.isSettled == false) }
    let note = shot?.hasNoVideo == true ? strings(S.memories_video_needs_server) : ""
    if caption.note != note { caption.note = note }
    updateVideo()
    // What comes next is here when it is wanted.
    if shot?.isSettled == true, warmed != opened {
      warmed = opened
      for photo in play.ahead(2) { pictures.warm(photo, .screen, side: pictureSide) }
    }
  }

  private func updateVideo() {
    upShot?.play(play.isReady && !play.isHeld && !play.isCovered && !isLeaving)
    updateMusic()
  }

  /// It goes on over the closing page, and while one chooses it is what one listens to.
  private func updateMusic() { music.pause(isLeaving || !isInFront || !isChoosing && (!play.isReady || play.isHeld)) }

  private func suggest() { if let memory = play.current { music.suggest(MusicFacts(memory).track) } }

  private func showTicks() {
    ticks.isHidden = play.hasEnded
    ticks.show(count: play.current?.photos.count ?? 0, photo: play.photo, progress: play.progress)
  }

  private func updateCaption(animated: Bool) {
    captionHost?.view.isHidden = play.hasEnded
    timelineHost?.view.isHidden = play.hasEnded
    shareHost?.view.isHidden = play.hasEnded
    guard let memory = play.current, let photo = play.shown else {
      heartHost?.view.isHidden = true
      return updateElements()
    }
    updateHeart(photo)
    let change = {
      self.caption.title = self.words.title(memory, photo: photo)
      self.caption.date = self.words.date(photo)
      self.caption.city = photo.facts.city ?? ""
    }
    if animated { withAnimation(policy.reduced ? policy.fade() : Motion.shot.animation, change) } else { change() }
    updateElements()
  }

  @objc private func releasePictures() {
    pictures.dropAll()
    warmed = nil
    shots.forEach { $0.dropPicture() }
  }

  @objc private func loadPictures() { shots.forEach { $0.loadPicture(side: pictureSide) } }

  // MARK: Who does not see it, and who does not touch it

  @objc private func listened() {
    play.isHeard = UIAccessibility.isVoiceOverRunning
    updateElements()
  }

  private func updateElements() {
    let element = element ?? MemoryElement(accessibilityContainer: view as Any)
    self.element = element
    element.step = { [weak self] way in
      guard let self else { return }
      take(way > 0 ? play.next() : play.previous(), byItself: false)
      UIAccessibility.post(notification: .layoutChanged, argument: self.element)
    }
    element.accessibilityFrameInContainerSpace = view.bounds.insetBy(dx: 0, dy: 110)
    element.accessibilityTraits = [.image, .adjustable]
    element.accessibilityIdentifier = "memory-photo"
    if let memory = play.current, let photo = play.shown {
      let position = strings(S.memories_photo_of, ["index": .number(play.photo + 1), "count": .number(memory.photos.count)])
      element.accessibilityLabel = [words.title(memory, photo: photo), words.date(photo), photo.facts.city].compactMap(\.self).joined(separator: ", ")
      element.accessibilityValue = position
      func action(_ key: StringKey, _ act: @escaping () -> Void) -> UIAccessibilityCustomAction {
        UIAccessibilityCustomAction(name: strings(key)) { _ in
          act()
          return true
        }
      }
      element.accessibilityCustomActions = [
        action(S.memories_next_photo) { [weak self] in self?.element?.step(1) },
        action(S.memories_previous_photo) { [weak self] in self?.element?.step(-1) },
        action(S.next_memory) { [weak self] in if let self { turn(to: play.memory + 1) } },
        action(S.previous_memory) { [weak self] in if let self { turn(to: play.memory - 1) } },
      ]
      let elements: [NSObject?] = [closeHost?.view, musicHost?.view, element, shareHost?.view, heartHost?.view, timelineHost?.view]
      view.accessibilityElements = elements.compactMap(\.self)
    } else {
      view.accessibilityElements = [closeHost?.view, pages[play.memory]].compactMap(\.self)
    }
  }

  public override func accessibilityPerformEscape() -> Bool {
    leave()
    return true
  }

  public override func accessibilityPerformMagicTap() -> Bool {
    hold(!play.isHeld)
    return true
  }

  public override var keyCommands: [UIKeyCommand]? {
    func key(_ input: String, _ title: String) -> UIKeyCommand {
      let command = UIKeyCommand(input: input, modifierFlags: [], action: #selector(pressed(_:)))
      command.wantsPriorityOverSystemBehavior = true
      command.discoverabilityTitle = title
      return command
    }
    return [
      key(UIKeyCommand.inputEscape, strings(S.close)), key(UIKeyCommand.inputRightArrow, strings(S.memories_next_photo)),
      key(UIKeyCommand.inputLeftArrow, strings(S.memories_previous_photo)), key(UIKeyCommand.inputDownArrow, strings(S.next_memory)),
      key(UIKeyCommand.inputUpArrow, strings(S.previous_memory)), key(" ", strings(S.pause)),
    ]
  }

  @objc private func pressed(_ command: UIKeyCommand) {
    guard !isLeaving else { return }
    switch command.input {
    case UIKeyCommand.inputEscape: leave()
    case " ": hold(!play.isHeld)
    case UIKeyCommand.inputDownArrow: turn(to: play.memory + 1)
    case UIKeyCommand.inputUpArrow: turn(to: play.memory - 1)
    case UIKeyCommand.inputLeftArrow, UIKeyCommand.inputRightArrow:
      if play.hasEnded { return }
      let isOn = (command.input == UIKeyCommand.inputRightArrow) != isRightToLeft
      take(isOn ? play.next() : play.previous(), byItself: false)
    default: break
    }
  }
}
#endif
