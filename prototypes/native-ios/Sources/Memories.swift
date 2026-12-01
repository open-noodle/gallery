import AVKit
import SwiftUI
import UIKit

// MARK: the lane on the timeline

/// Memories at the top of Photos, scrolling with them. Each photo drifts a little inside its card.
final class MemoryLane: UIView, UIScrollViewDelegate {
  static let height: Double = 226
  private let scroll = UIScrollView()
  private var cards: [Card] = []
  private(set) var list: [Memory] = []
  var open: (Int) -> Void = { _ in }
  var rtl = false

  override init(frame: CGRect) {
    super.init(frame: frame)
    scroll.showsHorizontalScrollIndicator = false
    scroll.alwaysBounceHorizontal = true
    scroll.delegate = self
    scroll.clipsToBounds = false
    scroll.delaysContentTouches = true
    addSubview(scroll)
    accessibilityLabel = "Memories"
  }

  required init?(coder: NSCoder) { fatalError() }

  func set(_ l: [Memory]) {
    if l == list { return }
    list = l
    cards.forEach { $0.removeFromSuperview() }
    cards = l.enumerated().map { k, m in
      let c = Card(m)
      c.addAction(UIAction { [weak self] _ in
        if Fingers.several { return }
        Haptics.tick()
        self?.open(k)
      }, for: .touchUpInside)
      scroll.addSubview(c)
      return c
    }
    setNeedsLayout()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    scroll.frame = bounds
    let w: CGFloat = bounds.width > 700 ? 190 : 154, h = bounds.height - 22, g: CGFloat = 10
    let total = CGFloat(cards.count) * (w + g) - g + 32
    scroll.contentSize = CGSize(width: max(bounds.width, total), height: bounds.height)
    for (k, c) in cards.enumerated() {
      let x = 16 + CGFloat(k) * (w + g)
      c.transform = .identity
      c.frame = CGRect(x: rtl ? scroll.contentSize.width - x - w : x, y: 6, width: w, height: h)
    }
    if rtl && scroll.contentOffset.x == 0 { scroll.contentOffset.x = scroll.contentSize.width - bounds.width }
    drift()
  }

  func scrollViewDidScroll(_ s: UIScrollView) { drift() }

  private func drift() {
    let mid = scroll.contentOffset.x + bounds.width / 2
    for c in cards { c.drift = Policy.reduced ? 0 : ((c.center.x - mid) / bounds.width).clamped(-1, 1) }
  }

  /// Where a card is in the window now, or nil when it is out of sight.
  func rect(_ k: Int) -> CGRect? {
    guard window != nil, cards.indices.contains(k) else { return nil }
    let r = cards[k].convert(cards[k].bounds, to: nil)
    return r.maxX > 20 && r.minX < window!.bounds.width - 20 && r.maxY > 60 && r.minY < window!.bounds.height - 60 ? r : nil
  }

  func hide(_ k: Int?) { for (n, c) in cards.enumerated() { c.alpha = n == k ? 0 : 1 } }

  /// Brings a card into sight, so the viewer can close into it.
  func reveal(_ k: Int) {
    guard cards.indices.contains(k) else { return }
    scroll.scrollRectToVisible(cards[k].frame.insetBy(dx: -16, dy: 0), animated: false)
  }

  private final class Card: UIControl {
    private let image = UIImageView(), shadeLayer = CAGradientLayer(), title = UILabel(), box = UIView()
    var drift: CGFloat = 0 { didSet { image.transform = CGAffineTransform(translationX: -drift * 26, y: 0) } }

    init(_ m: Memory) {
      super.init(frame: .zero)
      box.isUserInteractionEnabled = false
      box.clipsToBounds = true
      box.layer.cornerRadius = 26
      box.layer.cornerCurve = .continuous
      box.backgroundColor = UIColor(rgb: Fixtures.colors[m.cover])
      addSubview(box)
      image.contentMode = .scaleAspectFill
      image.image = (Covers.peek(m.cover, true) ?? Hashes.get(m.cover)).map { UIImage(cgImage: $0) }
      box.addSubview(image)
      shadeLayer.colors = [UIColor.clear.cgColor, UIColor(shade(Fixtures.colors[m.cover])).withAlphaComponent(0.85).cgColor]
      shadeLayer.locations = [0.45, 1]
      box.layer.addSublayer(shadeLayer)
      title.text = m.title
      title.font = .systemFont(ofSize: 17, weight: .bold)
      title.textColor = .white
      title.numberOfLines = 2
      box.addSubview(title)
      isAccessibilityElement = true
      accessibilityLabel = "Memory, \(m.title)"
      accessibilityTraits = .button
      Task { @MainActor [weak self] in
        guard let i = await Covers.load(m.cover, true), let self else { return }
        let t = CATransition()
        t.type = .fade
        t.duration = Motion.base
        image.layer.add(t, forKey: "in")
        image.image = UIImage(cgImage: i)
      }
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
      super.layoutSubviews()
      box.frame = bounds
      let d = drift
      image.transform = .identity
      image.frame = bounds.insetBy(dx: -28, dy: 0)
      drift = d
      CATransaction.begin()
      CATransaction.setDisableActions(true)
      shadeLayer.frame = bounds
      CATransaction.commit()
      let s = title.sizeThatFits(CGSize(width: bounds.width - 28, height: 60))
      title.frame = CGRect(x: 14, y: bounds.height - s.height - 13, width: bounds.width - 28, height: s.height)
    }

    override var isHighlighted: Bool {
      didSet {
        if isHighlighted == oldValue { return }
        let k: CGFloat = isHighlighted ? 0.96 : 1
        let was = layer.presentation()?.transform ?? layer.transform
        layer.transform = CATransform3DMakeScale(k, k, 1)
        if !Policy.reduced { layer.add(spring("transform", isHighlighted ? Motion.snappy : Motion.bouncy, from: was), forKey: "press") }
      }
    }
  }
}

// MARK: the viewer

/// Runs the clock: what is showing, how far along it is, and whether a finger holds it.
@Observable final class MemoryPlayer {
  let list: [Memory]
  @ObservationIgnored let store: Store
  private(set) var m: Int
  private(set) var i = 0
  private var left = (m: -1, i: 0)
  /// 1 forwards, -1 back: which way the last change went.
  private(set) var way = 1
  var held = false
  var ready = false
  private(set) var progress = 0.0
  @ObservationIgnored private var link: CADisplayLink?
  @ObservationIgnored private var last = 0.0
  @ObservationIgnored private var cache: [Int: [Int]] = [:]
  @ObservationIgnored var finished: () -> Void = {}

  init(_ list: [Memory], _ at: Int, _ store: Store) {
    self.list = list
    self.store = store
    m = at
  }

  /// The photos of a memory, oldest first, without repeats, at most 24.
  func rows(_ k: Int) -> [Int] {
    if let r = cache[k] { return r }
    guard list.indices.contains(k) else { return [] }
    var seen = Set<Int32>(), out: [Int] = []
    for r in (list[k].from..<list[k].until).reversed() where !store.has(r, Flags.trashed | Flags.locked | Flags.archived | Flags.gone) && seen.insert(store.src[r]).inserted { out.append(r) }
    // The card's own photo opens the memory, so what was tapped is what grows.
    if let c = out.firstIndex(where: { Int(store.src[$0]) == list[k].cover }) { out.insert(out.remove(at: c), at: 0) }
    let r = Array(out.prefix(24))
    cache[k] = r
    return r
  }

  /// The photo a memory shows, also while it is on its way out.
  func at(_ k: Int) -> Int { k == m ? i : k == left.m ? left.i : 0 }

  var ended: Bool { m >= list.count }
  var row: Int? { rows(m).indices.contains(i) ? rows(m)[i] : nil }
  private var length: Double {
    guard let r = row else { return 5 }
    let fx = store.photo(r)
    return fx.video ? (Double(fx.ms) / 1000).clamped(3, 15) : 5
  }

  func start() {
    let l = CADisplayLink(target: self, selector: #selector(tick))
    l.preferredFrameRateRange = CAFrameRateRange(minimum: 20, maximum: 60, preferred: 60)
    l.add(to: .main, forMode: .common)
    link = l
  }

  func stop() {
    link?.invalidate()
    link = nil
  }

  @objc private func tick(_ l: CADisplayLink) {
    let dt = min(0.1, l.timestamp - last)
    last = l.timestamp
    if held || !ready || ended || UIAccessibility.isVoiceOverRunning { return }
    progress += dt / length
    if progress >= 1 { next() }
  }

  func next() {
    way = 1
    if i + 1 < rows(m).count {
      go(i + 1)
      Haptics.fastTick()
    } else { finished() }
  }

  func previous() {
    way = -1
    if i > 0 {
      go(i - 1)
      Haptics.fastTick()
    } else { progress = 0 }
  }

  private func go(_ n: Int) {
    progress = 0
    withAnimation(Policy.reduced ? Policy.fade() : Motion.shot.anim) { i = n }
  }

  func memory(_ n: Int) {
    way = n > m ? 1 : -1
    left = (m, i)
    m = n
    i = 0
    progress = 0
    Haptics.longPress()
  }
}

/// A shape that goes from the card to the whole screen.
private struct Grow: ViewModifier, Animatable {
  var p: Double
  let from: CGRect, size: CGSize
  var animatableData: Double {
    get { p }
    set { p = newValue }
  }

  func body(content: Content) -> some View {
    let q = max(-0.15, p)
    let w = from.width + (size.width - from.width) * q, h = from.height + (size.height - from.height) * q
    content
      .frame(width: max(1, w), height: max(1, h))
      .clipShape(.rect(cornerRadius: max(0, 26 + (50 - 26) * max(0, q) * (q < 1 ? 1 : 0)), style: .continuous))
      .position(x: from.midX + (size.width / 2 - from.midX) * q, y: from.midY + (size.height / 2 - from.midY) * q)
  }
}

struct MemoryViewer: View {
  let app: Model, open: OpenMemory
  @State private var play: MemoryPlayer
  @State private var p = 0.0 // 0 in its card, 1 the whole screen
  @State private var from = CGRect.zero
  @State private var pull = CGSize.zero
  @State private var axis = 0 // 1 across photos, 2 across memories
  @State private var downAt: Date?
  @State private var closing = false
  @State private var chrome = 0.0

  init(app: Model, open: OpenMemory) {
    self.app = app
    self.open = open
    _play = State(initialValue: MemoryPlayer(open.list, open.index, app.store))
  }

  var body: some View {
    GeometryReader { geo in
      let size = geo.size
      ZStack {
        Color.black.opacity(p.clamped(0, 1) * (1 - 0.6 * close(size))).ignoresSafeArea()
        ZStack {
          ForEach(visible, id: \.self) { k in page(k, size, geo.safeAreaInsets) }
        }
        .scaleEffect(1 - 0.14 * close(size))
        .offset(closingPull(size))
        .modifier(Grow(p: p, from: from, size: size))
      }
      .contentShape(Rectangle())
      .gesture(touch(size))
      .overlay(alignment: .top) { top(geo.safeAreaInsets).opacity(chrome * (1 - close(size) * 2)) }
      .overlay(alignment: .bottom) { bottom(geo.safeAreaInsets).opacity(chrome * (1 - close(size) * 2)) }
      .onAppear { enter(size) }
      .onDisappear { play.stop() }
    }
    .ignoresSafeArea()
    .environment(\.colorScheme, .dark)
    .statusBarHidden()
    .accessibilityAction(.escape) { leave() }
    .accessibilityAction(named: "Next photo") { play.next() }
    .accessibilityAction(named: "Previous photo") { play.previous() }
  }

  // MARK: pages

  private var visible: [Int] { [play.m - 1, play.m, play.m + 1].filter { $0 >= 0 && $0 <= open.list.count && ($0 == play.m || axis == 2) } }

  /// How far a pull past either end has gone towards closing, 0 to 1.
  private func close(_ s: CGSize) -> Double {
    guard axis == 2 else { return 0 }
    if pull.height > 0 && play.m == 0 { return (pull.height / (s.height * 0.5)).clamped(0, 1) }
    if pull.height < 0 && play.ended { return (-pull.height / (s.height * 0.5)).clamped(0, 1) }
    return 0
  }

  private func closingPull(_ s: CGSize) -> CGSize { close(s) > 0 ? pull : .zero }

  @ViewBuilder private func page(_ k: Int, _ s: CGSize, _ safe: EdgeInsets) -> some View {
    let dy = axis == 2 && close(s) == 0 ? pull.height : 0
    let at = CGFloat(k - play.m) * s.height + dy
    let away = min(1, abs(at) / s.height)
    ZStack {
      if k == open.list.count { Epilogue(again: { turn(0) }) } else { MemoryPage(play: play, k: k, size: s, dx: axis == 1 && k == play.m ? pull.width : 0, title: p) }
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .clipShape(.rect(cornerRadius: away > 0.001 ? 44 : 0, style: .continuous))
    .scaleEffect(1 - 0.1 * away)
    .offset(y: at)
  }

  // MARK: chrome

  private func top(_ safe: EdgeInsets) -> some View {
    VStack(spacing: 12) {
      if !play.ended { Ticks(play: play) }
      HStack {
        Button { leave() } label: { Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 44, height: 44) }
          .glassEffect(.regular.interactive(), in: .circle).accessibilityLabel("Close")
        Spacer()
        if play.held { Image(systemName: "pause.fill").font(.footnote).foregroundStyle(.white.opacity(0.8)).transition(.opacity) }
      }
    }
    .padding(.horizontal, 16)
    .padding(.top, max(safe.top, 14) + 2)
    .tint(.white)
  }

  @ViewBuilder private func bottom(_ safe: EdgeInsets) -> some View {
    if let r = play.row {
      HStack {
        VStack(alignment: .leading, spacing: 1) {
          Text(open.list[play.m].title).font(.footnote.weight(.medium)).foregroundStyle(.white.opacity(0.75))
          Text(Day.plain(Int(app.store.day[r]))).font(.subheadline.weight(.semibold)).contentTransition(.numericText())
          if let c = app.store.photo(r).city { Text(c).font(.footnote).foregroundStyle(.white.opacity(0.75)) }
        }
        .foregroundStyle(.white)
        .shadow(color: .black.opacity(0.5), radius: 6)
        Spacer()
        Button { timeline(r) } label: { Image(systemName: "photo.on.rectangle.angled").font(.body.weight(.semibold)).frame(width: 48, height: 48) }
          .glassEffect(.regular.interactive(), in: .circle).accessibilityLabel("View in timeline")
      }
      .padding(.horizontal, 20)
      .padding(.bottom, max(safe.bottom, 16) + 4)
      .tint(.white)
    }
  }

  // MARK: touch: one finger taps, holds, swipes photos or memories

  private func touch(_ s: CGSize) -> some Gesture {
    DragGesture(minimumDistance: 0)
      .onChanged { g in
        if closing { return }
        if downAt == nil {
          downAt = Date()
          withAnimation(Policy.fade()) { play.held = true }
        }
        let t = g.translation
        if axis == 0 && hypot(t.width, t.height) > 12 { axis = abs(t.width) > abs(t.height) ? 1 : 2 }
        if axis == 1 {
          let end = (play.i == 0 && t.width > 0) || (play.i == play.rows(play.m).count - 1 && t.width < 0 && play.m == open.list.count)
          pull = CGSize(width: t.width * (end || play.ended ? 0.3 : 1), height: 0)
        }
        if axis == 2 { pull = CGSize(width: close(s) > 0 ? t.width * 0.6 : 0, height: t.height) }
      }
      .onEnded { g in
        let quick = downAt.map { Date().timeIntervalSince($0) < 0.28 } ?? false
        downAt = nil
        let was = axis
        withAnimation(Policy.fade()) { play.held = false }
        if closing { return }
        if was == 0 {
          if quick && !play.ended && !Fingers.several { if g.location.x < s.width * 0.33 { play.previous() } else { play.next() } }
          return
        }
        let v = g.velocity, t = g.translation
        if was == 1 {
          let on = t.width < -s.width * 0.22 || v.width < -500, back = t.width > s.width * 0.22 || v.width > 500
          withAnimation(Policy.move(Motion.turn)) { pull = .zero }
          if !play.ended { if on { play.next() } else if back { play.previous() } }
          axis = 0
          return
        }
        let d = t.height, fast = abs(v.height) > 500
        if close(s) > 0 && (abs(d) > s.height * 0.14 || (fast && v.height * d > 0)) { return leave() }
        if d < 0 && !play.ended && (-d > s.height * 0.2 || v.height < -500) { return turn(play.m + 1, s, d) }
        if d > 0 && play.m > 0 && (d > s.height * 0.2 || v.height > 500) { return turn(play.m - 1, s, d) }
        withAnimation(Policy.move(Motion.turn)) { pull = .zero } completion: { axis = 0 }
      }
  }

  /// To another memory, continuing from where the finger left it.
  private func turn(_ n: Int, _ s: CGSize? = nil, _ d: CGFloat = 0) {
    let h = s?.height ?? UIScreen.main.bounds.height
    let step: CGFloat = n > play.m ? 1 : -1
    axis = 2
    pull = CGSize(width: 0, height: d + step * h)
    play.memory(n)
    withAnimation(Policy.reduced ? nil : Motion.turn.anim) { pull = .zero } completion: { if pull == .zero { axis = 0 } }
  }

  // MARK: in and out

  private func enter(_ size: CGSize) {
    let r = open.rect(open.index)
    from = r ?? CGRect(x: size.width * 0.05, y: size.height * 0.05, width: size.width * 0.9, height: size.height * 0.9)
    open.hide(open.index)
    play.finished = { if !closing && axis == 0 { turn(play.m + 1) } }
    play.start()
    withAnimation(Policy.reduced ? Policy.fade() : Motion.flight.anim) { p = 1 } completion: { play.ready = true }
    withAnimation(.easeOut(duration: Motion.quick).delay(0.06)) { chrome = 1 }
  }

  private func leave() {
    if closing { return }
    closing = true
    play.ready = false
    let k = min(play.m, open.list.count - 1)
    open.hide(k)
    if let r = open.rect(k) { from = r } else { from = CGRect(x: from.midX, y: from.midY, width: 10, height: 10) }
    withAnimation(.easeOut(duration: 0.09)) { chrome = 0 }
    withAnimation(Policy.reduced ? Policy.fade() : Motion.flight.anim) {
      p = 0
      pull = .zero
    } completion: {
      open.hide(nil)
      app.memory = nil
    }
  }

  private func timeline(_ r: Int) {
    leave()
    DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
      app.tab = 0
      app.photos.go(2)
      let i = app.photos.lib.find(r)
      if i >= 0 { app.photos.view?.jump(i) }
    }
  }
}

/// One memory: its photos slide and dissolve, and each drifts slowly while it is up.
private struct MemoryPage: View {
  let play: MemoryPlayer, k: Int, size: CGSize, dx: CGFloat, title: Double

  var body: some View {
    let rows = play.rows(k), at = play.at(k)
    ZStack {
      ForEach(Array(max(0, at - 1)...max(0, min(rows.count - 1, at + 1))).filter { rows.indices.contains($0) }, id: \.self) { n in
        Shot(src: Int(play.store.src[rows[n]]), showing: n == at && k == play.m, odd: n % 2 == 1)
          .offset(x: CGFloat(n - at) * size.width + dx)
          .zIndex(n == at ? 1 : 0)
      }
      if at == 0, play.list.indices.contains(k) {
        VStack {
          Spacer()
          Text(play.list[k].title).font(.system(size: 38, weight: .bold)).kerning(-0.8).foregroundStyle(.white).shadow(color: .black.opacity(0.5), radius: 12)
            .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 22).padding(.bottom, 128).opacity(title)
        }
        .offset(x: dx)
        .transition(.opacity)
        .zIndex(2)
      }
    }
    .background(Color.black)
    .clipped()
  }
}

private struct Shot: View {
  let src: Int, showing: Bool, odd: Bool
  @State private var img: CGImage?
  @State private var drift = false

  /// Fills a card, shows the whole photo on the whole screen, and anything between on the way.
  static func size(_ r: CGFloat, _ b: CGSize, fill: Bool) -> CGSize {
    let shape = b.width / max(1, b.height)
    let cover = r > shape ? CGSize(width: b.height * r, height: b.height) : CGSize(width: b.width, height: b.width / r)
    if fill { return cover }
    let fit = r > shape ? CGSize(width: b.width, height: b.width / r) : CGSize(width: b.height * r, height: b.height)
    let t = ((b.height - 230) / max(1, UIScreen.main.bounds.height - 230)).clamped(0, 1)
    return CGSize(width: max(1, cover.width + (fit.width - cover.width) * t), height: max(1, cover.height + (fit.height - cover.height) * t))
  }

  var body: some View {
    let fx = Fixtures.photos[src]
    GeometryReader { g in
      let screen = g.size.width / max(1, g.size.height)
      // Nearly the screen's shape: fill it. Otherwise the whole photo, on its own colour.
      let fill = screen * 0.75 < fx.ratio && screen * 1.25 > fx.ratio
      let tone = HSV(Fixtures.colors[src])
      ZStack {
        LinearGradient(colors: [Color(hue: Double(tone.h / 6), saturation: Double(tone.s), brightness: Double(tone.v * 0.42)), Color(hue: Double(tone.h / 6), saturation: Double(tone.s), brightness: Double(tone.v * 0.2))], startPoint: .top, endPoint: .bottom)
        let box = Shot.size(fx.ratio, g.size, fill: fill)
        ZStack {
          if let i = img ?? Covers.peek(src, true) ?? Covers.peek(src, false) ?? Hashes.get(src) { Image(decorative: i, scale: 1).resizable().scaledToFill().frame(width: box.width, height: box.height).clipped() }
        }
        .frame(width: g.size.width, height: g.size.height)
        .scaleEffect(drift ? 1.09 : 1.0, anchor: odd ? .topTrailing : .bottomLeading)
        .clipped()
        if fx.video && showing { Clip(src: src).aspectRatio(fx.ratio, contentMode: fill ? .fill : .fit) }
        LinearGradient(stops: [.init(color: .black.opacity(0.45), location: 0), .init(color: .clear, location: 0.2), .init(color: .clear, location: 0.66), .init(color: .black.opacity(0.6), location: 1)], startPoint: .top, endPoint: .bottom)
      }
    }
    .task { if let i = await Covers.load(src, true) { withAnimation(Policy.fade()) { img = i } } }
    .onChange(of: showing, initial: true) {
      if showing && !Policy.reduced { withAnimation(.linear(duration: 7)) { drift.toggle() } }
    }
  }
}

private struct Clip: UIViewRepresentable {
  let src: Int
  final class V: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    let player = AVPlayer()
  }

  func makeUIView(context: Context) -> V {
    let v = V()
    v.player.isMuted = true
    v.player.replaceCurrentItem(with: AVPlayerItem(url: Fixtures.clip(src)))
    (v.layer as! AVPlayerLayer).player = v.player
    (v.layer as! AVPlayerLayer).videoGravity = .resizeAspectFill
    v.player.play()
    return v
  }

  func updateUIView(_ v: V, context: Context) {}
  static func dismantleUIView(_ v: V, coordinator: ()) { v.player.pause() }
}

private struct Ticks: View {
  let play: MemoryPlayer
  var body: some View {
    let n = play.rows(play.m).count
    HStack(spacing: n > 14 ? 2 : 4) {
      ForEach(0..<n, id: \.self) { k in
        Capsule().fill(.white.opacity(0.32)).overlay(alignment: .leading) {
          GeometryReader { g in Capsule().fill(.white).frame(width: g.size.width * (k < play.i ? 1 : k == play.i ? play.progress.clamped(0, 1) : 0)) }
        }
        .clipShape(.capsule)
      }
    }
    .frame(height: 3)
    .accessibilityLabel("Photo \(play.i + 1) of \(n)")
  }
}

private struct Epilogue: View {
  let again: () -> Void
  var body: some View {
    VStack(spacing: 14) {
      Image(systemName: "checkmark.circle").font(.system(size: 60, weight: .light)).foregroundStyle(.tint).symbolEffect(.bounce, options: .nonRepeating)
      Text("All caught up").font(.title.weight(.bold))
      Text("Check back tomorrow for more memories").foregroundStyle(.white.opacity(0.75))
      Button("Start over", action: again).font(.headline).padding(.horizontal, 22).frame(height: 48).glassEffect(.regular.interactive(), in: .capsule).padding(.top, 10)
      Text("Swipe up to close").font(.footnote).foregroundStyle(.white.opacity(0.6)).padding(.top, 40)
    }
    .foregroundStyle(.white)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color.black)
  }
}
