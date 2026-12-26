import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import Testing
import UIDesign
@testable import FeatureEditor
@testable import UIEditing

/// What a lens draws and bends, and the pictures of uploaded stickers.
struct LensDrawingTests {
  typealias D = MarkupDrawingTests
  static let view = MarkupView(width: 400, height: 300)
  static let eyes = [0.4, 0.4, 0.6, 0.4]

  static func png(_ width: Int, _ height: Int, _ color: (CGFloat, CGFloat, CGFloat) = (1, 0, 0)) -> Data {
    let context = CGContext(
      data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    context.setFillColor(red: color.0, green: color.1, blue: color.2, alpha: 1)
    context.fill(CGRect(x: 0, y: 0, width: width, height: height))
    let out = NSMutableData(), made = CGImageDestinationCreateWithData(out, "public.png" as CFString, 1, nil)!
    CGImageDestinationAddImage(made, context.makeImage()!, nil)
    CGImageDestinationFinalize(made)
    return out as Data
  }

  /// White squares and black ones, so that every bend shows.
  static func board(_ width: Int = 400, _ height: Int = 300) -> CGImage {
    var bytes: [UInt8] = []
    for y in 0..<height { for x in 0..<width { bytes += (x / 10 + y / 10).isMultiple(of: 2) ? [230, 230, 230, 255] : [40, 40, 40, 255] } }
    return AdjustPreviewTests.image(bytes, width, height)
  }

  static func bytes(_ image: CGImage) -> Data {
    let context = CGContext(
      data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4,
      space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
    context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    return Data(bytes: context.data!, count: image.width * image.height * 4)
  }

  static func lens(_ id: LensId, _ eyes: [Double] = eyes, opacity: Double = 100) -> MarkupMark {
    MarkupMark(.lens, points: eyes, width: 1, opacity: opacity, text: id.lens.hasText ? "14:05" : nil, lens: id)
  }

  /// Every picture the web draws can be read here.
  @Test(arguments: LensArt.allCases) func everyPictureIsRead(_ art: LensArt) throws {
    let picture = try #require(LensPicture.all[art])
    #expect(!picture.shapes.isEmpty && !art.shapes.isEmpty)
  }

  @Test(arguments: LensId.allCases) func everyLensChangesThePhoto(_ id: LensId) throws {
    let photo = Self.board(), mark = Self.lens(id)
    let made = try #require(MarkupDrawing.lay([mark], on: photo, degrees: 0, turn: .none))
    #expect(Self.bytes(made) != Self.bytes(photo))
    // The layer that darkens is sent only when there is something on it.
    let dark = D.covered(try #require(MarkupDrawing.picture([mark], Self.view, .highlight, 400)))
    #expect(dark.isNull != mark.darkens, "\(id)")
    #expect(MarkupDrawing.sample(id, on: photo, eyes: Self.eyes, text: "14:05", side: 60)?.width == 60)
  }

  @Test func shadesAreOnTheEyesAlsoOfAHeadHeldAskew() throws {
    let level = D.covered(try #require(MarkupDrawing.picture([Self.lens(.shades)], Self.view, .ink, 400)))
    #expect(level.contains(CGPoint(x: 0.4, y: 0.4)) && level.contains(CGPoint(x: 0.6, y: 0.4)) && level.maxY < 0.7)
    let lying = D.covered(try #require(MarkupDrawing.picture([Self.lens(.shades, [0.5, 0.3, 0.5, 0.6])], Self.view, .ink, 400)))
    #expect(lying.width * 400 < lying.height * 300 && level.width * 400 > level.height * 300)
  }

  @Test func aFainterLensIsFainter() throws {
    let whole = D.pixel(try #require(MarkupDrawing.picture([Self.lens(.shades)], Self.view, .ink, 400)), 0.4, 0.41)
    let half = D.pixel(try #require(MarkupDrawing.picture([Self.lens(.shades, opacity: 50)], Self.view, .ink, 400)), 0.4, 0.41)
    #expect(whole[3] > 0 && abs(half[3] - whole[3] / 2) <= 3, "\(whole) \(half)")
  }

  /// Two faces make the photo no darker than one.
  @Test func aMoodLiesOnceHoweverManyFaces() throws {
    let one = Self.lens(.blinds), two = Self.lens(.blinds, [0.7, 0.4, 0.8, 0.4])
    let single = try #require(MarkupDrawing.picture([one], Self.view, .highlight, 400))
    let both = try #require(MarkupDrawing.picture([one, two], Self.view, .highlight, 400))
    #expect(D.pixel(single, 0.05, 0.95) == D.pixel(both, 0.05, 0.95))
  }

  /// Without this the server would keep the photo as it is under a big mouth.
  @Test func whatItBendsIsSentWithIt() throws {
    let marks = [MarkupMark(.pen, points: [0.1, 0.1]), Self.lens(.bigMouth), Self.lens(.cat)]
    let made = try #require(MarkupDrawing.upload(marks, Self.view, longest: 400))
    #expect(made.bends.map(\.isEmpty) == [true, false, true] && made.highlight == nil)
    #expect(made.bends[1] == LensBend.all(marks[1], Self.view))
  }

  @Test func theTimeStandsUprightUnderTheFace() throws {
    let level = D.covered(try #require(MarkupDrawing.picture([Self.lens(.time)], Self.view, .ink, 400)))
    #expect(!level.isNull)
    let turned = MarkupView(width: 400, height: 300, degrees: 0, turn: Turn(quarterTurns: 1))
    let made = try #require(MarkupDrawing.sample(.time, on: nil, eyes: nil, text: "14:05", side: 200))
    #expect(!D.covered(made).isNull)
    #expect(try !D.covered(#require(MarkupDrawing.picture([Self.lens(.time)], turned, .ink, 400))).isNull)
  }

  @Test func anUploadedStickerIsDrawnInItsShape() throws {
    let id = "wide red"
    #expect(StickerPictures.shared.add(Self.png(80, 40), as: id) && !StickerPictures.shared.add(Data([1, 2]), as: "nothing"))
    let mark = MarkupMark(.picture, points: [0.5, 0.5], width: 500, picture: id)
    let made = try #require(MarkupDrawing.picture([mark], Self.view, .ink, 400)), covered = D.covered(made)
    #expect(D.pixel(made, 0.5, 0.5) == [255, 0, 0, 255])
    #expect(abs(covered.width * 400 - 200) < 3 && abs(covered.height * 300 - 100) < 3, "\(covered)")
    let gone = MarkupMark(.picture, points: [0.5, 0.5], width: 500, picture: "not here")
    #expect(D.covered(try #require(MarkupDrawing.picture([gone], Self.view, .ink, 400))).isNull)
  }

  @Test func aLargePictureIsMadeSmallEnoughForTheServer() throws {
    func size(_ data: Data) throws -> [Int] {
      let image = try #require(StickerPictures.decoded(data, longest: 4000))
      return [image.width, image.height]
    }
    #expect(try size(#require(OwnStickers.png(Self.png(2000, 1000)))) == [512, 256])
    #expect(try size(#require(OwnStickers.png(Self.png(60, 90)))) == [60, 90], "a small one is not blown up")
    let plain = try #require(OwnStickers.png(Self.png(2000, 1000)))
    let less = try #require(OwnStickers.png(Self.png(2000, 1000), mostLetters: (plain.count + 2) / 3 * 4 - 4))
    #expect(try size(less)[0] < 512)
    #expect(OwnStickers.png(Data([1, 2, 3])) == nil)
  }
}

/// The Lenses tab: faces come from the server, and a lens is one of the photo's marks.
@MainActor struct LensModelTests {
  typealias F = EditorFixtures
  static let faces = [[0.2, 0.3, 0.3, 0.3], [0.6, 0.4, 0.7, 0.4]]
  static let cat = MarkupMark(.lens, points: [0.2, 0.3, 0.3, 0.3], color: "#ffffff", width: 1, lens: .cat)

  final class Uploads: @unchecked Sendable {
    var ids = ["one"]
    var isThere = true
  }

  func opened(_ uploads: Uploads? = Uploads(), _ change: (inout EditorServerFake.State) -> Void = { _ in }) async -> (EditorModel, EditorServerFake) {
    let server = EditorServerFake(F.asset())
    server.set {
      $0.support = AdjustSupport(looks: true, straighten: true)
      $0.markup = MarkupRead()
      $0.eyes = Self.faces
      change(&$0)
    }
    var (services, _) = F.services(server)
    if let uploads {
      services.markup.own = StickerCalls(
        list: { if uploads.isThere { uploads.ids } else { throw AppError.gone } }, picture: { _ in LensDrawingTests.png(40, 20) },
        add: { _ in "new" }, remove: { id in uploads.ids.removeAll { $0 == id } })
    }
    let model = EditorModel(services, id: F.photo)
    await model.load()
    return (model, server)
  }

  @Test func onlyAServerThatKnowsThemIsOfferedThem() async {
    #expect(await opened().0.tools[.lenses] == .available)
    let older = Uploads()
    older.isThere = false
    let (m, _) = await opened(older)
    #expect(m.tools[.lenses] == .hidden && m.tools[.markup] == .available)
    #expect(await opened(nil).0.tools[.lenses] == .hidden)
  }

  @Test func aLensIsPutOnEveryFaceAndSaved() async throws {
    let (m, server) = await opened()
    m.tool = .lenses
    #expect(m.markup.isLenses)
    await m.findFaces()
    #expect(m.lensFaces == .found(Self.faces))
    m.wear(.bigEyes)
    #expect(m.lens == .bigEyes && m.markup.lenses.map(\.points) == Self.faces && m.hasChanges)
    #expect(await m.save())
    let sent = try #require(server.state.withLock { $0.sentMarkup })
    #expect(sent.marks.map(\.lens) == [.bigEyes, .bigEyes] && sent.bends.allSatisfy { !$0.isEmpty })
    await m.findFaces()
    #expect(server.calls.filter { $0 == "eyes" }.count == 1, "asked once")
  }

  /// Chosen before the server answered, it waits for the faces.
  @Test func aLensWaitsForTheFaces() async {
    let (m, _) = await opened()
    m.tool = .lenses
    let looking = Task { await m.findFaces() }
    await until { m.lensFaces == .looking || m.lensFaces == .found(Self.faces) }
    m.wear(.cat)
    await looking.value
    #expect(m.lens == .cat && m.markup.lenses.map(\.points) == Self.faces && m.waitingLens == nil)
  }

  @Test func withoutAnAnswerItIsPutOnByHandAndAskedAgain() async {
    let (m, server) = await opened { $0.refuse["eyes"] = .unreachable }
    m.tool = .lenses
    await m.findFaces()
    #expect(m.lensFaces == .failed)
    m.wear(.cat)
    #expect(m.markup.lenses.count == 1 && m.markup.selection == 0, "its two dots show")
    server.set { $0.refuse = [:] }
    await m.findFaces()
    #expect(m.lensFaces == .found(Self.faces) && m.markup.lenses.count == 1)
  }

  @Test func aSavedLensOpensAndIsNoChange() async {
    let (m, _) = await opened { $0.markup = MarkupRead([Self.cat]) }
    #expect(m.lens == .cat && !m.hasChanges && m.canReset)
    m.tool = .lenses
    #expect(!m.hasChanges)
    m.wear(nil)
    #expect(m.lens == nil && m.hasChanges)
  }

  @Test func theTimeIsWhenThePhotoWasTaken() async {
    let taken = Date(timeIntervalSince1970: 14 * 3600 + 5 * 60)
    let (m, _) = await opened { state in
      state.asset = EditableAsset(id: F.photo, kind: .image, owner: F.me, size: PixelSize(width: 400, height: 300), takenHere: taken)
    }
    #expect(m.lensText.contains("05") && (m.lensText.contains("2") || m.lensText.contains("14")), "\(m.lensText)")
    m.tool = .lenses
    await m.findFaces()
    m.wear(.time)
    m.setLensText("Summer")
    #expect(m.markup.lenses.allSatisfy { $0.text == "Summer" })
    // An empty one still is a lens.
    m.setLensText("")
    #expect(m.hasChanges)
  }

  /// Without its picture the sticker would be gone after a save.
  @Test func aStickerWithoutItsPictureClosesTheDrawing() async {
    let sticker = MarkupMark(.picture, points: [0.5, 0.5], width: 200, picture: "somebody's")
    let (m, _) = await opened { $0.markup = MarkupRead([sticker]) }
    #expect(m.hasUnknownMarks && m.tools[.markup] == .hidden && m.tools[.lenses] == .hidden)
    let (n, _) = await opened { $0.markup = MarkupRead([sticker], pictures: ["somebody's": LensDrawingTests.png(40, 20)]) }
    #expect(!n.hasUnknownMarks && n.tools[.markup] == .available)
  }

  @Test func ownStickersAreAddedAndDeleted() async throws {
    let uploads = Uploads(), (m, _) = await opened(uploads)
    let own = try #require(m.drawing.own)
    #expect(own.isKnown && own.ids == ["one"])
    try await own.prepare("one")
    m.drawing.add(picture: "one")
    #expect(m.markup.selected?.picture == "one" && m.hasChanges)
    #expect(try await own.upload(LensDrawingTests.png(900, 300)) == "new")
    #expect(own.ids == ["new", "one"])
    try await own.remove("one")
    #expect(own.ids == ["new"] && uploads.ids.isEmpty && m.markup.marks.count == 1, "a photo it is on keeps it")
    await #expect(throws: OwnStickers.NoPicture.self) { _ = try await own.upload(Data([0])) }
  }
}
