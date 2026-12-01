import UIKit

/// A layer that never animates unless told to.
class Still: CALayer {
  override init() { super.init() }
  override init(layer: Any) { super.init(layer: layer) }
  required init?(coder: NSCoder) { fatalError() }
  override func action(forKey event: String) -> CAAction? { nil }
}

struct Look {
  var ink = UIColor.label, surface = UIColor.systemBackground, accent = UIColor.tintColor, scale: CGFloat = 3

  mutating func resolve(_ t: UITraitCollection, tint: UIColor) {
    ink = UIColor.label.resolvedColor(with: t)
    surface = UIColor.systemBackground.resolvedColor(with: t)
    accent = tint.resolvedColor(with: t)
    scale = max(1, t.displayScale)
  }

  var surfaceRGB: RGB {
    var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
    surface.getRed(&r, green: &g, blue: &b, alpha: &a)
    return RGB(r * 255) << 16 | RGB(g * 255) << 8 | RGB(b * 255)
  }
}

/// Small pictures drawn once: badges, checks.
enum Marks {
  private static var cache: [String: CGImage] = [:]

  static func image(_ key: String, _ size: CGSize, _ scale: CGFloat, _ draw: (CGContext) -> Void) -> CGImage {
    let k = "\(key)@\(scale)"
    if let i = cache[k] { return i }
    let f = UIGraphicsImageRendererFormat()
    f.scale = scale
    let i = UIGraphicsImageRenderer(size: size, format: f).image { draw($0.cgContext) }.cgImage!
    cache[k] = i
    return i
  }

  private static func shadow(_ c: CGContext) {
    c.setShadow(offset: CGSize(width: 0, height: 0.5), blur: 3, color: UIColor.black.withAlphaComponent(0.55).cgColor)
  }

  /// SF Symbol with an optional label to its left, white with a soft shadow.
  static func badge(_ symbol: String, _ text: String, _ scale: CGFloat) -> (CGImage, CGSize) {
    let conf = UIImage.SymbolConfiguration(pointSize: 11.5, weight: .semibold)
    let img = UIImage(systemName: symbol, withConfiguration: conf)!.withTintColor(.white, renderingMode: .alwaysOriginal)
    let str = NSAttributedString(string: text, attributes: [.font: UIFont.systemFont(ofSize: 11.5, weight: .semibold), .foregroundColor: UIColor.white])
    let tw = text.isEmpty ? 0 : str.size().width + 3
    let size = CGSize(width: ceil(tw + img.size.width + 8), height: 24)
    return (image("b\(symbol)|\(text)", size, scale) { c in
      shadow(c)
      if !text.isEmpty { str.draw(at: CGPoint(x: 4, y: 12 - str.size().height / 2)) }
      img.draw(at: CGPoint(x: 4 + tw, y: 12 - img.size.height / 2))
    }, size)
  }

  static func dot(_ color: RGB, _ scale: CGFloat) -> CGImage {
    image("d\(color)", CGSize(width: 12, height: 12), scale) { c in
      c.setFillColor(UIColor.white.withAlphaComponent(0.92).cgColor)
      c.fillEllipse(in: CGRect(x: 0.5, y: 0.5, width: 11, height: 11))
      c.setFillColor(UIColor(rgb: color).cgColor)
      c.fillEllipse(in: CGRect(x: 2, y: 2, width: 8, height: 8))
    }
  }

  static func check(_ accent: UIColor, _ scale: CGFloat) -> CGImage {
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
}

func spring(_ key: String, _ t: Tok, from: Any, to: Any? = nil, additive: Bool = false) -> CASpringAnimation {
  let a = CASpringAnimation(keyPath: key)
  a.mass = 1
  a.stiffness = t.stiffness
  a.damping = 2 * t.damping * t.stiffness.squareRoot()
  a.fromValue = from
  if let to { a.toValue = to }
  a.isAdditive = additive
  a.duration = a.settlingDuration
  return a
}

func fadeIn(_ key: String = "opacity", from: Any, _ s: Double) -> CABasicAnimation {
  let a = CABasicAnimation(keyPath: key)
  a.fromValue = from
  a.duration = s
  return a
}

/// One photo at the large levels.
final class Tile: Still {
  var uid = -1, index = -1, src = -1
  private let photo = Still()
  private var under: Still?
  private var checkMark: Still?
  private var marks: [Still] = []
  private var ring: CAShapeLayer?
  private(set) var selected = false
  private(set) var size: CGFloat = 0
  private var radius: CGFloat = 0
  var tier = 0
  var shownTier = -2 // -1 the hash

  override init() {
    super.init()
    photo.masksToBounds = true
    photo.contentsGravity = .resizeAspectFill
    photo.cornerCurve = .continuous
    addSublayer(photo)
  }

  override init(layer: Any) { super.init(layer: layer) }
  required init?(coder: NSCoder) { fatalError() }

  func begin(_ uid: Int, _ i: Int, _ lib: Library, _ size: CGFloat, _ radius: CGFloat, _ tier: Int) {
    self.uid = uid
    index = i
    src = lib.src(i)
    self.size = size
    self.radius = radius
    self.tier = tier
    shownTier = -2
    removeAllAnimations()
    photo.removeAllAnimations()
    photo.contents = nil
    photo.backgroundColor = UIColor(rgb: lib.color[i]).cgColor
    photo.cornerRadius = radius
    photo.transform = CATransform3DIdentity
    bounds = CGRect(x: 0, y: 0, width: size, height: size)
    photo.frame = bounds
    opacity = 1
    isHidden = false
    select(false, animated: false, .tintColor, 3)
    for m in marks { m.removeFromSuperlayer() }
    marks = []
    ring?.removeFromSuperlayer()
    ring = nil
  }

  /// Takes the sharpest image there is. A better one dissolves in.
  func show(_ t: Thumbs, instant: Bool) {
    var best: CGImage?
    var got = -2
    for k in [tier, 2, 1, 0] where k <= tier || best == nil {
      if let i = t.get(uid, k) {
        best = i
        got = k
        break
      }
    }
    if best == nil, let i = Smalls.get(uid) {
      best = i
      got = -1
    }
    if best == nil, let h = Hashes.get(src) {
      best = h
      got = -1
    }
    guard let best, got > shownTier || shownTier == -2 else { return }
    if shownTier >= -1 && !instant {
      let a = CATransition()
      a.type = .fade
      a.duration = Motion.quick
      photo.add(a, forKey: "fade")
    }
    photo.contents = best
    shownTier = got
  }

  var complete: Bool { shownTier >= tier }

  func select(_ on: Bool, animated: Bool, _ accent: UIColor, _ scale: CGFloat) {
    if on == selected && (on || checkMark == nil) { return }
    selected = on
    let k: CGFloat = on ? 0.86 : 1
    let was = photo.presentation()?.transform ?? photo.transform
    photo.transform = CATransform3DMakeScale(k, k, 1)
    photo.cornerRadius = on ? radius + min(14, size * 0.12) : radius
    if animated && !Policy.reduced { photo.add(spring("transform", Motion.snappy, from: was), forKey: "sel") }
    if on {
      if under == nil {
        let u = Still()
        insertSublayer(u, at: 0)
        under = u
      }
      under?.frame = bounds
      under?.backgroundColor = accent.withAlphaComponent(0.22).cgColor
      if checkMark == nil {
        let c = Still()
        addSublayer(c)
        checkMark = c
      }
      if let c = checkMark {
        c.contents = Marks.check(accent, scale)
        c.bounds = CGRect(x: 0, y: 0, width: 24, height: 24)
        c.position = CGPoint(x: size - 18, y: size - 18)
        c.opacity = 1
        c.transform = CATransform3DIdentity
        if animated && !Policy.reduced { c.add(spring("transform.scale", Motion.snappy, from: 0.2), forKey: "pop") }
      }
    } else {
      under?.removeFromSuperlayer()
      under = nil
      if let c = checkMark {
        c.opacity = 0
        if animated { c.add(fadeIn(from: 1, Motion.quick), forKey: "out") } else {
          c.removeFromSuperlayer()
          checkMark = nil
        }
      }
    }
    for m in marks { m.isHidden = on }
  }

  func press(_ on: Bool) {
    if selected { return }
    let was = photo.presentation()?.transform ?? photo.transform
    photo.transform = on ? CATransform3DMakeScale(0.95, 0.95, 1) : CATransform3DIdentity
    if !Policy.reduced { photo.add(spring("transform", on ? Motion.snappy : Motion.bouncy, from: was), forKey: "press") }
  }

  /// Only what is unusual about a photo gets a mark: not backed up yet, a favourite, more than a still.
  func badge(_ lib: Library, _ scale: CGFloat) {
    for m in marks { m.removeFromSuperlayer() }
    marks = []
    guard size > 62 else { return }
    let st = lib.store, fx = lib.fx(index), f = lib.flags(index)
    func put(_ b: (CGImage, CGSize), right: Bool, bottom: Bool, inset: CGFloat = 0) {
      let l = Still()
      l.contents = b.0
      let x = right ? size - b.1.width - 2 - inset : 2 + inset
      l.frame = CGRect(x: x, y: bottom ? size - b.1.height - 1 : 1, width: b.1.width, height: b.1.height)
      addSublayer(l)
      l.isHidden = selected
      marks.append(l)
    }
    if fx.video {
      put(Marks.badge("play.fill", "0:" + String(format: "%02d", fx.ms / 1000), scale), right: true, bottom: false)
    } else if !fx.burst.isEmpty {
      put(Marks.badge("square.stack.3d.up.fill", "\(fx.burst.count + 1)", scale), right: true, bottom: false)
    } else if fx.motion {
      put(Marks.badge("livephoto", "", scale), right: true, bottom: false)
    }
    if f & Flags.favorite != 0 { put(Marks.badge("heart.fill", "", scale), right: false, bottom: true) }
    var end: CGFloat = 0
    if st.uploadAt[uid] != nil {
      upload(st.uploadAt[uid]!)
      end = 22
    } else {
      ring?.removeFromSuperlayer()
      ring = nil
      if let d = st.uploadedAt[uid], CACurrentMediaTime() - d < 1.4 {
        put(Marks.badge("checkmark.icloud.fill", "", scale), right: true, bottom: true)
        if let m = marks.last {
          m.opacity = 0
          let a = CAKeyframeAnimation(keyPath: "opacity")
          a.values = [1, 1, 0]
          a.keyTimes = [0, 0.7, 1]
          a.duration = 1.4
          m.add(a, forKey: "bye")
          if !Policy.reduced { m.add(spring("transform.scale", Motion.bouncy, from: 1.5), forKey: "pop") }
        }
        end = 22
      } else if f & (Flags.local | Flags.remote) == Flags.local {
        put(Marks.badge("icloud.slash", "", scale), right: true, bottom: true)
        end = 22
      }
    }
    let s = Int(st.space[uid])
    if s >= 0 {
      let l = Still()
      l.contents = Marks.dot(Fixtures.spaces[s].color, scale)
      l.frame = CGRect(x: size - 18 - end, y: size - 18, width: 12, height: 12)
      addSublayer(l)
      l.isHidden = selected
      marks.append(l)
    }
  }

  private func upload(_ start: Double) {
    if ring != nil { return }
    let r = CAShapeLayer()
    r.path = UIBezierPath(arcCenter: CGPoint(x: size - 14, y: size - 14), radius: 7, startAngle: -.pi / 2, endAngle: 1.5 * .pi, clockwise: true).cgPath
    r.fillColor = nil
    r.strokeColor = UIColor.white.cgColor
    r.lineWidth = 2.4
    r.lineCap = .round
    let a = CABasicAnimation(keyPath: "strokeEnd")
    a.fromValue = 0
    a.toValue = 1
    a.duration = Model.uploadTime
    a.beginTime = start
    a.fillMode = .both
    r.add(a, forKey: "up")
    addSublayer(r)
    ring = r
  }
}

/// A block of a dense level: its colours at once, then photos dissolving in.
final class PageLayer: Still {
  let page: Page
  private let colors = Still()
  private let gaps = Still()
  private let photo = Still()
  private var marked: [Int: Still] = [:]

  init(_ p: Page, gapMask: CGImage?, scale: CGFloat) {
    page = p
    super.init()
    let size = CGSize(width: Double(p.width) / scale, height: Double(p.height) / scale)
    bounds = CGRect(origin: .zero, size: size)
    anchorPoint = .zero
    colors.contents = p.tiny
    colors.magnificationFilter = .nearest
    colors.frame = bounds
    addSublayer(colors)
    if let m = gapMask {
      gaps.contents = m
      gaps.contentsRect = CGRect(x: 0, y: 0, width: 1, height: min(1, Double(p.height) / Double(m.height)))
      gaps.frame = bounds
      addSublayer(gaps)
    }
    photo.frame = bounds
    photo.contentsGravity = .topLeft
    photo.contentsScale = scale
    photo.isOpaque = true
    photo.isHidden = true
    addSublayer(photo)
  }

  override init(layer: Any) {
    page = (layer as! PageLayer).page
    super.init(layer: layer)
  }

  required init?(coder: NSCoder) { fatalError() }

  var hasPhoto: Bool { !photo.isHidden }

  func show(_ s: IOSurface, instant: Bool) {
    if instant && photo.isHidden {
      photo.isHidden = false
      photo.contents = s
      return
    }
    let a = CATransition()
    a.type = .fade
    a.duration = Pages.fade
    if photo.isHidden {
      photo.isHidden = false
      photo.contents = s
      photo.add(fadeIn(from: 0, Pages.fade), forKey: "in")
    } else {
      photo.contents = s
      photo.add(a, forKey: "fade")
    }
  }

  /// Selected cells, and the one open in the viewer, are covered on top of the page.
  func mark(_ chosen: Set<Int>, hidden: Int, _ look: Look) {
    if chosen.isEmpty && hidden < 0 && marked.isEmpty { return }
    for i in page.first..<page.until {
      let u = page.g.lib.uid(i)
      let on = chosen.contains(u) || u == hidden
      if on, marked[i] == nil {
        let l = Still()
        let r = page.rect(i)
        l.frame = CGRect(x: r.minX / look.scale, y: r.minY / look.scale, width: r.width / look.scale, height: r.height / look.scale)
        if u == hidden {
          l.backgroundColor = look.surface.cgColor
        } else {
          l.backgroundColor = look.accent.withAlphaComponent(0.42).cgColor
          l.borderColor = look.accent.cgColor
          l.borderWidth = min(2, l.frame.width * 0.1)
        }
        addSublayer(l)
        marked[i] = l
      } else if !on, let l = marked.removeValue(forKey: i) {
        l.removeFromSuperlayer()
      }
    }
  }
}

/// A date on the first photo of its day, month or year.
final class LabelLayer: Still {
  private(set) var mark = -1

  func set(_ g: GridLayout, _ k: Int, _ look: Look) {
    mark = k
    let i = g.marks[k], lib = g.lib, c = Day.civil(Int(lib.day[i]))
    anchorPoint = .zero
    if g.group != .day {
      // A light chip in a column down the edge: the month to read, the year to place it.
      let font = UIFont.systemFont(ofSize: 17, weight: .semibold)
      let t = NSMutableAttributedString(string: g.group == .year ? "\(c.y)" : Day.shortMonths[c.m - 1], attributes: [.font: font, .foregroundColor: UIColor(white: 0.06, alpha: 1)])
      if g.group == .month { t.append(NSAttributedString(string: " \(c.y)", attributes: [.font: UIFont.systemFont(ofSize: 17, weight: .regular), .foregroundColor: UIColor(white: 0.42, alpha: 1)])) }
      let ts = t.size()
      let size = CGSize(width: ceil(ts.width) + 18, height: 29)
      contents = Marks.image("month\(t.string)", size, look.scale) { _ in
        UIColor(white: 1, alpha: 0.94).setFill()
        UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 9).fill()
        UIColor(white: 0, alpha: 0.16).setStroke()
        let edge = UIBezierPath(roundedRect: CGRect(x: 0.25, y: 0.25, width: size.width - 0.5, height: size.height - 0.5), cornerRadius: 9)
        edge.lineWidth = 0.5
        edge.stroke()
        t.draw(at: CGPoint(x: 9, y: (size.height - ts.height) / 2))
      }
      bounds = CGRect(origin: .zero, size: size)
      return
    }
    let text: String = switch g.group {
    case .day: "\(c.d) \(Day.shortMonths[c.m - 1])" + (c.y == Day.civil(Day.today).y ? "" : " \(c.y)")
    case .month, .year: "\(c.y)"
    }
    let pt: CGFloat = switch g.group { case .day: g.cell > 110 ? 14 : 12.5; default: 15 }
    let t = NSAttributedString(string: text, attributes: [.font: UIFont.systemFont(ofSize: pt, weight: .bold), .foregroundColor: UIColor.white])
    let ts = t.size()
    let size = CGSize(width: ceil(ts.width) + 14, height: ceil(ts.height) + 6)
    contents = Marks.image("m\(text)|\(pt)", size, look.scale) { x in
      let p = UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: size.height / 2)
      UIColor(white: 0.05, alpha: 0.86).setFill()
      p.fill()
      UIColor(white: 1, alpha: 0.55).setStroke()
      let q = UIBezierPath(roundedRect: CGRect(x: 0.5, y: 0.5, width: size.width - 1, height: size.height - 1), cornerRadius: size.height / 2)
      q.lineWidth = 1
      q.stroke()
      t.draw(at: CGPoint(x: 7, y: 3))
    }
    bounds = CGRect(origin: .zero, size: size)
    anchorPoint = .zero
  }
}

/// A section heading, drawn once as a picture.
final class HeadLayer: Still {
  var section = -1
  private let ring = Still()
  private var ringOn = false

  func set(_ g: GridLayout, _ s: Int, _ look: Look) {
    section = s
    let lib = g.lib, i = g.starts[s], n = g.end(s) - i
    var title = "", sub = ""
    switch g.group {
    case .day:
      title = Day.long(Int(lib.day[i]))
      var places: [String] = []
      for k in i..<min(i + 60, g.end(s)) {
        if let c = lib.fx(k).city, !places.contains(c) {
          places.append(c)
          if places.count == 2 { break }
        }
      }
      sub = places.joined(separator: " · ")
    case .month:
      title = Day.month(Int(lib.month[i]))
      sub = n.formatted()
    case .year:
      title = "\(lib.month[i] / 12)"
      sub = n.formatted()
    }
    let size = CGSize(width: g.width, height: g.header)
    let pt: CGFloat = switch g.group { case .day: 18; case .month: 25; case .year: g.gaps ? 34 : 48 }
    let f = UIGraphicsImageRendererFormat()
    f.scale = look.scale
    f.preferredRange = .standard
    let font = UIFont.systemFont(ofSize: pt, weight: .bold)
    let subFont = UIFont.systemFont(ofSize: 13, weight: .medium)
    let t = NSAttributedString(string: title, attributes: [.font: font, .foregroundColor: look.ink, .kern: -0.2])
    let u = NSAttributedString(string: sub, attributes: [.font: subFont, .foregroundColor: look.ink.withAlphaComponent(0.55)])
    let base = g.header - (g.gaps ? 12 : 13)
    contents = UIGraphicsImageRenderer(size: size, format: f).image { _ in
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
  }

  func mark(_ g: GridLayout, _ chosen: Set<Int>, _ look: Look) {
    if chosen.isEmpty {
      if ringOn {
        ring.removeFromSuperlayer()
        ringOn = false
      }
      return
    }
    let all = (g.starts[section]..<g.end(section)).allSatisfy { chosen.contains(g.lib.uid($0)) }
    ring.frame = CGRect(x: g.rtl ? 14 : g.width - 38, y: g.header - 32, width: 24, height: 24)
    ring.contents = all ? Marks.check(look.accent, look.scale) : Marks.image("r\(look.ink)", CGSize(width: 24, height: 24), look.scale) { c in
      c.setStrokeColor(look.ink.withAlphaComponent(0.35).cgColor)
      c.setLineWidth(1.8)
      c.strokeEllipse(in: CGRect(x: 2, y: 2, width: 20, height: 20))
    }
    if !ringOn {
      addSublayer(ring)
      ringOn = true
    }
  }
}
