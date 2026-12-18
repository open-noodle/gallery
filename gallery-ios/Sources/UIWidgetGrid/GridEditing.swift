#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion

// Edit mode of a page of widgets (moved from the Filters page, #1425): what a finger does to a widget or a handle, every
// frame while it holds one. The rules are `WidgetGridLayoutEditing.swift`'s; this follows the finger, scrolls, and tells the
// page's `GridEditor` the result once the finger lets go.

/// A finger held on a view, in the window's coordinates: a hold of `hold` seconds that moves less than `slop` points begins
/// it, then it follows the finger until it lifts, or the system cancels it.
public struct HoldTracker: UIGestureRecognizerRepresentable {
  let hold: Double
  let slop: Double
  var isEnabled = true
  let changed: (UIGestureRecognizer.State, CGPoint) -> Void

  public init(hold: Double, slop: Double, isEnabled: Bool = true, changed: @escaping (UIGestureRecognizer.State, CGPoint) -> Void) {
    self.hold = hold
    self.slop = slop
    self.isEnabled = isEnabled
    self.changed = changed
  }

  public func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
    let recognizer = UILongPressGestureRecognizer()
    recognizer.minimumPressDuration = hold
    recognizer.allowableMovement = slop
    recognizer.isEnabled = isEnabled
    return recognizer
  }

  public func updateUIGestureRecognizer(_ recognizer: UILongPressGestureRecognizer, context: Context) {
    recognizer.isEnabled = isEnabled
  }

  public func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
    changed(recognizer.state, context.converter.location(in: .global))
  }
}

/// Calls `tick` once a frame, with the seconds since the last one and the time now, while it answers true.
@MainActor final class FrameTicker {
  private var link: CADisplayLink?
  private var last = 0.0
  private let tick: (Double, Double) -> Bool

  init(_ tick: @escaping (Double, Double) -> Bool) { self.tick = tick }

  private final class Proxy {
    weak var ticker: FrameTicker?
    init(_ ticker: FrameTicker) { self.ticker = ticker }
    @MainActor @objc func step(_ link: CADisplayLink) { ticker?.step(link) }
  }

  func start() {
    guard link == nil else { return }
    last = 0
    let link = CADisplayLink(target: Proxy(self), selector: #selector(Proxy.step(_:)))
    link.add(to: .main, forMode: .common)
    self.link = link
  }

  func stop() {
    link?.invalidate()
    link = nil
  }

  private func step(_ link: CADisplayLink) {
    let dt = last == 0 ? 1.0 / 60 : min(0.05, max(0.004, link.timestamp - last))
    last = link.timestamp
    if !tick(dt, link.timestamp) { stop() }
  }
}

/// What a finger is doing in edit mode, and where the page stands for it, in the window's coordinates.
@MainActor @Observable public final class EditGestures<ID: GridID> {
  /// A widget held up and carried: its copy follows the finger, its place is the gap.
  public struct Lift: Equatable {
    public let id: ID
    public let size: CGSize
    /// Where the finger took the widget, from its top left.
    public let grab: CGPoint
    public var finger: CGPoint
    /// The widgets with this one where the gap is: what the page shows, and what a drop keeps.
    public var order: [GridEntry<ID>]
    var gap: GapChooser
    /// Flying into the gap after the finger let go.
    public var landing = false
  }

  /// A handle being dragged: the size follows the finger, measured from where the touch began.
  public struct Resize: Equatable {
    public let id: ID
    let start: WidgetSize
    var size: WidgetSize
    let from: CGPoint
    /// Where the touch began, from the grid's top: autoscroll moves the grid, not this.
    let fromGridY: CGFloat
    var finger: CGPoint
    var moved = false
  }

  public internal(set) var lift: Lift?
  public internal(set) var resize: Resize?
  /// The grid and the scroll area, in the window.
  public var grid: CGRect = .zero
  public var scrollFrame: CGRect = .zero
  public var scroll: ScrollGeometry?
  public var position = ScrollPosition()
  /// The page's grid: columns, and its metrics (a cell's height, the gap, edit mode's feel).
  @ObservationIgnored public var columns = 4
  @ObservationIgnored public var metrics: GridMetrics
  /// The height each band measured itself at; a page without bands leaves it empty.
  @ObservationIgnored public var bandHeights: [ID: Double] = [:]
  /// A page that spaces its bands itself (`GridSpacing`), so that the gap and the drop are where it draws its rows; nil for
  /// the Filters page's uniform rows.
  @ObservationIgnored public var spacing: GridSpacing?
  /// Asked when the finger lets go of a lifted widget: true when the page took it somewhere outside the grid (a pin dropped
  /// onto the Pinned row); the grid then keeps nothing of the drag.
  @ObservationIgnored public var dropsOutside: (ID, CGPoint) -> Bool = { _, _ in false }
  /// Whether the finger is over a place outside the grid that takes this widget (the Pinned row): the gap stays where it was
  /// rather than chase the finger to the grid's nearest place.
  @ObservationIgnored public var isOutside: (ID, CGPoint) -> Bool = { _, _ in false }
  @ObservationIgnored private var ticker: FrameTicker?
  /// Where the gestures end up: the drop, the size.
  @ObservationIgnored public var dropped: ([GridEntry<ID>]) -> Void = { _ in }
  @ObservationIgnored public var resized: (ID, WidgetSize) -> Void = { _, _ in }
  @ObservationIgnored public var stepped: (ID) -> Void = { _ in }
  @ObservationIgnored public var policy = MotionPolicy.full

  public init(metrics: GridMetrics) { self.metrics = metrics }

  public var isBusy: Bool { lift != nil || resize != nil }

  var geometry: GridGeometry {
    GridGeometry(width: grid.width, columns: columns, cell: metrics.cell, gap: metrics.gap, spacing: spacing)
  }

  /// The grid with the rows `packed` makes: a band's row as tall as it measured itself.
  func geometry(_ packed: [PackedGridItem<ID>]) -> GridGeometry { geometry.rows(packed, bandHeights: bandHeights) }

  /// The widgets as the page draws them now: the lifted order, or the size the handle is at.
  public func entries(_ base: [GridEntry<ID>]) -> [GridEntry<ID>] {
    if let lift { return lift.order }
    if let resize { return base.map { $0.id == resize.id ? GridEntry($0.id, resize.size) : $0 } }
    return base
  }

  /// "Medium · 4×2" while a handle is dragged.
  public var sizeLabel: WidgetSize? { resize.flatMap { $0.moved ? $0.size : nil } }

  // MARK: Lifting and moving

  public func began(_ entries: [GridEntry<ID>], _ id: ID, at finger: CGPoint) {
    guard !isBusy, let at = entries.firstIndex(where: { $0.id == id }) else { return }
    let all = WidgetGridLayout<ID>.pack(entries, columns: columns), packed = all[at], g = geometry(all)
    let origin = g.origin(packed), size = g.size(packed)
    let grab = CGPoint(x: finger.x - grid.minX - origin.x, y: finger.y - grid.minY - origin.y)
    lifted(entries, id, at: at, size: CGSize(width: size.x, height: size.y), grab: grab, finger: finger)
  }

  /// A widget carried onto the grid from outside it (a pin lifted out of the Pinned row): its copy under the finger, held by
  /// its middle, and the gap where it would land nearest the finger among `entries`.
  public func arrived(_ entries: [GridEntry<ID>], _ entry: GridEntry<ID>, at finger: CGPoint) {
    guard !isBusy else { return }
    let all = entries.filter { $0.id != entry.id } + [entry]
    let packed = WidgetGridLayout<ID>.pack(all, columns: columns), g = geometry(packed), size = g.size(packed[all.count - 1])
    let here = GridPoint(x: finger.x - grid.minX, y: finger.y - grid.minY)
    let centres = geometry.landedCentres(all, lifted: all.count - 1, bandHeights: bandHeights)
    let at = centres.indices.min { hypot(centres[$0].x - here.x, centres[$0].y - here.y) < hypot(centres[$1].x - here.x, centres[$1].y - here.y) } ?? 0
    let order = WidgetGridLayout<ID>.inserting(all, lifted: all.count - 1, at: at)
    lifted(order, entry.id, at: at, size: CGSize(width: size.x, height: size.y), grab: CGPoint(x: size.x / 2, y: size.y / 2), finger: finger)
  }

  private func lifted(_ entries: [GridEntry<ID>], _ id: ID, at: Int, size: CGSize, grab: CGPoint, finger: CGPoint) {
    Haptics.shared.play(.dragStart)
    lift = Lift(
      id: id, size: size, grab: grab, finger: finger, order: entries,
      gap: GapChooser(at: at, lead: metrics.feel.gapLead, delay: metrics.feel.gapDelay))
    run()
  }

  public func moved(to finger: CGPoint) {
    lift?.finger = finger
    resize?.finger = finger
  }

  /// The finger let go: the copy flies into the gap, and the order the gap showed is kept.
  public func drop() {
    guard var lift, !lift.landing, let at = lift.order.firstIndex(where: { $0.id == lift.id }) else { return }
    if dropsOutside(lift.id, lift.finger) {
      Haptics.shared.play(.end)
      self.lift = nil
      return
    }
    let all = WidgetGridLayout<ID>.pack(lift.order, columns: columns), packed = all[at], origin = geometry(all).origin(packed)
    let order = lift.order
    Haptics.shared.play(.end)
    let land = { [weak self] in
      self?.lift = nil
      self?.dropped(order)
    }
    guard let move = policy.move(Motion.snappy) else { return land() }
    withAnimation(move) {
      lift.landing = true
      lift.finger = CGPoint(x: grid.minX + origin.x + lift.grab.x, y: grid.minY + origin.y + lift.grab.y)
      self.lift = lift
    } completion: {
      land()
    }
  }

  /// The system took the touch: the order from before the drag.
  public func cancel() {
    lift = nil
    resize = nil
  }

  /// The lifted copy's centre, and the distance from it to each place it could land, in the grid's points.
  private func updateGap(now: Double) {
    guard var lift, !lift.landing, let at = lift.order.firstIndex(where: { $0.id == lift.id }) else { return }
    guard !isOutside(lift.id, lift.finger) else { return }
    let centre = GridPoint(
      x: lift.finger.x - grid.minX - lift.grab.x + lift.size.width / 2, y: lift.finger.y - grid.minY - lift.grab.y + lift.size.height / 2)
    let distances = geometry.landedCentres(lift.order, lifted: at, bandHeights: bandHeights).map { hypot($0.x - centre.x, $0.y - centre.y) }
    guard lift.gap.update(distances, now: now) else {
      self.lift?.gap = lift.gap
      return
    }
    Haptics.shared.play(.fastTick)
    lift.order = WidgetGridLayout<ID>.inserting(lift.order, lifted: at, at: lift.gap.index)
    withAnimation(policy.move(Motion.snappy)) { self.lift = lift }
  }

  // MARK: Resizing by the handle

  public func grabbed(_ id: ID, size: WidgetSize, at finger: CGPoint) {
    guard !isBusy else { return }
    resize = Resize(id: id, start: size, size: size, from: finger, fromGridY: finger.y - grid.minY, finger: finger)
  }

  /// Once the finger has moved `slop` points it is a drag; until then a tap.
  public func handleMoved(to finger: CGPoint) {
    guard var resize else { return }
    resize.finger = finger
    if !resize.moved, hypot(finger.x - resize.from.x, finger.y - resize.from.y) >= metrics.feel.slop {
      resize.moved = true
      self.resize = resize
      run()
      return
    }
    self.resize = resize
    if resize.moved { updateSize() }
  }

  /// Letting go keeps the size; a touch that never moved steps to the next size.
  public func released() {
    guard let resize else { return }
    self.resize = nil
    if !resize.moved {
      Haptics.shared.play(.fastTick)
      stepped(resize.id)
    } else if resize.size != resize.start {
      resized(resize.id, resize.size)
    }
  }

  private func updateSize() {
    guard var resize else { return }
    let g = geometry
    let moved = GridPoint(x: resize.finger.x - resize.from.x, y: (resize.finger.y - grid.minY) - resize.fromGridY)
    let size = resize.id.grid.resized(
      from: resize.start, current: resize.size, moved: moved, pitch: GridPoint(x: g.pitchX, y: g.pitchY), columns: columns,
      nearRightEdge: resize.finger.x >= grid.maxX - metrics.feel.rightEdge, bias: metrics.feel.sizeBias,
      room: Double(scrollFrame.maxX - resize.from.x))
    guard size != resize.size else { return }
    Haptics.shared.play(.fastTick)
    resize.size = size
    withAnimation(policy.move(Motion.snappy)) { self.resize = resize }
  }

  // MARK: Every frame: autoscroll, the gap, the size

  private func run() {
    if ticker == nil { ticker = FrameTicker { [weak self] dt, now in self?.frame(dt, now) ?? false } }
    ticker?.start()
  }

  private func frame(_ dt: Double, _ now: Double) -> Bool {
    let finger: CGPoint
    if let lift, !lift.landing { finger = lift.finger } else if let resize, resize.moved { finger = resize.finger } else { return false }
    autoscroll(finger.y, dt)
    if lift != nil { updateGap(now: now) } else { updateSize() }
    return true
  }

  private func autoscroll(_ y: CGFloat, _ dt: Double) {
    guard let scroll else { return }
    let top = scrollFrame.minY + scroll.contentInsets.top, bottom = scrollFrame.maxY - scroll.contentInsets.bottom
    let speed = Autoscroll.speed(zone: metrics.feel.edgeZone, most: metrics.feel.edgeSpeed, finger: y, top: top, bottom: bottom)
    guard speed != 0 else { return }
    let least = -scroll.contentInsets.top
    let most = max(least, scroll.contentSize.height - scroll.containerSize.height + scroll.contentInsets.bottom)
    let to = min(max(scroll.contentOffset.y + speed * dt, least), most)
    guard to != scroll.contentOffset.y else { return }
    // The geometry's offset counts the top inset (a page under the header is at -inset at its top); a scroll position's
    // does not. Without the inset, the first step jumped a page under the header back by it, and every step after asked
    // for less than the top, so a drag held at the bottom took the page up instead of down.
    position.scrollTo(y: to + scroll.contentInsets.top)
  }
}

/// A widget's back-and-forth in edit mode: neighbours swing the other way; nothing under Reduce Motion. The angle is the
/// clock's, not an animation each view starts: a widget and its − and handle, drawn as separate layers, swing together, so
/// a badge never drifts over the name it stands beside (an animation started when the badge appeared ran out of step with
/// its widget's).
public struct Jiggle: ViewModifier {
  let isOn: Bool
  let phase: Bool
  let feel: GridMetrics.Feel
  @Environment(\.motionPolicy) private var policy

  public init(isOn: Bool, phase: Bool, feel: GridMetrics.Feel) {
    self.isOn = isOn
    self.phase = phase
    self.feel = feel
  }

  public func body(content: Content) -> some View {
    let swings = isOn && policy.jiggle != nil
    TimelineView(.animation(paused: !swings)) { context in
      content.rotationEffect(.degrees(swings ? Self.angle(at: context.date, phase: phase, feel) : 0))
    }
  }

  /// Each way in `jiggleTime`, eased at the ends as the swing turns.
  static func angle(at date: Date, phase: Bool, _ feel: GridMetrics.Feel) -> Double {
    let turns = date.timeIntervalSinceReferenceDate / (2 * feel.jiggleTime)
    return sin(turns * 2 * .pi) * feel.jiggle * (phase ? 1 : -1)
  }
}

/// A − or a handle: drawn `badge` points wide, taking touches `badgeTouch` points wide. The − is secondary grey; the handle
/// is the accent, its arrows in the colour that reads on it.
public struct EditBadge: View {
  let isHandle: Bool
  let feel: GridMetrics.Feel
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme

  public init(isHandle: Bool, feel: GridMetrics.Feel) {
    self.isHandle = isHandle
    self.feel = feel
  }

  public var body: some View {
    Group {
      if isHandle {
        Circle().fill(.tint)
          .overlay {
            Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: feel.badge * 0.42, weight: .bold))
              .foregroundStyle(Color.on(rgb: accent.rgb(scheme)))
          }
      } else {
        Image(systemName: "minus.circle.fill").resizable().foregroundStyle(.white, Color(uiColor: .systemGray))
      }
    }
    .frame(width: feel.badge, height: feel.badge)
    .shadow(color: .black.opacity(0.15), radius: 1.5, y: 0.5)
    .frame(width: feel.badgeTouch, height: feel.badgeTouch)
    .contentShape(.rect)
  }
}

extension WidgetSize {
  /// "Medium · 4×2", on the columns it is drawn on.
  public func label(columns: Int, _ words: GridWords, _ tr: Strings) -> String {
    let span = span(columns: columns)
    return tr(words.sizeLabel, ["size": .text(words.name(nameKey, tr)), "columns": .number(span.columns), "rows": .number(span.rows)])
  }

  /// "Medium, 4 by 2", for VoiceOver.
  public func spoken(columns: Int, _ words: GridWords, _ tr: Strings) -> String {
    let span = span(columns: columns)
    return tr(words.sizeValue, ["size": .text(words.name(nameKey, tr)), "columns": .number(span.columns), "rows": .number(span.rows)])
  }
}

extension GridEditor {
  /// What VoiceOver says after a move: "People, position 3 of 11".
  public static func announce(_ position: GridPosition?, name: String, _ words: GridWords, _ tr: Strings) {
    announce(position, said: words.name(name, tr), words, tr)
  }

  /// The same, with the widget's name as it is said (a pin's own name).
  public static func announce(_ position: GridPosition?, said name: String, _ words: GridWords, _ tr: Strings) {
    guard let position else { return }
    let text = tr(words.position, ["name": .text(name), "index": .number(position.index), "count": .number(position.count)])
    AccessibilityNotification.Announcement(text).post()
  }
}
#endif
