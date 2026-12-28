#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import UIKit
import UIMotion

/// One memory: the slide that is seen and those beside it, and over the first its title.
final class MemoryPageView: UIView {
  let memory: Memory
  private let slides: () -> [CollagePage]
  private let make: (Int, CollagePage) -> MemoryShot
  private var shown: [Int: (page: CollagePage, shots: [MemoryShot], ground: MemoryGround?)] = [:]
  private let ground: (Int) -> MemoryGround
  private let title = UILabel()
  private let isRightToLeft: Bool
  private var titleRoom = -1.0

  /// `make`: the photo of this number, on its slide. `ground`: what is beneath those that share one.
  init(
    _ memory: Memory, title text: String, isRightToLeft: Bool, slides: @escaping () -> [CollagePage], ground: @escaping (Int) -> MemoryGround,
    make: @escaping (Int, CollagePage) -> MemoryShot
  ) {
    self.memory = memory
    self.slides = slides
    self.make = make
    self.ground = ground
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

  var all: [MemoryShot] { shown.values.flatMap { $0.shots } }
  func shots(on slide: Int) -> [MemoryShot] { shown[slide]?.shots ?? [] }

  /// `offset`: of a slide, in steps, forwards. The title stays where the finger has it and fades as the first slide leaves.
  func place(slide: Int, offset: (Int) -> Double, screen: CGSize, titleAlpha: Double, titleShift: Double) {
    let slides = slides(), first = max(0, slide - 1), last = min(slides.count - 1, slide + 1)
    // Those further away, and those the screen's new shape has put together differently.
    for (k, old) in shown where k < first || k > last || slides[k] != old.page {
      old.shots.forEach {
        $0.set(up: false, reduced: true)
        $0.removeFromSuperview()
      }
      old.ground?.removeFromSuperview()
      shown[k] = nil
    }
    guard first <= last else { return }
    let shape = MemoryStage.collage(screen).shape, shared = MemoryStage.collage(in: bounds.size, screen: screen)
    for k in first...last {
      let page = slides[k]
      let shots = shown[k]?.shots ?? {
        let new = page.photos.map { make($0, page) }
        let beneath = page.isShared ? ground(page.start) : nil
        beneath.map { insertSubview($0, belowSubview: title) }
        shown[k] = (page, new, beneath)
        new.forEach { insertSubview($0, belowSubview: title) }
        return new
      }()
      let x = offset(k) * MemoryStage.step(screen.width) * (isRightToLeft ? -1 : 1), whole = CGRect(origin: CGPoint(x: x, y: 0), size: bounds.size)
      let places = page.isShared
        ? CollagePlace.places(memory.photos[page.photos].map(CollagePhoto.init), shape: shape) : [.whole]
      let isHidden = abs(x) >= max(bounds.width, screen.width) && k != slide
      if let beneath = shown[k]?.ground {
        beneath.layer.zPosition = k == slide ? 1 : 0
        beneath.frame = whole
        beneath.isHidden = isHidden
      }
      for (shot, place) in zip(shots, places) {
        shot.layer.zPosition = k == slide ? 1 : 0
        shot.place(place.frame(in: page.isShared ? shared : whole.size, isRightToLeft: isRightToLeft).offsetBy(dx: x, dy: 0), on: whole, screen: screen)
        shot.isHidden = isHidden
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
    let x = 22 + titleShift * MemoryStage.step(screen.width) * (isRightToLeft ? -1 : 1)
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
