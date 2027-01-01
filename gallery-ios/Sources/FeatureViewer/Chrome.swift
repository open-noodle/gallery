#if canImport(UIKit)
import CoreModel
import GalleryStrings
import Observation
import UIKit
import UIMotion
import UITimeline

/// What the bars show.
struct ChromeState {
  var bars = ViewerBars(.normal, ViewerActionContext(.remoteOnly), readOnly: true) { _ in false }
  var title = ""
  var subtitle = ""
  /// Nil for a photo without a moving part.
  var motion: Bool?
  var offline = false
  var isAiStarred = false
  var isOn = Set<ViewerItemID>()
  var titles: [ViewerItemID: StringKey] = [:]
  var readOnly = false

  @MainActor func title(_ item: ViewerItem) -> StringKey {
    isOn.contains(item.id) ? item.onTitle ?? item.title : titles[item.id] ?? item.title
  }
}

/// The system's glass buttons around the photo.
final class Chrome: UIView {
  var back: () -> Void = {}
  var info: () -> Void = {}
  var perform: (ViewerItemID) -> Void = { _ in }
  var held: (ViewerItemID) -> Void = { _ in }
  var motion: () -> Void = {}

  private let strings: Strings
  private let items: [ViewerItemID: ViewerItem]
  let backButton = UIButton(configuration: .glass())
  private let menu = UIButton(configuration: .glass())
  let motionButton = UIButton(configuration: .glass())
  private let title = UILabel(), sub = UILabel()
  let titleGlass = UIVisualEffectView(effect: UIGlassEffect(style: .regular))
  /// The whole of the glass: a tap on it opens the details. A control, since only over those the viewer leaves a tap alone.
  let when = UIButton(type: .custom)
  private let bar = UIStackView()
  private var buttons: [ViewerBars.Button: UIButton] = [:]
  var state: ChromeState?

  init(_ strings: Strings, _ items: [ViewerItem]) {
    self.strings = strings
    self.items = Dictionary(items.map { ($0.id, $0) }) { $1 }
    super.init(frame: .zero)
    overrideUserInterfaceStyle = .dark
    plain(backButton, "chevron.backward", strings(S.back))
    backButton.addAction(UIAction { [weak self] _ in self?.back() }, for: .touchUpInside)
    plain(menu, "ellipsis", strings(S.more))
    menu.showsMenuAsPrimaryAction = true
    plain(motionButton, "play.fill", strings(S.play_motion_photo))
    motionButton.addAction(UIAction { [weak self] _ in self?.motion() }, for: .touchUpInside)
    for (l, size, weight) in [(title, 15.0, UIFont.Weight.semibold), (sub, 12.0, .medium)] {
      let font = UIFont.systemFont(ofSize: size, weight: weight)
      l.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(for: font, maximumPointSize: size * 1.6)
      l.adjustsFontForContentSizeCategory = true
      l.textAlignment = .center
      l.adjustsFontSizeToFitWidth = true
      l.minimumScaleFactor = 0.6
      titleGlass.contentView.addSubview(l)
    }
    sub.textColor = .secondaryLabel
    titleGlass.cornerConfiguration = .capsule()
    // Still the heading it was, and a button.
    when.isAccessibilityElement = true
    when.accessibilityTraits = [.header, .button]
    when.accessibilityHint = strings(S.details)
    when.isPointerInteractionEnabled = true
    when.addAction(UIAction { [weak self] _ in self?.info() }, for: .touchUpInside)
    titleGlass.contentView.addSubview(when)
    for v in [backButton, menu, motionButton, titleGlass] as [UIView] { addSubview(v) }
    bar.distribution = .equalSpacing
    addSubview(bar)
  }

  required init?(coder: NSCoder) { nil }

  // Their names grow, in the large content viewer; a symbol that did would leave its button.
  private static let symbol = UIImage.SymbolConfiguration(pointSize: 17, weight: .semibold)
  private static let light = UIImage.SymbolConfiguration(pointSize: 17, weight: .regular)

  private func plain(_ b: UIButton, _ symbol: String, _ label: String) {
    b.configuration?.image = UIImage(systemName: symbol, withConfiguration: Self.light)
    b.configuration?.cornerStyle = .capsule
    b.accessibilityLabel = label
    b.showsLargeContentViewer = true
    b.largeContentTitle = label
    b.largeContentImage = UIImage(systemName: symbol)
    b.isPointerInteractionEnabled = true
  }

  override func point(inside p: CGPoint, with e: UIEvent?) -> Bool {
    guard isUserInteractionEnabled else { return false }
    return subviews.contains { v in
      if v.isHidden { return false }
      if v === bar { return bar.arrangedSubviews.contains { $0.convert($0.bounds, to: self).contains(p) } }
      return v.frame.contains(p)
    }
  }

  func button(_ id: ViewerItemID) -> UIView? {
    buttons[.item(id)] ?? (ViewerBars.underAdd.contains(id) ? buttons[.add] : nil)
      ?? (state?.bars.menu.contains(id) == true ? menu : nil)
  }

  func set(_ s: ChromeState) {
    let old = state
    state = s
    if old?.bars.bar != s.bars.bar { build(s.bars.bar) }
    for (b, v) in buttons {
      switch b {
      case .info: break
      case .add: v.menu = UIMenu(children: s.bars.add.compactMap(element))
      case .item(let id):
        guard let item = items[id] else { continue }
        let on = s.isOn.contains(id)
        let name = on ? item.symbol + ".fill" : item.symbol
        v.configuration?.image = UIImage(systemName: name, withConfiguration: Self.symbol) ?? UIImage(systemName: item.symbol)
        v.configuration?.baseForegroundColor = on ? .systemPink : .white
        let text = strings(s.title(item))
        v.accessibilityLabel = text
        v.largeContentTitle = text
        let off = s.offline && item.needsServer
        v.isEnabled = !off
        v.accessibilityValue = off ? strings(S.offline) : nil
      }
    }
    title.text = s.title
    if s.isAiStarred, let star = UIImage(systemName: AiStar.symbol, withConfiguration: UIImage.SymbolConfiguration(font: title.font)) {
      // Drawn to a plain picture: a label tints a symbol in its own text color.
      let mark = UIGraphicsImageRenderer(size: star.size).image { _ in
        star.withTintColor(AiStar.color, renderingMode: .alwaysOriginal).draw(at: .zero)
      }
      let attachment = NSTextAttachment(image: mark.withRenderingMode(.alwaysOriginal))
      attachment.bounds = CGRect(origin: CGPoint(x: 0, y: (title.font.capHeight - star.size.height) / 2), size: star.size)
      let text = NSMutableAttributedString(attachment: attachment)
      text.append(NSAttributedString(string: " " + s.title))
      title.attributedText = text
    }
    sub.text = s.subtitle
    when.accessibilityLabel = [s.title, s.subtitle, s.isAiStarred ? strings(S.ai_star) : ""].filter { !$0.isEmpty }.joined(separator: ", ")
    titleGlass.isHidden = s.title.isEmpty && s.subtitle.isEmpty
    // Nothing to offer, no ⋯ (Details stands in the bar, not in the menu as well).
    menu.isHidden = s.readOnly || s.bars.menu.isEmpty
    menu.menu = UIMenu(children: s.bars.menu.compactMap(element))
    motionButton.isHidden = s.motion == nil
    if let on = s.motion {
      let text = strings(on ? S.stop_motion_photo : S.play_motion_photo)
      motionButton.configuration?.image = UIImage(systemName: on ? "stop.fill" : "play.fill", withConfiguration: Self.light)
      motionButton.accessibilityLabel = text
      motionButton.largeContentTitle = text
    }
    place(safe)
  }

  private func element(_ id: ViewerItemID) -> UIMenuElement? {
    if id == .action(.openInfo) {
      return UIAction(title: strings(S.details), image: UIImage(systemName: "info.circle")) { [weak self] _ in self?.info() }
    }
    guard let item = items[id], let s = state else { return nil }
    let off = s.offline && item.needsServer
    var attributes: UIMenuElement.Attributes = []
    if off { attributes.insert(.disabled) }
    if item.isDestructive { attributes.insert(.destructive) }
    return UIAction(
      title: strings(s.title(item)), subtitle: off ? strings(S.offline) : nil,
      image: UIImage(systemName: item.symbol), attributes: attributes
    ) { [weak self] _ in self?.perform(id) }
  }

  /// The first and the last stand alone, Share and Delete; those between share one glass, as in Photos.
  private func build(_ list: [ViewerBars.Button]) {
    bar.arrangedSubviews.forEach { $0.removeFromSuperview() }
    buttons = [:]
    let grouped = list.count >= 4 ? Set(list.dropFirst().dropLast()) : []
    var pill: UIStackView?
    for b in list {
      let inPill = grouped.contains(b)
      let v = UIButton(configuration: inPill ? .plain() : .glass())
      switch b {
      case .info:
        plain(v, "info.circle", strings(S.details))
        v.addAction(UIAction { [weak self] _ in self?.info() }, for: .touchUpInside)
      case .add:
        plain(v, "plus.rectangle.on.rectangle", strings(S.add_to))
        v.showsMenuAsPrimaryAction = true
      case .item(let id):
        guard let item = items[id] else { continue }
        plain(v, item.symbol, strings(item.title))
        v.addAction(UIAction { [weak self] _ in self?.perform(id) }, for: .touchUpInside)
        if item.held != nil {
          let hold = UILongPressGestureRecognizer(target: self, action: #selector(holding))
          hold.name = nil
          v.addGestureRecognizer(hold)
        }
      }
      v.configuration?.image = v.configuration?.image?.withConfiguration(Self.symbol)
      v.configuration?.baseForegroundColor = .white
      v.widthAnchor.constraint(equalToConstant: inPill ? Self.inPill : 50).isActive = true
      v.heightAnchor.constraint(equalToConstant: 50).isActive = true
      if inPill {
        if pill == nil {
          let glass = UIVisualEffectView(effect: UIGlassEffect(style: .regular))
          glass.cornerConfiguration = .capsule()
          let row = UIStackView()
          row.axis = .horizontal
          row.translatesAutoresizingMaskIntoConstraints = false
          glass.contentView.addSubview(row)
          NSLayoutConstraint.activate([
            row.leadingAnchor.constraint(equalTo: glass.contentView.leadingAnchor, constant: Self.pillInset),
            row.trailingAnchor.constraint(equalTo: glass.contentView.trailingAnchor, constant: -Self.pillInset),
            row.topAnchor.constraint(equalTo: glass.contentView.topAnchor),
            row.bottomAnchor.constraint(equalTo: glass.contentView.bottomAnchor),
          ])
          bar.addArrangedSubview(glass)
          pill = row
        }
        pill?.addArrangedSubview(v)
      } else {
        bar.addArrangedSubview(v)
      }
      buttons[b] = v
    }
  }

  /// A button's width inside the shared glass, and the glass's margin at each end.
  private static let inPill: CGFloat = 46, pillInset: CGFloat = 4

  @objc private func holding(_ r: UILongPressGestureRecognizer) {
    guard r.state == .began, let b = buttons.first(where: { $0.value === r.view })?.key, case .item(let id) = b else { return }
    held(id)
  }

  /// Nobody sees a bar that is not there.
  func spoken(_ on: Bool) { accessibilityElementsHidden = !on }

  private var safe = UIEdgeInsets.zero
  func place(_ s: UIEdgeInsets) {
    safe = s
    guard bounds.width > 0 else { return }
    let y = max(s.top, 12) + 2, left = max(16, s.left + 8), right = bounds.width - max(16, s.right + 8)
    let rtl = effectiveUserInterfaceLayoutDirection == .rightToLeft
    func put(_ v: UIView, _ n: CGFloat, leading: Bool) {
      let x = leading != rtl ? left + n * 54 : right - 46 - n * 54
      v.frame = CGRect(x: x, y: y, width: 46, height: 46)
    }
    put(backButton, 0, leading: true)
    put(menu, 0, leading: false)
    put(motionButton, menu.isHidden ? 0 : 1, leading: false)
    title.sizeToFit()
    sub.sizeToFit()
    let beside: CGFloat = motionButton.isHidden || menu.isHidden ? 150 : 258
    let w = min(bounds.width - beside, max(title.bounds.width, sub.bounds.width) + 34)
    let h = max(46, title.bounds.height + sub.bounds.height + 10)
    titleGlass.frame = CGRect(x: bounds.midX - w / 2, y: y, width: w, height: h)
    when.frame = titleGlass.bounds
    let top = (h - title.bounds.height - sub.bounds.height) / 2
    title.frame = CGRect(x: 12, y: top, width: max(0, w - 24), height: title.bounds.height)
    sub.frame = CGRect(x: 12, y: top + title.bounds.height, width: max(0, w - 24), height: sub.bounds.height)
    let n = CGFloat(buttons.count)
    // Five of them fill the width; fewer stand closer together.
    let bw = min(bounds.width - 40, n >= 5 ? 420 : n * 92)
    bar.distribution = bar.arrangedSubviews.count == 1 ? .fill : .equalSpacing
    let width = bar.arrangedSubviews.count == 1 ? 50 : bw
    bar.frame = CGRect(x: bounds.midX - width / 2, y: bounds.height - max(s.bottom, 12) - 56, width: width, height: 50)
  }
}

/// Play, time, slider, sound.
final class VideoControls: UIView {
  private let strings: Strings
  private let glass = UIVisualEffectView(effect: UIGlassEffect(style: .regular))
  private let play = UIButton(type: .system), sound = UIButton(type: .system)
  let slider = UISlider()
  private let now = UILabel(), total = UILabel()
  private var session: VideoSession?
  /// Touched, so the controls stay.
  var onUse: () -> Void = {}
  var onSound: (ViewerSound) -> Void = { _ in }

  init(_ strings: Strings) {
    self.strings = strings
    super.init(frame: .zero)
    overrideUserInterfaceStyle = .dark
    glass.cornerConfiguration = .capsule()
    addSubview(glass)
    for l in [now, total] {
      l.font = UIFontMetrics(forTextStyle: .caption1).scaledFont(
        for: .monospacedDigitSystemFont(ofSize: 12, weight: .medium), maximumPointSize: 18)
      l.adjustsFontForContentSizeCategory = true
      l.textColor = .white
      l.isAccessibilityElement = false
    }
    total.textAlignment = .right
    slider.minimumTrackTintColor = .white
    slider.maximumTrackTintColor = .white.withAlphaComponent(0.3)
    slider.accessibilityLabel = strings(S.viewer_video_position)
    slider.addTarget(self, action: #selector(began), for: .touchDown)
    slider.addTarget(self, action: #selector(moved), for: .valueChanged)
    slider.addTarget(self, action: #selector(ended), for: [.touchUpInside, .touchUpOutside, .touchCancel])
    for b in [play, sound] {
      b.tintColor = .white
      b.showsLargeContentViewer = true
      b.isPointerInteractionEnabled = true
    }
    play.addAction(
      UIAction { [weak self] _ in
        self?.session?.toggle()
        self?.onUse()
      }, for: .touchUpInside)
    sound.addAction(
      UIAction { [weak self] _ in
        guard let self, let s = session else { return }
        s.sound = s.sound.toggled
        onSound(s.sound)
        onUse()
      }, for: .touchUpInside)
    play.accessibilityLabel = strings(S.play)
    sound.accessibilityLabel = strings(S.viewer_sound_off)
    for v in [play, now, slider, total, sound] as [UIView] { glass.contentView.addSubview(v) }
    isHidden = true
  }

  required init?(coder: NSCoder) { nil }

  func set(_ s: VideoSession?) {
    session = s
    isHidden = s == nil
    watch()
  }

  /// Follows the session for as long as it is the one.
  private func watch() {
    guard let s = session else { return }
    withObservationTracking {
      show(s)
    } onChange: { [weak self] in
      DispatchQueue.main.async {
        MainActor.assumeIsolated { if self?.session === s { self?.watch() } }
      }
    }
  }

  private func show(_ s: VideoSession) {
    let status = s.status
    let (symbol, label) =
      switch status {
      case .completed: ("arrow.counterclockwise", strings(S.viewer_play_again))
      case .playing, .buffering: ("pause.fill", strings(S.pause))
      default: ("play.fill", strings(S.play))
      }
    play.setImage(UIImage(systemName: symbol), for: .normal)
    play.accessibilityLabel = label
    play.largeContentTitle = label
    play.isEnabled = status != .failed
    let quiet = s.sound == .off
    sound.setImage(UIImage(systemName: quiet ? "speaker.slash.fill" : "speaker.wave.2.fill"), for: .normal)
    sound.accessibilityLabel = strings(quiet ? S.viewer_sound_on : S.viewer_sound_off)
    sound.largeContentTitle = sound.accessibilityLabel
    let duration = s.duration, position = s.position
    slider.maximumValue = Float(max(duration, 0.01))
    slider.isEnabled = s.isReady && duration > 0
    if !slider.isTracking { slider.value = Float(min(position, duration)) }
    let a = VideoSession.time(position), b = VideoSession.time(duration)
    slider.accessibilityValue = a + " / " + b
    if now.text?.count != a.count || total.text?.count != b.count { setNeedsLayout() }
    now.text = a
    total.text = b
  }

  @objc private func began() {
    session?.hold(.scrub)
    onUse()
  }

  @objc private func moved() {
    // VoiceOver moves it without a finger.
    session?.seek(to: Double(slider.value))
    onUse()
  }

  @objc private func ended() {
    session?.release(.scrub)
    onUse()
  }

  override func layoutSubviews() {
    super.layoutSubviews()
    glass.frame = bounds
    let rtl = effectiveUserInterfaceLayoutDirection == .rightToLeft
    let h = bounds.height
    now.sizeToFit()
    total.sizeToFit()
    // Time runs the same way everywhere, as in the system's player; only the buttons change sides.
    let left = rtl ? sound : play, right = rtl ? play : sound
    left.frame = CGRect(x: 4, y: 0, width: 44, height: h)
    right.frame = CGRect(x: bounds.width - 48, y: 0, width: 44, height: h)
    now.frame = CGRect(x: 50, y: 0, width: now.bounds.width, height: h)
    total.frame = CGRect(x: bounds.width - 50 - total.bounds.width, y: 0, width: total.bounds.width, height: h)
    slider.semanticContentAttribute = .forceLeftToRight
    slider.frame = CGRect(x: now.frame.maxX + 10, y: 0, width: max(20, total.frame.minX - now.frame.maxX - 20), height: h)
  }
}
#endif
