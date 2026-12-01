import SwiftUI

/// A run of photos: one month, or one year. `end` is exclusive.
struct Period: Hashable {
  let start: Int, end: Int, month: Int
  var count: Int { end - start }
  var year: Int { month / 12 }
  var name: String { Day.months[month % 12] }
  func contains(_ i: Int) -> Bool { i >= start && i < end }
}

final class Periods {
  let lib: Library
  let months: [Period]
  let years: [Period]
  private var picks: [[Int]: [Int]] = [:]
  private var where_: [Int: String] = [:]

  init(_ lib: Library) {
    self.lib = lib
    func runs(_ key: (Int) -> Int32) -> [Period] {
      var out: [Period] = []
      var s = 0
      for i in 1...lib.size where i == lib.size || key(i) != key(s) {
        out.append(Period(start: s, end: i, month: Int(lib.month[s])))
        s = i
      }
      return out
    }
    months = runs { lib.month[$0] }
    years = runs { lib.month[$0] / 12 }
  }

  /// The most colourful photo of each of n equal slices, so a card shows the whole period and not its first burst.
  func highlights(_ p: Period, _ n: Int) -> [Int] {
    let key = [p.start, p.end, n]
    if let x = picks[key] { return x }
    let c = min(n, p.count)
    var out: [Int] = []
    for k in 0..<c {
      let a = p.start + p.count * k / c, b = max(a + 1, p.start + p.count * (k + 1) / c)
      var best = a, score: Float = -9
      for i in stride(from: a, to: b, by: max(1, (b - a) / 40)) {
        let h = HSV(lib.color[i]), fx = lib.fx(i)
        let s = h.s + (1 - abs(h.v - 0.6)) * 0.6 + (fx.ratio > 1 ? 0.25 : 0) - (fx.video ? 0.6 : 0)
        if s > score {
          score = s
          best = i
        }
      }
      // The same picture twice in one card reads as a mistake.
      if !out.contains(where: { lib.src($0) == lib.src(best) }) { out.append(best) }
    }
    picks[key] = out
    return out
  }

  func places(_ p: Period) -> String {
    if let x = where_[p.start * 1_000_000 + p.count] { return x }
    var n: [String: Int] = [:]
    for i in stride(from: p.start, to: p.end, by: max(1, p.count / 400)) { if let c = lib.fx(i).city { n[c, default: 0] += 1 } }
    let t = n.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(2).map(\.key).joined(separator: " · ")
    where_[p.start * 1_000_000 + p.count] = t
    return t
  }
}

/// Cover images, independent of the grid's loader. Keyed by fixture.
enum Covers {
  private static let cache: NSCache<NSNumber, CGImage> = {
    let c = NSCache<NSNumber, CGImage>()
    c.totalCostLimit = 96 << 20
    return c
  }()

  static func peek(_ src: Int, _ big: Bool) -> CGImage? { cache.object(forKey: NSNumber(value: src * 2 + (big ? 1 : 0))) }

  static func load(_ src: Int, _ big: Bool) async -> CGImage? {
    if let i = peek(src, big) { return i }
    return await Task.detached(priority: .userInitiated) {
      guard let i = Fixtures.image(Fixtures.url(src, big: big), short: big ? 900 : 360) else { return nil }
      cache.setObject(i, forKey: NSNumber(value: src * 2 + (big ? 1 : 0)), cost: i.bytesPerRow * i.height)
      return i
    }.value
  }
}

/// A photo filling its frame: colour, then hash, then the picture.
struct Cover: View {
  let src: Int
  var big = true
  @State private var img: CGImage?
  @State private var loaded = -1

  var body: some View {
    let now = loaded == src ? img : Covers.peek(src, big)
    Color(rgb: Fixtures.colors[src])
      .overlay {
        if let h = Hashes.get(src), now == nil { Image(decorative: h, scale: 1).resizable().scaledToFill() }
        if let now { Image(decorative: now, scale: 1).resizable().scaledToFill().transition(.opacity) }
      }
      .clipped()
      .task(id: src) {
        if Proto.shared.mode == .loading || Covers.peek(src, big) != nil { return }
        let i = await Covers.load(src, big)
        withAnimation(Policy.fade(Motion.base)) {
          img = i
          loaded = src
        }
      }
  }
}

struct Press: ButtonStyle {
  var scale = 0.96
  func makeBody(configuration c: Configuration) -> some View {
    c.label.scaleEffect(c.isPressed ? scale : 1).animation(Policy.move(c.isPressed ? Motion.snappy : Motion.bouncy), value: c.isPressed)
  }
}

private let gap: CGFloat = 12
private func mostColumns(_ w: CGFloat) -> Int { max(2, Int(w / 172)) }

/// Where on the screen something was tapped, so the next view can grow out of it.
func unit(_ p: CGPoint) -> UnitPoint {
  let s = (UIApplication.shared.connectedScenes.first as? UIWindowScene)?.windows.first?.bounds.size ?? CGSize(width: 400, height: 800)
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
            let more = Proto.shared.pinchInForMore ? g < 0.8 : g > 1.25, fewer = Proto.shared.pinchInForMore ? g > 1.25 : g < 0.8
            let to = more && cols < most ? cols + 1 : fewer && cols > 1 ? cols - 1 : cols
            if to != cols {
              // Continue from the size the cards have on screen right now.
              pull = (pull * CGFloat(to) / CGFloat(cols)).clamped(0.6, 1.7)
              set(to)
              Haptics.tick()
              base = v.magnification
              withAnimation(Policy.move(Motion.photo)) { pull = 1 }
            } else {
              pull = 1 + (g.clamped(0.7, 1.4) - 1) * 0.45
            }
          }
          .onEnded { _ in
            active = false
            base = 1
            withAnimation(Policy.move(Motion.recoil)) { pull = 1 }
          }
      )
  }
}

// MARK: the scroll of cards

struct CardSlot: Identifiable {
  enum Kind { case card, heading }
  let id: Int, kind: Kind, rect: CGRect, period: Period
}

/// The cards as something to scrub.
private final class CardOwner: ScrubOwner {
  var head = 100.0, rtl = false, look = Look()
  var lib: Library?
  var slots: [CardSlot] = []
  var height = 1.0, viewport = 1.0, y = 0.0
  var yearly = false
  var go: (Double) -> Void = { _ in }
  weak var view: ScrubberView?

  private var room: Double { max(1, height - viewport) }
  var scrollable: Bool { lib != nil && height > viewport * 1.6 }
  var grabbable: Bool { true }
  var fraction: Double { (y / room).clamped(0, 1) }

  var mark: ScrubMark {
    let p = (slots.first { $0.kind == .card && $0.rect.midY > y + head } ?? slots.last { $0.kind == .card })?.period
    let m = p?.month ?? 0
    return yearly ? ScrubMark(key: m / 12, group: m / 12, main: "\(m / 12)", sub: "") : ScrubMark(key: m, group: m / 12, main: Day.months[m % 12], sub: "\(m / 12)")
  }

  func scrub(to f: Double) {
    y = f * room
    go(y)
  }

  func wake() { view?.wake() }

  func items(_ a: Double, _ b: Double) -> Range<Int> {
    let at = height * a, c = slots.first { $0.kind == .card && $0.rect.maxY > at } ?? slots.last { $0.kind == .card }!
    let h = max(1, Double(c.rect.height)), f = ((at - c.rect.minY) / h).clamped(0, 0.999)
    let i = c.period.start + Int(f * Double(c.period.count))
    return i..<min(lib!.size, max(i + 1, i + Int((b - a) * height / h * Double(c.period.count))))
  }

  func yearStarts() -> [(Int, Double)] {
    var out: [(Int, Double)] = []
    for c in slots where out.last?.0 != c.period.year { out.append((c.period.year, (c.rect.minY - head) / room)) }
    return out
  }
}

private struct CardScrubber: UIViewRepresentable {
  let owner: CardOwner
  func makeUIView(context: Context) -> ScrubberView {
    let v = ScrubberView()
    v.scrubber.owner = owner
    owner.view = v
    return v
  }

  func updateUIView(_ v: ScrubberView, context: Context) {
    owner.look.resolve(v.traitCollection, tint: UIColor(Color.accentColor))
    owner.rtl = Proto.shared.rtl
    owner.view = v
    v.scrubber.reset()
  }
}

/// Cards at positions worked out beforehand. A lazy grid guesses the height of what it has not built, opens in the wrong
/// place and corrects itself on screen; here there is nothing to guess.
private struct CardScroll<V: View>: View {
  let s: SurfaceState, mode: Int, slots: [CardSlot], height: CGFloat, head: CGFloat, cols: Int, most: Int
  let set: (Int) -> Void
  @ViewBuilder let card: (CardSlot) -> V
  @State private var pos: ScrollPosition
  @State private var y: CGFloat
  @State private var view: CGFloat
  @State private var byHand = false
  @State private var pinching = false
  @State private var owner = CardOwner()

  init(
    s: SurfaceState, mode: Int, slots: [CardSlot], height: CGFloat, head: CGFloat, viewport: CGFloat, cols: Int, most: Int,
    set: @escaping (Int) -> Void, @ViewBuilder card: @escaping (CardSlot) -> V
  ) {
    self.s = s
    self.mode = mode
    self.slots = slots
    self.height = height
    self.head = head
    self.cols = cols
    self.most = most
    self.set = set
    self.card = card
    var at = CardScroll.offset(slots, s.top, head, height, viewport)
    if let h = s.hold, let c = slots.first(where: { $0.kind == .card && $0.period.start == h.0 }) {
      at = (c.rect.minY - h.1).clamped(0, max(0, height - viewport))
    }
    _pos = State(initialValue: ScrollPosition(point: CGPoint(x: 0, y: at)))
    _y = State(initialValue: at)
    _view = State(initialValue: max(400, viewport))
  }

  /// Where the anchor's card is just under the header, with its heading when it has one.
  static func offset(_ slots: [CardSlot], _ anchor: Int, _ head: CGFloat, _ height: CGFloat, _ viewport: CGFloat) -> CGFloat {
    guard let k = slots.firstIndex(where: { $0.kind == .card && $0.period.contains(anchor) }) else { return 0 }
    let top = k > 0 && slots[k - 1].kind == .heading ? slots[k - 1].rect.minY : slots[k].rect.minY
    return (top - head).clamped(0, max(0, height - viewport))
  }

  private func claim() { DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { if s.mode == mode { owner.view?.claim() } } }

  private func setUp() {
    owner.head = Double(head)
    owner.slots = slots
    owner.height = Double(height)
    owner.viewport = Double(view)
    owner.lib = s.lib
    owner.yearly = mode == 0
    owner.go = { pos.scrollTo(y: CGFloat($0)) }
  }

  var body: some View {
    let lo = y - view * 0.7, hi = y + view * 1.7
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
    .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y } action: { _, at in
      let scrubbing = owner.view?.scrubber.active == true
      if !scrubbing { owner.y = Double(at) }
      if byHand || scrubbing {
        owner.view?.scrubber.moved()
        owner.wake()
      }
      s.scrubbing = scrubbing
    }
    .overlay { CardScrubber(owner: owner) }
    .onScrollGeometryChange(for: CGSize.self) { CGSize(width: ($0.contentOffset.y / 60).rounded() * 60, height: $0.containerSize.height) } action: { _, v in
      y = v.width
      view = max(400, v.height)
      track(v.width)
    }
    // Only a finger moves the place the three views share; opening a view never does.
    .onScrollPhaseChange { _, p in byHand = p == .tracking || p == .interacting || p == .decelerating }
    .onAppear {
      s.hold = nil
      claim()
    }
    .onChange(of: s.mode) { if s.mode == mode { claim() } }
    .onChange(of: s.jumps) { pos.scrollTo(y: CardScroll.offset(slots, s.top, head, height, view)) }
  }

  private func track(_ at: CGFloat) {
    guard byHand || owner.view?.scrubber.active == true, s.mode == mode, let c = slots.first(where: { $0.kind == .card && $0.rect.midY > at + head }), !c.period.contains(s.top) else { return }
    s.top = c.period.start
    s.setTitle(force: false)
  }

  /// The card nearest the top stays where it is while the columns change.
  private func change(_ to: Int) {
    if let c = slots.first(where: { $0.kind == .card && $0.rect.maxY > y + head + 20 }) { s.hold = (c.period.start, c.rect.minY - y) }
    set(to)
  }
}

private func place(_ w: CGFloat, _ cols: Int, _ k: Int) -> (x: CGFloat, w: CGFloat) {
  let cw = (w - gap * CGFloat(cols - 1)) / CGFloat(cols)
  return (14 + CGFloat(k) * (cw + gap), cw)
}

// MARK: Years

struct YearsView: View {
  let s: SurfaceState, periods: Periods, head: CGFloat, foot: CGFloat

  var body: some View {
    GeometryReader { geo in
      let width = geo.size.width - 28, most = mostColumns(width)
      let cols = (s.yearColumns == 0 ? min(Int(width / 360), Proto.shared.yearColumns) : s.yearColumns).clamped(1, most)
      let slots = layout(width, cols)
      CardScroll(
        s: s, mode: 0, slots: slots, height: (slots.last?.rect.maxY ?? 0) + foot, head: head, viewport: geo.size.height,
        cols: cols, most: most, set: { s.yearColumns = $0 }
      ) { c in YearCard(s: s, periods: periods, y: c.period, width: c.rect.width) }
        .id("\(cols) \(Int(width))")
    }
    .background(Color(.systemBackground))
  }

  private func layout(_ width: CGFloat, _ cols: Int) -> [CardSlot] {
    let cw = place(width, cols, 0).w, h = YearCard.height(cw)
    return periods.years.enumerated().map { k, y in
      CardSlot(id: y.start, kind: .card, rect: CGRect(x: place(width, cols, k % cols).x, y: head + CGFloat(k / cols) * (h + gap), width: cw, height: h), period: y)
    }
  }
}

private struct YearCard: View {
  let s: SurfaceState, periods: Periods, y: Period, width: CGFloat

  static func height(_ w: CGFloat) -> CGFloat { w < 280 ? 190 : w > 620 ? 340 : 290 }

  var body: some View {
    let lib = periods.lib
    let cover = periods.highlights(y, 1)[0]
    let dark = shade(lib.color[cover])
    let small = width < 280
    let h = YearCard.height(width)
    let months = periods.months.filter { $0.year == y.year }
    Cover(src: lib.src(cover))
      // The cover drifts more slowly than the card.
      .scaleEffect(1.22)
      .visualEffect { c, g in
        let mid = (g.bounds(of: .scrollView)?.height ?? 800) / 2
        let f = ((g.frame(in: .scrollView).midY - mid) / mid).clamped(-1, 1)
        return c.offset(y: -f * g.size.height * 0.1)
      }
      .frame(width: width, height: h)
      .overlay { LinearGradient(stops: [.init(color: .clear, location: 0.25), .init(color: dark.opacity(0.72), location: 0.68), .init(color: dark, location: 1)], startPoint: .top, endPoint: .bottom) }
      .overlay(alignment: .bottomLeading) {
        VStack(alignment: .leading, spacing: 0) {
          Text(String(y.year)).font(.system(size: small ? 36 : 58, weight: .bold)).kerning(-1.5)
          Text([photosText(y.count), small ? "" : periods.places(y)].filter { !$0.isEmpty }.joined(separator: "  ·  "))
            .font(small ? .footnote.weight(.medium) : .callout.weight(.medium)).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
          if !small { Rhythm(s: s, periods: periods, months: months) }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, small ? 16 : 22)
        .padding(.bottom, 14)
      }
      .clipShape(.rect(cornerRadius: small ? 24 : 32, style: .continuous))
      .contentShape(.rect(cornerRadius: 32))
      .modifier(PressTap { p in
        s.top = y.start
        s.go(1, at: p)
      })
      .accessibilityElement(children: .combine)
      .accessibilityLabel("\(String(y.year)), \(photosText(y.count))")
      .accessibilityAddTraits(.isButton)
  }
}

/// A tap that squeezes while held and knows where it happened.
struct PressTap: ViewModifier {
  let act: (UnitPoint) -> Void
  @State private var mid = CGPoint.zero
  func body(content: Content) -> some View {
    Button { if !Fingers.several { act(unit(mid)) } } label: { content }
      .buttonStyle(Press())
      .onGeometryChange(for: CGPoint.self) { CGPoint(x: $0.frame(in: .global).midX, y: $0.frame(in: .global).midY) } action: { mid = $0 }
  }
}

/// The shape of the year: one bar per month, as tall as it was busy, in that month's colour. Tap a bar to go there.
private struct Rhythm: View {
  let s: SurfaceState, periods: Periods, months: [Period]
  @State private var grow = 0.0

  var body: some View {
    let most = Double(months.map(\.count).max() ?? 1)
    GeometryReader { geo in
      Bars(grow: grow, values: (0..<12).map { m in
        months.first { $0.month % 12 == m }.map { (($0.count.d / most).squareRoot(), vivid(periods.lib.color[periods.highlights($0, 1)[0]])) }
      }, labels: Day.initials)
        .contentShape(Rectangle())
        .gesture(SpatialTapGesture(coordinateSpace: .local).onEnded { v in
          if Fingers.several { return }
          let m = Int(v.location.x / geo.size.width * 12).clamped(0, 11)
          guard let p = months.first(where: { $0.month % 12 == m }) else { return }
          Haptics.tick()
          let f = geo.frame(in: .global)
          s.top = p.start
          s.go(1, at: unit(CGPoint(x: f.minX + v.location.x, y: f.minY + v.location.y)))
        })
    }
    .frame(height: 64)
    .padding(.top, 8)
    .onAppear { withAnimation(Policy.move(Motion.bloom)) { grow = 1 } }
  }
}

extension Int { var d: Double { Double(self) } }

private struct Bars: View, Animatable {
  var grow: Double
  let values: [(Double, UIColor)?]
  let labels: [String]
  var animatableData: Double {
    get { grow }
    set { grow = newValue }
  }

  var body: some View {
    Canvas { c, size in
      let step = size.width / CGFloat(values.count), w = min(step - 4, 22), foot = size.height - 18
      for (m, v) in values.enumerated() {
        let h = max(4, foot * (v?.0 ?? 0) * grow), x = step * (CGFloat(m) + 0.5)
        c.fill(Path(roundedRect: CGRect(x: x - w / 2, y: foot - h, width: w, height: h), cornerRadius: min(w / 2, 7)), with: .color(v.map { Color(uiColor: $0.1) } ?? .white.opacity(0.22)))
        c.draw(Text(labels[m]).font(.system(size: 11, weight: .semibold)).foregroundStyle(.white.opacity(v == nil ? 0.4 : 0.85)), at: CGPoint(x: x, y: size.height - 8))
      }
    }
  }
}

// MARK: Months

struct MonthsView: View {
  let s: SurfaceState, periods: Periods, head: CGFloat, foot: CGFloat

  var body: some View {
    GeometryReader { geo in
      let width = geo.size.width - 28, most = mostColumns(width)
      let cols = s.monthColumns.clamped(1, most)
      let slots = layout(width, cols)
      CardScroll(
        s: s, mode: 1, slots: slots, height: (slots.last?.rect.maxY ?? 0) + foot, head: head, viewport: geo.size.height,
        cols: cols, most: most, set: { s.monthColumns = $0 }
      ) { c in
        if c.kind == .heading {
          HStack(alignment: .firstTextBaseline, spacing: 12) {
            Text(String(c.period.year)).font(.system(size: 38, weight: .bold)).kerning(-1)
            Text(photosText(c.period.count)).foregroundStyle(.secondary)
          }
          .padding(.leading, 6)
          .frame(maxHeight: .infinity, alignment: .bottom)
        } else {
          MonthCard(s: s, periods: periods, m: c.period, width: c.rect.width)
        }
      }
      .id("\(cols) \(Int(width))")
    }
    .background(Color(.systemBackground))
  }

  private func layout(_ width: CGFloat, _ cols: Int) -> [CardSlot] {
    var out: [CardSlot] = []
    var y = head, col = 0, year = -1
    let cw = place(width, cols, 0).w, h: CGFloat = cw < 280 ? 150 : 208
    let years = Dictionary(uniqueKeysWithValues: periods.years.map { ($0.year, $0) })
    for m in periods.months {
      if m.year != year {
        if col > 0 { y += h + gap }
        col = 0
        year = m.year
        out.append(CardSlot(id: -1 - m.start, kind: .heading, rect: CGRect(x: 14, y: y, width: width, height: 58), period: years[year]!))
        y += 66
      }
      out.append(CardSlot(id: m.start, kind: .card, rect: CGRect(x: place(width, cols, col).x, y: y, width: cw, height: h), period: m))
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
  let s: SurfaceState, periods: Periods, m: Period, width: CGFloat

  var body: some View {
    let lib = periods.lib
    let small = width < 280, wide = width >= 560
    let most = wide ? Int((width - 300) / 156).clamped(2, 7) : 1
    let tiles = wide ? 1 + most + (most + 1) / 2 : small ? 1 : m.count >= 24 ? 4 : m.count >= 8 ? 3 : m.count >= 2 ? 2 : 1
    let picks = periods.highlights(m, tiles)
    let rest = Array(picks.dropFirst())
    let used = min(most, rest.count)
    let dark = shade(lib.color[picks[0]])
    // Photos widen to fill the row. Only when that would crop them to a ribbon does the rest become the days panel.
    let natural = 460 * CGFloat(1 + used)
    let photosWide = wide && width - natural >= 220 ? natural : width
    let lead = rest.isEmpty ? photosWide : wide ? max(300, photosWide / CGFloat(1 + used)) : width / 2
    let h: CGFloat = small ? 150 : 208
    ZStack(alignment: .topLeading) {
      dark
      HStack(spacing: 3) {
        Cover(src: lib.src(picks[0])).frame(width: lead, height: h)
          .overlay { LinearGradient(stops: [.init(color: .clear, location: 0.35), .init(color: dark.opacity(0.94), location: 1)], startPoint: .top, endPoint: .bottom) }
        if !rest.isEmpty {
          if !wide {
            VStack(spacing: 3) {
              Cover(src: lib.src(rest[0]), big: false)
              if rest.count > 1 {
                HStack(spacing: 3) { ForEach(rest.dropFirst(), id: \.self) { Cover(src: lib.src($0), big: false) } }.frame(height: 94)
              }
            }
          } else {
            ForEach(Array(columns(rest, used).enumerated()), id: \.0) { _, col in
              VStack(spacing: 3) { ForEach(col, id: \.self) { Cover(src: lib.src($0), big: (photosWide - lead) / CGFloat(max(1, used)) > 240) } }
            }
          }
        }
      }
      .frame(width: photosWide, height: h)
      if photosWide < width {
        LinearGradient(colors: [dark.opacity(0), dark], startPoint: .leading, endPoint: .trailing).frame(width: 151, height: h).offset(x: photosWide - 150)
        Days(s: s, lib: lib, m: m).frame(width: width - photosWide, height: h).offset(x: photosWide)
      }
      VStack(alignment: .leading, spacing: 0) {
        Text(m.name).font(.system(size: small ? 21 : 28, weight: .bold)).kerning(-0.5).lineLimit(1)
        Text(photosText(m.count)).font(.footnote.weight(.medium)).opacity(0.9)
        if !small, !periods.places(m).isEmpty { Text(periods.places(m)).font(.footnote).opacity(0.7).lineLimit(1) }
      }
      .foregroundStyle(.white)
      .padding(small ? 14 : 18)
      .frame(maxWidth: lead, maxHeight: .infinity, alignment: .bottomLeading)
    }
    .frame(width: width, height: h)
    .clipShape(.rect(cornerRadius: small ? 24 : 28, style: .continuous))
    .modifier(PressTap { p in
      s.top = m.start
      s.go(2, at: p)
    })
    .accessibilityLabel("\(m.name) \(String(m.year)), \(photosText(m.count))")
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
  let s: SurfaceState, lib: Library, m: Period

  var body: some View {
    let n = Day.length(m.year, m.month % 12 + 1)
    var first = [Int](repeating: -1, count: n + 1), count = first.map { _ in 0 }
    for i in m.start..<m.end {
      let d = Day.civil(Int(lib.day[i])).d
      if first[d] < 0 { first[d] = i }
      count[d] += 1
    }
    let starts = first, counts = count, most = Double(count.max() ?? 1)
    return GeometryReader { geo in
      Canvas { c, size in
        let step = size.width / CGFloat(n), w = min(step * 0.62, 14), foot = size.height - 24
        for d in 1...n {
          let on = counts[d] > 0, x = step * (CGFloat(d) - 0.5)
          let h = on ? foot * (0.45 + 0.55 * (counts[d].d / most).squareRoot()) : w
          c.fill(Path(roundedRect: CGRect(x: x - w / 2, y: foot - h, width: w, height: h), cornerRadius: w / 2), with: .color(on ? Color(uiColor: vivid(lib.color[starts[d]])) : .white.opacity(0.16)))
          if on, !(1..<d).contains(where: { counts[$0] > 0 && CGFloat(d - $0) * step < 22 }) {
            c.draw(Text("\(d)").font(.system(size: 12, weight: .semibold)).foregroundStyle(.white.opacity(0.92)), at: CGPoint(x: x, y: size.height - 8))
          }
        }
      }
      .contentShape(Rectangle())
      .gesture(SpatialTapGesture().onEnded { v in
        if Fingers.several { return }
        let d = Int(v.location.x / geo.size.width * CGFloat(n)) + 1
        guard let hit = (1...n).filter({ starts[$0] >= 0 }).min(by: { abs($0 - d) < abs($1 - d) }) else { return }
        Haptics.tick()
        let f = geo.frame(in: .global)
        s.top = starts[hit]
        s.go(2, at: unit(CGPoint(x: f.minX + v.location.x, y: f.minY + v.location.y)))
      })
    }
    .padding(EdgeInsets(top: 40, leading: 20, bottom: 22, trailing: 28))
  }
}
