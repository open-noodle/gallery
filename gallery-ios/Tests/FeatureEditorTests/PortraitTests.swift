import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import FeatureEditor

/// The Portrait tab: when it is offered, what a tap and the sliders change, and that its picture is the arithmetic every
/// client and the server share (`PortraitFixtureTests`).
@MainActor struct PortraitTests {
  typealias F = EditorFixtures

  func opened(_ change: (inout EditorServerFake.State) -> Void = { _ in }, _ flags: F.Flags = F.Flags()) async -> (EditorModel, EditorServerFake) {
    let server = EditorServerFake(F.asset())
    server.set {
      $0.support = AdjustSupport(looks: true, straighten: true, portrait: true)
      change(&$0)
    }
    let model = EditorModel(F.services(server, flags).0, id: F.photo)
    await model.load()
    return (model, server)
  }

  @Test func theTabIsOfferedWhereThereIsDepth() async {
    #expect(await opened().0.tools[.portrait] == .available)
    #expect(await opened { $0.support.portrait = false }.0.tools[.portrait] == .hidden, "an older server, or a light this app does not know")
    let off = F.Flags()
    off.makesDepth = false
    #expect(await opened({ _ in }, off).0.tools[.portrait] == .hidden, "Spatial Scene is off")
    let (saved, server) = await opened({ $0.adjust.portrait = Portrait(blur: 40, focus: 78) }, off)
    #expect(saved.tools[.portrait] == .available, "a portrait that is there can be changed and taken away")
    await until { saved.depthMap != nil }
    #expect(server.calls.contains("depth") && !saved.hasChanges)
  }

  @Test func theDepthMapIsAskedForOnceAndAgainAfterAFailure() async {
    let (m, server) = await opened { $0.depth = nil }
    #expect(!server.calls.contains("depth"), "not before the tab is looked at")
    await m.loadDepth()
    #expect(m.depth == .failed && m.lightAim == nil)
    server.set { $0.depth = F.depth() }
    await m.loadDepth()
    await m.loadDepth()
    #expect(m.depthMap != nil && server.calls.filter { $0 == "depth" }.count == 2)
  }

  @Test func theLargestFaceIsTheSubjectOfAnUneditedPhoto() async {
    let face = UnitRect(x: 0.1, y: 0.2, width: 0.2, height: 0.4)
    let (m, _) = await opened { $0.faces = [UnitRect(x: 0.8, y: 0.1, width: 0.1, height: 0.1), face] }
    await m.loadDepth()
    #expect(m.aim?.lightX == 0.2 && abs((m.aim?.lightY ?? 0) - 0.4) < 1e-9 && m.aim?.focus == 78)
    for edited in [{ $0.edits = EditList([.rotate(90)]) }, { $0.adjust.straighten = 3 }] as [(inout EditorServerFake.State) -> Void] {
      let (other, server) = await opened {
        $0.faces = [face]
        edited(&$0)
      }
      await other.loadDepth()
      #expect(!server.calls.contains("faces"), "they were found on the edited photo")
    }
    let (without, server) = await opened { $0.refuse["faces"] = .unreachable }
    await without.loadDepth()
    #expect(without.depthMap != nil && server.calls.contains("faces"), "the depth is enough")
  }

  @Test func theFirstChangeKeepsTheSubjectSharp() async {
    let (m, _) = await opened { $0.faces = [UnitRect(x: 0.1, y: 0.2, width: 0.2, height: 0.4)] }
    await m.loadDepth()
    #expect(m.focusShown == 78)
    m.showsDepth = true
    m.set(\.blur, to: 30.4)
    #expect(m.adjust.portrait.blur == 30 && m.adjust.portrait.focus == 78 && m.adjust.portrait.lightX == 0.2 && !m.showsDepth)
    m.set(\.focus, to: 20)
    m.choose(.studio)
    #expect(m.adjust.portrait.focus == 20 && m.adjust.portrait.lightStrength == 100, "what was chosen stays")
    m.set(\.lightStrength, to: 40)
    m.choose(.contour)
    #expect(m.adjust.portrait.lightStrength == 40)
    m.choose(.natural)
    m.set(\.blur, to: 0)
    #expect(m.adjust.portrait == .none && !m.hasChanges, "a focus alone is no edit")
  }

  @Test func aTapChoosesWhatStaysSharp() async {
    let (m, _) = await opened()
    m.tap(UnitPoint2(x: 0.1, y: 0.5))
    #expect(m.adjust.isNeutral, "nothing to go by yet")
    await m.loadDepth()
    m.tap(UnitPoint2(x: 0.9, y: 0.25))
    #expect(m.adjust.portrait.blur == EditorModel.firstBlur && m.adjust.portrait.focus == 20)
    #expect(m.adjust.portrait.lightX == 0.9 && m.adjust.portrait.lightY == 0.25)
    // Mirrored, the left of the screen is the right of the photo.
    m.transform?.flip(.horizontal)
    m.tap(UnitPoint2(x: 0.9, y: 0.25))
    #expect(abs(m.adjust.portrait.lightX - 0.1) < 1e-9 && m.adjust.portrait.focus == 78)
    #expect(m.tapped?.place == UnitPoint2(x: 0.9, y: 0.25) && m.tapped?.count == 2)
    m.transform?.flip(.horizontal)
    m.adjust.straighten = 10
    m.tap(UnitPoint2(x: 0.9, y: 0.5))
    #expect(m.adjust.portrait.lightY < 0.5, "turned clockwise, the right side is lower than it was")
  }

  @Test func looksAutoAndColoursLeaveThePortraitAlone() async {
    let (m, _) = await opened()
    await m.loadDepth()
    m.set(\.blur, to: 60)
    let portrait = m.adjust.portrait
    m.choose(Look.noir)
    m.applyAuto()
    m.set(ImageAdjust.Amount.contrast, 5)
    #expect(m.adjust.portrait == portrait)
    m.choose(Look?.none)
    #expect(m.isOriginal && m.adjust.portrait == portrait)
    m.reset()
    #expect(m.adjust.isNeutral)
  }

  @Test func thePictureIsTheSharedArithmetic() async throws {
    var bytes = [UInt8](repeating: 255, count: 80 * 60 * 4)
    for i in 0..<80 * 60 { for c in 0..<3 { bytes[i * 4 + c] = UInt8((i * (7 + c) + i / 80 * 13) % 256) } }
    let photo = AdjustPreviewTests.image(bytes, 80, 60), depth = try #require(DepthMap(F.depth()))
    var adjust = ImageAdjust([.warmth: 20], straighten: 4)
    adjust.portrait = Portrait(blur: 70, focus: 78, light: .contour, lightStrength: 80, lightX: 0.3, lightY: 0.4)
    let preview = AdjustPreview()
    let made = try #require(await preview.image(photo, adjust, depth: depth))

    var expected = AdjustPreviewTests.pixels(try #require(AdjustPreview.draw(photo, ImageAdjust(straighten: 4))))
    expected.withUnsafeMutableBufferPointer {
      let p = $0.baseAddress!
      let work = PortraitWork(p, bytesPerRow: 320, width: 80, height: 60, depth: depth, degrees: 4)
      PortraitPainter(adjust.portrait, work, blurs: work.blurs(blur: 70, focus: 78), width: 80, height: 60).paint(p, bytesPerRow: 320, rows: 0..<60)
      AdjustPainter(adjust, width: 80, height: 60).paint(p, bytesPerRow: 320, rows: 0..<60)
    }
    #expect(AdjustPreviewTests.pixels(made) == expected)

    // What is kept from one picture to the next is not painted over.
    var other = adjust
    other.portrait.light = .stage
    _ = await preview.image(photo, other, depth: depth)
    let again = try #require(await preview.image(photo, adjust, depth: depth))
    #expect(AdjustPreviewTests.pixels(again) == expected)
    let without = try #require(await preview.image(photo, adjust))
    #expect(AdjustPreviewTests.pixels(without) != expected, "without a depth map there is no portrait to show")
  }

  @Test func aDepthMapIsReadAsItIsInTheFile() throws {
    let values = (0..<256).map { UInt8($0) }
    let file = NSMutableData()
    let out = try #require(CGImageDestinationCreateWithData(file, UTType.png.identifier as CFString, 1, nil))
    CGImageDestinationAddImage(out, F.grey(values, 16, 16), nil)
    #expect(CGImageDestinationFinalize(out))
    // As `PictureFile` decodes what the server sends.
    let source = try #require(CGImageSourceCreateWithData(file, nil))
    let decoded = try #require(CGImageSourceCreateThumbnailAtIndex(source, 0, [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: 4096,
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
    ] as CFDictionary))
    #expect(DepthMap(decoded)?.values == values)
  }

  @Test func theLightsAreShownOnThePhoto() async {
    let (m, _) = await opened()
    #expect(await m.lightPictures().isEmpty)
    await m.loadDepth()
    #expect(await Set(m.lightPictures().keys) == Set(PortraitLight.allCases))
  }
}
