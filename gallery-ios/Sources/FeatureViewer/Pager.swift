#if canImport(UIKit)
import CoreModel
import UIKit
import UIMotion
import UITimeline

/// The photos' own scrolling. A row in the details that scrolls sideways as well, such as that of the people, has the finger while it goes on
/// that way; at its end the swipe is the photos'.
final class PagerScroll: UIScrollView, UIGestureRecognizerDelegate {
  func gestureRecognizer(_ g: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool {
    guard g === panGestureRecognizer, let row = other.view as? UIScrollView, other === row.panGestureRecognizer, isRow(row) else { return false }
    return isAtItsEnd(row, going: 1) || isAtItsEnd(row, going: -1)
  }

  override func gestureRecognizerShouldBegin(_ g: UIGestureRecognizer) -> Bool {
    if g === panGestureRecognizer, let row = row(at: g.location(in: self)), !isAtItsEnd(row, going: -g.speed(in: row)) { return false }
    return super.gestureRecognizerShouldBegin(g)
  }

  /// `way` above 0: to what lies on its right.
  func isAtItsEnd(_ row: UIScrollView, going way: CGFloat) -> Bool {
    let inset = row.adjustedContentInset, x = row.contentOffset.x
    return way > 0 ? x >= row.contentSize.width + inset.right - row.bounds.width - 1 : x <= 1 - inset.left
  }

  private func row(at point: CGPoint) -> UIScrollView? {
    var v = hitTest(point, with: nil)
    while let x = v, x !== self {
      if let row = x as? UIScrollView, isRow(row) { return row }
      v = x.superview
    }
    return nil
  }

  /// In the details, and longer than it is wide. A zoomed photo is none.
  private func isRow(_ v: UIScrollView) -> Bool {
    guard v !== self, v.isScrollEnabled, v.contentSize.width > v.bounds.width + 1 else { return false }
    var up = v.superview
    while let x = up, x !== self {
      if x is PageDetails { return true }
      up = x.superview
    }
    return false
  }
}

extension UIGestureRecognizer {
  fileprivate func speed(in v: UIView) -> CGFloat { (self as? UIPanGestureRecognizer)?.velocity(in: v).x ?? 0 }
}

/// Photos side by side. The one in front is known by its key: whatever the list becomes, it stays where it is, also under a
/// finger. The page changes when the scroll has come to rest, so a video plays on while the next photo is dragged in.
final class Pager: UIView, UIScrollViewDelegate {
  let scroll = PagerScroll()
  private(set) var pages: [RowKey: PhotoPage] = [:]
  private(set) var key: RowKey
  private(set) var index: TimelineIndex
  private var part: PageWindow
  var rtl = false { didSet { if rtl != oldValue { rebase() } } }

  var make: (RowKey) -> PhotoPage
  /// Another photo came to rest in front, by a finger.
  var onTurn: (PhotoPage) -> Void = { _ in }
  /// This one is on the screen, if only in part.
  var onSeen: (PhotoPage) -> Void = { _ in }
  /// This one is let go.
  var onGone: (PhotoPage) -> Void = { _ in }

  init(_ index: TimelineIndex, at key: RowKey, rtl: Bool, make: @escaping (RowKey) -> PhotoPage) {
    self.index = index
    self.key = key
    self.make = make
    self.rtl = rtl
    part = PageWindow(count: index.size, around: index.find(key) ?? 0, rtl: rtl)
    super.init(frame: .zero)
    scroll.isPagingEnabled = true
    scroll.showsHorizontalScrollIndicator = false
    scroll.showsVerticalScrollIndicator = false
    scroll.contentInsetAdjustmentBehavior = .never
    scroll.clipsToBounds = false
    scroll.scrollsToTop = false
    scroll.semanticContentAttribute = .forceLeftToRight
    scroll.delegate = self
    addSubview(scroll)
  }

  required init?(coder: NSCoder) { nil }

  var page: PhotoPage? { pages[key] }
  private var pitch: Double { Double(bounds.width) + ViewerShape.gap }
  /// A finger is on it, or it has not come to rest.
  var isMoving: Bool { scroll.isTracking || scroll.isDragging || scroll.isDecelerating }

  /// It is on its way to another photo. A finger that only lies on it is not yet that.
  var isSwiping: Bool { scroll.isDragging || scroll.isDecelerating }

  private var sized = CGSize.zero
  override func layoutSubviews() {
    super.layoutSubviews()
    guard bounds.size != sized else { return }
    sized = bounds.size
    scroll.frame = CGRect(x: 0, y: 0, width: pitch, height: bounds.height)
    rebase()
  }

  /// Around the photo in front, nothing moving.
  private func rebase() {
    guard bounds.width > 0 else { return }
    part = PageWindow(count: index.size, around: index.find(key) ?? 0, rtl: rtl)
    place()
  }

  private var placing = false
  private func place() {
    placing = true
    scroll.contentSize = CGSize(width: part.width(pitch: pitch), height: bounds.height)
    if let i = index.find(key) { scroll.contentOffset = CGPoint(x: part.x(of: i, pitch: pitch), y: 0) }
    placing = false
    tile()
  }

  /// The list changed; its photo is still in it. What is on screen stays, also in the middle of a swipe.
  func adopt(_ new: TimelineIndex) {
    let old = index
    index = new
    guard bounds.width > 0, let from = old.find(key), let to = new.find(key) else { return rebase() }
    if !isMoving { return rebase() }
    part = part.moved(from: from, to: to, count: new.size)
    placing = true
    let x = scroll.contentOffset
    scroll.contentSize = CGSize(width: part.width(pitch: pitch), height: bounds.height)
    scroll.contentOffset = x
    placing = false
    tile()
  }

  /// Another photo, at once.
  func show(_ key: RowKey, in new: TimelineIndex) {
    index = new
    self.key = key
    scroll.layer.removeAllAnimations()
    rebase()
  }

  /// To the one beside it. False at the end.
  func step(_ by: Int, animated: Bool) -> Bool {
    guard !isMoving, let i = index.find(key), i + by >= 0, i + by < index.size, part.range.contains(i + by) else { return false }
    if animated {
      scroll.setContentOffset(CGPoint(x: part.x(of: i + by, pitch: pitch), y: 0), animated: true)
    } else {
      scroll.contentOffset = CGPoint(x: part.x(of: i + by, pitch: pitch), y: 0)
      settle()
    }
    return true
  }

  /// Pages that can be seen, or could be next.
  private func tile() {
    guard bounds.width > 0, index.size > 0 else { return }
    let x = Double(scroll.contentOffset.x)
    let near = part.position(atX: x, pitch: pitch)
    var wanted: [RowKey: Int] = [:]
    for i in near - 1...near + 1 where part.range.contains(i) { wanted[index.key(i)] = i }
    if let i = index.find(key) { wanted[key] = i }
    for (k, p) in pages where wanted[k] == nil {
      p.rest()
      onGone(p)
      p.removeFromSuperview()
      pages[k] = nil
    }
    for (k, i) in wanted {
      let p =
        pages[k]
        ?? {
          let p = make(k)
          pages[k] = p
          scroll.addSubview(p)
          return p
        }()
      let frame = CGRect(x: part.x(of: i, pitch: pitch), y: 0, width: bounds.width, height: bounds.height)
      if p.frame != frame { p.frame = frame }
      if abs(frame.minX - scroll.contentOffset.x) < bounds.width { onSeen(p) }
    }
  }

  func scrollViewDidScroll(_ s: UIScrollView) { if !placing { tile() } }
  func scrollViewDidEndDragging(_ s: UIScrollView, willDecelerate: Bool) { if !willDecelerate { settle() } }
  func scrollViewDidEndDecelerating(_ s: UIScrollView) { settle() }
  func scrollViewDidEndScrollingAnimation(_ s: UIScrollView) { settle() }

  /// To the next page or the one before, moving as a swipe does; it settles at the end.
  func turn(forward: Bool) {
    let x = Double(scroll.contentOffset.x) + (forward ? pitch : -pitch)
    guard x >= 0, x <= Double(scroll.contentSize.width - scroll.bounds.width) + 0.5 else { return }
    scroll.setContentOffset(CGPoint(x: x, y: 0), animated: true)
  }

  private func settle() {
    guard index.size > 0 else { return }
    let i = part.position(atX: Double(scroll.contentOffset.x), pitch: pitch), k = index.key(i)
    let turned = k != key
    key = k
    rebase()
    if turned, let p = page { onTurn(p) }
  }
}
#endif
