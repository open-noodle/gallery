#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import UIKit
import UIMotion

/// A layer that never animates unless told to.
class Still: CALayer {
  override init() { super.init() }
  override init(layer: Any) { super.init(layer: layer) }
  required init?(coder: NSCoder) { nil }
  override func action(forKey event: String) -> CAAction? { nil }
}

struct Look {
  var ink = UIColor.label, surface = UIColor.systemBackground, accent = UIColor.tintColor, scale: CGFloat = 3

  mutating func resolve(_ t: UITraitCollection, tint: UIColor, paper: UIColor?) {
    ink = UIColor.label.resolvedColor(with: t)
    surface = (paper ?? UIColor.systemBackground).resolvedColor(with: t)
    accent = tint.resolvedColor(with: t)
    scale = max(1, t.displayScale)
  }

  var surfaceRGB: UInt32 {
    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
    surface.getRed(&r, green: &g, blue: &b, alpha: &a)
    return UInt32(r * 255) << 16 | UInt32(g * 255) << 8 | UInt32(b * 255)
  }
}

extension UIColor {
  convenience init(rgb: UInt32, alpha: CGFloat = 1) {
    self.init(
      red: CGFloat((rgb >> 16) & 255) / 255, green: CGFloat((rgb >> 8) & 255) / 255, blue: CGFloat(rgb & 255) / 255, alpha: alpha)
  }
}

/// The mark of an AI star, as the web and Android have it: four points, amber.
public enum AiStar {
  public static let symbol = "sparkle"
  public static let color = UIColor(rgb: 0xFFB900)
}

/// Small pictures drawn once: badges, checks.
@MainActor enum Marks {
  private static var cache: [String: CGImage] = [:]

  static func image(_ key: String, _ size: CGSize, _ scale: CGFloat, _ draw: (CGContext) -> Void) -> CGImage? {
    let k = "\(key)@\(scale)"
    if let i = cache[k] { return i }
    let f = UIGraphicsImageRendererFormat()
    f.scale = scale
    let i = UIGraphicsImageRenderer(size: size, format: f).image { draw($0.cgContext) }.cgImage
    if cache.count > 600 { cache = [:] }
    cache[k] = i
    return i
  }

  private static func shadow(_ c: CGContext) {
    c.setShadow(offset: CGSize(width: 0, height: 0.5), blur: 3, color: UIColor.black.withAlphaComponent(0.55).cgColor)
  }

  /// SF Symbol with an optional label to its left, white with a soft shadow.
  static func badge(_ symbol: String, _ text: String, _ scale: CGFloat, _ tint: UIColor = .white) -> (CGImage?, CGSize) {
    let conf = UIImage.SymbolConfiguration(pointSize: 11.5, weight: .semibold)
    let img =
      symbol.isEmpty
      ? UIImage()
      : UIImage(systemName: symbol, withConfiguration: conf)?.withTintColor(tint, renderingMode: .alwaysOriginal) ?? UIImage()
    let str = NSAttributedString(
      string: text, attributes: [.font: UIFont.systemFont(ofSize: 11.5, weight: .semibold), .foregroundColor: UIColor.white])
    let tw = text.isEmpty ? 0 : str.size().width + 3
    let size = CGSize(width: ceil(tw + img.size.width + 8), height: 24)
    return (
      image("b\(symbol)|\(text)|\(tint)", size, scale) { c in
        shadow(c)
        if !text.isEmpty { str.draw(at: CGPoint(x: 4, y: 12 - str.size().height / 2)) }
        img.draw(at: CGPoint(x: 4 + tw, y: 12 - img.size.height / 2))
      }, size
    )
  }

  static func dot(_ color: UInt32, _ scale: CGFloat) -> CGImage? {
    image("d\(color)", CGSize(width: 12, height: 12), scale) { c in
      c.setFillColor(UIColor.white.withAlphaComponent(0.92).cgColor)
      c.fillEllipse(in: CGRect(x: 0.5, y: 0.5, width: 11, height: 11))
      c.setFillColor(UIColor(rgb: color).cgColor)
      c.fillEllipse(in: CGRect(x: 2, y: 2, width: 8, height: 8))
    }
  }

  static func check(_ accent: UIColor, _ scale: CGFloat) -> CGImage? {
    image("c\(accent)", CGSize(width: 24, height: 24), scale) { c in
      c.setFillColor(UIColor.white.cgColor)
      c.fillEllipse(in: CGRect(x: 0.5, y: 0.5, width: 23, height: 23))
      c.setFillColor(accent.cgColor)
      c.fillEllipse(in: CGRect(x: 2, y: 2, width: 20, height: 20))
      c.setStrokeColor(UIColor.white.cgColor)
      c.setLineWidth(2.1)
      c.setLineCap(.round)
      c.setLineJoin(.round)
      c.move(to: CGPoint(x: 7.4, y: 12.4))
      c.addLine(to: CGPoint(x: 10.7, y: 15.7))
      c.addLine(to: CGPoint(x: 16.8, y: 8.8))
      c.strokePath()
    }
  }

  static func ring(_ ink: UIColor, _ scale: CGFloat) -> CGImage? {
    image("r\(ink)", CGSize(width: 24, height: 24), scale) { c in
      c.setStrokeColor(ink.withAlphaComponent(0.35).cgColor)
      c.setLineWidth(1.8)
      c.strokeEllipse(in: CGRect(x: 2, y: 2, width: 20, height: 20))
    }
  }
}

/// One photo at the large levels. It belongs to a key; where that is in the list is the level's business.
final class Tile: Still {
  private(set) var key = RowKey(low: -1)
  /// Where the key is in the snapshot shown now.
  var index = -1
  private let photo = Still()
  private var under: Still?
  private var checkMark: Still?
  private var marks: [Still] = []
  private var ring: CAShapeLayer?
  private(set) var selected = false
  private(set) var size: CGFloat = 0
  /// Its height: `size` but for a photo at its own shape.
  private(set) var tall: CGFloat = 0
  /// Shown whole and not as the middle square: a photo at its own shape.
  private(set) var whole = false
  private var radius: CGFloat = 0
  private var tier = ThumbTier.low
  /// -2 nothing, -1 the hash or a small square, else the tier.
  private(set) var shownTier = -2

  override init() {
    super.init()
    photo.masksToBounds = true
    photo.contentsGravity = .resizeAspectFill
    photo.cornerCurve = .continuous
    addSublayer(photo)
  }

  override init(layer: Any) { super.init(layer: layer) }
  required init?(coder: NSCoder) { nil }

  @MainActor func begin(
    _ i: Int, _ index: TimelineIndex, _ size: CGFloat, _ radius: CGFloat, _ tier: ThumbTier, height: CGFloat? = nil, whole: Bool = false
  ) {
    key = index.key(i)
    self.index = i
    self.size = size
    tall = height ?? size
    self.whole = whole
    self.radius = radius
    self.tier = tier
    shownTier = -2
    removeAllAnimations()
    photo.removeAllAnimations()
    photo.contents = nil
    color(index.color(i))
    photo.cornerRadius = radius
    photo.transform = CATransform3DIdentity
    bounds = CGRect(x: 0, y: 0, width: size, height: tall)
    photo.frame = bounds
    opacity = 1
    isHidden = false
    zPosition = 0
    select(false, animated: false, .tintColor, 3)
    clearMarks()
  }

  func color(_ rgb: UInt32) { photo.backgroundColor = UIColor(rgb: rgb).cgColor }

  /// Stretched towards its shape or back: what is at the bottom stays at the bottom.
  func stretch(to height: CGFloat) {
    let dy = height - tall
    guard abs(dy) > 0.01 else { return }
    let half = tall / 2
    tall = height
    bounds.size.height = height
    photo.frame = bounds
    under?.frame = bounds
    for l in sublayers ?? [] where l !== photo && l !== under && l.frame.midY > half { l.position.y += dy }
  }

  /// The whole picture, once there is one: it takes over from the square. `instant` while it morphs: no fade over anything.
  func showWhole(_ image: CGImage, _ key: RowKey, instant: Bool = false) {
    guard whole, key == self.key else { return }
    if !instant { photo.add(LayerMotion.dissolve(Motion.quick), forKey: "fade") }
    photo.contents = image
    shownTier = ThumbTier.high.rawValue
  }

  /// Exactly here, this size: a tile on its way from one level to the other. Its anchor is its top left corner.
  func place(_ frame: CGRect) {
    // What is on the right or at the bottom stays there.
    for m in marks {
      if m.frame.midX > size / 2 { m.position.x += frame.width - size }
      if m.frame.midY > tall / 2 { m.position.y += frame.height - tall }
    }
    size = frame.width
    tall = frame.height
    bounds = CGRect(origin: .zero, size: frame.size)
    photo.frame = bounds
    position = frame.origin
  }

  private func clearMarks() {
    for m in marks { m.removeFromSuperlayer() }
    marks = []
    ring?.removeFromSuperlayer()
    ring = nil
  }

  /// Takes the sharpest picture there is. A better one dissolves in.
  @MainActor func show(_ t: Thumbs, instant: Bool) {
    var best: CGImage?
    var got = -2
    for k in ThumbTier.allCases.reversed() where best == nil {
      // The wanted one first, then whatever is sharper, then whatever is there.
      if let i = t.get(key, tier) {
        best = i
        got = tier.rawValue
      } else if let i = t.get(key, k) {
        best = i
        got = k.rawValue
      }
    }
    if best == nil, let i = t.smalls.get(key) ?? t.placeholder(key) {
      best = i
      got = -1
    }
    guard let best, got > shownTier || shownTier == -2 else { return }
    if shownTier >= -1 && !instant { photo.add(LayerMotion.dissolve(Motion.quick), forKey: "fade") }
    photo.contents = best
    shownTier = got
  }

  /// The photo changed: start again, over what is shown.
  func stale() { if shownTier >= 0 { shownTier = -1 } }

  var complete: Bool { shownTier >= tier.rawValue }

  @MainActor func select(_ on: Bool, animated: Bool, _ accent: UIColor, _ scale: CGFloat) {
    if on == selected && (on || checkMark == nil) { return }
    selected = on
    let moves = animated && !MotionPolicy.grid.reduced
    let k: CGFloat = on ? 0.86 : 1
    let was = photo.presentation()?.transform ?? photo.transform
    photo.transform = CATransform3DMakeScale(k, k, 1)
    photo.cornerRadius = on ? radius + min(14, size * 0.12) : radius
    if moves { photo.add(Motion.snappy.layer("transform", from: was), forKey: "sel") }
    if on {
      let u = under ?? Still()
      if under == nil { insertSublayer(u, at: 0) }
      under = u
      u.frame = bounds
      u.backgroundColor = accent.withAlphaComponent(0.22).cgColor
      let c = checkMark ?? Still()
      if checkMark == nil { addSublayer(c) }
      checkMark = c
      c.removeAllAnimations()
      c.contents = Marks.check(accent, scale)
      c.bounds = CGRect(x: 0, y: 0, width: 24, height: 24)
      c.position = CGPoint(x: size - 18, y: tall - 18)
      c.opacity = 1
      c.transform = CATransform3DIdentity
      if moves { c.add(Motion.snappy.layer("transform.scale", from: 0.2), forKey: "pop") }
    } else {
      under?.removeFromSuperlayer()
      under = nil
      if let c = checkMark {
        c.opacity = 0
        if animated {
          c.add(LayerMotion.fade(from: 1, Motion.quick), forKey: "out")
        } else {
          c.removeFromSuperlayer()
          checkMark = nil
        }
      }
    }
    for m in marks { m.isHidden = on }
  }

  @MainActor func press(_ on: Bool) {
    if selected { return }
    let was = photo.presentation()?.transform ?? photo.transform
    photo.transform = on ? CATransform3DMakeScale(0.95, 0.95, 1) : CATransform3DIdentity
    if !MotionPolicy.grid.reduced {
      photo.add((on ? Motion.snappy : Motion.bouncy).layer("transform", from: was), forKey: "press")
    }
  }

  /// Only what is unusual about a photo gets a mark: not backed up yet, a favorite, more than a still.
  @MainActor func badge(_ f: TileFlags, _ d: TileDetail?, _ rules: BadgeRules, _ scale: CGFloat) {
    let running: Bool
    if case .running = d?.upload { running = ring != nil } else { running = false }
    for m in marks { m.removeFromSuperlayer() }
    marks = []
    if !running {
      ring?.removeFromSuperlayer()
      ring = nil
    }
    guard size > 62 else { return }
    func put(_ b: (CGImage?, CGSize), right: Bool, bottom: Bool, past: CGFloat = 0) {
      let l = Still()
      l.contents = b.0
      l.frame = CGRect(
        x: right ? size - b.1.width - 2 : 2 + past, y: bottom ? tall - b.1.height - 1 : 1, width: b.1.width, height: b.1.height)
      addSublayer(l)
      l.isHidden = selected
      marks.append(l)
    }
    if f.contains(.video) {
      put(Marks.badge("play.fill", d?.seconds.map(Tile.time) ?? "", scale), right: true, bottom: false)
    } else if f.contains(.stack) {
      put(
        Marks.badge("square.stack.3d.up.fill", (d?.stack).flatMap { $0 > 1 ? "\($0)" : nil } ?? "", scale), right: true,
        bottom: false)
    } else if f.contains(.motion) {
      put(Marks.badge("livephoto", "", scale), right: true, bottom: false)
    } else if f.contains(.gif) {
      put(Marks.badge("", "GIF", scale), right: true, bottom: false)
    }
    var start: CGFloat = 0
    if f.contains(.favorite) {
      let heart = Marks.badge("heart.fill", "", scale)
      put(heart, right: false, bottom: true)
      start = heart.1.width - 4
    }
    if f.contains(.aiStar) { put(Marks.badge(AiStar.symbol, "", scale, AiStar.color), right: false, bottom: true, past: start) }
    var end: CGFloat = 0
    switch d?.upload ?? .none {
    case .running(let since, let seconds):
      upload(since, seconds)
      end = 22
    case .finished(let at) where CACurrentMediaTime() - at < GridTimes.uploaded:
      put(Marks.badge("checkmark.icloud.fill", "", scale), right: true, bottom: true)
      if let m = marks.last {
        m.opacity = 0
        m.add(LayerMotion.goodbye(), forKey: "bye")
        if !MotionPolicy.grid.reduced { m.add(Motion.bouncy.layer("transform.scale", from: 1.5), forKey: "pop") }
      }
      end = 22
    case .failed:
      put(Marks.badge("exclamationmark.icloud.fill", "", scale), right: true, bottom: true)
      end = 22
    default:
      if rules.notBackedUp && f.contains(.onDevice) && !f.contains(.onServer) {
        put(Marks.badge("icloud.slash", "", scale), right: true, bottom: true)
        end = 22
      }
    }
    if !rules.spaces {
      // The user does not want to see them.
    } else if f.spaces > 1 {
      put(Marks.badge("person.2.fill", "\(f.spaces)" + (f.spaces == 15 ? "+" : ""), scale), right: true, bottom: true)
      marks.last?.frame.origin.x -= end
    } else if f.spaces == 1 {
      let l = Still()
      l.contents = Marks.dot((f.spaceColor ?? .primary).rgb, scale)
      l.frame = CGRect(x: size - 18 - end, y: tall - 18, width: 12, height: 12)
      addSublayer(l)
      l.isHidden = selected
      marks.append(l)
    }
  }

  static func time(_ seconds: Int) -> String { "\(seconds / 60):" + (seconds % 60 < 10 ? "0" : "") + "\(seconds % 60)" }

  @MainActor private func upload(_ start: Double, _ seconds: Double) {
    if ring != nil { return }
    let r = CAShapeLayer()
    let mid = CGPoint(x: size - 14, y: tall - 14)
    r.path = UIBezierPath(arcCenter: mid, radius: 7, startAngle: -.pi / 2, endAngle: 1.5 * .pi, clockwise: true).cgPath
    r.fillColor = nil
    r.strokeColor = UIColor.white.cgColor
    r.lineWidth = 2.4
    r.lineCap = .round
    let a = LayerMotion.fade("strokeEnd", from: 0, seconds)
    a.toValue = 1
    a.beginTime = start
    a.fillMode = .both
    r.add(a, forKey: "up")
    addSublayer(r)
    ring = r
  }
}

/// A month or a year, as a light chip in a column down the edge: the month to read, the year to place it.
final class LabelLayer: Still {
  private(set) var text = ""

  @MainActor func set(_ g: GridLayout, _ k: Int, _ look: Look, _ words: DateText) {
    let c = Day.civil(g.index.day(g.marks[k]))
    let font = UIFont.systemFont(ofSize: 17, weight: .semibold)
    let t = NSMutableAttributedString(
      string: g.group == .year ? "\(c.y)" : words.shortMonths[c.m - 1],
      attributes: [.font: font, .foregroundColor: UIColor(white: 0.06, alpha: 1)]
    )
    if g.group == .month {
      t.append(
        NSAttributedString(
          string: " \(c.y)",
          attributes: [.font: UIFont.systemFont(ofSize: 17, weight: .regular), .foregroundColor: UIColor(white: 0.42, alpha: 1)]))
    }
    text = t.string
    let ts = t.size()
    let size = CGSize(width: ceil(ts.width) + 18, height: 29)
    contents = Marks.image("month\(t.string)", size, look.scale) { _ in
      UIColor(white: 1, alpha: 0.94).setFill()
      UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 9).fill()
      UIColor(white: 0, alpha: 0.16).setStroke()
      let edge = UIBezierPath(
        roundedRect: CGRect(x: 0.25, y: 0.25, width: size.width - 0.5, height: size.height - 0.5), cornerRadius: 9)
      edge.lineWidth = 0.5
      edge.stroke()
      t.draw(at: CGPoint(x: 9, y: (size.height - ts.height) / 2))
    }
    bounds = CGRect(origin: .zero, size: size)
    anchorPoint = .zero
  }
}

/// A section heading, drawn once as a picture.
final class HeadLayer: Still {
  private(set) var title = ""
  /// Something it says was not known yet.
  private(set) var isWaiting = false
  private let ring = Still()
  private var ringOn = false
  /// What the ring was last set to.
  private struct RingState: Equatable {
    var all: Bool, color: UIColor, scale: CGFloat, x: Double, y: Double
  }
  private var ringState: RingState?

  @MainActor func set(_ g: GridLayout, _ s: Int, _ look: Look, _ words: DateText, _ details: (any TimelineDetails)?) {
    let index = g.index, i = g.starts[s], n = g.end(s) - i
    var sub = ""
    isWaiting = false
    if g.group == .day {
      title = words.long(index.day(i))
      var places: [String] = []
      for k in i..<min(i + 60, g.end(s)) {
        let detail = details?.detail(index.key(k))
        if details != nil, detail == nil { isWaiting = true }
        if let c = detail?.place, !places.contains(c) {
          places.append(c)
          if places.count == 2 { break }
        }
      }
      sub = places.joined(separator: " · ")
    } else {
      title = "\(index.month(i) / 12)"
      sub = n.formatted()
    }
    let size = CGSize(width: g.width, height: g.header)
    let f = UIGraphicsImageRendererFormat()
    f.scale = look.scale
    f.preferredRange = .standard
    let font = UIFont.systemFont(ofSize: g.group == .day ? 18 : 34, weight: .bold)
    let subFont = UIFont.systemFont(ofSize: 13, weight: .medium)
    let t = NSAttributedString(string: title, attributes: [.font: font, .foregroundColor: look.ink, .kern: -0.2])
    let u = NSAttributedString(string: sub, attributes: [.font: subFont, .foregroundColor: look.ink.withAlphaComponent(0.55)])
    let base = g.header - (g.gaps ? 12 : 13)
    contents =
      UIGraphicsImageRenderer(size: size, format: f).image { _ in
        let tw = t.size().width, uw = u.size().width
        t.draw(at: CGPoint(x: g.rtl ? size.width - 16 - tw : 16, y: base - font.ascender))
        if tw + uw + 26 + 52 < size.width {
          u.draw(at: CGPoint(x: g.rtl ? size.width - 25 - tw - uw : 25 + tw, y: base - subFont.ascender))
        }
      }.cgImage
    bounds = CGRect(origin: .zero, size: size)
    anchorPoint = .zero
    ring.removeFromSuperlayer()
    ringOn = false
    ringState = nil
  }

  @MainActor func mark(_ g: GridLayout, _ s: Int, _ chosen: Set<RowKey>, _ look: Look) {
    if chosen.isEmpty {
      if ringOn {
        ring.removeFromSuperlayer()
        ringOn = false
      }
      return
    }
    let all = (g.starts[s]..<g.end(s)).allSatisfy { chosen.contains(g.index.key($0)) }
    // Marked again for every photo selected: the ring's picture is looked up by its color's name, which costs more than
    // everything else here, so it is only set when it changes.
    let shown = RingState(
      all: all, color: all ? look.accent : look.ink, scale: look.scale, x: g.rtl ? 14 : g.width - 38, y: g.header - 32)
    if shown != ringState {
      ringState = shown
      ring.frame = CGRect(x: shown.x, y: shown.y, width: 24, height: 24)
      ring.contents = all ? Marks.check(look.accent, look.scale) : Marks.ring(look.ink, look.scale)
    }
    if !ringOn {
      addSublayer(ring)
      ringOn = true
    }
  }
}

extension SpaceColor {
  /// As the Flutter app's space badge has it: the light end of the space card, which reads on a photo.
  var rgb: UInt32 {
    switch self {
    case .primary: 0x818CF8
    case .pink: 0xF9A8D4
    case .red: 0xF87171
    case .yellow: 0xFDE047
    case .blue: 0x60A5FA
    case .green: 0x4ADE80
    case .purple: 0xC084FC
    case .orange: 0xFB923C
    case .gray: 0x9CA3AF
    case .amber: 0xFBBF24
    }
  }
}

extension MotionPolicy {
  /// Set by the app's own switch or a test; otherwise the system's.
  @MainActor static var gridOverride: MotionPolicy?
  @MainActor static var grid: MotionPolicy { gridOverride ?? .system }
}
#endif
