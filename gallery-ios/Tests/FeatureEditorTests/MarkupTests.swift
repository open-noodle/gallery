import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import Testing
import UIDesign
@testable import UIEditing
@testable import FeatureEditor

/// The pictures of a drawing that the server lays on the photo, and the drawing on a photo of this device.
struct MarkupDrawingTests {
  static let blue = "#1d7afc"

  /// Red, green, blue and how solid it is (0 to 255), the colour not multiplied.
  static func pixel(_ image: CGImage, _ x: Double, _ y: Double) -> [Int] {
    let canvas = CGContext(
      data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    canvas.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    let p = canvas.data!.assumingMemoryBound(to: UInt8.self)
    let at = min(Int(y * Double(image.height)), image.height - 1) * canvas.bytesPerRow + min(Int(x * Double(image.width)), image.width - 1) * 4
    let solid = Int(p[at + 3])
    return (0..<3).map { solid == 0 ? 0 : Int((Double(p[at + $0]) * 255 / Double(solid)).rounded()) } + [solid]
  }

  /// The box around everything that is not see-through, as parts of the picture.
  static func covered(_ image: CGImage) -> CGRect {
    let w = image.width, h = image.height
    let canvas = CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    canvas.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
    let p = canvas.data!.assumingMemoryBound(to: UInt8.self)
    var box = CGRect.null
    for y in 0..<h { for x in 0..<w where p[y * canvas.bytesPerRow + x * 4 + 3] > 40 {
      box = box.union(CGRect(x: Double(x) / Double(w), y: Double(y) / Double(h), width: 1 / Double(w), height: 1 / Double(h)))
    } }
    return box
  }

  private func ink(_ marks: [MarkupMark], _ view: MarkupView = MarkupView(width: 400, height: 300), _ layer: MarkupDrawing.Layer = .ink) throws -> CGImage {
    try #require(MarkupDrawing.picture(marks, view, layer, 400))
  }

  private func near(_ a: [Int], _ b: [Int], _ slack: Int = 4) -> Bool { zip(a, b).allSatisfy { abs($0 - $1) <= slack } }

  @Test func aPenIsInkWhereItWasDrawn() throws {
    let pen = MarkupMark(.pen, points: [0.1, 0.2, 0.4, 0.2], color: Self.blue, width: 40)
    let made = try ink([pen])
    #expect(near(Self.pixel(made, 0.25, 0.2), [0x1d, 0x7a, 0xfc, 255]))
    #expect(Self.pixel(made, 0.25, 0.8)[3] == 0, "y goes down")
    #expect(Self.pixel(made, 0.8, 0.2)[3] == 0)
    #expect(try Self.covered(ink([pen], MarkupView(width: 400, height: 300), .highlight)).isNull)
    var faint = pen
    faint.opacity = 50
    #expect(abs(Self.pixel(try ink([faint]), 0.25, 0.2)[3] - 128) <= 2)
  }

  /// Darkens what is under it, and leaves a little of its colour on a dark photo.
  @Test func aHighlighterIsOnBothLayers() throws {
    let mark = MarkupMark(.highlighter, points: [0.1, 0.5, 0.9, 0.5], color: "#ffd23f", width: 60, opacity: 40)
    let dark = Self.pixel(try ink([mark], MarkupView(width: 400, height: 300), .highlight), 0.5, 0.5)
    let light = Self.pixel(try ink([mark]), 0.5, 0.5)
    #expect(abs(dark[3] - 102) <= 2 && abs(light[3] - 51) <= 2, "\(dark) \(light)")
  }

  /// Every kind is drawn, inside its box and the thickness of its lines.
  @Test(arguments: MarkupKind.allCases) func everyKindIsDrawnInItsPlace(_ kind: MarkupKind) throws {
    let places: [Double] = kind.isSized ? [0.5, 0.5] : kind == .lens ? [0.45, 0.4, 0.55, 0.4] : kind == .magnifier ? [0.5, 0.5, 0.6, 0.5] : [0.3, 0.3, 0.7, 0.7]
    let mark = MarkupMark(
      kind, points: places, width: kind == .text ? 80 : kind == .picture ? 300 : 10, text: kind == .text ? "Wedding" : nil, font: kind == .text ? .plain : nil,
      strokes: kind == .signature ? [[0, 0, 0.5, 1, 1, 0]] : nil,
      picture: kind == .picture ? "drawn" : nil, lens: kind == .lens ? .shades : nil)
    if kind == .picture { StickerPictures.shared.add(LensDrawingTests.png(40, 20), as: "drawn") }
    let view = MarkupView(width: 400, height: 300), covered = Self.covered(try ink([mark]))
    let box = MarkupDrawing.canvas(view).box(mark)
    let want = CGRect(x: box.x / 400, y: box.y / 300, width: box.width / 400, height: box.height / 300).insetBy(dx: -0.06, dy: -0.08)
    #expect(!covered.isNull && want.contains(covered), "\(covered) in \(want)")
    #expect(covered.width > 0.15 && covered.height > 0.05, "\(covered)")
  }

  /// A drawing keeps to the photo, and writing is upright once the photo is turned.
  @Test func writingIsUprightOnATurnedPhoto() throws {
    let text = MarkupMark(.text, points: [0.5, 0.5], width: 80, text: "Wedding", font: .plain)
    let level = Self.covered(try ink([text]))
    #expect(level.width * 400 > level.height * 300 * 2)
    let turned = Self.covered(try ink([text], MarkupView(width: 400, height: 300, degrees: 0, turn: Turn(quarterTurns: 1))))
    #expect(turned.height * 300 > turned.width * 400 * 2, "it stands on the photo that lies")
  }

  @Test func thePicturesAreAsLargeAsTheServerTakes() throws {
    let marks = [MarkupMark(.pen, points: [0.1, 0.1, 0.9, 0.9])], view = MarkupView(width: 6000, height: 3000)
    func size(_ data: Data) -> CGSize {
      let image = DeviceCopyTests.decoded(data).0
      return CGSize(width: image.width, height: image.height)
    }
    let made = try #require(MarkupDrawing.upload(marks, view, longest: 6000))
    #expect(made.marks == marks && made.highlight == nil)
    #expect(size(made.ink) == CGSize(width: 4096, height: 2048))
    #expect(try size(#require(MarkupDrawing.upload(marks, view, longest: 600)).ink) == CGSize(width: 600, height: 300), "no more than the photo has")
    let letters = made.ink.base64EncodedString().count
    let less = try #require(MarkupDrawing.upload(marks, view, longest: 6000, mostLetters: letters - 1))
    #expect(less.ink.base64EncodedString().count < letters && size(less.ink) == CGSize(width: 3072, height: 1536))
    let both = try #require(MarkupDrawing.upload([MarkupMark(.highlighter, points: [0.1, 0.1, 0.9, 0.9])], view, longest: 400))
    #expect(both.highlight != nil)
  }

  /// On a photo of this device it lies where the server would lay it: in the photo's own places, whatever the turns.
  @Test(arguments: [Turn.none, Turn(quarterTurns: 1), Turn(mirrored: true), Turn(quarterTurns: 3, mirrored: true)])
  func itIsLaidOnThePhotoBeforeItsTurns(_ turn: Turn) throws {
    let photo = AdjustPreviewTests.image([UInt8](repeating: 255, count: 400 * 300 * 4), 400, 300)
    let dot = MarkupMark(.pen, points: [0.25, 0.25], color: Self.blue, width: 60)
    let made = try #require(MarkupDrawing.lay([dot], on: photo, degrees: 0, turn: turn))
    #expect(near(Self.pixel(made, 0.25, 0.25), [0x1d, 0x7a, 0xfc, 255]))
    #expect([(0.75, 0.25), (0.25, 0.75), (0.75, 0.75)].allSatisfy { Self.pixel(made, $0.0, $0.1) == [255, 255, 255, 255] })
    // The photo is straightened before anything is drawn, and the mark follows the place it was drawn on.
    let place = MarkupView(width: 400, height: 300, degrees: 12).toFrame(MarkupPoint(0.25, 0.25))
    let tilted = try #require(MarkupDrawing.lay([dot], on: photo, degrees: 12, turn: turn))
    #expect(near(Self.pixel(tilted, place.x / 400, place.y / 300), [0x1d, 0x7a, 0xfc, 255]))
  }

  @Test func aHighlighterLeavesWritingReadable() throws {
    // Black on the left half, white on the right.
    var bytes: [UInt8] = []
    for _ in 0..<100 { for x in 0..<200 { bytes += (x < 100 ? [0, 0, 0] : [255, 255, 255]) + [255] } }
    let mark = MarkupMark(.highlighter, points: [0, 0.5, 1, 0.5], color: "#ffd23f", width: 300, opacity: 40)
    let made = try #require(MarkupDrawing.lay([mark], on: AdjustPreviewTests.image(bytes, 200, 100), degrees: 0, turn: .none))
    let black = Self.pixel(made, 0.25, 0.5), white = Self.pixel(made, 0.75, 0.5)
    #expect(black[0] < 70 && white[0] > 240 && white[2] < 200, "\(black) \(white)")
  }

  @Test func aMagnifierShowsThePhotoLarger() throws {
    // A white square in the middle of a black photo.
    var bytes: [UInt8] = []
    for y in 0..<100 { for x in 0..<100 { bytes += (abs(x - 50) < 6 && abs(y - 50) < 6 ? [255, 255, 255] : [0, 0, 0]) + [255] } }
    let photo = AdjustPreviewTests.image(bytes, 100, 100), mark = MarkupMark(.magnifier, points: [0.5, 0.5, 0.8, 0.5])
    let made = try #require(MarkupDrawing.lay([mark], on: photo, degrees: 0, turn: .none))
    #expect(Self.pixel(photo, 0.58, 0.5)[0] == 0 && Self.pixel(made, 0.58, 0.5)[0] > 200, "the square is wider in it")
    #expect(Self.pixel(made, 0.05, 0.05)[0] == 0)
  }

  /// Nothing odd that a server holds stops the app.
  @Test func oddMarksAreHarmless() throws {
    let odd = [
      MarkupMark(.pen, points: []), MarkupMark(.arrow, points: [0.5, 0.5]), MarkupMark(.box, points: [0.5, 0.5, 0.5, 0.5], width: 1000),
      MarkupMark(.bubble, points: [0.5, 0.5, 0.5, 0.9]), MarkupMark(.text, points: [0.5, 0.5], width: 60, text: "", filled: true),
      MarkupMark(.signature, points: [0.1, 0.1, 0.2, 0.2], strokes: [[], [0.5]]), MarkupMark(.magnifier, points: [0.5, 0.5]),
      MarkupMark(.star, points: [-4, -4, 5, 5], color: "nothing", opacity: 1),
    ]
    let photo = AdjustPreviewTests.image([UInt8](repeating: 255, count: 40 * 30 * 4), 40, 30)
    #expect(MarkupDrawing.lay(odd, on: photo, degrees: 45, turn: Turn(quarterTurns: 1, mirrored: true)) != nil)
    #expect(MarkupDrawing.upload(odd, MarkupView(width: 40, height: 30), longest: 40) != nil)
  }
}

/// The tab: what the server holds opens in it, and what is sent is what is seen.
@MainActor struct MarkupModelTests {
  typealias F = EditorFixtures
  static let pen = MarkupMark(.pen, points: [0.1, 0.1, 0.4, 0.4], color: "#1d7afc")
  static let words = MarkupMark(.text, points: [0.5, 0.5], width: 60, text: "Hi", font: .plain)

  func opened(_ marks: [MarkupMark] = [], unknown: Bool = false, _ flags: F.Flags = F.Flags(), _ change: (inout EditorServerFake.State) -> Void = { _ in })
    async -> (EditorModel, EditorServerFake, Toasts) {
    let server = EditorServerFake(F.asset())
    server.set {
      $0.support = AdjustSupport(looks: true, straighten: true)
      $0.markup = MarkupRead(marks, hasUnknown: unknown)
      change(&$0)
    }
    let (services, toasts) = F.services(server, flags)
    let model = EditorModel(services, id: F.photo)
    await model.load()
    return (model, server, toasts)
  }

  /// A line across the middle, as a finger draws it.
  private func draw(_ m: EditorModel) {
    let canvas = m.markupCanvas(400, 300)
    m.drawing.press(MarkupPoint(100, 150), canvas)
    for x in stride(from: 110.0, through: 300, by: 10) { m.drawing.drag(MarkupPoint(x, 150), canvas) }
    m.drawing.release()
  }

  @Test func whatIsDrawnOpensAndIsNoChange() async {
    let (m, _, _) = await opened([Self.pen])
    #expect(m.tools[.markup] == .available && m.markup.marks == [Self.pen] && !m.hasChanges && m.canReset)
    let (old, _, _) = await opened { $0.markup = nil }
    #expect(old.tools[.markup] == .hidden && old.phase == .ready, "a server that keeps no drawings")
  }

  @Test func aDrawingIsSentWithItsPictures() async throws {
    let (m, server, _) = await opened([Self.pen])
    m.drawing.choose(.highlighter)
    draw(m)
    #expect(m.markup.marks.count == 2 && m.hasChanges)
    #expect(await m.save())
    #expect(server.calls.last == "setMarkup 2" && !server.calls.contains { $0.hasPrefix("setAdjust") || $0.hasPrefix("setEdits") })
    let sent = try #require(server.state.withLock { $0.sentMarkup })
    #expect(sent.highlight != nil)
    #expect(DeviceCopyTests.decoded(sent.ink).0.width == 400, "as large as the photo")
    #expect(!m.hasChanges && m.markupBase.count == 2)
  }

  @Test func takingEverythingAwayRemovesIt() async {
    let (m, server, _) = await opened([Self.pen])
    m.markup.clear()
    #expect(m.hasChanges)
    m.markup.undo()
    #expect(!m.hasChanges)
    m.markup.redo()
    #expect(await m.save() && server.calls.last == "removeMarkup")
  }

  /// First, so that a colour or crop that comes after is rendered on the new drawing.
  @Test func itIsSentBeforeTheOthers() async {
    let (m, server, _) = await opened()
    draw(m)
    m.set(.exposure, 20)
    m.transform?.rotate(clockwise: true)
    #expect(await m.save())
    let sent = server.calls.filter { $0.hasPrefix("set") }.map { String($0.prefix { $0 != " " }) }
    #expect(sent == ["setMarkup", "setAdjust", "setEdits"])
  }

  /// Writing stands upright, so its picture is another one once the photo is turned or straightened.
  @Test func aTurnDrawsItAnew() async {
    let (m, server, _) = await opened([Self.words])
    m.transform?.rotate(clockwise: true)
    #expect(await m.save() && server.calls.contains("setMarkup 1"))
    let (n, straight, _) = await opened([Self.words])
    n.adjust.straighten = 4
    #expect(await n.save() && straight.calls.contains("setMarkup 1"))
    let (c, coloured, _) = await opened([Self.words])
    c.set(.exposure, 20)
    #expect(await c.save() && !coloured.calls.contains { $0.hasPrefix("setMarkup") }, "a colour does not")
    let (e, empty, _) = await opened()
    e.transform?.rotate(clockwise: true)
    #expect(await e.save() && !empty.calls.contains { $0.contains("Markup") }, "nor a photo without a drawing")
  }

  /// Sent back without a mark this app cannot draw, that mark would be gone.
  @Test func aDrawingOfANewerServerIsLeftAlone() async {
    let flags = F.Flags()
    flags.support.copies = true
    let (m, server, _) = await opened([Self.pen], unknown: true, flags)
    #expect(m.hasUnknownMarks && m.tools[.markup] == .hidden && !m.offersCopy)
    m.set(.exposure, 20)
    m.transform?.rotate(clockwise: true)
    #expect(await m.save() && !server.calls.contains { $0.contains("Markup") })
  }

  @Test func aCopyHasTheDrawing() async throws {
    let flags = F.Flags()
    flags.support.copies = true
    let (m, server, _) = await opened([Self.pen], unknown: false, flags)
    #expect(m.canSaveCopy, "also of a drawing that is saved already")
    #expect(await m.saveCopy())
    #expect(try #require(server.state.withLock { $0.sentMarkup }).marks == [Self.pen])
    let (n, other, _) = await opened([Self.pen], unknown: false, flags)
    n.markup.clear()
    n.set(.exposure, 10)
    #expect(await n.saveCopy() && other.state.withLock { $0.sentMarkup } == nil)
  }

  @Test func resetTakesItAwayToo() async {
    let (m, server, _) = await opened([Self.pen])
    m.reset()
    #expect(m.markup.marks.isEmpty && !m.canReset)
    #expect(await m.save() && server.calls.last == "removeMarkup")
  }

  @Test func aRefusalKeepsTheDrawing() async {
    let (m, server, toasts) = await opened()
    server.set { $0.refuse["setMarkup"] = .validation("Not today") }
    draw(m)
    #expect(await m.save() == false && m.hasChanges && !m.isSaving && toasts.current != nil)
    server.set { $0.refuse = [:] }
    #expect(await m.save())
  }

  /// A text nobody can see is not sent, and is no change.
  @Test func anEmptyTextIsNoMark() async {
    let (m, server, _) = await opened()
    m.drawing.add(.text)
    #expect(m.markup.selected?.text == StringCatalog.shared.strings(.english)(S.editor_markup_your_text) && m.hasChanges)
    m.markup.setText("  ")
    #expect(!m.hasChanges)
    #expect(await m.save() == false && !server.calls.contains { $0.contains("setMarkup") })
  }

  /// In the middle of what the crop keeps, also on a mirrored photo.
  @Test func addedThingsComeWhereTheyAreSeen() async throws {
    let (m, _, _) = await opened()
    m.transform?.crop = UnitRect(x: 0, y: 0.5, width: 0.5, height: 0.5)
    m.transform?.flip(.horizontal)
    m.drawing.add(.box)
    let points = try #require(m.markup.selected).points
    #expect(abs((points[0] + points[2]) / 2 - 0.25) < 0.001 && abs((points[1] + points[3]) / 2 - 0.75) < 0.001, "\(points)")
  }

  @Test func aSignatureIsDrawnOnceAndKept() async {
    let server = EditorServerFake(F.asset())
    server.set { $0.markup = MarkupRead() }
    var (services, _) = F.services(server), kept: Signature?
    services.markup.signature = { kept }
    services.markup.keepSignature = { kept = $0 }
    let m = EditorModel(services, id: F.photo)
    await m.load()
    m.drawing.add(.signature)
    #expect(m.markup.isSigning && m.markup.marks.isEmpty)
    m.drawing.sign([[MarkupPoint(5, 5)]])
    #expect(kept == nil && m.markup.isSigning, "a dot is no signature")
    m.drawing.sign([[MarkupPoint(10, 10), MarkupPoint(110, 60)]])
    #expect(kept?.ratio == 2 && !m.markup.isSigning && m.markup.selected?.kind == .signature)
    m.drawing.add(.signature)
    #expect(!m.markup.isSigning && m.markup.marks.count == 2, "the next time it is there")
  }

  @Test func aSecondFingerTakesTheLineBack() async {
    let (m, _, _) = await opened([Self.pen])
    let canvas = m.markupCanvas(400, 300)
    m.drawing.press(MarkupPoint(100, 150), canvas)
    m.drawing.drag(MarkupPoint(200, 150), canvas)
    #expect(m.markup.marks.count == 2)
    m.drawing.cancel()
    m.drawing.drag(MarkupPoint(300, 150), canvas)
    m.drawing.release()
    #expect(m.markup.marks == [Self.pen] && !m.hasChanges)
  }

  /// A finger that rests turns what it drew into the shape it looks like.
  @Test func aLineThatRestsGetsNeat() async {
    let (m, _, _) = await opened()
    let canvas = m.markupCanvas(400, 300)
    m.drawing.press(MarkupPoint(100, 150), canvas)
    for x in stride(from: 110.0, through: 300, by: 10) { m.drawing.drag(MarkupPoint(x, 150 + (x == 200 ? 4 : 0)), canvas) }
    #expect((m.markup.marks.first?.points.count ?? 0) > 4)
    await until { m.markup.marks.first?.points.count == 4 }
    m.drawing.release()
    #expect(m.markup.marks.first?.kind == .pen)
  }
}
