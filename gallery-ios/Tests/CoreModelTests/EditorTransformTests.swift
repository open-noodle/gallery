import Foundation
import Testing
@testable import CoreModel

/// Crop, rotate and mirror and the quick rotation of a selection, held to the server's geometry: crop first in
/// the photo's own pixels, then the rotations and mirrors in their order (`server/src/utils/transform.ts`), which this file
/// ports with its own trigonometry so the whole-number matrices of `Turn` are checked against something else.
struct EditorTransformTests {
  /// `transformPoints` of the server for rotations and mirrors: points of a w×h photo, and the size it ends up.
  static func serverMap(_ points: [(Double, Double)], _ edits: [AssetEdit], w: Double, h: Double) -> [(Double, Double)] {
    var pts = points, cw = w, ch = h
    for edit in edits {
      switch edit {
      case let .rotate(angle):
        let r = Double(angle) * .pi / 180
        let nw = angle == 90 || angle == 270 ? ch : cw, nh = angle == 90 || angle == 270 ? cw : ch
        pts = pts.map { p in
          let x = p.0 - cw / 2, y = p.1 - ch / 2
          return (x * cos(r) - y * sin(r) + nw / 2, x * sin(r) + y * cos(r) + nh / 2)
        }
        (cw, ch) = (nw, nh)
      case let .mirror(axis):
        pts = pts.map { axis == .horizontal ? (cw - $0.0, $0.1) : ($0.0, ch - $0.1) }
      case .crop: break
      }
    }
    return pts
  }

  static let ops: [AssetEdit] = [.rotate(90), .rotate(180), .rotate(270), .mirror(.horizontal), .mirror(.vertical)]

  /// Every list of up to three rotations and mirrors.
  static var lists: [[AssetEdit]] {
    var all: [[AssetEdit]] = [[]]
    for _ in 0..<3 { all += all.filter { $0.count == all.map(\.count).max() }.flatMap { l in ops.map { l + [$0] } } }
    return all
  }

  @Test func whatIsSentTurnsEveryPointAsTheListDid() {
    let w = 400.0, h = 300.0
    let probe = [(0.0, 0.0), (400.0, 0.0), (0.0, 300.0), (100.0, 50.0)]
    #expect(Self.lists.count == 1 + 5 + 25 + 125)
    for list in Self.lists {
      let sent = Turn(list).edits
      let a = Self.serverMap(probe, list, w: w, h: h), b = Self.serverMap(probe, sent, w: w, h: h)
      for (p, q) in zip(a, b) { #expect(abs(p.0 - q.0) < 1e-6 && abs(p.1 - q.1) < 1e-6, "\(list) became \(sent)") }
      // At most one mirror and one rotation, mirror first: the server refuses two of one action.
      #expect(sent.count <= 2)
      if sent.count == 2 { #expect(sent[0] == .mirror(.horizontal)) }
    }
  }

  /// Flutter's `editor_test.dart` cases: the normal form keeps what each list does.
  @Test(arguments: [
    [AssetEdit](), [.rotate(90)], [.rotate(180)], [.rotate(270)], [.mirror(.horizontal)], [.mirror(.vertical)],
    [.rotate(90), .mirror(.horizontal)], [.rotate(90), .mirror(.vertical)], [.rotate(90), .mirror(.horizontal), .mirror(.vertical)],
    [.rotate(180), .mirror(.horizontal)], [.rotate(180), .mirror(.vertical)], [.rotate(270), .mirror(.horizontal)],
    [.mirror(.horizontal), .rotate(90)], [.mirror(.vertical), .mirror(.horizontal)],
  ])
  func flutterCasesKeepTheirMeaning(_ list: [AssetEdit]) {
    let probe = [(10.0, 20.0), (70.0, 5.0)]
    let a = Self.serverMap(probe, list, w: 80, h: 30), b = Self.serverMap(probe, Turn(list).edits, w: 80, h: 30)
    for (p, q) in zip(a, b) { #expect(abs(p.0 - q.0) < 1e-6 && abs(p.1 - q.1) < 1e-6) }
  }

  /// The buttons act on the photo as it is seen: after a quarter turn, left to right is still left to right on screen.
  @Test func buttonsActOnThePhotoAsSeen() {
    var d = TransformDraft(size: PixelSize(width: 400, height: 300))
    d.rotate(clockwise: true)
    let before = Self.serverMap([(0, 0)], d.edits, w: 400, h: 300)[0]
    d.flip(.horizontal)
    let after = Self.serverMap([(0, 0)], d.edits, w: 400, h: 300)[0]
    // Shown 300 wide: the top-left of the photo went from the right edge to the left edge, at the same height.
    #expect(abs(before.0 - 300) < 1e-6 && abs(after.0 - 0) < 1e-6 && abs(before.1 - after.1) < 1e-6)
    var e = TransformDraft(size: PixelSize(width: 400, height: 300))
    for _ in 0..<4 { e.rotate(clockwise: false) }
    #expect(e.edits.isEmpty, "four turns are none")
    e.flip(.vertical)
    e.flip(.vertical)
    #expect(e.isNeutral)
  }

  @Test func existingEditsAreReadBackExactly() {
    let size = PixelSize(width: 4031, height: 3023)
    let edits: [AssetEdit] = [.crop(PixelRect(x: 17, y: 301, width: 2999, height: 1001)), .mirror(.horizontal), .rotate(270)]
    let d = TransformDraft(size: size, edits: edits)
    #expect(d.edits == edits, "opened and saved untouched, nothing moves by a pixel")
    #expect(d.turn == Turn(quarterTurns: 3, mirrored: true))
  }

  @Test func theCropIsSentFirstAndNeverPastTheEdge() throws {
    var d = TransformDraft(size: PixelSize(width: 101, height: 77))
    d.crop = UnitRect(x: 0.5, y: 0.5, width: 0.5000001, height: 0.6)
    d.rotate(clockwise: true)
    let crop = try #require(d.cropPixels)
    #expect(crop.x + crop.width <= 101 && crop.y + crop.height <= 77)
    if case .crop = d.edits[0] {} else { Issue.record("crop first: \(d.edits)") }
    d.crop = .whole
    #expect(d.cropPixels == nil && d.edits == [.rotate(90)], "the whole photo is no crop")
  }

  @Test func turningKeepsWhatIsKeptAndFlipsTheShape() {
    var d = TransformDraft(size: PixelSize(width: 400, height: 300))
    d.choose(.r16x9)
    let kept = d.cropPixels
    d.rotate(clockwise: true)
    #expect(d.cropPixels == kept)
    #expect(d.ratio == .r9x16)
    #expect(CropRatio.r1x1.flipped == .r1x1 && CropRatio.free.flipped == .free && CropRatio.r5x7.flipped == .r7x5)
  }

  @Test(arguments: CropRatio.allCases)
  func aShapeIsTheLargestThatFitsAndHasItsPixels(_ ratio: CropRatio) throws {
    for turns in 0..<2 {
      var d = TransformDraft(size: PixelSize(width: 4000, height: 3000))
      for _ in 0..<turns { d.rotate(clockwise: true) }
      d.choose(ratio)
      let s = d.shownCrop
      #expect(s.x >= -1e-9 && s.y >= -1e-9 && s.x + s.width <= 1 + 1e-9 && s.y + s.height <= 1 + 1e-9)
      guard let want = d.lockedAspect else { continue }
      #expect(abs(s.width - 1) < 1e-9 || abs(s.height - 1) < 1e-9, "as large as fits")
      let px = try #require(d.cropPixels ?? PixelRect(x: 0, y: 0, width: 4000, height: 3000))
      let shownW = Double(turns == 1 ? px.height : px.width), shownH = Double(turns == 1 ? px.width : px.height)
      #expect(abs(shownW / shownH - want) < 0.002, "\(ratio) turned \(turns): \(px)")
    }
  }

  @Test func handlesKeepTheShapeTheSmallestAndThePhoto() {
    var d = TransformDraft(size: PixelSize(width: 3000, height: 2000))
    d.choose(.r1x1)
    d.drag(.init(x: 1, y: 1), by: -0.3, -0.1)
    var s = d.shownCrop
    #expect(abs(s.width * 3000 - s.height * 2000) < 1e-6)
    d.drag(.init(x: 0, y: 1), by: 0, 0.2)
    #expect(d.shownCrop == s, "a shape locks the edges")
    d.drag(.init(x: -1, y: -1), by: 5, 5)
    s = d.shownCrop
    #expect(s.width >= TransformDraft.smallest - 1e-9 && s.height >= TransformDraft.smallest - 1e-9)
    d.ratio = .free
    d.drag(.init(x: 1, y: 0), by: 9, 0)
    #expect(abs(d.shownCrop.x + d.shownCrop.width - 1) < 1e-9, "never past the photo")
    d.move(by: -9, -9)
    #expect(d.shownCrop.x == 0 && d.shownCrop.y == 0)
  }

  @Test func resetIsTheOriginal() {
    var d = TransformDraft(size: PixelSize(width: 10, height: 10), edits: [.crop(PixelRect(x: 1, y: 1, width: 5, height: 5)), .rotate(90)])
    d.reset()
    #expect(d.isNeutral && d.edits.isEmpty && d.ratio == .free)
  }

  /// Web's `RotateAction`: turned further, the crop kept.
  @Test func aSelectionTurnsEachPhotoFurther() {
    let crop = AssetEdit.crop(PixelRect(x: 1, y: 2, width: 3, height: 4))
    #expect(rotatedEdits([], quarterTurns: 1) == [.rotate(90)])
    #expect(rotatedEdits([crop, .rotate(270)], quarterTurns: 1) == [crop], "a full turn leaves only the crop")
    #expect(rotatedEdits([crop, .mirror(.horizontal), .rotate(90)], quarterTurns: 2) == [crop, .mirror(.horizontal), .rotate(270)])
    #expect(rotatedEdits([.rotate(180)], quarterTurns: 2).isEmpty, "none left is sent as a removal")
    // The same as the server turning the old result once more.
    for list in Self.lists {
      for q in 1...3 {
        let probe = [(5.0, 7.0), (90.0, 1.0)]
        let want = Self.serverMap(probe, list + [.rotate(q * 90)], w: 100, h: 60)
        let got = Self.serverMap(probe, rotatedEdits(list, quarterTurns: q), w: 100, h: 60)
        for (p, r) in zip(want, got) { #expect(abs(p.0 - r.0) < 1e-6 && abs(p.1 - r.1) < 1e-6) }
      }
    }
  }

  @Test func sizesLieOnTheirSideForOrientationsFiveToEight() {
    #expect(PixelSize(exifWidth: 4000, exifHeight: 3000, orientation: "6") == PixelSize(width: 3000, height: 4000))
    #expect(PixelSize(exifWidth: 4000, exifHeight: 3000, orientation: "3") == PixelSize(width: 4000, height: 3000))
    #expect(PixelSize(exifWidth: 4000, exifHeight: 3000, orientation: nil) == PixelSize(width: 4000, height: 3000))
  }
}

/// A crop drawn by hand, and the lines that lie over one.
struct CropToolTests {
  @Test func aDrawnBoxIsNeverTooSmallAndNeverOutside() {
    var t = TransformDraft(size: PixelSize(width: 400, height: 300))
    t.choose(.r1x1)
    t.draw(from: (0.2, 0.3), to: (0.7, 0.9), least: (0.1, 0.1))
    #expect(t.ratio == .free && t.cropPixels == PixelRect(x: 80, y: 90, width: 200, height: 180))
    t.draw(from: (0.7, 0.9), to: (0.2, 0.3), least: (0.1, 0.1))
    #expect(t.cropPixels == PixelRect(x: 80, y: 90, width: 200, height: 180), "whichever corner it began at")
    t.draw(from: (0.98, 0.5), to: (1.4, 0.51), least: (0.25, 0.2))
    #expect(t.cropPixels == PixelRect(x: 300, y: 150, width: 100, height: 60))
    t.rotate(clockwise: true)
    t.draw(from: (0, 0), to: (0.5, 0.25), least: (0.1, 0.1))
    #expect(t.shownCrop == UnitRect(x: 0, y: 0, width: 0.5, height: 0.25), "drawn on the photo as it is seen")
  }

  @Test func theChosenGuideIsKeptAsText() {
    let choice = CropGuideChoice(.spiral, turn: 5)
    #expect(choice.turn == 1 && CropGuideChoice(text: choice.text) == choice)
    #expect(CropGuideChoice(text: nil) == CropGuideChoice() && CropGuideChoice(text: "of a later version") == CropGuideChoice())
  }

  @Test func squaresHelpWhileThePhotoIsStraightened() {
    #expect(CropGuideChoice(.thirds).shown(isMoving: false, isStraightening: false) == .none)
    #expect(CropGuideChoice(.thirds).shown(isMoving: true, isStraightening: false) == .thirds)
    #expect(CropGuideChoice(.none).shown(isMoving: true, isStraightening: false) == .none)
    #expect(CropGuideChoice(.none).shown(isMoving: false, isStraightening: true) == .squares)
    #expect(CropGuideChoice(.golden).shown(isMoving: false, isStraightening: true) == .golden)
  }
}

/// The server's own cases for the colour adjustment (`image-adjust.spec.ts`), some measured in Chromium; the shared fixture
/// (`EditorFixtureTests`) holds the rest.
struct ImageAdjustTests {
  static func px(_ a: ImageAdjust, _ rgb: (UInt8, UInt8, UInt8)) -> [UInt8] {
    var pixel = [rgb.0, rgb.1, rgb.2, 77]
    pixel.withUnsafeMutableBufferPointer { AdjustPainter(a, width: 1, height: 1).paint($0.baseAddress!, bytesPerRow: 4, rows: 0..<1) }
    #expect(pixel[3] == 77, "alpha stays")
    return Array(pixel.prefix(3))
  }

  @Test func theServersCases() {
    #expect(Self.px(ImageAdjust(exposure: 50), (50, 100, 150)) == [75, 150, 225])
    #expect(Self.px(ImageAdjust(contrast: 50), (200, 200, 200)) == [236, 236, 236])
    #expect(Self.px(ImageAdjust(exposure: 100, contrast: -50), (199, 80, 40)) == [191, 144, 104], "clamped between steps")
    let combined = ImageAdjust(exposure: 20, contrast: 30, saturation: -50, invert: true)
    #expect(Self.px(combined, (199, 80, 40)) == [124, 217, 248], "Chromium's")
    #expect(Self.px(combined, (128, 128, 128)) == [160, 160, 160], "Chromium's")
    #expect(Self.px(ImageAdjust(invert: true), (50, 50, 50)) == [205, 205, 205])
    #expect(Self.px(ImageAdjust(exposure: -40, invert: true), (50, 50, 50)) == [123, 123, 123], "invert first")
    #expect(Self.px(ImageAdjust(saturation: -100), (200, 80, 40)) == [103, 103, 103])
    #expect(Self.px(ImageAdjust(saturation: -100, invert: true), (200, 80, 40)) == [152, 152, 152])
    let wide = Self.px(ImageAdjust(saturation: 100), (200, 80, 40))
    #expect(Int(wide[0]) - Int(wide[2]) > 160 && wide[1] < 80 && wide[2] == 0)
    #expect(Self.px(ImageAdjust(invert: true), (100, 50, 200)) == [155, 205, 55])
  }

  @Test func valuesStayInTheServersRange() {
    #expect(ImageAdjust(exposure: 300, contrast: -.infinity, saturation: .nan) == ImageAdjust(exposure: 100))
    #expect(ImageAdjust.neutral.isNeutral && !ImageAdjust(invert: true).isNeutral)
    #expect(ImageAdjust([.fade: -20, .warmth: -300], straighten: 90) == ImageAdjust([.warmth: -100], straighten: 45), "fade only adds")
  }

  @Test func coloursLeaveThePhotoAsStraightAsItIs() {
    let level = ImageAdjust(exposure: 10, straighten: 3)
    #expect(level.colours(of: Look.mono.adjust(strength: 100)) == ImageAdjust([.saturation: -100, .contrast: 10], straighten: 3))
    #expect(!level.hasNeutralColours && ImageAdjust(straighten: 3).hasNeutralColours && !ImageAdjust(straighten: 3).isNeutral)
  }
}

struct TrimRangeTests {
  @Test func handlesKeepASecondAndStayInTheVideo() {
    var t = TrimRange(duration: 10)
    #expect(t.isWhole)
    t.setStart(9.7)
    #expect(t.start == 9 && t.end == 10)
    t.setEnd(2)
    #expect(t.end == 10, "a second at least is kept")
    t.setStart(-3)
    t.setEnd(4.5)
    #expect(t.start == 0 && t.end == 4.5 && t.kept == 4.5 && !t.isWhole)
    t.setEnd(.nan)
    #expect(t.end == 4.5)
    t.reset()
    #expect(t.isWhole)
    #expect(TrimRange(duration: 8, start: 2, end: 6) == { var r = TrimRange(duration: 8); r.setStart(2); r.setEnd(6); return r }())
  }

  @Test func shortVideosCannotBeTrimmed() {
    #expect(!TrimRange.canTrim(durationSeconds: 1.99) && TrimRange.canTrim(durationSeconds: 2))
  }

  @Test func clockIsMinutesAndTenths() {
    #expect(TrimRange.clock(125.04) == (2, 5.0))
    #expect(TrimRange.clock(59.96) == (1, 0.0))
  }
}
