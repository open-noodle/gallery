#if canImport(UIKit)
import CoreAPI
import CoreModel
import Observation
import SwiftUI
import UIDesign
import UIKit

/// What the list of the details leaves free around them.
@MainActor @Observable final class DetailsRoom {
  var top = 0.0
  var bottom = 0.0
  /// Beside a camera. The window's: a page that slides in would have another safe area in each frame.
  var leading = 0.0
  var trailing = 0.0
}

/// How the list lies in its scroll view. Asked for so that a change is told; what is free around the rows may be in either.
struct DetailsExtent: Equatable {
  var above = 0.0
  var content = 0.0
}

/// The details of one page. Their list lies over the whole page, with room at the top through which the picture is seen, so that
/// every touch scrolls the page; the ground of the details lies beneath it and goes along.
final class PageDetails: UIView {
  /// A finger on the list.
  enum Touch: Equatable {
    case down
    /// Let go with this speed, above 0 further into the details.
    case up(Double)
  }

  let model: DetailsModel
  let host: UIHostingController<DetailsView>
  let ground = UIHostingController(rootView: DetailsGround())
  /// The list scrolled itself here.
  var onScroll: (Double) -> Void = { _ in }
  var onTouch: (Touch) -> Void = { _ in }

  private let room: DetailsRoom
  private(set) var at = 0.0
  private(set) weak var list: UIScrollView?
  private var watch: NSKeyValueObservation?
  private var isPlacing = false
  /// Something else than the list moves the page, or nothing yet: what the list does by itself is not heard.
  var isTaken = false
  private var extent = DetailsExtent()
  /// How high the details themselves are.
  private var rows = 0.0
  /// Where it stands, while what is read of the photo is still on its way and the list is not that long yet.
  private var wanted: Double?

  var page: DetailsPage {
    didSet { if page != oldValue { fit() } }
  }

  /// Above the first line, where the handle is.
  private static let head = 22.0
  /// The ground goes no further up than this, so that its corners are gone.
  private static let above = Double(Corner.large) + 8

  /// `view` makes the list, with this room, which tells how it lies.
  init(_ model: DetailsModel, _ page: DetailsPage, view: (DetailsModel, DetailsRoom, @escaping (DetailsExtent) -> Void) -> DetailsView) {
    self.model = model
    self.page = page
    let room = DetailsRoom()
    self.room = room
    let told = Told()
    host = UIHostingController(rootView: view(model, room) { told.changed($0) })
    super.init(frame: .zero)
    told.changed = { [weak self] in self?.changed($0) }
    clipsToBounds = true
    for h in [ground, host] as [UIViewController] {
      h.view.backgroundColor = .clear
      addSubview(h.view)
    }
    host.sizingOptions = []
    ground.sizingOptions = []
    // What is free beside the camera is told by `keepClear`.
    host.safeAreaRegions = .keyboard
    ground.safeAreaRegions = []
    ground.view.isUserInteractionEnabled = false
    fit()
  }

  required init?(coder: NSCoder) { nil }

  /// The list is made before this view can be told anything.
  @MainActor private final class Told { var changed: (DetailsExtent) -> Void = { _ in } }

  /// For another photo, of which nothing is known yet.
  func begin(_ row: ViewerRow?, _ page: DetailsPage) {
    model.show(row)
    rows = 0
    extent = DetailsExtent()
    wanted = nil
    // Laid out, a list tells where it stands once more: that is no scrolling back to the picture.
    isTaken = true
    self.page = page
    fit()
  }

  func keepClear(leading: CGFloat, trailing: CGFloat) {
    if room.leading != Double(leading) { room.leading = Double(leading) }
    if room.trailing != Double(trailing) { room.trailing = Double(trailing) }
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    if host.view.frame != bounds { host.view.frame = bounds }
    let size = CGSize(width: bounds.width, height: bounds.height + Self.above)
    if ground.view.bounds.size != size { ground.view.bounds.size = size }
    show()
    find()
  }

  override func safeAreaInsetsDidChange() {
    super.safeAreaInsetsDidChange()
    fit()
  }

  /// The scroll view SwiftUI makes for the list: there once it was laid out in a window.
  private func find() {
    guard list == nil, window != nil, let s = scrollView(in: host.view) else { return }
    list = s
    s.scrollsToTop = false
    s.panGestureRecognizer.addTarget(self, action: #selector(panned))
    watch = s.observe(\.contentOffset) { [weak self] _, _ in MainActor.assumeIsolated { self?.scrolled() } }
    place(wanted ?? at)
  }

  private func scrollView(in v: UIView) -> UIScrollView? {
    if let s = v as? UIScrollView { return s }
    for c in v.subviews { if let s = scrollView(in: c) { return s } }
    return nil
  }

  /// A finger is on it, or it runs out.
  var isBusy: Bool { list.map { $0.isTracking || $0.isDragging || $0.isDecelerating } ?? false }

  /// The furthest it can be scrolled.
  var most: Double {
    guard let list else { return page.stop }
    let all = list.adjustedContentInset
    return max(page.stop, Double(all.top + list.contentSize.height + all.bottom - list.bounds.height))
  }

  /// Whether the picture is seen there, and not the details.
  func isPicture(_ p: CGPoint) -> Bool { Double(p.y) < page.begin - at }

  /// The page is scrolled this far now.
  func place(_ y: Double) {
    at = y
    show()
    guard let list else {
      wanted = y
      return
    }
    wanted = y > most + 0.5 ? y : nil
    isPlacing = true
    list.contentOffset.y = CGFloat(y) - list.adjustedContentInset.top
    isPlacing = false
  }

  /// The list does not go on by itself. That tells the same place once more, which is no movement of the list's.
  func stop() {
    guard let list, list.isDecelerating || list.isDragging else { return }
    isPlacing = true
    list.setContentOffset(list.contentOffset, animated: false)
    isPlacing = false
  }

  private func scrolled() {
    guard !isPlacing, let list else { return }
    let y = Double(list.contentOffset.y + list.adjustedContentInset.top)
    if isTaken, !list.isTracking { return }
    // What it does by itself while it is not long enough yet is none of the user's.
    if wanted != nil, !isBusy { return }
    wanted = nil
    // Above the picture there is nothing to scroll to: closing the viewer takes a new pull.
    if y < 0 { place(0) } else { at = y }
    show()
    onScroll(at)
  }

  @objc private func panned(_ r: UIPanGestureRecognizer) {
    switch r.state {
    case .began:
      isTaken = false
      onTouch(.down)
    case .ended, .cancelled, .failed: onTouch(.up(-Double(r.velocity(in: self).y)))
    default: break
    }
  }

  /// The ground stands where the details begin, and what lies over the picture from the start fades in.
  private func show() {
    let top = max(page.begin - at, -Self.above)
    ground.view.center = CGPoint(x: bounds.midX, y: CGFloat(top) + ground.view.bounds.height / 2)
    alpha = CGFloat(min(1, max(0, at / DetailsPage.overlap)))
  }

  private func fit() {
    room.top = page.begin + Self.head
    let foot = Double(safeAreaInsets.bottom) + 12
    // A photo of which little is known still reaches its stop.
    room.bottom = max(foot, page.window + page.stop - page.begin - Self.head - rows)
    show()
  }

  private func changed(_ new: DetailsExtent) {
    guard new != extent else { return }
    extent = new
    find()
    if let list {
      // The free room is a part of the content (iOS 26.5), and would be none if it were an inset.
      let isWithin = list.adjustedContentInset.top < 1
      let high = max(0, Double(list.contentSize.height) - (isWithin ? room.top + room.bottom : 0))
      // Heights are rounded: every change of the room would ask for another one.
      if abs(high - rows) > 0.5 { rows = high }
    }
    fit()
    if !isBusy { place(wanted ?? at) }
  }
}

/// What the details lie on: the user's page colour, opaque, with a handle at its top.
struct DetailsGround: View {
  var body: some View {
    Color(.systemGroupedBackground)
      .overlay { PageTint() }
      .clipShape(.rect(topLeadingRadius: Corner.large, topTrailingRadius: Corner.large, style: .continuous))
      .overlay(alignment: .top) { Capsule().fill(.tertiary).frame(width: 36, height: 5).padding(.top, 7) }
      .ignoresSafeArea()
      .accessibilityHidden(true)
  }
}

/// Over open details, in place of the viewer's own bars: a dark strip under the status bar, as the details scroll beneath it, and the
/// way back to the picture where the viewer's back button is.
final class DetailsBars: UIView {
  var back: () -> Void = {}
  let strip = UIView()
  let button = UIButton(configuration: .glass())

  init(_ label: String) {
    super.init(frame: .zero)
    strip.backgroundColor = .black.withAlphaComponent(0.6)
    strip.isUserInteractionEnabled = false
    button.configuration?.image = UIImage(
      systemName: "chevron.backward", withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .regular))
    button.configuration?.cornerStyle = .capsule
    button.accessibilityLabel = label
    button.showsLargeContentViewer = true
    button.largeContentTitle = label
    button.isPointerInteractionEnabled = true
    button.addAction(UIAction { [weak self] _ in self?.back() }, for: .touchUpInside)
    addSubview(strip)
    addSubview(button)
    show(0)
  }

  required init?(coder: NSCoder) { nil }

  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool { !isHidden && button.frame.contains(p) }

  /// They come once the viewer's own are gone.
  func show(_ openness: Double) {
    alpha = CGFloat(max(0, openness * 2 - 1))
    isHidden = openness <= 0.5
  }
}
#endif
