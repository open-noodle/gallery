#if canImport(UIKit)
import CoreModel
import GalleryImages
import GalleryStrings
import UIDesign
import UIKit
import UIMotion
import UITimeline

/// The neighbors of the open photo; the one in the middle grows. Right to left it runs the other way.
final class Filmstrip: UIView, UICollectionViewDataSource, UICollectionViewDelegate {
  var pick: (RowKey) -> Void = { _ in }
  private let strings: Strings
  private let layout = StripLayout()
  private lazy var list = UICollectionView(frame: .zero, collectionViewLayout: layout)
  private var index = TimelineIndex.empty
  private var thumbs: Thumbs?
  private var part = PageWindow(count: 0, around: 0, rtl: false)
  private var current = 0
  static let radius = 2000

  init(_ strings: Strings) {
    self.strings = strings
    super.init(frame: .zero)
    list.backgroundColor = .clear
    list.showsHorizontalScrollIndicator = false
    list.dataSource = self
    list.delegate = self
    list.decelerationRate = .fast
    list.scrollsToTop = false
    list.register(Cell.self, forCellWithReuseIdentifier: "c")
    list.contentInsetAdjustmentBehavior = .never
    list.semanticContentAttribute = .forceLeftToRight
    addSubview(list)
    isAccessibilityElement = true
    accessibilityTraits = .adjustable
    accessibilityLabel = strings(S.photos)
  }

  required init?(coder: NSCoder) { nil }

  var rtl = false {
    didSet {
      guard rtl != oldValue else { return }
      rebase()
    }
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    guard list.frame != bounds else { return }
    list.frame = bounds
    let side = bounds.width / 2 - StripLayout.pitch / 2
    list.contentInset = UIEdgeInsets(top: 0, left: side, bottom: 0, right: side)
    move(false)
  }

  /// A finger is on it, or it has not come to rest.
  var isMoving: Bool { list.isTracking || list.isDragging || list.isDecelerating }

  func set(_ new: TimelineIndex, _ t: Thumbs, _ i: Int, move go: Bool, _ policy: MotionPolicy) {
    if thumbs !== t {
      thumbs?.listen(self, nil)
      thumbs = t
      t.listen(self) { [weak self] key in self?.arrived(key) }
    }
    let changed = new !== index, far = abs(i - current) >= 12
    let from = current
    index = new
    current = i
    accessibilityValue = strings(S.cleanup_photo_position, ["index": .number(i + 1), "total": .number(new.size)])
    if changed || !part.range.contains(i) {
      if isMoving && !changed { return }
      if isMoving, changed {
        part = part.moved(from: from, to: i, count: new.size)
        list.reloadData()
        return
      }
      rebase()
    } else if go && !isMoving {
      move(!far && !policy.reduced)
    }
  }

  private func rebase() {
    part = PageWindow(count: index.size, around: current, radius: Self.radius, rtl: rtl)
    layout.slots = part.range.isEmpty ? 0 : Int(part.width(pitch: 1))
    list.reloadData()
    list.layoutIfNeeded()
    move(false)
  }

  private func move(_ animated: Bool) {
    guard part.range.contains(current), bounds.width > 0 else { return }
    let x = part.x(of: current, pitch: StripLayout.pitch)
    list.setContentOffset(CGPoint(x: x - list.contentInset.left, y: 0), animated: animated)
  }

  func collectionView(_ c: UICollectionView, numberOfItemsInSection s: Int) -> Int {
    layout.slots = part.range.isEmpty ? 0 : Int(part.width(pitch: 1))
    return layout.slots
  }

  private func position(_ slot: Int) -> Int { part.position(atX: Double(slot), pitch: 1) }

  func collectionView(_ c: UICollectionView, cellForItemAt p: IndexPath) -> UICollectionViewCell {
    let x = c.dequeueReusableCell(withReuseIdentifier: "c", for: p)
    guard let x = x as? Cell, let thumbs, index.size > 0 else { return x }
    let k = index.key(position(p.item))
    if let old = x.key, old != k { thumbs.cancel(old, .low) }
    x.key = k
    let color = index.snapshot.colors[position(p.item)]
    x.contentView.backgroundColor = UIColor.photo(color)
    x.image.image = (thumbs.best(k) ?? thumbs.placeholder(k)).map { UIImage(cgImage: $0) }
    if thumbs.best(k) == nil { thumbs.request(k, .low) }
    return x
  }

  func collectionView(_ c: UICollectionView, didEndDisplaying cell: UICollectionViewCell, forItemAt p: IndexPath) {
    if let x = cell as? Cell, let k = x.key { thumbs?.cancel(k, .low) }
  }

  private func arrived(_ key: RowKey) {
    for case let x as Cell in list.visibleCells where x.key == key {
      if let i = thumbs?.best(key) { x.image.image = UIImage(cgImage: i) }
    }
  }

  func collectionView(_ c: UICollectionView, didSelectItemAt p: IndexPath) {
    current = position(p.item)
    move(!MotionPolicy.system.reduced)
    pick(index.key(current))
  }

  func scrollViewDidScroll(_ s: UIScrollView) {
    guard s.isDragging || s.isDecelerating, index.size > 0 else { return }
    let i = part.position(atX: Double(s.contentOffset.x + s.contentInset.left), pitch: StripLayout.pitch)
    if i != current {
      current = i
      Haptics.shared.play(.fastTick)
      pick(index.key(i))
    }
  }

  func scrollViewWillEndDragging(_ s: UIScrollView, withVelocity v: CGPoint, targetContentOffset t: UnsafeMutablePointer<CGPoint>)
  {
    let slot = ((t.pointee.x + s.contentInset.left) / StripLayout.pitch).rounded()
    t.pointee.x = slot * StripLayout.pitch - s.contentInset.left
  }

  func scrollViewDidEndDecelerating(_ s: UIScrollView) { rested() }
  func scrollViewDidEndDragging(_ s: UIScrollView, willDecelerate: Bool) { if !willDecelerate { rested() } }

  /// Near the end of what it holds it starts anew around where it is.
  private func rested() {
    if min(current - part.range.lowerBound, part.range.upperBound - 1 - current) < 200, part.range.count < index.size { rebase() }
  }

  override func accessibilityIncrement() { step(1) }
  override func accessibilityDecrement() { step(-1) }

  private func step(_ by: Int) {
    guard index.size > 0 else { return }
    let i = min(max(current + by, 0), index.size - 1)
    if i != current { pick(index.key(i)) }
  }

  final class Cell: UICollectionViewCell {
    let image = UIImageView()
    var key: RowKey?
    override init(frame: CGRect) {
      super.init(frame: frame)
      image.contentMode = .scaleAspectFill
      contentView.clipsToBounds = true
      contentView.layer.cornerRadius = 5
      contentView.layer.cornerCurve = .continuous
      contentView.addSubview(image)
    }

    required init?(coder: NSCoder) { nil }
    override func layoutSubviews() {
      super.layoutSubviews()
      image.frame = contentView.bounds
    }
  }

  final class StripLayout: UICollectionViewLayout {
    static let pitch: CGFloat = 30
    var slots = 0
    override var collectionViewContentSize: CGSize {
      CGSize(width: CGFloat(slots) * StripLayout.pitch, height: collectionView?.bounds.height ?? 0)
    }

    override func shouldInvalidateLayout(forBoundsChange b: CGRect) -> Bool { true }

    override func layoutAttributesForItem(at p: IndexPath) -> UICollectionViewLayoutAttributes? {
      guard let c = collectionView else { return nil }
      let a = UICollectionViewLayoutAttributes(forCellWith: p)
      let base = (CGFloat(p.item) + 0.5) * StripLayout.pitch
      let d = base - c.bounds.midX
      let k = min(1, abs(d) / StripLayout.pitch)
      a.bounds = CGRect(x: 0, y: 0, width: 27 + 13 * (1 - k), height: 38 + 8 * (1 - k))
      a.center = CGPoint(x: base + (d < 0 ? -1 : 1) * 11 * k, y: c.bounds.height / 2)
      return a
    }

    override func layoutAttributesForElements(in r: CGRect) -> [UICollectionViewLayoutAttributes]? {
      guard slots > 0 else { return [] }
      let a = max(0, Int((r.minX - 40) / StripLayout.pitch)), b = min(slots - 1, Int((r.maxX + 40) / StripLayout.pitch))
      if b < a { return [] }
      return (a...b).compactMap { layoutAttributesForItem(at: IndexPath(item: $0, section: 0)) }
    }
  }
}

/// The photos of a stack, the one shown with a frame.
final class StackStrip: UIView {
  var pick: (ViewerRowRef) -> Void = { _ in }
  typealias ViewerRowRef = Int
  private let scroll = UIScrollView()
  private let row = UIStackView()
  private let strings: Strings
  private var thumbs: Thumbs?
  private var keys: [RowKey] = []
  private var buttons: [UIButton] = []
  static let side: CGFloat = 46

  init(_ strings: Strings) {
    self.strings = strings
    super.init(frame: .zero)
    row.spacing = 6
    scroll.showsHorizontalScrollIndicator = false
    scroll.contentInsetAdjustmentBehavior = .never
    scroll.scrollsToTop = false
    scroll.addSubview(row)
    addSubview(scroll)
  }

  required init?(coder: NSCoder) { nil }

  func set(_ new: [RowKey], chosen: Int, _ t: Thumbs) {
    if thumbs !== t {
      thumbs?.listen(self, nil)
      thumbs = t
      t.listen(self) { [weak self] key in self?.arrived(key) }
    }
    if new != keys {
      keys = new
      row.arrangedSubviews.forEach { $0.removeFromSuperview() }
      buttons = new.enumerated().map { n, k in
        let b = UIButton(type: .custom)
        b.clipsToBounds = true
        b.layer.cornerRadius = Corner.small
        b.layer.cornerCurve = .continuous
        b.layer.borderColor = UIColor.white.cgColor
        b.imageView?.contentMode = .scaleAspectFill
        b.contentHorizontalAlignment = .fill
        b.contentVerticalAlignment = .fill
        b.setImage((t.best(k) ?? t.placeholder(k)).map { UIImage(cgImage: $0) }, for: .normal)
        if t.best(k) == nil { t.request(k, .low) }
        b.widthAnchor.constraint(equalToConstant: Self.side).isActive = true
        b.heightAnchor.constraint(equalToConstant: Self.side).isActive = true
        b.accessibilityLabel = strings(S.viewer_stack_position, ["index": .number(n + 1), "total": .number(new.count)])
        b.addAction(UIAction { [weak self] _ in self?.pick(n) }, for: .touchUpInside)
        row.addArrangedSubview(b)
        return b
      }
      setNeedsLayout()
    }
    for (n, b) in buttons.enumerated() {
      b.layer.borderWidth = n == chosen ? 2 : 0
      b.accessibilityTraits = n == chosen ? [.button, .image, .selected] : [.button, .image]
    }
    isHidden = new.count < 2
  }

  private func arrived(_ key: RowKey) {
    guard let n = keys.firstIndex(of: key), let i = thumbs?.best(key) else { return }
    buttons[n].setImage(UIImage(cgImage: i), for: .normal)
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    scroll.frame = bounds
    let w = CGFloat(keys.count) * Self.side + CGFloat(max(0, keys.count - 1)) * row.spacing
    row.frame = CGRect(x: 0, y: 0, width: w, height: Self.side)
    scroll.contentSize = row.frame.size
    let side = max(16, (bounds.width - w) / 2)
    scroll.contentInset = UIEdgeInsets(top: 0, left: side, bottom: 0, right: side)
    if !scroll.isDragging, scroll.contentOffset.x == 0 || w < bounds.width - 32 { scroll.contentOffset.x = -side }
  }

  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool {
    isUserInteractionEnabled && !isHidden && row.convert(row.bounds, to: self).contains(p)
  }
}

extension UIColor {
  /// 0xAARRGGBB; nothing known is the gray of a photo without a hash.
  static func photo(_ argb: UInt32) -> UIColor {
    let c = argb == 0 ? 0x777777 : argb
    func part(_ shift: UInt32) -> CGFloat { CGFloat((c >> shift) & 255) / 255 }
    return UIColor(red: part(16), green: part(8), blue: part(0), alpha: 1)
  }
}
#endif
