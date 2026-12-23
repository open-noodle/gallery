#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import UIKit
import UIMotion

/// One memory: the page of photos that is seen and those beside it, and over the first its title.
final class MemoryPageView: UIView {
  let memory: Memory
  private let pages: [CollagePage]
  private var places: [Int: [CollagePlace]] = [:]
  private var shape = 0.0
  private let make: (MemoryPhoto, Int) -> MemoryShot
  private var shots: [Int: MemoryShot] = [:]
  private let title = UILabel()
  private let isRightToLeft: Bool
  private var titleRoom = -1.0

  init(_ memory: Memory, _ pages: [CollagePage], title text: String, isRightToLeft: Bool, make: @escaping (MemoryPhoto, Int) -> MemoryShot) {
    self.memory = memory
    self.pages = pages
    self.make = make
    self.isRightToLeft = isRightToLeft
    super.init(frame: .zero)
    backgroundColor = .black
    clipsToBounds = true
    layer.cornerCurve = .continuous
    title.attributedText = NSAttributedString(string: text, attributes: [.kern: -0.8])
    title.font = UIFontMetrics(forTextStyle: .largeTitle).scaledFont(for: .systemFont(ofSize: 38, weight: .bold))
    title.adjustsFontForContentSizeCategory = true
    title.maximumContentSizeCategory = .accessibilityMedium
    title.textColor = .white
    title.numberOfLines = 4
    title.textAlignment = isRightToLeft ? .right : .left
    title.layer.shadowColor = UIColor.black.cgColor
    title.layer.shadowOpacity = 0.5
    title.layer.shadowRadius = 12
    title.layer.shadowOffset = .zero
    title.layer.zPosition = 2
    title.isAccessibilityElement = false
    addSubview(title)
  }

  required init?(coder: NSCoder) { nil }

  var all: [MemoryShot] { Array(shots.values) }
  func shot(_ photo: Int) -> MemoryShot? { shots[photo] }

  private func places(_ page: Int, on screen: CGSize) -> [CollagePlace] {
    let shape = screen.width / max(1, screen.height)
    if shape != self.shape { (self.shape, places) = (shape, [:]) }
    if let known = places[page] { return known }
    let new = CollagePlace.places(pages[page].kind, pages[page].photos.map { CollagePhoto(memory.photos[$0]) }, shape: shape)
    places[page] = new
    return new
  }

  /// `offset`: of a page, in widths, forwards. The title stays where the finger has it and fades as the first page leaves.
  func place(photo: Int, offset: (Int) -> Double, screen: CGSize, titleAlpha: Double, titleShift: Double, reduced: Bool) {
    let page = pages.firstIndex { $0.photos.contains(photo) } ?? 0
    let near = max(0, page - 1)...min(pages.count - 1, page + 1)
    for (k, shot) in shots where !near.contains(where: { pages[$0].photos.contains(k) }) {
      shot.removeFromSuperview()
      shots[k] = nil
    }
    for at in near {
      let one = pages[at], places = places(at, on: screen), x = offset(at) * screen.width * (isRightToLeft ? -1 : 1)
      // Of a page beside it, the first photo is there, or all of them.
      let last = at == page ? photo : at < page ? one.start + one.count - 1 : one.start
      for (k, cell) in zip(one.photos, places) {
        let isHere = k <= last
        let shot = shots[k] ?? {
          let new = make(memory.photos[k], k)
          shots[k] = new
          new.share(one.kind, cell, isHere: isHere)
          insertSubview(new, belowSubview: title)
          return new
        }()
        var frame = cell.frame(in: bounds.size, isRightToLeft: isRightToLeft)
        if one.kind == .collage { frame = frame.insetBy(dx: MemoryShape.seam, dy: MemoryShape.seam) }
        // A later one of a pile lies on the ones before.
        shot.layer.zPosition = (at == page ? 1 : 0) + Double(k - one.start) / 100
        shot.place(frame.offsetBy(dx: x, dy: 0), screen: screen)
        shot.set(isHere: isHere, isLast: k == last, reduced: reduced)
        shot.isHidden = abs(x) >= max(bounds.width, screen.width) && at != page
      }
    }
    title.alpha = titleAlpha
    title.isHidden = titleAlpha <= 0
    if title.isHidden { return }
    let room = max(0, bounds.width - 44)
    if titleRoom != room || title.bounds.height > bounds.height / 2 {
      titleRoom = room
      let height = title.sizeThatFits(CGSize(width: room, height: .greatestFiniteMagnitude)).height
      title.bounds.size = CGSize(width: room, height: min(height, bounds.height / 2))
    }
    let x = 22 + titleShift * screen.width * (isRightToLeft ? -1 : 1)
    title.center = CGPoint(x: x + room / 2, y: bounds.height - 128 - title.bounds.height / 2)
  }
}

/// After the last memory.
final class MemoryEpilogue: UIView {
  private let symbol = UIImageView(), title = UILabel(), text = UILabel(), hint = UILabel()
  let again = UIButton(configuration: .glass())
  private let stack = UIStackView()
  private let isReduced: Bool

  init(_ strings: Strings, isReduced: Bool, again act: @escaping () -> Void) {
    self.isReduced = isReduced
    super.init(frame: .zero)
    backgroundColor = .black
    clipsToBounds = true
    layer.cornerCurve = .continuous
    symbol.image = UIImage(systemName: "checkmark.circle", withConfiguration: UIImage.SymbolConfiguration(pointSize: 60, weight: .light))
    symbol.contentMode = .center
    func label(_ label: UILabel, _ words: String, _ style: UIFont.TextStyle, bold: Bool = false, alpha: CGFloat) {
      label.text = words
      let font = UIFont.preferredFont(forTextStyle: style)
      label.font = bold ? UIFontMetrics(forTextStyle: style).scaledFont(for: .systemFont(ofSize: 28, weight: .bold)) : font
      label.adjustsFontForContentSizeCategory = true
      label.textColor = UIColor(white: 1, alpha: alpha)
      label.numberOfLines = 0
      label.textAlignment = .center
    }
    label(title, strings(S.memories_all_caught_up), .title1, bold: true, alpha: 1)
    label(text, strings(S.memories_check_back_tomorrow), .body, alpha: 0.75)
    label(hint, strings(S.memories_swipe_to_close), .footnote, alpha: 0.6)
    title.accessibilityTraits = .header
    again.configuration?.title = strings(S.memories_start_over)
    again.configuration?.baseForegroundColor = .white
    again.configuration?.cornerStyle = .capsule
    again.configuration?.contentInsets = NSDirectionalEdgeInsets(top: 13, leading: 22, bottom: 13, trailing: 22)
    again.configuration?.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { old in
      var new = old
      new.font = .preferredFont(forTextStyle: .headline)
      return new
    }
    again.accessibilityIdentifier = "memories-again"
    again.addAction(UIAction { _ in act() }, for: .touchUpInside)
    stack.axis = .vertical
    stack.alignment = .center
    stack.spacing = 14
    [symbol, title, text, again, hint].forEach(stack.addArrangedSubview)
    stack.setCustomSpacing(24, after: text)
    stack.setCustomSpacing(54, after: again)
    stack.translatesAutoresizingMaskIntoConstraints = false
    addSubview(stack)
    NSLayoutConstraint.activate([
      stack.centerYAnchor.constraint(equalTo: centerYAnchor),
      stack.centerXAnchor.constraint(equalTo: centerXAnchor),
      stack.widthAnchor.constraint(lessThanOrEqualTo: widthAnchor, constant: -48),
    ])
  }

  required init?(coder: NSCoder) { nil }

  func bounce() { if !isReduced { symbol.addSymbolEffect(.bounce, options: .nonRepeating) } }
}

/// One mark for each photo, filling as its time passes.
final class MemoryTicks: UIView {
  private var marks: [(back: CALayer, front: CALayer)] = []
  private var count = 0, photo = 0, progress = 0.0
  var isRightToLeft = false
  /// Narrower than this nobody could tell them apart: one line for all.
  private static let narrowest = 3.0

  override init(frame: CGRect) {
    super.init(frame: frame)
    isUserInteractionEnabled = false
    isAccessibilityElement = false
  }

  required init?(coder: NSCoder) { nil }

  static func gap(_ count: Int) -> Double { count > 14 ? 2 : 4 }

  /// How many marks `count` photos have in `width`.
  static func marks(_ count: Int, in width: Double) -> Int {
    count > 1 && (width - gap(count) * Double(count - 1)) / Double(count) < narrowest ? 1 : count
  }

  func show(count: Int, photo: Int, progress: Double) {
    if count != self.count {
      self.count = count
      setNeedsLayout()
    }
    self.photo = photo
    self.progress = progress
    fill()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    let wanted = bounds.width > 0 ? Self.marks(count, in: bounds.width) : 0
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    while marks.count > wanted { marks.removeLast().back.removeFromSuperlayer() }
    while marks.count < wanted {
      let back = CALayer(), front = CALayer()
      back.backgroundColor = UIColor(white: 1, alpha: 0.32).cgColor
      front.backgroundColor = UIColor.white.cgColor
      back.masksToBounds = true
      back.addSublayer(front)
      layer.addSublayer(back)
      marks.append((back, front))
    }
    let gap = Self.gap(wanted), width = (bounds.width - gap * Double(max(0, wanted - 1))) / Double(max(1, wanted))
    for (k, mark) in marks.enumerated() {
      let x = Double(k) * (width + gap)
      mark.back.frame = CGRect(x: isRightToLeft ? bounds.width - x - width : x, y: 0, width: width, height: bounds.height)
      mark.back.cornerRadius = bounds.height / 2
    }
    CATransaction.commit()
    fill()
  }

  private func fill() {
    CATransaction.begin()
    CATransaction.setDisableActions(true)
    let all = (Double(photo) + progress) / Double(max(1, count))
    for (k, mark) in marks.enumerated() {
      let share = marks.count < count ? all : k < photo ? 1 : k == photo ? min(max(progress, 0), 1) : 0
      let size = mark.back.bounds.size
      mark.front.frame = CGRect(x: isRightToLeft ? size.width * (1 - share) : 0, y: 0, width: size.width * share, height: size.height)
    }
    CATransaction.commit()
  }
}
#endif
