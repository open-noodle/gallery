#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIKit
import UIMotion

// The Filters page's edit mode (search spec 6.6 "Edit mode", 6.13, 6.14): what a finger does to a widget, a handle or a quick
// filter, every frame while it holds one. The rules are `SearchLayoutEditing.swift`'s; this follows the finger, scrolls, and
// tells `LayoutEditor` the result once the finger lets go.

/// A finger held on a view, in the window's coordinates: a hold of `hold` seconds that moves less than `slop` points begins
/// it, then it follows the finger until it lifts, or the system cancels it.
struct HoldTracker: UIGestureRecognizerRepresentable {
  let hold: Double
  let slop: Double
  var isEnabled = true
  let changed: (UIGestureRecognizer.State, CGPoint) -> Void

  func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
    let recognizer = UILongPressGestureRecognizer()
    recognizer.minimumPressDuration = hold
    recognizer.allowableMovement = slop
    recognizer.isEnabled = isEnabled
    return recognizer
  }

  func updateUIGestureRecognizer(_ recognizer: UILongPressGestureRecognizer, context: Context) {
    recognizer.isEnabled = isEnabled
  }

  func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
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
@MainActor @Observable final class EditGestures {
  /// A widget held up and carried: its copy follows the finger, its place is the gap.
  struct Lift: Equatable {
    let id: SearchWidgetID
    let size: CGSize
    /// Where the finger took the widget, from its top left.
    let grab: CGPoint
    var finger: CGPoint
    /// The widgets with this one where the gap is: what the page shows, and what a drop keeps.
    var order: [WidgetEntry]
    var gap: GapChooser
    /// Flying into the gap after the finger let go.
    var landing = false
  }

  /// A handle being dragged: the size follows the finger, measured from where the touch began.
  struct Resize: Equatable {
    let id: SearchWidgetID
    let start: WidgetSize
    var size: WidgetSize
    let from: CGPoint
    /// Where the touch began, from the grid's top: autoscroll moves the grid, not this.
    let fromGridY: CGFloat
    var finger: CGPoint
    var moved = false
  }

  var lift: Lift?
  var resize: Resize?
  /// The grid and the scroll area, in the window.
  var grid: CGRect = .zero
  var scrollFrame: CGRect = .zero
  var scroll: ScrollGeometry?
  var position = ScrollPosition()
  /// The page's grid: columns and a cell's height.
  @ObservationIgnored var columns = 4
  @ObservationIgnored var cell: CGFloat = Approved.Search.cell
  @ObservationIgnored private var ticker: FrameTicker?
  /// Where the gestures end up: the drop, the size.
  @ObservationIgnored var dropped: ([WidgetEntry]) -> Void = { _ in }
  @ObservationIgnored var resized: (SearchWidgetID, WidgetSize) -> Void = { _, _ in }
  @ObservationIgnored var stepped: (SearchWidgetID) -> Void = { _ in }
  @ObservationIgnored var policy = MotionPolicy.full

  var isBusy: Bool { lift != nil || resize != nil }

  var geometry: GridGeometry {
    GridGeometry(width: grid.width, columns: columns, cell: cell, gap: Approved.Search.gap)
  }

  /// The widgets as the page draws them now: the lifted order, or the size the handle is at.
  func entries(_ base: [WidgetEntry]) -> [WidgetEntry] {
    if let lift { return lift.order }
    if let resize { return base.map { $0.id == resize.id ? WidgetEntry($0.id, resize.size) : $0 } }
    return base
  }

  /// "Medium · 4×2" while a handle is dragged.
  var sizeLabel: WidgetSize? { resize.flatMap { $0.moved ? $0.size : nil } }

  // MARK: Lifting and moving

  func began(_ entries: [WidgetEntry], _ id: SearchWidgetID, at finger: CGPoint) {
    guard !isBusy, let at = entries.firstIndex(where: { $0.id == id }) else { return }
    let packed = SearchLayout.pack(entries, columns: columns)[at], g = geometry
    let origin = g.origin(packed), size = g.size(packed)
    let grab = CGPoint(x: finger.x - grid.minX - origin.x, y: finger.y - grid.minY - origin.y)
    Haptics.shared.play(.dragStart)
    lift = Lift(
      id: id, size: CGSize(width: size.x, height: size.y), grab: grab, finger: finger, order: entries,
      gap: GapChooser(at: at, lead: Approved.Search.gapLead, delay: Approved.Search.gapDelay))
    run()
  }

  func moved(to finger: CGPoint) {
    lift?.finger = finger
    resize?.finger = finger
  }

  /// The finger let go: the copy flies into the gap, and the order the gap showed is kept.
  func drop() {
    guard var lift, !lift.landing, let at = lift.order.firstIndex(where: { $0.id == lift.id }) else { return }
    let packed = SearchLayout.pack(lift.order, columns: columns)[at], origin = geometry.origin(packed)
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
  func cancel() {
    lift = nil
    resize = nil
  }

  /// The lifted copy's centre, and the distance from it to each place it could land, in the grid's points.
  private func updateGap(now: Double) {
    guard var lift, !lift.landing, let at = lift.order.firstIndex(where: { $0.id == lift.id }) else { return }
    let centre = GridPoint(
      x: lift.finger.x - grid.minX - lift.grab.x + lift.size.width / 2, y: lift.finger.y - grid.minY - lift.grab.y + lift.size.height / 2)
    let distances = geometry.landedCentres(lift.order, lifted: at).map { hypot($0.x - centre.x, $0.y - centre.y) }
    guard lift.gap.update(distances, now: now) else {
      self.lift?.gap = lift.gap
      return
    }
    Haptics.shared.play(.fastTick)
    lift.order = SearchLayout.inserting(lift.order, lifted: at, at: lift.gap.index)
    withAnimation(policy.move(Motion.snappy)) { self.lift = lift }
  }

  // MARK: Resizing by the handle

  func grabbed(_ id: SearchWidgetID, size: WidgetSize, at finger: CGPoint) {
    guard !isBusy else { return }
    resize = Resize(id: id, start: size, size: size, from: finger, fromGridY: finger.y - grid.minY, finger: finger)
  }

  /// Once the finger has moved `slop` points it is a drag; until then a tap.
  func handleMoved(to finger: CGPoint) {
    guard var resize else { return }
    resize.finger = finger
    if !resize.moved, hypot(finger.x - resize.from.x, finger.y - resize.from.y) >= Approved.Search.slop {
      resize.moved = true
      self.resize = resize
      run()
      return
    }
    self.resize = resize
    if resize.moved { updateSize() }
  }

  /// Letting go keeps the size; a touch that never moved steps to the next size.
  func released() {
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
    let size = resize.id.descriptor.resized(
      from: resize.start, current: resize.size, moved: moved, pitch: GridPoint(x: g.pitchX, y: g.pitchY), columns: columns,
      nearRightEdge: resize.finger.x >= grid.maxX - Approved.Search.rightEdge, bias: Approved.Search.sizeBias,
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
    let speed = Autoscroll.speed(zone: Approved.Search.edgeZone, most: Approved.Search.edgeSpeed, finger: y, top: top, bottom: bottom)
    guard speed != 0 else { return }
    let least = -scroll.contentInsets.top
    let most = max(least, scroll.contentSize.height - scroll.containerSize.height + scroll.contentInsets.bottom)
    let to = min(max(scroll.contentOffset.y + speed * dt, least), most)
    guard to != scroll.contentOffset.y else { return }
    position.scrollTo(y: to)
  }
}

/// A widget's back-and-forth in edit mode: neighbours swing the other way; nothing under Reduce Motion. The angle is the
/// clock's, not an animation each view starts: a widget and its − and handle, drawn as separate layers, swing together, so
/// a badge never drifts over the name it stands beside (an animation started when the badge appeared ran out of step with
/// its widget's).
struct Jiggle: ViewModifier {
  let isOn: Bool
  let phase: Bool
  @Environment(\.motionPolicy) private var policy

  func body(content: Content) -> some View {
    let swings = isOn && policy.jiggle != nil
    TimelineView(.animation(paused: !swings)) { context in
      content.rotationEffect(.degrees(swings ? Self.angle(at: context.date, phase: phase) : 0))
    }
  }

  /// Each way in `jiggleTime`, eased at the ends as the swing turns.
  static func angle(at date: Date, phase: Bool) -> Double {
    let turns = date.timeIntervalSinceReferenceDate / (2 * Approved.Search.jiggleTime)
    return sin(turns * 2 * .pi) * Approved.Search.jiggle * (phase ? 1 : -1)
  }
}

/// A − or a handle: drawn `badge` points wide, taking touches `badgeTouch` points wide. The − is secondary grey; the handle
/// is the accent, its arrows in the colour that reads on it.
struct EditBadge: View {
  let isHandle: Bool
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme

  var body: some View {
    Group {
      if isHandle {
        Circle().fill(.tint)
          .overlay {
            Image(systemName: "arrow.up.left.and.arrow.down.right").font(.system(size: Approved.Search.badge * 0.42, weight: .bold))
              .foregroundStyle(Color.on(rgb: accent.rgb(scheme)))
          }
      } else {
        Image(systemName: "minus.circle.fill").resizable().foregroundStyle(.white, Color(uiColor: .systemGray))
      }
    }
    .frame(width: Approved.Search.badge, height: Approved.Search.badge)
    .shadow(color: .black.opacity(0.15), radius: 1.5, y: 0.5)
    .frame(width: Approved.Search.badgeTouch, height: Approved.Search.badgeTouch)
    .contentShape(.rect)
  }
}

extension WidgetSize {
  /// "Medium · 4×2", on the columns it is drawn on.
  func label(columns: Int, _ tr: Strings) -> String {
    let span = span(columns: columns)
    return tr(S.search_edit_size_label, ["size": .text(SearchWords.key(nameKey, tr)), "columns": .number(span.columns), "rows": .number(span.rows)])
  }

  /// "Medium, 4 by 2", for VoiceOver.
  func spoken(columns: Int, _ tr: Strings) -> String {
    let span = span(columns: columns)
    return tr(S.search_edit_size_value, ["size": .text(SearchWords.key(nameKey, tr)), "columns": .number(span.columns), "rows": .number(span.rows)])
  }
}

extension LayoutEditor {
  /// What VoiceOver says after a move: "People, position 3 of 11".
  static func announce(_ position: SearchLayout.Position?, _ widget: SearchWidget, _ tr: Strings) {
    guard let position else { return }
    let text = tr(S.search_edit_position, [
      "name": .text(SearchWords.key(widget.name, tr)), "index": .number(position.index), "count": .number(position.count),
    ])
    AccessibilityNotification.Announcement(text).post()
  }
}
#endif
