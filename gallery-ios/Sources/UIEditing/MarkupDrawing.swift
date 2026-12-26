import CoreGraphics
import CoreModel
import CoreText
import Foundation

/// Draws what is marked on a photo, as `drawMarks` in `web/src/lib/gallery/edit/markup.ts` does, so that a drawing looks the
/// same wherever it was made.
public enum MarkupDrawing {
  /// `highlight` darkens what is under it, like a real highlighter, so that writing stays readable; `ink` lies on it.
  public enum Layer { case highlight, ink }

  /// What only darkens cannot be seen on a dark photo, so a highlighter also leaves this much of its colour as ink.
  private static let highlighterInk = 0.5

  public static func canvas(_ view: MarkupView) -> MarkupCanvas {
    MarkupCanvas(view) { text, font, size in CTLineGetTypographicBounds(line(text, font, size), nil, nil, nil) } measureSticker: { emoji, size in
      let ink = ink(line(emoji, .plain, size))
      return (ink.width, ink.height)
    } measurePicture: { id in
      StickerPictures.shared[id].map { (Double($0.width), Double($0.height)) } ?? (1, 1)
    }
  }

  // MARK: Pictures

  public static func picture(_ marks: [MarkupMark], _ view: MarkupView, _ layer: Layer, _ longest: Double) -> CGImage? {
    let scale = longest / max(view.width, view.height)
    let width = max(Int((view.width * scale).rounded()), 1), height = max(Int((view.height * scale).rounded()), 1)
    guard let context = CGContext(
      data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    down(context)
    let m = view.photoMatrix(across: Double(width))
    context.concatenate(CGAffineTransform(a: m[0], b: m[1], c: m[2], d: m[3], tx: m[4], ty: m[5]))
    draw(marks, canvas(view), layer, in: context)
    return context.makeImage()
  }

  /// Makes y go down, as everywhere in the drawing.
  private static func down(_ context: CGContext) {
    context.translateBy(x: 0, y: Double(context.height))
    context.scaleBy(x: 1, y: -1)
  }

  /// Everything on a straightened and coloured photo before its crop, mirroring and turns, as the server lays it: lenses bend it,
  /// magnifiers show that, the highlighter darkens that, and the ink lies on top.
  public static func lay(_ marks: [MarkupMark], on photo: CGImage, degrees: Double, turn: Turn) -> CGImage? {
    guard let context = PhotoCanvas.canvas(photo, photo.width, photo.height) else { return nil }
    let width = Double(photo.width), height = Double(photo.height)
    context.draw(photo, in: CGRect(x: 0, y: 0, width: width, height: height))
    bend(context, bends(marks, width: width, height: height), degrees)
    magnify(context, loupes(marks, width: width, height: height), degrees)
    down(context)
    // The frame that is drawn in is mirrored already.
    if turn.mirrored {
      context.translateBy(x: width, y: 0)
      context.scaleBy(x: -1, y: 1)
    }
    lay(marks, canvas(MarkupView(width: width, height: height, degrees: degrees, turn: turn)), in: context)
    return context.makeImage()
  }

  /// Both layers over what a context has already, whose y goes down.
  public static func lay(_ marks: [MarkupMark], _ canvas: MarkupCanvas, in context: CGContext) {
    context.saveGState()
    context.setBlendMode(.multiply)
    context.beginTransparencyLayer(auxiliaryInfo: nil)
    draw(marks, canvas, .highlight, in: context)
    context.endTransparencyLayer()
    context.restoreGState()
    draw(marks, canvas, .ink, in: context)
  }

  // MARK: Lenses and magnifiers

  public static func bends(_ marks: [MarkupMark], width: Double, height: Double) -> [LensBend] {
    let view = MarkupView(width: width, height: height)
    return marks.flatMap { LensBend.all($0, view) }
  }

  static func bend(_ context: CGContext, _ bends: [LensBend], _ degrees: Double) {
    guard !bends.isEmpty, let data = context.data else { return }
    LensBend.bend(
      data.assumingMemoryBound(to: UInt8.self), bytesPerRow: context.bytesPerRow, width: context.width, height: context.height, bends,
      degrees: degrees)
  }

  public static func loupes(_ marks: [MarkupMark], width: Double, height: Double) -> [Loupe] {
    marks.compactMap { Loupe($0, width: width, height: height) }
  }

  /// With what the lenses bend, and then what the magnifiers show.
  public static func magnified(_ photo: CGImage, _ bends: [LensBend], _ loupes: [Loupe], degrees: Double) -> CGImage? {
    guard let context = PhotoCanvas.canvas(photo, photo.width, photo.height) else { return nil }
    context.draw(photo, in: CGRect(x: 0, y: 0, width: photo.width, height: photo.height))
    bend(context, bends, degrees)
    magnify(context, loupes, degrees)
    return context.makeImage()
  }

  private static func magnify(_ context: CGContext, _ loupes: [Loupe], _ degrees: Double) {
    guard !loupes.isEmpty, let data = context.data else { return }
    Loupe.magnify(
      data.assumingMemoryBound(to: UInt8.self), bytesPerRow: context.bytesPerRow, width: context.width, height: context.height, loupes,
      degrees: degrees)
  }

  // MARK: Marks

  /// One layer of the marks, in the units of the frame, on a context whose y goes down.
  public static func draw(_ marks: [MarkupMark], _ canvas: MarkupCanvas, _ layer: Layer, in context: CGContext) {
    moods(marks, canvas.view, layer, context)
    for mark in marks {
      if mark.kind == .lens {
        lens(mark, canvas.view, layer, context)
      } else if mark.kind == .highlighter, layer == .ink {
        var faint = mark
        faint.opacity *= highlighterInk
        draw(faint, canvas, layer, context)
      } else if (mark.kind == .highlighter) == (layer == .highlight) {
        draw(mark, canvas, layer, context)
      }
    }
  }

  private static func draw(_ mark: MarkupMark, _ canvas: MarkupCanvas, _ layer: Layer, _ context: CGContext) {
    let view = canvas.view, unit = view.unit, line = max(mark.width * unit, 0.5), color = color(mark.color)
    context.saveGState()
    defer { context.restoreGState() }
    context.setAlpha(mark.opacity / 100)
    context.setStrokeColor(color)
    context.setFillColor(color)
    context.setLineWidth(line)
    context.setLineCap(.round)
    context.setLineJoin(.round)

    if mark.kind.isLine {
      let points = MarkupMark.places(mark.points).map { point(view.toFrame($0)) }
      guard !points.isEmpty else { return }
      if mark.kind == .highlighter {
        // One stroke over another gets darker, as on paper.
        context.setBlendMode(layer == .highlight ? .multiply : .normal)
        context.setLineCap(points.count == 1 ? .square : .butt)
      }
      if mark.kind == .arrow, points.count > 1 {
        let from = points[0], to = points[1], angle = atan2(to.y - from.y, to.x - from.x), head = max(line * 3.4, 9 * unit)
        context.move(to: from)
        context.addLine(to: to)
        for side in [-0.55, 0.55] {
          context.move(to: to)
          context.addLine(to: CGPoint(x: to.x - head * cos(angle + side), y: to.y - head * sin(angle + side)))
        }
        context.strokePath()
      } else if mark.kind == .pencil {
        // Four thin lines that wander a little apart look like graphite.
        for layer in 0..<4 {
          let l = Double(layer)
          context.setAlpha(mark.opacity / 100 * 0.42)
          context.setLineWidth(line * (0.7 - l * 0.1))
          trace(points.enumerated().map { i, p in
            CGPoint(x: p.x + sin(Double(i) * 12.9 + l * 78) * line * 0.22, y: p.y + cos(Double(i) * 7.7 + l * 37) * line * 0.22)
          }, context)
        }
      } else {
        trace(points, context)
      }
      return
    }

    let box = canvas.box(mark)
    var width = box.width, height = box.height
    context.translateBy(x: box.x + width / 2, y: box.y + height / 2)
    if mark.kind.isUpright {
      context.rotate(by: -Double(view.rotation) * .pi / 180)
      if view.isSideways { (width, height) = (height, width) }
    }
    switch mark.kind {
    case .text: text(mark, canvas, context)
    case .picture:
      guard let picture = mark.picture.flatMap({ StickerPictures.shared[$0] }) else { return }
      context.interpolationQuality = .high
      context.scaleBy(x: 1, y: -1)
      context.draw(picture, in: CGRect(x: -width / 2, y: -height / 2, width: width, height: height))
    // Only its ring: what it shows is worked out from the pixels of the photo.
    case .magnifier: context.strokeEllipse(in: CGRect(x: -width / 2, y: -width / 2, width: width, height: width))
    case .signature:
      for stroke in mark.strokes ?? [] {
        trace(MarkupMark.places(stroke).map { CGPoint(x: ($0.x - 0.5) * width, y: ($0.y - 0.5) * height) }, context)
      }
    default:
      guard let outline = outline(mark.kind, width, height, line) else { return }
      if mark.filled {
        context.addPath(outline)
        context.fillPath()
      }
      context.addPath(outline)
      context.strokePath()
    }
  }

  /// A smooth line through places.
  private static func trace(_ points: [CGPoint], _ context: CGContext) {
    guard let first = points.first, let last = points.last else { return }
    context.move(to: first)
    // A dot: a line without a length is not drawn.
    if points.count == 1 { context.addLine(to: CGPoint(x: first.x + 0.01, y: first.y)) }
    for i in points.indices.dropFirst().dropLast() {
      let p = points[i], next = points[i + 1]
      context.addQuadCurve(to: CGPoint(x: (p.x + next.x) / 2, y: (p.y + next.y) / 2), control: p)
    }
    context.addLine(to: last)
    context.strokePath()
  }

  /// Around the middle.
  private static func outline(_ kind: MarkupKind, _ width: Double, _ height: Double, _ line: Double) -> CGPath? {
    let left = -width / 2, top = -height / 2, whole = CGRect(x: left, y: top, width: width, height: height)
    let path = CGMutablePath()
    switch kind {
    case .box: rounded(path, whole, min(line, width / 4, height / 4))
    case .oval: path.addEllipse(in: whole)
    case .star:
      for i in 0..<10 {
        let reach = i % 2 == 0 ? 0.5 : 0.21, angle = Double(i) * .pi / 5 - .pi / 2
        let p = CGPoint(x: cos(angle) * reach * width, y: sin(angle) * reach * height)
        if i == 0 { path.move(to: p) } else { path.addLine(to: p) }
      }
      path.closeSubpath()
    case .bubble:
      let right = left + width, bottom = top + height * 0.8, corner = min(width, height) * 0.24
      func at(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: x, y: y) }
      path.move(to: at(left + corner, top))
      path.addArc(tangent1End: at(right, top), tangent2End: at(right, bottom), radius: corner)
      path.addArc(tangent1End: at(right, bottom), tangent2End: at(left, bottom), radius: corner)
      path.addLine(to: at(left + width * 0.42, bottom))
      path.addLine(to: at(left + width * 0.16, top + height))
      path.addLine(to: at(left + width * 0.22, bottom))
      path.addArc(tangent1End: at(left, bottom), tangent2End: at(left, top), radius: corner)
      path.addArc(tangent1End: at(left, top), tangent2End: at(right, top), radius: corner)
      path.closeSubpath()
    default: return nil
    }
    return path
  }

  /// Core Graphics stops the app for corners that are larger than half a side.
  private static func rounded(_ path: CGMutablePath, _ box: CGRect, _ corner: Double) {
    let most = min(box.width, box.height) / 2
    path.addRoundedRect(in: box, cornerWidth: min(corner, most), cornerHeight: min(corner, most))
  }

  // MARK: Text

  private static func text(_ mark: MarkupMark, _ canvas: MarkupCanvas, _ context: CGContext) {
    let size = mark.width * canvas.view.unit
    if mark.isSticker {
      // The middle of the picture, not of its line, is where the sticker is.
      let made = line(mark.text ?? "", .plain, size), ink = Self.ink(made)
      context.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
      context.textPosition = CGPoint(x: -ink.midX, y: ink.midY)
      CTLineDraw(made, context)
      return
    }
    let (width, height) = canvas.textSize(mark)
    var ink = mark.color
    if mark.filled {
      let path = CGMutablePath()
      rounded(path, CGRect(x: -width / 2 - size * 0.35, y: -height / 2 - size * 0.1, width: width + size * 0.7, height: height + size * 0.2), size * 0.3)
      context.addPath(path)
      context.fillPath()
      ink = MarkupColor.isDark(mark.color) ? "#ffffff" : MarkupColor.black.hex
    }
    let lines = (mark.text ?? "").split(separator: "\n", omittingEmptySubsequences: false)
    for (i, words) in lines.enumerated() {
      let made = line(String(words), mark.font ?? .plain, size, color(ink))
      var ascent: CGFloat = 0, descent: CGFloat = 0
      let across = CTLineGetTypographicBounds(made, &ascent, &descent, nil)
      let middle = (Double(i) - Double(lines.count - 1) / 2) * size * MarkupCanvas.lineHeight
      // Letters stand on a line whose y goes up.
      context.textMatrix = CGAffineTransform(scaleX: 1, y: -1)
      context.textPosition = CGPoint(x: -across / 2, y: middle + (ascent - descent) / 2)
      CTLineDraw(made, context)
    }
  }

  private static func line(_ text: String, _ font: MarkupFont, _ size: Double, _ ink: CGColor? = nil) -> CTLine {
    var attributes: [CFString: Any] = [kCTFontAttributeName: Self.font(font, size)]
    if let ink { attributes[kCTForegroundColorAttributeName] = ink }
    return CTLineCreateWithAttributedString(CFAttributedStringCreate(nil, text as CFString, attributes as CFDictionary)!)
  }

  /// What a line covers, from where it starts; its y goes up.
  private static func ink(_ line: CTLine) -> CGRect {
    let runs = CTLineGetGlyphRuns(line) as? [CTRun] ?? []
    return runs.reduce(CGRect.null) { all, run in
      let count = CTRunGetGlyphCount(run)
      guard count > 0, let font = font(of: run) else { return all }
      var glyphs = [CGGlyph](repeating: 0, count: count), places = [CGPoint](repeating: .zero, count: count)
      var boxes = [CGRect](repeating: .zero, count: count)
      CTRunGetGlyphs(run, CFRange(), &glyphs)
      CTRunGetPositions(run, CFRange(), &places)
      CTFontGetBoundingRectsForGlyphs(font, .default, glyphs, &boxes, count)
      return zip(boxes, places).reduce(all) { $1.0.isEmpty ? $0 : $0.union($1.0.offsetBy(dx: $1.1.x, dy: $1.1.y)) }
    }
  }

  /// Whether this device has a picture for an emoji: one it lacks is an empty box, or falls apart into several.
  public static func hasPicture(_ emoji: String) -> Bool {
    let runs = CTLineGetGlyphRuns(line(emoji, .plain, 20)) as? [CTRun] ?? []
    guard runs.count == 1, let run = runs.first, CTRunGetGlyphCount(run) == 1, let font = font(of: run) else { return false }
    return CTFontCopyPostScriptName(font) as String == "AppleColorEmoji"
  }

  private static func font(of run: CTRun) -> CTFont? {
    guard let font = (CTRunGetAttributes(run) as NSDictionary)[kCTFontAttributeName] as? AnyObject, CFGetTypeID(font) == CTFontGetTypeID()
    else { return nil }
    return unsafeDowncast(font, to: CTFont.self)
  }

  /// The ones the web asks for on an Apple device. Letters a font does not have are taken from another one.
  public static func font(_ font: MarkupFont, _ size: Double) -> CTFont {
    let name = switch font {
    case .plain: "Helvetica-Bold"
    case .round: "ArialRoundedMTBold"
    case .serif: "Georgia-Bold"
    case .hand: "BradleyHandITCTT-Bold"
    case .typed: "CourierNewPS-BoldMT"
    }
    return (font == .plain ? CTFontCreateUIFontForLanguage(.emphasizedSystem, size, nil) : nil) ?? CTFontCreateWithName(name as CFString, size, nil)
  }

  private static func color(_ hex: String) -> CGColor {
    let c = MarkupColor.parts(hex)
    return CGColor(srgbRed: c.red / 255, green: c.green / 255, blue: c.blue / 255, alpha: 1)
  }

  private static func point(_ p: MarkupPoint) -> CGPoint { CGPoint(x: p.x, y: p.y) }
}
