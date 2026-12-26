#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import UIKit
import UIMotion
import UITimeline

/// Memories at the top of Photos, scrolling with them. Each photo drifts a little inside its card.
public final class MemoryLaneView: UIView, UIScrollViewDelegate, MemoryPlaces {
  public static let height = MemoryShape.laneHeight
  private let scroll = UIScrollView()
  private let pictures: MemoryPictures
  private let words: MemoryWords
  private var cards: [Card] = []
  private(set) var list: [Memory] = []
  private var extraCards: [ExtraCard] = []
  private var extras: [MemoryExtra] = []
  private var openExtra: (RemoteId) -> Void = { _ in }
  private let isRightToLeft: Bool
  private let open: ([Memory], Int, any MemoryPlaces) -> Void
  private var isPlaced = false
  private var emptied: RemoteId?

  /// Follows `model` for as long as it is there.
  public convenience init(_ model: MemoriesModel, isRightToLeft: Bool? = nil) {
    self.init(
      model.ports.pictures, model.words, strings: model.ports.strings, isRightToLeft: isRightToLeft ?? model.ports.strings.locale.isRightToLeft
    ) { [weak model] list, index, places in model?.open(list, at: index, from: places) }
    openExtra = { [weak model] in model?.openExtra($0) }
    follow(model)
  }

  init(
    _ pictures: MemoryPictures, _ words: MemoryWords, strings: Strings, isRightToLeft: Bool,
    open: @escaping ([Memory], Int, any MemoryPlaces) -> Void
  ) {
    self.pictures = pictures
    self.words = words
    self.isRightToLeft = isRightToLeft
    self.open = open
    super.init(frame: .zero)
    scroll.showsHorizontalScrollIndicator = false
    scroll.alwaysBounceHorizontal = true
    scroll.delegate = self
    scroll.clipsToBounds = false
    scroll.contentInsetAdjustmentBehavior = .never
    addSubview(scroll)
    accessibilityLabel = strings(S.memories)
    accessibilityContainerType = .semanticGroup
    for name in [UIApplication.didReceiveMemoryWarningNotification, UIApplication.didEnterBackgroundNotification] {
      NotificationCenter.default.addObserver(self, selector: #selector(dropPictures), name: name, object: nil)
    }
    NotificationCenter.default.addObserver(self, selector: #selector(reload), name: UIApplication.willEnterForegroundNotification, object: nil)
    registerForTraitChanges([UITraitPreferredContentSizeCategory.self]) { (lane: MemoryLaneView, _) in lane.setNeedsLayout() }
  }

  required init?(coder: NSCoder) { nil }

  private func follow(_ model: MemoriesModel) {
    withObservationTracking {
      set(model.lane)
      set(extras: model.extras)
    } onChange: { [weak self, weak model] in
      DispatchQueue.main.async { MainActor.assumeIsolated { if let self, let model { self.follow(model) } } }
    }
  }

  func set(_ new: [Memory]) {
    if new == list { return }
    let known = Dictionary(zip(list.map(\.id), cards)) { first, _ in first }
    list = new
    cards.forEach { $0.removeFromSuperview() }
    cards = new.enumerated().map { index, memory in
      let title = words.title(memory)
      // One that is there already keeps its picture and its place under a finger.
      let card = known[memory.id] ?? Card()
      card.set(memory, title: title, label: words.label(memory, title), cake: words.hasCake(memory), pictures)
      card.alpha = memory.id == emptied ? 0 : 1
      card.act = { [weak self] in self?.tapped(index) }
      scroll.addSubview(card)
      return card
    }
    isPlaced = false
    setNeedsLayout()
  }

  /// After the memories.
  func set(extras new: [MemoryExtra]) {
    if new == extras { return }
    let known = Dictionary(zip(extras.map(\.id), extraCards)) { first, _ in first }
    extras = new
    extraCards.forEach { $0.removeFromSuperview() }
    extraCards = new.map { extra in
      let card = known[extra.id] ?? ExtraCard()
      card.set(extra)
      card.act = { [weak self] in
        if Fingers.several { return }
        Haptics.shared.play(.tick)
        self?.openExtra(extra.id)
      }
      scroll.addSubview(card)
      return card
    }
    isPlaced = false
    setNeedsLayout()
  }

  private func tapped(_ index: Int) {
    // Two fingers rarely land together: the first would pass for a tap.
    if Fingers.several { return }
    Haptics.shared.play(.tick)
    open(list, index, self)
  }

  public override func layoutSubviews() {
    super.layoutSubviews()
    let offset = scroll.contentOffset.x, was = scroll.frame.width
    scroll.frame = bounds
    let width = bounds.width > MemoryShape.wideLane ? MemoryShape.wideCard : MemoryShape.card, gap = MemoryShape.cardGap
    let height = bounds.height - MemoryShape.cardBelow
    let all = cards as [PressedCard] + extraCards
    let total = Double(all.count) * (width + gap) - gap + 2 * MemoryShape.edge
    scroll.contentSize = CGSize(width: max(bounds.width, total), height: bounds.height)
    for (index, card) in all.enumerated() {
      let x = MemoryShape.edge + Double(index) * (width + gap)
      let frame = CGRect(x: isRightToLeft ? scroll.contentSize.width - x - width : x, y: MemoryShape.cardTop, width: width, height: height)
      // Not its frame: it may be pressed in.
      card.bounds.size = frame.size
      card.center = CGPoint(x: frame.midX, y: frame.midY)
    }
    if isRightToLeft, !isPlaced || was != bounds.width {
      scroll.contentOffset.x = scroll.contentSize.width - bounds.width
    } else if scroll.contentOffset.x != offset {
      scroll.contentOffset.x = min(max(offset, 0), max(0, scroll.contentSize.width - bounds.width))
    }
    isPlaced = bounds.width > 0
    drift()
  }

  public func scrollViewDidScroll(_: UIScrollView) { drift() }

  private func drift() {
    guard bounds.width > 0 else { return }
    let middle = scroll.contentOffset.x + bounds.width / 2
    for card in cards { card.drift = MotionPolicy.system.reduced ? 0 : min(max((card.center.x - middle) / bounds.width, -1), 1) }
  }

  @objc private func dropPictures() {
    pictures.dropAll()
    cards.forEach { $0.dropPicture() }
  }

  @objc private func reload() { cards.forEach { $0.load() } }

  /// The lane moved sideways by `dx` points, as a finger would; within its ends.
  @_spi(Bench) public func benchSlide(_ dx: Double) {
    scroll.contentOffset.x = min(max(0, scroll.contentOffset.x + dx), max(0, scroll.contentSize.width - scroll.bounds.width))
  }

  /// The memory at `index` opened from its card, as a tap on it.
  @_spi(Bench) public func benchOpen(_ index: Int) { if list.indices.contains(index) { open(list, index, self) } }

  // MARK: MemoryPlaces

  public func rect(_ memory: RemoteId) -> CGRect? {
    guard let window, let index = list.firstIndex(where: { $0.id == memory }), cards.indices.contains(index) else { return nil }
    layoutIfNeeded()
    scroll.scrollRectToVisible(cards[index].frame.insetBy(dx: -MemoryShape.edge, dy: 0), animated: false)
    let card = cards[index], rect = card.convert(card.bounds, to: nil)
    let isInSight = rect.maxX > 20 && rect.minX < window.bounds.width - 20 && rect.maxY > 60 && rect.minY < window.bounds.height - 60
    return isInSight ? rect : nil
  }

  public func hide(_ memory: RemoteId?) {
    emptied = memory
    for (index, card) in cards.enumerated() { card.alpha = list[index].id == memory ? 0 : 1 }
  }

  // MARK: A card

  /// It gives way under a finger.
  class PressedCard: UIControl {
    var act: () -> Void = {}

    init(_ identifier: String) {
      super.init(frame: .zero)
      isAccessibilityElement = true
      accessibilityTraits = .button
      accessibilityIdentifier = identifier
      addAction(UIAction { [weak self] _ in self?.act() }, for: .touchUpInside)
    }

    required init?(coder: NSCoder) { nil }

    static func box() -> UIView {
      let box = UIView()
      box.isUserInteractionEnabled = false
      box.clipsToBounds = true
      box.layer.cornerRadius = MemoryShape.cardCorner
      box.layer.cornerCurve = .continuous
      return box
    }

    static func title() -> UILabel {
      let title = UILabel()
      title.textColor = .white
      title.numberOfLines = 2
      title.adjustsFontForContentSizeCategory = true
      // As large as two lines of it fit a card.
      title.maximumContentSizeCategory = .accessibilityLarge
      title.font = UIFontMetrics(forTextStyle: .body).scaledFont(for: .systemFont(ofSize: 17, weight: .bold))
      return title
    }

    /// At the bottom, in at most two lines.
    func place(_ title: UILabel) {
      let room = CGSize(width: bounds.width - 28, height: bounds.height - 26), size = title.sizeThatFits(room)
      title.frame = CGRect(x: 14, y: bounds.height - min(size.height, room.height) - 13, width: room.width, height: min(size.height, room.height))
    }

    override var isHighlighted: Bool {
      didSet {
        if isHighlighted == oldValue { return }
        let scale = isHighlighted ? MemoryShape.press : 1
        let was = layer.presentation()?.transform ?? layer.transform
        layer.transform = CATransform3DMakeScale(scale, scale, 1)
        if MotionPolicy.system.reduced { return }
        layer.add((isHighlighted ? Motion.snappy : Motion.bouncy).layer("transform", from: was), forKey: "press")
      }
    }
  }

  /// All of its picture, over the same picture out of focus: it does not drift, as nothing of it is cut off.
  final class ExtraCard: PressedCard {
    private let box = box(), back = UIImageView(), blur = UIVisualEffectView(effect: UIBlurEffect(style: .systemThinMaterialDark))
    private let image = UIImageView(), title = title(), mark = UIImageView(image: UIImage(systemName: "wand.and.stars"))

    init() {
      super.init("creation-card")
      addSubview(box)
      back.contentMode = .scaleAspectFill
      image.contentMode = .scaleAspectFit
      mark.tintColor = .white
      for view in [back, blur, image, title, mark] { box.addSubview(view) }
    }

    required init?(coder: NSCoder) { nil }

    func set(_ extra: MemoryExtra) {
      let picture = UIImage(cgImage: extra.image)
      (back.image, image.image, title.text, accessibilityLabel) = (picture, picture, extra.title, extra.label)
      setNeedsLayout()
    }

    override func layoutSubviews() {
      super.layoutSubviews()
      box.frame = bounds
      (back.frame, blur.frame) = (bounds, bounds)
      place(title)
      let side = mark.intrinsicContentSize, isRight = effectiveUserInterfaceLayoutDirection == .rightToLeft
      mark.frame = CGRect(x: isRight ? bounds.width - 12 - side.width : 12, y: 12, width: side.width, height: side.height)
      let top = mark.frame.maxY + 8
      image.frame = CGRect(x: 12, y: top, width: bounds.width - 24, height: max(0, title.frame.minY - 10 - top))
    }
  }

  final class Card: PressedCard {
    private let box = box(), image = UIImageView(), shade = CAGradientLayer(), title = title(), cake = UIImageView()
    private var photo: MemoryPhoto?
    private var pictures: MemoryPictures?
    private var task: Task<Void, Never>?

    /// From -1 to 1 across the lane.
    var drift = 0.0 { didSet { image.transform = CGAffineTransform(translationX: -drift * MemoryShape.cardDrift, y: 0) } }

    init() {
      super.init("memory-card")
      addSubview(box)
      image.contentMode = .scaleAspectFill
      box.addSubview(image)
      shade.locations = [0.45, 1]
      box.layer.addSublayer(shade)
      box.addSubview(title)
      cake.image = UIImage(systemName: "birthday.cake.fill")
      cake.tintColor = .white
      box.addSubview(cake)
    }

    required init?(coder: NSCoder) { nil }

    deinit { task?.cancel() }

    func set(_ memory: Memory, title text: String, label: String, cake hasCake: Bool, _ pictures: MemoryPictures) {
      title.text = text
      cake.isHidden = !hasCake
      accessibilityLabel = label
      setNeedsLayout()
      let before = photo
      photo = memory.cover
      self.pictures = pictures
      if before?.facts.ref.row == memory.cover.facts.ref.row, before?.facts.contentVersion == memory.cover.facts.contentVersion { return }
      let color = MemoryPictures.color(memory.cover)
      box.backgroundColor = UIColor(rgb: color)
      shade.colors = [UIColor.clear.cgColor, UIColor.shade(of: color).withAlphaComponent(0.85).cgColor]
      image.image = pictures.peek(memory.cover, .card).map { UIImage(cgImage: $0) }
      load()
    }

    func load() {
      guard let photo, let pictures else { return }
      let isThere = pictures.has(photo, .card)
      if isThere, let now = pictures.peek(photo, .card) {
        image.image = UIImage(cgImage: now)
        return
      }
      let side = Int(MemoryShape.laneHeight * max(2, traitCollection.displayScale))
      task?.cancel()
      task = Task { [weak self] in
        guard let found = await pictures.get(photo, .card, side: side), let self, !Task.isCancelled, self.photo == photo else { return }
        image.layer.add(LayerMotion.dissolve(MotionPolicy.system.reduced ? Motion.quick : Motion.base), forKey: "in")
        image.image = UIImage(cgImage: found)
      }
    }

    func dropPicture() {
      task?.cancel()
      image.image = photo.flatMap { pictures?.peek($0, .card) }.map { UIImage(cgImage: $0) }
    }

    override func layoutSubviews() {
      super.layoutSubviews()
      box.frame = bounds
      let now = drift
      image.transform = .identity
      image.frame = bounds.insetBy(dx: -MemoryShape.cardOver, dy: 0)
      drift = now
      CATransaction.begin()
      CATransaction.setDisableActions(true)
      shade.frame = bounds
      CATransaction.commit()
      place(title)
      let side = cake.intrinsicContentSize
      let isRight = effectiveUserInterfaceLayoutDirection == .rightToLeft
      cake.frame = CGRect(x: isRight ? bounds.width - 14 - side.width : 14, y: title.frame.minY - side.height - 4, width: side.width, height: side.height)
    }
  }
}

extension UIColor {
  convenience init(rgb: UInt32) {
    self.init(
      red: CGFloat(rgb >> 16 & 255) / 255, green: CGFloat(rgb >> 8 & 255) / 255, blue: CGFloat(rgb & 255) / 255, alpha: 1)
  }

  /// A color of the photo, dark enough for white text.
  static func shade(of rgb: UInt32) -> UIColor { toned(rgb) { min($0, 0.2) } }

  /// The photo's own color, darker, behind it.
  static func tone(of rgb: UInt32, _ share: CGFloat) -> UIColor { toned(rgb) { $0 * share } }

  private static func toned(_ rgb: UInt32, _ change: (CGFloat) -> CGFloat) -> UIColor {
    var h: CGFloat = 0, s: CGFloat = 0, v: CGFloat = 0, a: CGFloat = 0
    UIColor(rgb: rgb).getHue(&h, saturation: &s, brightness: &v, alpha: &a)
    return UIColor(hue: h, saturation: s, brightness: change(v), alpha: 1)
  }
}
#endif
