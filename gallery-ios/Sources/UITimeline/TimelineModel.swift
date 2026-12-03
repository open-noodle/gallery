#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Years, Months, All.
public enum TimelineMode: Int, CaseIterable, Codable, Sendable { case years, months, all }

/// A timeline somewhere in the app: Photos, an album, the trash. The place the three views share is a photo, not a position.
@MainActor @Observable public final class TimelineModel: Identifiable {
  public private(set) var index = TimelineIndex.empty
  private(set) var periods: Periods?
  public let thumbs: Thumbs
  @ObservationIgnored public private(set) var details: (any TimelineDetails)?
  @ObservationIgnored public private(set) weak var view: GridView?
  @ObservationIgnored public let strings: Strings
  @ObservationIgnored public let words: DateText

  public private(set) var mode = TimelineMode.all
  var depth = 2.0
  /// The layers that exist now: the one shown, and during a change the one it comes from.
  var live: Set<Int> = [2]
  var focus = UnitPoint.center
  /// What is at the top: the same in all three views.
  @ObservationIgnored private var topKey: RowKey?
  @ObservationIgnored private var topDay = 0
  /// The cards on screen.
  @ObservationIgnored weak var cards: (any ScrubOwner)?
  /// The scrubber of Months or Years is held.
  @ObservationIgnored var scrubbing = false
  /// Year * 12 + month - 1 at the top, or -1.
  public private(set) var titleMonth = -1
  /// The time on screen, where nothing in the grid says it.
  public private(set) var titleRange: TimeRange?
  public private(set) var selected = 0
  public private(set) var scrollY = 0.0
  /// The user scrolls back up, by hand: the tab bar, folded on the way down, opens again.
  public private(set) var scrollsBack = false
  /// Where the scrolling last turned, to tell a way from a tremble.
  @ObservationIgnored private var turnY = 0.0
  var yearColumns = 0
  var monthColumns = 1
  /// Bumped when a card view that already exists must move to the place.
  var jumps = 0
  /// A card, by its month, and where it stood, while the number of columns changes.
  @ObservationIgnored var hold: (Int, CGFloat)?
  public var headings = false
  /// Off in the trash and the locked folder.
  public var badges = true
  public var badgeRules = BadgeRules()
  public var selectable = true
  /// To choose photos: a tap selects, and `locked` ones are there already.
  public var picking = false
  public var locked: Set<RowKey> = []
  /// Years and Months exist here: not in the trash and the locked folder.
  public var hasPeriods = true
  /// What is shown was narrowed by the user, which `menu` undoes.
  public var isNarrowed = false
  /// What stands behind the button beside Years, Months and All.
  @ObservationIgnored public var menu: (() -> AnyView)?
  /// Moves when something came that cards show and did not know.
  private(set) var cardFacts = 0
  @ObservationIgnored private var cardsDue = false

  @ObservationIgnored public var onOpen: (RowKey, CGRect) -> Void = { _, _ in }
  @ObservationIgnored public var onVanished: (Vanished) -> Void = { _ in }
  @ObservationIgnored private var roller: TitleRoller?
  @ObservationIgnored private var monthRoller: MonthRoller?
  @ObservationIgnored private var restored: (GridPlace?, Int)?
  @ObservationIgnored private var restoredSelection: [RowKey] = []

  public init(_ thumbs: Thumbs, details: (any TimelineDetails)?, strings: Strings, words: DateText = DateText()) {
    self.thumbs = thumbs
    self.details = details
    self.strings = strings
    self.words = words
    let clock = { CACurrentMediaTime() }
    func after(_ s: Double, _ f: @escaping () -> Void) {
      DispatchQueue.main.asyncAfter(deadline: .now() + s, execute: DispatchWorkItem(block: f))
    }
    roller = TitleRoller(
      now: clock, after: after,
      read: { [weak self] in
        MainActor.assumeIsolated { self.flatMap { $0.mode == .all ? $0.view?.timeRange : nil } }
      }, show: { [weak self] r in MainActor.assumeIsolated { self?.show(r) } })
    monthRoller = MonthRoller(
      now: clock, after: after,
      read: { [weak self] in
        MainActor.assumeIsolated { self.map { $0.index.size > 0 ? $0.index.month($0.top) : -1 } ?? -1 }
      }, show: { [weak self] m in MainActor.assumeIsolated { self?.show(month: m) } })
  }

  /// Also while photos fly into the bar, which would leave under them.
  public var selecting: Bool { selected > 0 || isBarHeld }
  public private(set) var isBarHeld = false

  /// Photos fly: the bar stays, and the list closes up when they have landed, whenever its photos went. What comes meanwhile
  /// waits, the newest of it.
  public var isFlying = false {
    didSet {
      guard isFlying != oldValue else { return }
      if isFlying {
        isBarHeld = true
      } else {
        withAnimation(MotionPolicy.grid.move(Motion.snappy)) { isBarHeld = false }
        if let next = waiting {
          waiting = nil
          update(next.index, fresh: next.fresh)
        }
      }
    }
  }

  @ObservationIgnored private var waiting: (index: TimelineIndex, fresh: Bool)?

  /// Years, Months and All apply here, now.
  public var grouped: Bool { hasPeriods && !selecting && index.size > 0 }

  /// What tiles show beyond the snapshot has come, or changed.
  public func detailsChanged() {
    view?.refreshTiles()
    guard periods?.isWaiting == true, !cardsDue else { return }
    cardsDue = true
    DispatchQueue.main.asyncAfter(deadline: .now() + GridTimes.rest) { [weak self] in
      guard let self else { return }
      cardsDue = false
      periods?.restart()
      cardFacts += 1
    }
  }

  /// A snapshot of the same list: what stands on screen stays. `fresh` is another list, from its top.
  public func update(_ new: TimelineIndex, fresh: Bool = false) {
    if isFlying {
      waiting = (new, fresh || waiting?.fresh == true)
      return
    }
    if new === index { return }
    let first = fresh || index.size == 0
    index = new
    periods = new.size > 0 ? Periods(new, details) { [thumbs] in thumbs.source.hash($0) } : nil
    if first {
      topKey = restored?.0?.key
      // What is restored waits for a view to restore it in.
      if let view {
        view.show(new, thumbs, at: restored?.0, density: restored?.1)
        if new.size > 0 { restoreNow(view) }
      }
    } else {
      view?.adopt(new)
    }
    setTitle(force: true)
  }

  /// Where the three views are, as a position in the snapshot shown now.
  var top: Int {
    get {
      guard index.size > 0 else { return 0 }
      if let k = topKey, let i = index.find(k) { return i }
      // Its photo went: the same day, or the next that has anything.
      if topKey != nil, index.day(0) >= index.day(index.size - 1),
        let s = index.dayStarts.first(where: { index.day($0) <= topDay })
      {
        return s
      }
      return 0
    }
    set {
      guard index.size > 0 else { return }
      let i = newValue.clamped(0, index.size - 1)
      topKey = index.key(i)
      topDay = index.day(i)
    }
  }

  func attach(_ v: GridView) {
    view = v
    v.timeline = self
    v.details = details
    v.onTop = { [weak self] k, i in self?.reached(k, i) }
    v.onSelection = { [weak self] n in
      guard let self, selected != n else { return }
      if (selected == 0) != (n == 0) {
        withAnimation(MotionPolicy.grid.move(Motion.snappy)) { self.selected = n }
      } else {
        selected = n
      }
    }
    v.onScroll = { [weak self, weak v] y in
      guard let self else { return }
      roller?.update(force: false)
      scrollY = y
      let byHand = v.map { $0.scroll.isTracking || $0.scroll.isDecelerating } ?? false
      scrolled(to: y, byHand: byHand)
    }
    v.onOpen = { [weak self] k, r in self?.onOpen(k, r) }
    v.onVanished = { [weak self] in self?.onVanished($0) }
    v.badges = badges
    v.badgeRules = badgeRules
    v.picking = picking
    v.locked = locked
    v.headings = headings
    v.show(index, thumbs, at: restored?.0, density: restored?.1)
    if index.size > 0 { restoreNow(v) }
  }

  private func restoreNow(_ v: GridView) {
    restored = nil
    if !restoredSelection.isEmpty, selectable { v.select(restoredSelection) }
    restoredSelection = []
  }

  private func reached(_ k: RowKey, _ i: Int) {
    if mode == .all {
      topKey = k
      topDay = index.day(i)
    }
    setTitle(force: false)
  }

  public func setTitle(force: Bool) {
    roller?.update(force: force)
    monthRoller?.update(force: force)
  }

  private func show(_ r: TimeRange?) {
    let p = MotionPolicy.grid
    withAnimation(titleRange == nil ? nil : p.reduced ? p.fade() : Motion.gentle.animation) { titleRange = r }
  }

  private func show(month m: Int) {
    // While scrubbing the drop rolls; the title just follows.
    if view?.scrubbing == true || scrubbing || m < 0 {
      titleMonth = m
    } else {
      withAnimation(MotionPolicy.grid.move(Motion.snappy)) { titleMonth = m }
    }
  }

  public func go(_ to: TimelineMode, at: UnitPoint = .center) {
    if to == mode || index.size == 0 { return }
    focus = at
    if to == .all {
      view?.jump(top)
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [self] in if mode == .all { view?.claim() } }
    }
    view?.inFront = to == .all
    if live.contains(to.rawValue) { jumps += 1 } else { live.insert(to.rawValue) }
    let from = mode, p = MotionPolicy.grid
    withAnimation(p.move(Motion.snappy)) { mode = to }
    live.insert(from.rawValue)
    // The new layer has to exist at its resting place before it can move.
    DispatchQueue.main.async { [self] in
      withAnimation(p.move(Motion.depth)) {
        depth = Double(to.rawValue)
      } completion: { [self] in
        if mode == to { live = [to.rawValue] }
      }
    }
    setTitle(force: true)
  }

  // MARK: restoring (4.8)

  public struct Saved: Codable, Equatable, Sendable {
    public var place: GridPlace?
    public var density: Int
    public var mode: TimelineMode
    public var selected: [RowKey]
    public init(place: GridPlace?, density: Int, mode: TimelineMode, selected: [RowKey] = []) {
      self.place = place
      self.density = density
      self.mode = mode
      self.selected = selected
    }

    /// More than these are not worth a page of text with every restart.
    public static let mostSelected = 5_000
  }

  public var saved: Saved {
    let chosen = view?.chosen ?? []
    let place = mode == .all ? view?.place : topKey.map { GridPlace(key: $0, y: (view?.head ?? 0) + 4) }
    return Saved(
      place: place, density: view?.settled ?? Density.initial, mode: mode,
      selected: chosen.count > Saved.mostSelected ? [] : chosen.sorted { ($0.high, $0.low) < ($1.high, $1.low) }
    )
  }

  /// Before the first snapshot.
  public func restore(_ s: Saved) {
    restored = (s.place, s.density)
    restoredSelection = s.selected
    if s.mode != .all {
      mode = s.mode
      depth = Double(s.mode.rawValue)
      live = [s.mode.rawValue]
      topKey = s.place?.key
    }
  }
}

/// The three stacked views over one list. Photos, an album and the trash all are this.
public struct TimelineLayers: View {
  let s: TimelineModel
  let head: CGFloat, foot: CGFloat, overviewHead: CGFloat
  let rtl: Bool
  let configure: (GridView) -> Void

  public init(
    _ s: TimelineModel, head: CGFloat, foot: CGFloat, overviewHead: CGFloat? = nil, rtl: Bool,
    configure: @escaping (GridView) -> Void = { _ in }
  ) {
    self.s = s
    self.head = head
    self.foot = foot
    self.overviewHead = overviewHead ?? head
    self.rtl = rtl
    self.configure = configure
  }

  public var body: some View {
    ZStack {
      TimelineHost(s: s, head: head, foot: foot, rtl: rtl, configure: configure).modifier(Sink(delta: s.depth - 2, at: s.focus))
      if let p = s.periods {
        if s.live.contains(1) {
          MonthsView(s: s, periods: p, head: overviewHead, foot: foot, rtl: rtl).modifier(Sink(delta: s.depth - 1, at: s.focus))
            .zIndex(1)
        }
        if s.live.contains(0) {
          YearsView(s: s, periods: p, head: overviewHead, foot: foot, rtl: rtl).modifier(Sink(delta: s.depth, at: s.focus))
            .zIndex(2)
        }
      }
    }
    .ignoresSafeArea()
  }
}

/// delta > 0: we are past this layer, it swells and fades. delta < 0: it waits slightly smaller underneath.
struct Sink: ViewModifier, Animatable {
  var delta: Double
  let at: UnitPoint
  nonisolated var animatableData: Double {
    get { delta }
    set { delta = newValue }
  }

  func body(content: Content) -> some View {
    content
      .scaleEffect(delta > 0 ? 1 + 0.7 * delta : 1 + 0.12 * delta, anchor: at)
      .opacity(delta > 0 ? (1 - delta * 1.25).clamped(0, 1) : delta < -0.995 ? 0 : 1)
      .allowsHitTesting(abs(delta) < 0.5)
      .accessibilityHidden(abs(delta) > 0.5)
  }
}

struct TimelineHost: UIViewRepresentable {
  let s: TimelineModel
  let head: CGFloat, foot: CGFloat, rtl: Bool
  let configure: (GridView) -> Void
  @Environment(\.accent) private var accent

  func makeUIView(context: Context) -> GridView {
    let v = GridView(s.thumbs, strings: s.strings, words: s.words)
    update(v)
    s.attach(v)
    configure(v)
    return v
  }

  private func update(_ v: GridView) {
    if v.accent != accent { v.accent = accent }
    v.rtl = rtl
    v.selectable = s.selectable
    v.picking = s.picking
    v.locked = s.locked
    v.badgeRules = s.badgeRules
    v.head = Double(head)
    v.foot = Double(foot)
    if v.headings != s.headings {
      v.headings = s.headings
      DispatchQueue.main.async { s.setTitle(force: true) }
    }
  }

  func updateUIView(_ v: GridView, context: Context) {
    update(v)
    configure(v)
  }
}

extension TimelineModel {
  /// A turn counts once it went this far: a finger's tremble, or a fast flick's last moments, do not open or fold the bar.
  /// Each change of the bar's behaviour starts the system's animation again, and two at once overlapped.
  static let turn = 60.0

  func scrolled(to y: Double, byHand: Bool) {
    // At the top the bar is open whatever its behaviour: changing it there, while a flick up opens the bar, overlapped.
    if y <= 0 {
      turnY = y
      return
    }
    // A jump (the scrubber, a month chosen, the place kept) is nobody's way back.
    guard byHand else {
      turnY = y
      return
    }
    if scrollsBack {
      if y < turnY { turnY = y } else if y - turnY > Self.turn { scrollsBack = false; turnY = y }
    } else {
      if y > turnY { turnY = y } else if turnY - y > Self.turn { scrollsBack = true; turnY = y }
    }
  }
}
#endif
