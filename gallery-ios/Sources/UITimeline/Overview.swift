#if canImport(UIKit)
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Caption color taken from the photo, dark enough for white text.
private func shade(_ c: UInt32) -> Color {
  var h = HSV(c)
  h.v = min(h.v, 0.2)
  return Color(uiColor: h.ui)
}

private func vivid(_ c: UInt32) -> UIColor {
  var h = HSV(c)
  h.s = min(h.s * 1.2, 0.7)
  h.v = h.v.clamped(0.8, 0.97)
  return h.ui
}

extension TimelineModel {
  func photosText(_ n: Int) -> String { strings(S.memory_assets_count, ["count": .number(n)]) }
}

/// A photo filling its frame: color, then hash, then the picture.
private struct Cover: View {
  let s: TimelineModel
  let key: RowKey, color: UInt32
  var size = Covers.Size.large
  @State private var img: CGImage?
  @State private var loaded: RowKey?

  init(_ s: TimelineModel, _ index: TimelineIndex, _ i: Int, _ size: Covers.Size = .large) {
    self.s = s
    key = index.key(i)
    color = index.color(i)
    self.size = size
  }

  var body: some View {
    let covers = s.thumbs.covers
    let now = loaded == key ? img : covers.peek(key, size)
    Color(rgb: color)
      .overlay {
        if now == nil, let h = s.thumbs.placeholder(key) { Image(decorative: h, scale: 1).resizable().scaledToFill() }
        if let now { Image(decorative: now, scale: 1).resizable().scaledToFill().transition(.opacity) }
      }
      .clipped()
      .task(id: key) {
        if covers.peek(key, size) != nil { return }
        guard let i = await covers.load(key, size) else { return }
        withAnimation(MotionPolicy.grid.fade(Motion.base)) {
          img = i
          loaded = key
        }
      }
  }
}

struct Press: ButtonStyle {
  var scale = 0.96
  func makeBody(configuration c: Configuration) -> some View {
    c.label.scaleEffect(c.isPressed ? scale : 1).animation(
      MotionPolicy.grid.move(c.isPressed ? Motion.snappy : Motion.bouncy), value: c.isPressed)
  }
}

private let gap: CGFloat = 12

/// Cards are pictures of one size, and their text stays inside of them.
private enum CardType {
  static let most = DynamicTypeSize.accessibility1
}

private func mostColumns(_ w: CGFloat) -> Int { max(2, Int(w / 172)) }

/// Where on the screen something was tapped, so the next view can grow out of it.
func unit(_ p: CGPoint) -> UnitPoint {
  let s =
    (UIApplication.shared.connectedScenes.first as? UIWindowScene)?.windows.first?.bounds.size ?? CGSize(width: 400, height: 800)
  return UnitPoint(x: (p.x / s.width).clamped(0, 1), y: (p.y / s.height).clamped(0, 1))
}

/// Pinch changes how many cards share a row, the same way round as in All: together for more, apart for bigger.
private struct Pinchable: ViewModifier {
  let cols: Int, most: Int
  @Binding var active: Bool
  let set: (Int) -> Void
  @State private var base: CGFloat = 1
  @State private var pull: CGFloat = 1
  @State private var at = UnitPoint.center

  func body(content: Content) -> some View {
    content
      .scaleEffect(pull, anchor: at)
      .simultaneousGesture(
        MagnifyGesture(minimumScaleDelta: 0.02)
          .onChanged { v in
            if !active { active = true }
            at = v.startAnchor
            let g = v.magnification / base
            let more = g < 0.8, fewer = g > 1.25
            let to = more && cols < most ? cols + 1 : fewer && cols > 1 ? cols - 1 : cols
            if to != cols {
              // Continue from the size the cards have on screen right now.
              pull = (pull * CGFloat(to) / CGFloat(cols)).clamped(0.6, 1.7)
              set(to)
              Haptics.shared.play(.tick)
              base = v.magnification
              withAnimation(MotionPolicy.grid.move(Motion.photo)) { pull = 1 }
            } else {
              pull = 1 + (g.clamped(0.7, 1.4) - 1) * 0.45
            }
          }
          .onEnded { _ in
            active = false
            base = 1
            withAnimation(MotionPolicy.grid.move(Motion.recoil)) { pull = 1 }
          }
      )
  }
}

// MARK: the scroll of cards

struct CardSlot: Identifiable {
  enum Kind { case card, heading }
  /// Its month or year, which another snapshot has too.
  let id: Int
  let kind: Kind, rect: CGRect, period: Period

  /// The same id twice only in a list that is not in the order of time.
  static func unique(_ id: Int, _ used: inout Set<Int>) -> Int {
    var n = id
    while !used.insert(n).inserted { n += 1_000_000 }
    return n
  }
}

/// The cards as something to scrub.
final class CardOwner: ScrubOwner {
  var head = 100.0, rtl = false, look = Look()
  var scrubHead: Double?
  var scrubTop: Double { scrubHead ?? head }
  var index = TimelineIndex.empty
  let strings: Strings
  let words: DateText
  var slots: [CardSlot] = []
  var height = 1.0, viewport = 1.0, y = 0.0
  var yearly = false
  var go: (Double) -> Void = { _ in }
  var hold: (Bool) -> Void = { _ in }
  weak var view: ScrubberView?

  init(_ strings: Strings, _ words: DateText) {
    self.strings = strings
    self.words = words
  }

  private var room: Double { max(1, height - viewport) }
  var scrollable: Bool { index.size > 0 && height > viewport * 1.6 }
  var grabbable: Bool { true }
  var fraction: Double { (y / room).clamped(0, 1) }

  private var current: CardSlot? {
    slots.first { $0.kind == .card && $0.rect.midY > y + head } ?? slots.last { $0.kind == .card }
  }

  var mark: ScrubMark {
    let m = current?.period.month ?? 0
    return yearly
      ? ScrubMark(key: m / 12, group: m / 12, main: "\(m / 12)", sub: "")
      : ScrubMark(key: m, group: m / 12, main: words.months[m % 12], sub: "\(m / 12)")
  }

  func scrub(to f: Double) {
    y = f * room
    go(y)
  }

  func scrub(by n: Int) {
    let cards = slots.filter { $0.kind == .card }
    guard let c = current, let k = cards.firstIndex(where: { $0.id == c.id }) else { return }
    let to = cards[(k + n).clamped(0, cards.count - 1)]
    scrub(to: (to.rect.minY - head) / room)
  }

  func wake() { view?.wake() }
  func scrubbing(_ on: Bool) { hold(on) }

  func items(_ a: Double, _ b: Double) -> Range<Int> {
    let at = height * a
    guard let c = slots.first(where: { $0.kind == .card && $0.rect.maxY > at }) ?? slots.last(where: { $0.kind == .card }) else {
      return 0..<1
    }
    let h = max(1, Double(c.rect.height)), f = ((at - c.rect.minY) / h).clamped(0, 0.999)
    let i = min(index.size - 1, c.period.start + Int(f * Double(c.period.count)))
    return i..<min(index.size, max(i + 1, i + Int((b - a) * height / h * Double(c.period.count))))
  }

  func yearStarts() -> [(Int, Double)] {
    var out: [(Int, Double)] = []
    for c in slots where out.last?.0 != c.period.year { out.append((c.period.year, (c.rect.minY - head) / room)) }
    return out
  }
}

struct CardScrubber: UIViewRepresentable {
  let owner: CardOwner
  @Environment(\.accent) private var accent
  @Environment(\.isColorful) private var isColorful
  func makeUIView(context: Context) -> ScrubberView {
    let v = ScrubberView()
    v.scrubber.owner = owner
    owner.view = v
    return v
  }

  func updateUIView(_ v: ScrubberView, context: Context) {
    owner.look.resolve(v.traitCollection, tint: UIColor(accent.color), paper: isColorful ? accent.paper : nil)
    owner.view = v
    v.scrubber.reset()
  }
}

/// Cards at positions worked out beforehand. A lazy grid guesses the height of what it has not built, opens in the wrong
/// place and corrects itself on screen; here there is nothing to guess.
private struct CardScroll<V: View>: View {
  let s: TimelineModel, index: TimelineIndex, mode: TimelineMode, slots: [CardSlot], height: CGFloat, head: CGFloat, rtl: Bool,
    cols: Int, most: Int
  let set: (Int) -> Void
  @ViewBuilder let card: (CardSlot) -> V
  @State private var pos: ScrollPosition
  @State private var y: CGFloat
  @State private var view: CGFloat
  @State private var byHand = false
  /// A finger holds the scrubber: the cards jump a screen or more a frame, so only those in sight are built.
  @State private var held = false
  @State private var pinching = false
  /// The card nearest the top, and where.
  @State private var near: Near?
  @State private var owner: CardOwner

  init(
    s: TimelineModel, index: TimelineIndex, mode: TimelineMode, slots: [CardSlot], height: CGFloat, head: CGFloat, rtl: Bool,
    viewport: CGFloat, cols: Int, most: Int,
    set: @escaping (Int) -> Void, @ViewBuilder card: @escaping (CardSlot) -> V
  ) {
    self.s = s
    self.index = index
    self.rtl = rtl
    self.mode = mode
    self.slots = slots
    self.height = height
    self.head = head
    self.cols = cols
    self.most = most
    self.set = set
    self.card = card
    var at = CardScroll.offset(slots, s.top, head, height, viewport)
    if let h = s.hold, let c = slots.first(where: { $0.kind == .card && $0.period.month == h.0 }) {
      at = (c.rect.minY - h.1).clamped(0, max(0, height - viewport))
    }
    _pos = State(initialValue: ScrollPosition(point: CGPoint(x: 0, y: at)))
    _y = State(initialValue: at)
    _view = State(initialValue: max(400, viewport))
    _owner = State(initialValue: CardOwner(s.strings, s.words))
  }

  /// Where the anchor's card is just under the header, with its heading when it has one.
  private struct Near: Equatable { let id: Int, top: CGFloat }

  /// How far down the list is, from its top, and whether it is past its end, springing back.
  private struct BarScroll: Equatable {
    let y: Double, pastEnd: Bool
    init(_ g: ScrollGeometry) {
      y = Double(g.contentOffset.y + g.contentInsets.top)
      pastEnd = g.contentOffset.y > g.contentSize.height + g.contentInsets.bottom - g.containerSize.height + 1
    }
  }

  static func offset(_ slots: [CardSlot], _ anchor: Int, _ head: CGFloat, _ height: CGFloat, _ viewport: CGFloat) -> CGFloat {
    guard let k = slots.firstIndex(where: { $0.kind == .card && $0.period.contains(anchor) }) else { return 0 }
    let top = k > 0 && slots[k - 1].kind == .heading ? slots[k - 1].rect.minY : slots[k].rect.minY
    return (top - head).clamped(0, max(0, height - viewport))
  }

  private func claim() { DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { if s.mode == mode { owner.view?.claim() } } }

  private func setUp() {
    owner.head = Double(head)
    owner.scrubHead = s.scrubHead
    owner.slots = slots
    owner.height = Double(height)
    owner.viewport = Double(view)
    owner.index = index
    link()
    owner.rtl = rtl
    owner.yearly = mode == .years
    owner.go = { pos.scrollTo(y: CGFloat($0)) }
    owner.hold = { [held = $held, s] on in
      if held.wrappedValue != on { held.wrappedValue = on }
      if on { s.onDrag() }
    }
  }

  /// The model moves the cards shown through their owner: the scrubber of a page with a cover, and the bench. Told for this
  /// mode whatever mode is shown, as a view may be laid out before the switch to it and not again after it.
  private func link() {
    guard s.overview(owner, for: mode) else { return }
    // The scrubbers' layer over a page's cover draws this owner's scrubber: told once it is another one.
    if s.scrubbersAbove { DispatchQueue.main.async { s.cardsChanged += 1 } }
  }

  var body: some View {
    let lo = held ? y - 60 : y - view * 0.7, hi = held ? y + view + 60 : y + view * 1.7
    let _ = setUp()
    ScrollView {
      ZStack(alignment: .topLeading) {
        Color.clear.frame(height: height)
        ForEach(slots.filter { $0.rect.maxY > lo && $0.rect.minY < hi }) { c in
          card(c).frame(width: c.rect.width, height: c.rect.height, alignment: .topLeading).offset(x: c.rect.minX, y: c.rect.minY)
        }
      }
      .frame(maxWidth: .infinity, alignment: .topLeading)
      .modifier(Pinchable(cols: cols, most: most, active: $pinching, set: change))
    }
    .scrollPosition($pos)
    .scrollDisabled(pinching)
    .scrollIndicators(.hidden)
    .onScrollGeometryChange(for: CGFloat.self) {
      $0.contentOffset.y
    } action: { _, at in
      let scrubbing = owner.view?.scrubber.active == true
      if !scrubbing { owner.y = Double(at) }
      if let c = slots.first(where: { $0.kind == .card && $0.rect.maxY > at + head + 20 }) {
        near = Near(id: c.id, top: c.rect.minY - at)
      }
      if byHand || scrubbing {
        owner.view?.scrubber.moved()
        owner.wake()
      }
      s.scrubbing = scrubbing
    }
    .overlay { if !s.scrubbersAbove { CardScrubber(owner: owner) } }
    .onScrollGeometryChange(for: CGSize.self) {
      CGSize(width: ($0.contentOffset.y / 60).rounded() * 60, height: $0.containerSize.height)
    } action: { _, v in
      y = v.width
      view = max(400, v.height)
      track(v.width)
    }
    // Only a finger moves the place the three views share; opening a view never does.
    .onScrollPhaseChange { _, p in
      byHand = p == .tracking || p == .interacting || p == .decelerating
      if p == .interacting, s.mode == mode { s.onDrag() }
      if p == .idle, s.mode == mode { s.scrollEnded() }
    }
    // The tab bar opens on the way back up here as over the grid.
    .onScrollGeometryChange(for: BarScroll.self) { BarScroll($0) } action: { _, g in
      guard s.mode == mode else { return }
      s.overviewY = g.y
      s.scrolled(to: g.y, byHand: byHand && owner.view?.scrubber.active != true, atEnd: g.pastEnd)
    }
    .onAppear {
      s.hold = nil
      if s.mode == mode { s.overviewY = owner.y }
      claim()
    }
    .onChange(of: s.mode) {
      guard s.mode == mode else { return }
      s.overviewY = owner.y
      claim()
    }
    .onChange(of: slots.map(\.id)) { old, new in keep(old, new) }
    // A jump, not a scroll: `go` counts it inside the switch's animation.
    .onChange(of: s.jumps) {
      withTransaction(Transaction(animation: nil)) { pos.scrollTo(y: CardScroll.offset(slots, s.top, head, height, view)) }
    }
  }

  private func track(_ at: CGFloat) {
    guard byHand || owner.view?.scrubber.active == true, s.mode == mode,
      let c = slots.first(where: { $0.kind == .card && $0.rect.midY > at + head }), !c.period.contains(s.top)
    else { return }
    s.top = c.period.start
    s.setTitle(force: false)
  }

  /// Cards came or went in another snapshot: the one nearest the top stays where it is.
  private func keep(_ old: [Int], _ new: [Int]) {
    guard let n = near, owner.y > 1, let c = slots.first(where: { $0.id == n.id }) else { return }
    pos.scrollTo(y: c.rect.minY - n.top)
  }

  /// The card nearest the top stays where it is while the columns change.
  private func change(_ to: Int) {
    if let c = slots.first(where: { $0.kind == .card && $0.rect.maxY > y + head + 20 }) {
      s.hold = (c.period.month, c.rect.minY - y)
    }
    set(to)
  }
}

private func place(_ w: CGFloat, _ cols: Int, _ k: Int) -> (x: CGFloat, w: CGFloat) {
  let cw = (w - gap * CGFloat(cols - 1)) / CGFloat(cols)
  return (14 + CGFloat(k) * (cw + gap), cw)
}

// MARK: Years

struct YearsView: View {
  let s: TimelineModel, periods: Periods, head: CGFloat, foot: CGFloat, rtl: Bool

  var body: some View {
    GeometryReader { geo in
      let width = geo.size.width - 28, most = mostColumns(width)
      let cols = (s.yearColumns == 0 ? min(Int(width / 360), 3) : s.yearColumns).clamped(1, most)
      let slots = layout(width, cols)
      CardScroll(
        s: s, index: periods.index, mode: .years, slots: slots, height: (slots.last?.rect.maxY ?? 0) + foot, head: head, rtl: rtl,
        viewport: geo.size.height,
        cols: cols, most: most, set: { s.yearColumns = $0 }
      ) { c in YearCard(s: s, periods: periods, y: c.period, width: c.rect.width, rtl: rtl) }
      .id("\(cols) \(Int(width))")
    }
    .background { ZStack { Color(.systemBackground); PageTint() } }
  }

  private func layout(_ width: CGFloat, _ cols: Int) -> [CardSlot] {
    let cw = place(width, cols, 0).w, h = YearCard.height(cw)
    var used = Set<Int>()
    return periods.years.enumerated().map { k, y in
      CardSlot(
        id: CardSlot.unique(y.year, &used), kind: .card,
        rect: CGRect(x: place(width, cols, k % cols).x, y: head + CGFloat(k / cols) * (h + gap), width: cw, height: h), period: y)
    }
  }
}

private struct YearCard: View {
  let s: TimelineModel, periods: Periods, y: Period, width: CGFloat, rtl: Bool

  static func height(_ w: CGFloat) -> CGFloat { w < 280 ? 190 : w > 620 ? 340 : 290 }

  var body: some View {
    let _ = s.cardFacts
    let lib = periods.index
    let cover = periods.highlights(y, 1).first ?? y.start
    let dark = shade(lib.color(cover))
    let small = width < 280
    let h = YearCard.height(width)
    let months = periods.months.filter { $0.start >= y.start && $0.start < y.end }
    Cover(s, lib, cover)
      // The cover drifts more slowly than the card.
      .scaleEffect(1.22)
      .visualEffect { c, g in
        let mid = (g.bounds(of: .scrollView)?.height ?? 800) / 2
        let f = ((g.frame(in: .scrollView).midY - mid) / mid).clamped(-1, 1)
        return c.offset(y: -f * g.size.height * 0.1)
      }
      .frame(width: width, height: h)
      .overlay {
        LinearGradient(
          stops: [
            .init(color: .clear, location: 0.25), .init(color: dark.opacity(0.72), location: 0.68),
            .init(color: dark, location: 1)
          ], startPoint: .top, endPoint: .bottom)
      }
      .overlay(alignment: .bottomLeading) {
        VStack(alignment: .leading, spacing: 0) {
          Text(String(y.year)).font(.system(size: small ? 36 : 58, weight: .bold)).kerning(-1.5)
          Text([s.photosText(y.count), small ? "" : periods.places(y)].filter { !$0.isEmpty }.joined(separator: "  ·  "))
            .font(small ? .footnote.weight(.medium) : .callout.weight(.medium)).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
          if !small { Rhythm(s: s, periods: periods, months: months, rtl: rtl) }
        }
        .dynamicTypeSize(...CardType.most)
        .foregroundStyle(.white)
        .padding(.horizontal, small ? 16 : 22)
        .padding(.bottom, 14)
      }
      .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
      .contentShape(.rect(cornerRadius: Corner.large))
      .modifier(
        PressTap { p in
          s.top = y.start
          s.go(.months, at: p)
        }
      )
      .accessibilityElement(children: .combine)
      .accessibilityLabel("\(String(y.year)), \(s.photosText(y.count))")
      .accessibilityAddTraits(.isButton)
  }
}

/// A tap that squeezes while held and knows where it happened.
struct PressTap: ViewModifier {
  let act: (UnitPoint) -> Void
  @State private var mid = CGPoint.zero
  func body(content: Content) -> some View {
    Button {
      if !Fingers.several { act(unit(mid)) }
    } label: {
      content
    }
    .buttonStyle(Press())
    .onGeometryChange(for: CGPoint.self) {
      CGPoint(x: $0.frame(in: .global).midX, y: $0.frame(in: .global).midY)
    } action: {
      mid = $0
    }
  }
}

/// The shape of the year: one bar per month, as tall as it was busy, in that month's color. Tap a bar to go there.
private struct Rhythm: View {
  let s: TimelineModel, periods: Periods, months: [Period], rtl: Bool
  @State private var grow = 0.0

  var body: some View {
    let most = Double(months.map(\.count).max() ?? 1)
    GeometryReader { geo in
      Bars(
        grow: grow,
        values: (0..<12).map { m in
          months.first { $0.month % 12 == m }.map {
            ((Double($0.count) / most).squareRoot(), vivid(periods.index.color(periods.highlights($0, 1).first ?? $0.start)))
          }
        }, labels: s.words.initials, rtl: rtl
      )
      .contentShape(Rectangle())
      .gesture(
        SpatialTapGesture(coordinateSpace: .local).onEnded { v in
          if Fingers.several { return }
          let n = Int(v.location.x / geo.size.width * 12).clamped(0, 11), m = rtl ? 11 - n : n
          guard let p = months.first(where: { $0.month % 12 == m }) else { return }
          Haptics.shared.play(.tick)
          let f = geo.frame(in: .global)
          s.top = p.start
          s.go(.months, at: unit(CGPoint(x: f.minX + v.location.x, y: f.minY + v.location.y)))
        })
    }
    .frame(height: 64)
    .padding(.top, 8)
    .onAppear { withAnimation(MotionPolicy.grid.move(Motion.bloom)) { grow = 1 } }
  }
}

private struct Bars: View, Animatable {
  var grow: Double
  let values: [(Double, UIColor)?]
  let labels: [String]
  let rtl: Bool
  nonisolated var animatableData: Double {
    get { grow }
    set { grow = newValue }
  }

  var body: some View {
    Canvas { c, size in
      let step = size.width / CGFloat(values.count), w = min(step - 4, 22), foot = size.height - 18
      for (m, v) in values.enumerated() {
        let h = max(4, foot * (v?.0 ?? 0) * grow), x = step * (CGFloat(rtl ? values.count - 1 - m : m) + 0.5)
        c.fill(
          Path(roundedRect: CGRect(x: x - w / 2, y: foot - h, width: w, height: h), cornerRadius: min(w / 2, 7)),
          with: .color(v.map { Color(uiColor: $0.1) } ?? .white.opacity(0.22)))
        c.draw(
          Text(labels[m]).font(.system(size: 11, weight: .semibold)).foregroundStyle(.white.opacity(v == nil ? 0.4 : 0.85)),
          at: CGPoint(x: x, y: size.height - 8))
      }
    }
  }
}

// MARK: Months

struct MonthsView: View {
  let s: TimelineModel, periods: Periods, head: CGFloat, foot: CGFloat, rtl: Bool

  var body: some View {
    GeometryReader { geo in
      let width = geo.size.width - 28, most = mostColumns(width)
      let cols = s.monthColumns.clamped(1, most)
      let slots = layout(width, cols)
      CardScroll(
        s: s, index: periods.index, mode: .months, slots: slots, height: (slots.last?.rect.maxY ?? 0) + foot, head: head,
        rtl: rtl, viewport: geo.size.height,
        cols: cols, most: most, set: { s.monthColumns = $0 }
      ) { c in
        if c.kind == .heading {
          HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(String(c.period.year)).font(.system(size: 38, weight: .bold)).kerning(-1)
            Text(s.photosText(c.period.count)).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.6)
          }
          .dynamicTypeSize(...CardType.most)
          .padding(.leading, 6)
          .frame(maxHeight: .infinity, alignment: .bottom)
        } else {
          MonthCard(s: s, periods: periods, m: c.period, width: c.rect.width, rtl: rtl)
        }
      }
      .id("\(cols) \(Int(width))")
    }
    .background { ZStack { Color(.systemBackground); PageTint() } }
  }

  private func layout(_ width: CGFloat, _ cols: Int) -> [CardSlot] {
    var out: [CardSlot] = []
    var y = head, col = 0, year = -1
    let cw = place(width, cols, 0).w, h: CGFloat = cw < 280 ? 150 : 208
    let years = Dictionary(periods.years.map { ($0.year, $0) }) { a, _ in a }
    var used = Set<Int>()
    for m in periods.months {
      if m.year != year {
        if col > 0 { y += h + gap }
        col = 0
        year = m.year
        out.append(
          CardSlot(
            id: CardSlot.unique(-1 - m.year, &used), kind: .heading, rect: CGRect(x: 14, y: y, width: width, height: 58),
            period: years[year] ?? m))
        y += 66
      }
      out.append(
        CardSlot(
          id: CardSlot.unique(m.month, &used), kind: .card,
          rect: CGRect(x: place(width, cols, col).x, y: y, width: cw, height: h), period: m))
      col += 1
      if col == cols {
        col = 0
        y += h + gap
      }
    }
    return out
  }
}

/// Every card in a given density has the same height, and its name in the same place.
private struct MonthCard: View {
  let s: TimelineModel, periods: Periods, m: Period, width: CGFloat, rtl: Bool

  var body: some View {
    let _ = s.cardFacts
    let lib = periods.index
    let small = width < 280, wide = width >= 560
    let most = wide ? Int((width - 300) / 156).clamped(2, 7) : 1
    let tiles = wide ? 1 + most + (most + 1) / 2 : small ? 1 : m.count >= 24 ? 4 : m.count >= 8 ? 3 : m.count >= 2 ? 2 : 1
    let found = periods.highlights(m, tiles), picks = found.isEmpty ? [m.start] : found
    let rest = Array(picks.dropFirst())
    let used = min(most, rest.count)
    let dark = shade(lib.color(picks[0]))
    // Photos widen to fill the row. Only when that would crop them to a ribbon does the rest become the days panel.
    let natural = 460 * CGFloat(1 + used)
    let photosWide = wide && width - natural >= 220 ? natural : width
    let lead = rest.isEmpty ? photosWide : wide ? max(300, photosWide / CGFloat(1 + used)) : width / 2
    let h: CGFloat = small ? 150 : 208
    ZStack(alignment: .topLeading) {
      dark
      HStack(spacing: 3) {
        Cover(s, lib, picks[0]).frame(width: lead, height: h)
          .overlay {
            LinearGradient(
              stops: [.init(color: .clear, location: 0.35), .init(color: dark.opacity(0.94), location: 1)], startPoint: .top,
              endPoint: .bottom)
          }
        if !rest.isEmpty {
          if !wide {
            VStack(spacing: 3) {
              Cover(s, lib, rest[0], .small)
              if rest.count > 1 {
                HStack(spacing: 3) { ForEach(rest.dropFirst(), id: \.self) { Cover(s, lib, $0, .small) } }.frame(height: 94)
              }
            }
          } else {
            ForEach(Array(columns(rest, used).enumerated()), id: \.0) { _, col in
              VStack(spacing: 3) {
                ForEach(col, id: \.self) {
                  Cover(s, lib, $0, (photosWide - lead) / CGFloat(max(1, used)) > 240 ? .large : .small)
                }
              }
            }
          }
        }
      }
      .frame(width: photosWide, height: h)
      if photosWide < width {
        LinearGradient(colors: [dark.opacity(0), dark], startPoint: .leading, endPoint: .trailing).frame(width: 151, height: h)
          .offset(x: photosWide - 150)
        Days(s: s, index: lib, m: m, rtl: rtl).frame(width: width - photosWide, height: h).offset(x: photosWide)
      }
      VStack(alignment: .leading, spacing: 0) {
        Text(s.words.months[m.month % 12]).font(.system(size: small ? 21 : 28, weight: .bold)).kerning(-0.5).lineLimit(1)
        Text(s.photosText(m.count)).font(.footnote.weight(.medium)).opacity(0.9).lineLimit(1).minimumScaleFactor(0.6)
        if !small, !periods.places(m).isEmpty { Text(periods.places(m)).font(.footnote).opacity(0.7).lineLimit(1) }
      }
      .dynamicTypeSize(...CardType.most)
      .foregroundStyle(.white)
      .padding(small ? 14 : 18)
      .frame(maxWidth: lead, maxHeight: .infinity, alignment: .bottomLeading)
    }
    .frame(width: width, height: h)
    .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
    .modifier(
      PressTap { p in
        s.top = m.start
        s.go(.all, at: p)
      }
    )
    .accessibilityLabel("\(s.words.months[m.month % 12]) \(String(m.year)), \(s.photosText(m.count))")
  }

  /// Every other column is split when there are photos for it.
  private func columns(_ rest: [Int], _ used: Int) -> [[Int]] {
    var spare = rest.count - used, at = 0
    var out: [[Int]] = []
    for k in 0..<used {
      let n = k % 2 == 0 && spare > 0 ? 2 : 1
      if n == 2 { spare -= 1 }
      out.append(Array(rest[at..<at + n]))
      at += n
    }
    return out
  }
}

/// The month as a line of days: a bar where there are photos, a dot where not.
private struct Days: View {
  let s: TimelineModel, index: TimelineIndex, m: Period, rtl: Bool

  var body: some View {
    let n = Day.length(m.year, m.month % 12 + 1)
    var first = [Int](repeating: -1, count: n + 1), count = first.map { _ in 0 }
    for i in m.start..<min(m.end, index.size) {
      let d = Day.civil(index.day(i)).d
      if first[d] < 0 { first[d] = i }
      count[d] += 1
    }
    let starts = first, counts = count, most = Double(count.max() ?? 1)
    return GeometryReader { geo in
      Canvas { c, size in
        let step = size.width / CGFloat(n), w = min(step * 0.62, 14), foot = size.height - 24
        for d in 1...n {
          let on = counts[d] > 0, x = step * (CGFloat(rtl ? n + 1 - d : d) - 0.5)
          let h = on ? foot * (0.45 + 0.55 * (Double(counts[d]) / most).squareRoot()) : w
          c.fill(
            Path(roundedRect: CGRect(x: x - w / 2, y: foot - h, width: w, height: h), cornerRadius: w / 2),
            with: .color(on ? Color(uiColor: vivid(index.color(starts[d]))) : .white.opacity(0.16)))
          if on, !(1..<d).contains(where: { counts[$0] > 0 && CGFloat(d - $0) * step < 22 }) {
            c.draw(
              Text("\(d)").font(.system(size: 12, weight: .semibold)).foregroundStyle(.white.opacity(0.92)),
              at: CGPoint(x: x, y: size.height - 8))
          }
        }
      }
      .contentShape(Rectangle())
      .gesture(
        SpatialTapGesture().onEnded { v in
          if Fingers.several { return }
          let at = Int(v.location.x / geo.size.width * CGFloat(n)) + 1, d = rtl ? n + 1 - at : at
          guard let hit = (1...n).filter({ starts[$0] >= 0 }).min(by: { abs($0 - d) < abs($1 - d) }) else { return }
          Haptics.shared.play(.tick)
          let f = geo.frame(in: .global)
          s.top = starts[hit]
          s.go(.all, at: unit(CGPoint(x: f.minX + v.location.x, y: f.minY + v.location.y)))
        })
    }
    .padding(EdgeInsets(top: 40, leading: 20, bottom: 22, trailing: 28))
  }
}
#endif
