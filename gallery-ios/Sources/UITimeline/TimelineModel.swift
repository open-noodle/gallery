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
  /// The cards on screen: those of the mode shown.
  var cards: (any ScrubOwner)? { mode == .all ? nil : overviews[mode]?.owner }
  /// Months' and Years' cards, each told here by its own view whenever it is laid out. Kept by mode rather than set when the
  /// mode changes: SwiftUI may lay a view out before the switch to it and not again after it.
  @ObservationIgnored private var overviews: [TimelineMode: WeakOwner] = [:]
  private struct WeakOwner { weak var owner: CardOwner? }

  /// Whether `owner` is new for `mode`.
  func overview(_ owner: CardOwner, for mode: TimelineMode) -> Bool {
    if overviews[mode]?.owner === owner { return false }
    overviews[mode] = WeakOwner(owner: owner)
    return true
  }
  /// The scrubber of Months or Years is held.
  @ObservationIgnored var scrubbing = false
  /// Year * 12 + month - 1 at the top, or -1.
  public private(set) var titleMonth = -1
  /// The time on screen, where nothing in the grid says it.
  public private(set) var titleRange: TimeRange?
  public private(set) var selected = 0 { didSet { noteSelecting() } }
  public private(set) var scrollY = 0.0
  /// How far Months or Years, whichever is shown, is down from its top.
  public internal(set) var overviewY = 0.0
  /// Where the scrubber starts when not where the list does: a space or an album starts it as high as Photos, over its
  /// cover, not under it.
  @ObservationIgnored var scrubHead: Double?
  /// The page draws the scrubbers above what it lays over the photos (`TimelineScrubbers`), not the timeline under them.
  @ObservationIgnored var scrubbersAbove = false
  /// Where the grid's scrubber is drawn then.
  @ObservationIgnored weak var scrubberHost: ScrubberHostView?
  /// Another list of cards became the one shown.
  var cardsChanged = 0
  /// How far what is shown is down from its top: the grid, or Months or Years. A cover over the page goes up with it
  /// (it once stood still over Months and Years while they scrolled under it).
  public var shownY: Double { mode == .all ? scrollY : overviewY }
  /// Photos have scrolled under the title: it stands on them, in white. Changes only when that does, not with every point.
  public private(set) var photosUnderTitle = false
  /// The grid is zoomed out to where months and years stand on the photos themselves: the title says no date of its own.
  public private(set) var datesOnPhotos = false
  /// The user scrolls back up by hand while the tab bar is folded, or the grid reached its top: the shell makes the bar
  /// `.never` fold, which opens it, until the system says it is open (`barPlaced`) or the grid rests. The system folds the bar
  /// on the way down but does not open it on the way back up, nor at the top unless dragged there; it has no call to open
  /// it, and a behaviour changed during a drag holds for the rest of that drag, so `.never` must not outlast the opening.
  public private(set) var opensBar = false
  /// The tab bar is folded, as its accessory saw it; nil where nothing told.
  @ObservationIgnored private(set) var barFolded: Bool?
  /// How far the grid went in its present direction, negative upwards, and where it was.
  @ObservationIgnored private var run = 0.0
  @ObservationIgnored private var lastY: Double?
  /// When the system last folded the bar, and whether a way back up waits for that to end.
  @ObservationIgnored private var foldedAt = -Double.infinity
  @ObservationIgnored private var barWaits = false
  @ObservationIgnored var clock: () -> Double = { ProcessInfo.processInfo.systemUptime }
  var yearColumns = 0
  var monthColumns = 1
  /// Bumped when a card view that already exists must move to the place.
  var jumps = 0
  /// A card, by its month, and where it stood, while the number of columns changes.
  @ObservationIgnored var hold: (Int, CGFloat)?
  public var headings = false
  /// Search results ranked by relevance: the scrubber shows where in them, out of how many this gives (nil
  /// while it is not known), not dates. Nil for photos in time.
  @ObservationIgnored public var ranked: (() -> Int?)? { didSet { view?.ranked = ranked } }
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

  /// Also while photos fly into the bar, which would leave under them. Kept rather than worked out from `selected`: what reads
  /// only whether photos are selected (the shell, the page's title and bar, the tab bar) is not drawn again for every photo more.
  public private(set) var selecting = false
  public private(set) var isBarHeld = false { didSet { noteSelecting() } }

  private func noteSelecting() {
    let on = selected > 0 || isBarHeld
    if selecting != on { selecting = on }
  }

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
          present(next.index, fresh: next.fresh)
        }
      }
    }
  }

  @ObservationIgnored private var waiting: (index: TimelineIndex, fresh: Bool)?
  /// The page's own list while another one stands in its place (search), and whether what came meanwhile is
  /// another list.
  @ObservationIgnored private var own: (index: TimelineIndex, fresh: Bool)?
  /// Where the page stood, and at which density, when another list covered it: it comes back there, to the point.
  @ObservationIgnored private var coveredAt: (place: GridPlace?, density: Int)?
  /// Told the position at the top of All as it changes, for a list that reads more as it is reached.
  @ObservationIgnored public var onReach: ((Int) -> Void)?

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

  /// A snapshot of the same list: what stands on screen stays. `fresh` is another list, from its top. While the grid is covered
  /// it is kept for when it is not.
  public func update(_ new: TimelineIndex, fresh: Bool = false) {
    if let kept = own {
      own = (new, fresh || kept.fresh)
      return
    }
    present(new, fresh: fresh)
  }

  /// Shows another list in the page's place, such as search results, until `uncover`. The page's own lists keep coming
  /// meanwhile and wait. `fresh`: another list than the one shown, from its top.
  public func cover(_ new: TimelineIndex, fresh: Bool) {
    if own == nil {
      own = (waiting?.index ?? index, waiting?.fresh ?? false)
      waiting = nil
      isCovered = true
      if let view { coveredAt = (saved.place, view.settled) }
    }
    present(new, fresh: fresh)
  }

  /// The page's own list again, the last that came: where it stood when it was covered, at that density; with no grid then,
  /// at `place`, or from its top.
  public func uncover(at place: GridPlace? = nil) {
    guard let kept = own else { return }
    own = nil
    waiting = nil
    isCovered = false
    isDimmed = false
    let back = coveredAt
    coveredAt = nil
    if let back {
      // At its top it has no place: the top, at its density.
      restored = (back.place, back.density)
      if mode != .all, let p = back.place { topKey = p.key }
    } else if let place {
      restored = (place, view?.settled ?? restored?.1 ?? Density.initial)
      if mode != .all { topKey = place.key }
    }
    present(kept.index, fresh: true)
  }

  /// Where it stands now, to come back to after a cover.
  public var place: GridPlace? { saved.place }

  /// Another list stands in the page's place.
  public private(set) var isCovered = false
  /// While search shows its results here: what stands where the page's title draws. The Photos tab draws
  /// it as its title row; a page with a navigation bar as its principal item, under its name.
  public var searchHeader: ((SearchHeaderSpot) -> AnyView)?
  /// Search shows its results here: the grid is search's, and the page's own loading, empty and failed states give way to
  /// search's, which says when nothing matches.
  public var isSearching: Bool { searchHeader != nil }
  /// A finger scrolls what is shown, photos, Months or Years: while searching, the keyboard makes way. Never told of a scroll
  /// the app makes, as to the top for a new answer.
  @ObservationIgnored public var onDrag: () -> Void = {}
  /// A photo is about to open: true while searching with the keyboard up, which then makes way for it and is not back with the page.
  @ObservationIgnored public var onOpening: () -> Bool = { false }
  /// How long the keyboard and search's field go down before the photo opens over them.
  private static let keyboardLead = 0.12
  /// The answer for what is asked now is still to come: the grid shows the last one, dimmed.
  public var isDimmed = false

  private func present(_ new: TimelineIndex, fresh: Bool) {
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
    scrubberHost?.take(v.scrubber)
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
      if let v { noteDensity(v) }
      if (y > 1) != photosUnderTitle {
        withAnimation(MotionPolicy.grid.fade(Motion.base)) { self.photosUnderTitle = y > 1 }
      }
      let byHand = v.map { $0.scroll.isTracking || $0.scroll.isDecelerating } ?? false
      scrolled(to: y, byHand: byHand, atEnd: v?.pastEnd ?? false)
    }
    v.onScrollEnd = { [weak self] in self?.scrollEnded() }
    v.onDrag = { [weak self] in self?.onDrag() }
    // A pinch at the top: the title goes to the dates as the rows go up under it, not once the fingers lift.
    v.onPinchScroll = { [weak self] y in
      guard let self else { return }
      scrollY = y
      roller?.update(force: false)
      if (y > 1) != photosUnderTitle {
        withAnimation(MotionPolicy.grid.fade(Motion.base)) { self.photosUnderTitle = y > 1 }
      }
    }
    v.onOpen = { [weak self, weak v] k, r in
      guard let self else { return }
      guard onOpening() else { return onOpen(k, r) }
      // The keyboard goes before the photo's page is presented, or UIKit brings it back with the page. And a moment before: the
      // field goes down with the keyboard only until something is presented over it, and would stop halfway.
      v?.window?.endEditing(true)
      DispatchQueue.main.asyncAfter(deadline: .now() + Self.keyboardLead) { [weak self] in self?.onOpen(k, r) }
    }
    v.onVanished = { [weak self] in self?.onVanished($0) }
    v.badges = badges
    v.badgeRules = badgeRules
    v.picking = picking
    v.locked = locked
    v.headings = headings
    v.ranked = ranked
    v.show(index, thumbs, at: restored?.0, density: restored?.1)
    if index.size > 0 { restoreNow(v) }
    noteDensity(v)
  }

  /// The zoom the grid shows, or before it has a view, the one it will open at: what a loading page draws its squares at.
  public var level: Int { view?.settled ?? restored?.1 ?? Self.lastDensity ?? Density.initial }

  /// The zoom last settled on in any timeline, while the app runs.
  public private(set) static var lastDensity: Int?

  /// The zoom a timeline opens at: the one last settled on in any timeline, or before any, `kept`, the one kept in the
  /// settings when the app last went to the background (albums and spaces once opened at that one, far out,
  /// after Photos had been zoomed in since).
  public static func openingDensity(kept: Int?) -> Int? { lastDensity ?? kept }

  /// The three furthest levels carry their months and years on the photos. A zoom that settles is the one the next
  /// timeline opens at.
  private func noteDensity(_ v: GridView) {
    if !v.zooming, v.index.size > 0 { Self.lastDensity = v.settled }
    let far = v.settled >= Density.paged
    if far != datesOnPhotos { withAnimation(MotionPolicy.grid.fade(Motion.base)) { datesOnPhotos = far } }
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
      onReach?(i)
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
    // Not animated: the layers' anchor jumps to the tapped card, it does not slide there. Set only when it moves, since every
    // change outside the switch's own transaction makes SwiftUI update once more before it.
    if focus != at { focus = at }
    if to == .all {
      view?.jump(top)
      DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) { [self] in if mode == .all { view?.claim() } }
    }
    view?.inFront = to == .all
    let from = mode, p = MotionPolicy.grid
    // One transaction, so one update: a change outside `withAnimation` before it is flushed at once, in an update of its own,
    // when the animated one starts (about half of the time a switch took on the simulator). The layer comes in without a
    // transition (`TimelineLayers`), at a place where it cannot be seen, so the animation changes nothing of its own.
    withAnimation(p.move(Motion.snappy)) {
      if live.contains(to.rawValue) { jumps += 1 } else { live.insert(to.rawValue) }
      if !live.contains(from.rawValue) { live.insert(from.rawValue) }
      mode = to
    }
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

  // MARK: restoring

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

/// Where a page draws search's header.
public enum SearchHeaderSpot: Equatable, Sendable {
  /// In place of the title on a tab's first page, 64 high as it is; the account's picture beside it stays.
  case title
  /// As a navigation bar's principal item, under the page's name when it has one.
  case bar(String?)
}

/// The three stacked views over one list. Photos, an album and the trash all are this.
public struct TimelineLayers: View {
  let s: TimelineModel
  let head: CGFloat, foot: CGFloat, overviewHead: CGFloat
  let rtl: Bool
  let configure: (GridView) -> Void

  public init(
    _ s: TimelineModel, head: CGFloat, foot: CGFloat, overviewHead: CGFloat? = nil, scrubHead: CGFloat? = nil, rtl: Bool,
    configure: @escaping (GridView) -> Void = { _ in }
  ) {
    s.scrubHead = scrubHead.map(Double.init)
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
          // Comes and goes without a transition: `Sink` alone shows it, and `go` inserts it in an animated transaction.
          MonthsView(s: s, periods: p, head: overviewHead, foot: foot, rtl: rtl).modifier(Sink(delta: s.depth - 1, at: s.focus))
            .transition(.identity).zIndex(1)
        }
        if s.live.contains(0) {
          YearsView(s: s, periods: p, head: overviewHead, foot: foot, rtl: rtl).modifier(Sink(delta: s.depth, at: s.focus))
            .transition(.identity).zIndex(2)
        }
      }
    }
    .opacity(s.isDimmed ? Approved.Search.dimmed : 1)
    .animation(MotionPolicy.grid.fade(Motion.base), value: s.isDimmed)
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
  @Environment(\.isColorful) private var isColorful

  func makeUIView(context: Context) -> GridView {
    let v = GridView(s.thumbs, strings: s.strings, words: s.words)
    update(v)
    s.attach(v)
    configure(v)
    return v
  }

  private func update(_ v: GridView) {
    if v.accent != accent { v.accent = accent }
    if v.colorful != isColorful { v.colorful = isColorful }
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
  /// A way back up counts once it went this far in one direction: a finger's tremble does not open the bar (Android's 24 dp).
  static let turn = 24.0
  /// This close to the top the bar is open, however the grid got there (Android's 30 dp).
  static let nearTop = 30.0

  /// The grid moved to `y`. `byHand`: a finger drags it or it coasts after one; `atEnd`: past its end, springing back.
  func scrolled(to y: Double, byHand: Bool, atEnd: Bool = false) {
    let by = lastY.map { y - $0 } ?? 0
    lastY = y
    // Near the top a bar the system says is folded is asked for, on the way up or after a jump (a tap on the status bar or
    // the tab): the system leaves it folded there. Not on the way down, where the system may just have folded it, and not
    // where nothing says, or a drag down from the top would find `.never`.
    if y <= Self.nearTop {
      run = 0
      if barFolded == true, by <= 0 || !byHand { askForBar() }
      return
    }
    // A jump (the scrubber, a month chosen, the place kept) is nobody's way back, nor the spring back from the end.
    guard byHand, !atEnd else {
      run = 0
      return
    }
    guard by != 0 else { return }
    run = run * by < 0 ? by : run + by
    if run < -Self.turn, barFolded != false { askForBar() }
    if run > Self.turn {
      opensBar = false
      barWaits = false
    }
  }

  /// Opens the bar, once the system has finished folding it: opened sooner, the bar jumps open and the row of Years, Months
  /// and All stays where the folded bar had it, over the open bar, for up to a second.
  private func askForBar() {
    let left = foldedAt + GridTimes.barFold - clock()
    guard left > 0 else {
      opensBar = true
      return
    }
    guard !barWaits else { return }
    barWaits = true
    // Only this fold's end: a wait given up and a new one begun must not be ended by the first one's clock.
    let fold = foldedAt
    DispatchQueue.main.asyncAfter(deadline: .now() + left) { [weak self] in if self?.foldedAt == fold { self?.foldEnded() } }
  }

  /// The system's fold is over: a way back up that came during it opens the bar now.
  func foldEnded() {
    guard barWaits else { return }
    barWaits = false
    if barFolded == true { opensBar = true }
  }

  /// The grid came to rest: the next drag finds the system's own behaviour. A way back up still waiting for a fold to end
  /// opens the bar when it does.
  func scrollEnded() {
    opensBar = false
    lastY = nil
    run = 0
  }

  /// Where the system put the bar, as its accessory reads it: once it is open, the shell lets the system fold it again.
  public func barPlaced(folded: Bool) {
    if folded, barFolded != true { foldedAt = clock() }
    barFolded = folded
    if !folded {
      barWaits = false
      opensBar = false
    }
  }
}
#endif
