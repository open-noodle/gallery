import CoreGraphics
import CoreModel
import CoreText
import Foundation

/// A picture that lenses and stickers are made of: shapes on a small canvas whose y goes down.
struct LensPicture: Sendable {
  struct Shape: Sendable {
    /// Never changed once it is made.
    nonisolated(unsafe) let path: CGPath
    let color: CGColor
    /// Nil fills it.
    var line: (width: Double, cap: CGLineCap, join: CGLineJoin)?
  }

  let width: Double, height: Double
  let shapes: [Shape]

  /// `width height|f rrggbbaa path|s rrggbbaa width cap join path`
  init?(_ text: String) {
    var parts = text.split(separator: "|")[...]
    let size = parts.popFirst()?.split(separator: " ").compactMap { Double($0) } ?? []
    guard size.count == 2 else { return nil }
    (width, height) = (size[0], size[1])
    shapes = parts.compactMap { part in
      var words = part.split(separator: " ")[...]
      guard let kind = words.popFirst(), let color = words.popFirst().flatMap({ Self.color($0) }) else { return nil }
      if kind == "f" { return Shape(path: Self.path(words), color: color) }
      guard let width = words.popFirst().flatMap({ Double($0) }), let cap = words.popFirst(), let join = words.popFirst() else { return nil }
      return Shape(path: Self.path(words), color: color, line: (width, cap == "round" ? .round : .butt, join == "round" ? .round : .miter))
    }
  }

  private static func color(_ hex: Substring) -> CGColor? {
    guard let v = UInt32(hex, radix: 16) else { return nil }
    func part(_ shift: UInt32) -> Double { Double(v >> shift & 255) / 255 }
    return CGColor(srgbRed: part(24), green: part(16), blue: part(8), alpha: part(0))
  }

  private static func path(_ words: ArraySlice<Substring>) -> CGPath {
    let path = CGMutablePath()
    var words = words
    func next() -> CGPoint { CGPoint(x: words.popFirst().flatMap { Double($0) } ?? 0, y: words.popFirst().flatMap { Double($0) } ?? 0) }
    while let command = words.popFirst() {
      switch command {
      case "M": path.move(to: next())
      case "L": path.addLine(to: next())
      case "C":
        let first = next(), second = next(), end = next()
        path.addCurve(to: end, control1: first, control2: second)
      default: path.closeSubpath()
      }
    }
    return path.copy() ?? path
  }

  static let all: [LensArt: LensPicture] = LensArt.allCases.reduce(into: [:]) { $0[$1] = LensPicture($1.shapes) }

  /// Around a place, `across` wide.
  func draw(_ context: CGContext, _ x: Double, _ y: Double, across: Double, turn: Double = 0, squeeze: Double = 1) {
    context.saveGState()
    context.translateBy(x: x, y: y)
    context.scaleBy(x: squeeze, y: 1)
    context.rotate(by: turn)
    context.scaleBy(x: across / width, y: across / width)
    context.translateBy(x: -width / 2, y: -height / 2)
    // What is outside of it is not drawn on the web either.
    context.clip(to: CGRect(x: 0, y: 0, width: width, height: height))
    for shape in shapes {
      context.addPath(shape.path)
      if let line = shape.line {
        context.setStrokeColor(shape.color)
        context.setLineWidth(line.width)
        context.setLineCap(line.cap)
        context.setLineJoin(line.join)
        // Core Graphics would make points longer than SVG does.
        context.setMiterLimit(4)
        context.strokePath()
      } else {
        context.setFillColor(shape.color)
        context.fillPath()
      }
    }
    context.restoreGState()
  }
}

extension MarkupDrawing {
  private static func inked(_ hex: String, _ opacity: Double = 1) -> CGColor {
    let c = MarkupColor.parts(hex)
    return CGColor(srgbRed: c.red / 255, green: c.green / 255, blue: c.blue / 255, alpha: opacity)
  }

  /// Draws as one picture that is let through by so much.
  private static func through(_ opacity: Double, _ context: CGContext, _ draw: () -> Void) {
    context.saveGState()
    if opacity < 100 {
      context.setAlpha(opacity / 100)
      context.beginTransparencyLayer(auxiliaryInfo: nil)
    }
    draw()
    if opacity < 100 { context.endTransparencyLayer() }
    context.restoreGState()
  }

  /// In the units of the view, on the untouched photo.
  private static func onPhoto(_ view: MarkupView, _ context: CGContext, _ draw: () -> Void) {
    context.saveGState()
    let m = view.photoToFrame
    context.concatenate(CGAffineTransform(a: m[0], b: m[1], c: m[2], d: m[3], tx: m[4], ty: m[5]))
    draw()
    context.restoreGState()
  }

  // MARK: Moods

  /// What the lenses do to the whole photo, under every mark: each lens once, however many faces have it.
  static func moods(_ marks: [MarkupMark], _ view: MarkupView, _ layer: Layer, _ context: CGContext) {
    var drawn: Set<LensId> = []
    for mark in marks {
      guard let id = mark.lens, let mood = id.lens.mood, drawn.insert(id).inserted else { continue }
      let whole = CGRect(x: 0, y: 0, width: view.width, height: view.height), part = mark.opacity / 100
      onPhoto(view, context) {
        if layer == .highlight {
          guard let tint = mood.tint else { return }
          context.setBlendMode(.multiply)
          context.setFillColor(inked(tint, part))
          context.fill(whole)
          return
        }
        if let haze = mood.haze {
          context.setFillColor(inked(haze, mood.hazeOpacity * part))
          context.fill(whole)
        }
        if mood.hasBlinds { through(mark.opacity, context) { blinds(view, context) } }
        if mood.grain > 0 { grain(view, mood.grain * part, context) }
        if mood.hasScratches { scratches(view, part, context) }
      }
    }
  }

  /// Bars of light, softer at their edges, with the darker frame of the window between them.
  private static func blinds(_ view: MarkupView, _ context: CGContext) {
    let step = max(view.width, view.height) / 13, light = { (alpha: Double) in inked("#ffb77a", alpha) }
    guard let bar = CGGradient(
      colorsSpace: CGColorSpace(name: CGColorSpace.sRGB), colors: [light(0), light(0.5), light(0.5), light(0)] as CFArray, locations: [0.08, 0.24, 0.62, 0.78])
    else { return }
    context.saveGState()
    context.translateBy(x: view.width / 2, y: view.height / 2)
    context.rotate(by: -0.06)
    let left = -view.width * 0.62, reach = view.width * 1.24
    context.clip(to: [(0, 0.2), (0.22, 0.4), (0.64, 0.36)].map { from, share in
      CGRect(x: left + from * reach, y: -view.height, width: share * reach, height: view.height * 2)
    })
    var y = -view.height * 0.7
    while y < view.height * 0.7 {
      context.drawLinearGradient(bar, start: CGPoint(x: 0, y: y), end: CGPoint(x: 0, y: y + step), options: [])
      y += step
    }
    context.restoreGState()
  }

  /// Few steps, repeated: noise would otherwise make a picture too large to send.
  private static let grainTile: CGImage? = {
    let size = 128
    guard let context = CGContext(
      data: nil, width: size, height: size, bitsPerComponent: 8, bytesPerRow: size * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue), let data = context.data
    else { return nil }
    let pixels = data.assumingMemoryBound(to: UInt8.self)
    for i in 0..<(size * size) {
      let alpha: UInt8 = [0, 128, 255][Int(lensChance(i, 22) * 3)], value = lensChance(i, 21) > 0.5 ? alpha : 0
      (pixels[i * 4], pixels[i * 4 + 1], pixels[i * 4 + 2], pixels[i * 4 + 3]) = (value, value, value, alpha)
    }
    return context.makeImage()
  }()

  private static func grain(_ view: MarkupView, _ opacity: Double, _ context: CGContext) {
    guard let grainTile else { return }
    let m = context.ctm, scale = max(hypot(m.a, m.b), 1e-6)
    // Whole pixels, or it would be washed out.
    let cell = max((max(view.width, view.height) * scale / 1500).rounded(), 1), side = Double(grainTile.width) * cell / scale
    context.saveGState()
    context.clip(to: CGRect(x: 0, y: 0, width: view.width, height: view.height))
    context.setAlpha(opacity)
    context.interpolationQuality = .none
    context.draw(grainTile, in: CGRect(x: 0, y: 0, width: side, height: side), byTiling: true)
    context.restoreGState()
  }

  private static func scratches(_ view: MarkupView, _ opacity: Double, _ context: CGContext) {
    context.setLineCap(.round)
    for i in 0..<26 {
      let x = lensChance(i, 11) * view.width, y = lensChance(i, 12) * view.height
      let length = view.width * (0.004 + pow(lensChance(i, 13), 3) * 0.035), angle = lensChance(i, 14) * 2 * .pi
      context.setStrokeColor(inked("#fffaf0", (0.45 + lensChance(i, 15) * 0.5) * opacity))
      context.setLineWidth(view.width * (0.0012 + lensChance(i, 16) * 0.0018))
      context.move(to: CGPoint(x: x, y: y))
      context.addQuadCurve(
        to: CGPoint(x: x + cos(angle) * length, y: y + sin(angle) * length),
        control: CGPoint(x: x + cos(angle + 0.6) * length * 0.6, y: y + sin(angle + 0.6) * length * 0.6))
      context.strokePath()
    }
  }

  // MARK: One face

  static func lens(_ mark: MarkupMark, _ view: MarkupView, _ layer: Layer, _ context: CGContext) {
    guard let lens = mark.lens?.lens else { return }
    let face = LensFace(mark, view)
    if layer == .highlight, !lens.hasBlush { return }
    through(mark.opacity, context) {
      onPhoto(view, context) {
        let c = face.cosine * face.size, s = face.sine * face.size
        context.concatenate(CGAffineTransform(a: c, b: s, c: -s, d: c, tx: face.x, ty: face.y))
        if lens.hasBlush { blush(layer, context) }
        if layer == .highlight { return }
        if let picture = lens.spots.flatMap({ LensPicture.all[$0] }) {
          for (i, spot) in LensSpot.all.enumerated() {
            // Narrower towards the side of the face, as if they were painted on it.
            let squeeze = max(0.12, 1 - (spot.x / 1.25) * (spot.x / 1.25)).squareRoot()
            picture.draw(context, spot.x, spot.y, across: 0.36 * spot.size, turn: (lensChance(i, 9) - 0.5) * 0.9, squeeze: squeeze)
          }
        }
        for part in lens.parts { LensPicture.all[part.art]?.draw(context, part.x, part.y, across: part.width, turn: part.turn) }
      }
      if layer == .ink { below(mark, lens, face, view, context) }
    }
  }

  private static func blush(_ layer: Layer, _ context: CGContext) {
    if layer == .ink {
      context.setFillColor(inked("#7a3b24", 0.5))
      for i in 0..<26 {
        context.addEllipse(in: CGRect(x: (lensChance(i, 7) - 0.5) * 2 - 0.018, y: 0.4 + lensChance(i, 8) * 0.42 - 0.018, width: 0.036, height: 0.036))
      }
      context.fillPath()
      return
    }
    guard let cheek = CGGradient(
      colorsSpace: CGColorSpace(name: CGColorSpace.sRGB), colors: [inked("#ff8a8a", 0.6), inked("#ff8a8a", 0)] as CFArray, locations: [0, 1])
    else { return }
    for x in [-0.78, 0.78] {
      let middle = CGPoint(x: x, y: 0.62)
      context.drawRadialGradient(cheek, startCenter: middle, startRadius: 0, endCenter: middle, endRadius: 0.62, options: [])
    }
  }

  private static func below(_ mark: MarkupMark, _ lens: Lens, _ face: LensFace, _ view: MarkupView, _ context: CGContext) {
    guard lens.hasText || lens.below != nil else { return }
    let at = face.below(view)
    context.saveGState()
    context.translateBy(x: at.place.x, y: at.place.y)
    context.rotate(by: at.angle)
    if let picture = lens.below.flatMap({ LensPicture.all[$0] }) {
      picture.draw(context, 0, 0, across: at.size * 0.16)
    } else {
      stamp(mark.text ?? "", at.size, context)
    }
    context.restoreGState()
  }

  private static func stamp(_ text: String, _ size: Double, _ context: CGContext) {
    let font = CTFontCreateWithName("AvenirNextCondensed-DemiBold" as CFString, size * 0.12, nil)
    let attributes: [CFString: Any] = [kCTFontAttributeName: font, kCTForegroundColorFromContextAttributeName: true]
    let line = CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, text as CFString, attributes as CFDictionary)!)
    var ascent: CGFloat = 0, descent: CGFloat = 0
    let across = CTLineGetTypographicBounds(line, &ascent, &descent, nil)
    context.setLineJoin(.round)
    context.setLineWidth(size * 0.012)
    context.setStrokeColor(CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 0.25))
    context.setFillColor(CGColor(srgbRed: 1, green: 1, blue: 1, alpha: 1))
    // Letters stand on a line whose y goes up.
    context.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
    for mode in [CGTextDrawingMode.stroke, .fill] {
      context.setTextDrawingMode(mode)
      context.textPosition = CGPoint(x: -across / 2, y: (ascent - descent) / 2)
      CTLineDraw(line, context)
    }
    context.setTextDrawingMode(.fill)
  }

  // MARK: Pictures of a lens

  /// A face with a lens on it, to choose from: how many times the distance between the eyes is shown, and how far down they
  /// are, as hats need the room.
  private static let shownReach = 4.8, eyesAt = 0.56

  /// `side` pixels wide. Without a photo it is the lens alone; nil `lens` is the face alone.
  public static func sample(_ lens: LensId?, on photo: CGImage?, eyes: [Double]?, text: String, side: Int) -> CGImage? {
    let space = CGColorSpace(name: CGColorSpace.sRGB)!, size = Double(side), half = 0.5 / shownReach
    guard let context = CGContext(
      data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: space,
      bitmapInfo: (photo == nil ? CGImageAlphaInfo.premultipliedLast : .noneSkipLast).rawValue)
    else { return nil }
    var points = [0.5 - half, eyesAt, 0.5 + half, eyesAt]
    if let photo {
      let width = Double(photo.width), height = Double(photo.height)
      var part = min(width, height), left = (width - part) / 2, top = (height - part) / 2
      if let eyes, eyes.count >= 4 {
        let x = [eyes[0] * width, eyes[2] * width], y = [eyes[1] * height, eyes[3] * height]
        part = min(hypot(x[1] - x[0], y[1] - y[0]) * shownReach, width, height)
        left = min(max((x[0] + x[1] - part) / 2, 0), width - part)
        top = min(max((y[0] + y[1]) / 2 - part * eyesAt, 0), height - part)
        points = [(x[0] - left) / part, (y[0] - top) / part, (x[1] - left) / part, (y[1] - top) / part]
      }
      let scale = size / part
      context.interpolationQuality = .high
      context.draw(photo, in: CGRect(x: -left * scale, y: size - (height - top) * scale, width: width * scale, height: height * scale))
    }
    guard let lens else { return context.makeImage() }
    let mark = MarkupMark(.lens, points: points, text: text, lens: lens), view = MarkupView(width: size, height: size)
    if photo != nil { bend(context, LensBend.all(mark, view), 0) }
    context.translateBy(x: 0, y: size)
    context.scaleBy(x: 1, y: -1)
    if photo == nil { draw([mark], canvas(view), .ink, in: context) } else { lay([mark], canvas(view), in: context) }
    return context.makeImage()
  }
}
