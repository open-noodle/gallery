#if canImport(UIKit)
import UIKit
import UIMotion

/// The folded tab bar opening into two bars again, as Android's dock does: the tabs grow out of the circle they were folded
/// into and the row of Years, Months and All rises out of the folded bar, on the dock's spring.
///
/// The system opens a folded bar only at the top; asked to (`TimelineModel.opensBar`) it snaps open in one frame, and has
/// no call that opens it with its own animation (`UIView.animate` and `withAnimation` around the change do nothing). So,
/// in the same frame as the snap, the bar's pieces are put back where the folded bar had them and moved to where they are
/// now. The folded bar's places follow from the open one's: the circle at the platter's leading edge with the size and
/// height of the search button, the row between the two (iOS 26.5 and 27).
@MainActor
enum BarUnfold {
  /// The gap the system leaves between the circle, the row and the search button.
  static let gap = 14.0

  static func run() {
    let window = UIApplication.shared.connectedScenes.lazy.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
    guard !UIAccessibility.isReduceMotionEnabled, let tabs = tabs(window?.rootViewController) else { return }
    let bar = tabs.tabBar
    bar.superview?.layoutIfNeeded()
    guard let platter = bar.subviews.first(where: { named($0, "ItemPlatterView") }),
      let search = bar.subviews.first(where: { named($0, "AuxiliaryView") })
    else { return }
    let row = bar.superview?.subviews.first { named($0, "AccessoryContainer") }
    let open = platter.frame, side = search.frame.height
    // A bar that is not open (or right to left, where the circle is at the trailing edge) is left as it is.
    guard open.width > side * 3, search.frame.minX > open.midX else { return }
    let circle = CGRect(x: open.minX + (open.height - side) / 2, y: search.frame.minY, width: side, height: side)
    // The tabs, in each of the platter's layers (the plain one and the one under the selection), from the leading edge.
    let layers = platter.subviews.map { $0.subviews.filter { named($0, "TabButton") }.sorted { $0.frame.minX < $1.frame.minX } }
    let buttons = layers.flatMap { $0 }
    let ends = buttons.map(\.center)
    let middle = CGPoint(x: circle.midX - circle.minX, y: circle.midY - circle.minY)

    platter.frame = circle
    for b in buttons { b.center = middle }
    // Only the tab the circle showed was there: the others come out of it.
    for layer in layers {
      for (i, b) in layer.enumerated() where i != tabs.selectedIndex {
        b.layer.add(LayerMotion.fade(from: 0, Motion.base), forKey: "unfold")
      }
    }
    // The row keeps its width and is drawn narrower, from the folded bar's place between the circle and the search button:
    // its contents are laid out once, for the open bar.
    if let row, let up = row.superview {
      let from = up.convert(circle, from: bar), to = row.frame
      let left = from.maxX + gap, right = up.convert(search.frame, from: bar).minX - gap
      let scale = max(right - left, side) / to.width
      row.transform = CGAffineTransform(translationX: (left + right) / 2 - to.midX, y: from.midY - to.midY).scaledBy(x: scale, y: 1)
    }
    let move = Motion.dock.animator()
    move.addAnimations {
      platter.frame = open
      for (b, end) in zip(buttons, ends) { b.center = end }
      row?.transform = .identity
    }
    move.startAnimation()
  }

  private static func named(_ v: UIView, _ suffix: String) -> Bool { String(describing: type(of: v)).hasSuffix(suffix) }

  private static func tabs(_ c: UIViewController?) -> UITabBarController? {
    guard let c else { return nil }
    if let t = c as? UITabBarController { return t }
    return c.children.lazy.compactMap { tabs($0) }.first
  }
}
#endif
