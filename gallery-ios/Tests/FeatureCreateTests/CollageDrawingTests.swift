import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Synchronization
import Testing
@testable import FeatureCreate

func remote(_ number: Int) -> RemoteId { RemoteId("00000000-0000-4000-8000-" + String(format: "%012d", number))! }

/// One color, or with `lower` another in its lower half.
func picture(_ width: Int, _ height: Int, _ rgb: UInt32, lower: UInt32? = nil) -> CGImage {
  let context = CGContext(
    data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
    bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
  context.setFillColor(CollageDrawing.color(rgb))
  context.fill(CGRect(x: 0, y: 0, width: width, height: height))
  context.setFillColor(CollageDrawing.color(lower ?? rgb))
  context.fill(CGRect(x: 0, y: 0, width: width, height: height / 2))
  return context.makeImage()!
}

/// The colors of a JPEG file.
struct Pixels {
  let width: Int, height: Int
  private let bytes: [UInt8]

  init(_ data: Data) throws {
    let source = try #require(CGImageSourceCreateWithData(data as CFData, nil))
    let image = try #require(CGImageSourceCreateImageAtIndex(source, 0, nil))
    (width, height) = (image.width, image.height)
    var bytes = [UInt8](repeating: 0, count: image.width * image.height * 4)
    bytes.withUnsafeMutableBytes { memory in
      let context = CGContext(
        data: memory.baseAddress, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: image.width * 4,
        space: CGColorSpace(name: CGColorSpace.sRGB)!, bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
      context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    }
    self.bytes = bytes
  }

  /// At a place of the page, from the top left.
  func color(_ x: Double, _ y: Double) -> [Int] {
    let scale = Double(width) / Collage.pageWidth, at = (Int(y * scale) * width + Int(x * scale)) * 4
    return bytes[at..<at + 3].map(Int.init)
  }

  func isNear(_ x: Double, _ y: Double, _ rgb: UInt32, within: Int = 6) -> Bool {
    zip(color(x, y), [Int(rgb >> 16 & 0xFF), Int(rgb >> 8 & 0xFF), Int(rgb & 0xFF)]).allSatisfy { abs($0 - $1) <= within }
  }
}

@MainActor struct CollageDrawingTests {
  private let red: UInt32 = 0xC02020, blue: UInt32 = 0x2040C0, green: UInt32 = 0x20A040

  private func maker(_ count: Int, title: String = "", _ change: (inout CollageMaker) -> Void = { _ in }) throws -> CollageMaker {
    var maker = try #require(CollageMaker((1...count).map { CreatePhoto(id: remote($0), width: 400, height: 400) }, title: title))
    change(&maker)
    return maker
  }

  private func draw(_ maker: CollageMaker, _ images: [RemoteId: CGImage], _ marks: [MarkupMark] = []) async throws -> Pixels {
    try Pixels(try await CollageDrawing.jpeg(maker, marks) { photo, _ in images[photo.id]! })
  }

  @Test func thePhotosAreInTheirFramesTheRightWayUp() async throws {
    let maker = try maker(2) { $0.setLayout(.grid1) }
    let pixels = try await draw(maker, [maker.chosen[0]: picture(400, 400, red, lower: green), maker.chosen[1]: picture(400, 400, blue)])
    #expect(pixels.width == 2560 && pixels.height == 3200)
    let first = maker.frames[0].box, second = maker.frames[1].box
    #expect(pixels.isNear(first.x + first.width / 2, first.y + 60, red))
    #expect(pixels.isNear(first.x + first.width / 2, first.y + first.height - 60, green))
    #expect(pixels.isNear(second.x + second.width / 2, second.y + second.height / 2, blue))
    #expect(pixels.isNear(4, 4, 0xFFFFFF), "the gap around the page is the background")
  }

  @Test func aViewShowsItsPartOfThePhoto() async throws {
    let maker = try maker(2) { maker in
      maker.setLayout(.grid2)
      maker.zoom(at: 0, to: 4)
      maker.drag(at: 0, by: 0, 5_000)
      maker.zoom(at: 1, to: 4)
      maker.drag(at: 1, by: 0, -5_000)
    }
    let image = picture(400, 400, red, lower: green)
    let pixels = try await draw(maker, [maker.chosen[0]: image, maker.chosen[1]: image])
    for (index, color) in [red, green].enumerated() {
      let box = maker.frames[index].box
      #expect(pixels.isNear(box.x + 40, box.y + 40, color) && pixels.isNear(box.x + box.width - 40, box.y + box.height - 40, color))
    }
  }

  @Test func cornersAndCirclesShowTheBackground() async throws {
    let round = try maker(2) { maker in
      maker.setLayout(.grid1)
      maker.design.corners = 80
      maker.design.background = 0xBCD7E6
    }
    let images = Dictionary(uniqueKeysWithValues: round.chosen.map { ($0, picture(400, 400, red)) })
    let corner = round.frames[0].box, rounded = try await draw(round, images)
    #expect(rounded.isNear(corner.x + 6, corner.y + 6, 0xBCD7E6) && rounded.isNear(corner.x + 40, corner.y + 40, red))
    let holes = try maker(2) { $0.setLayout(.portholes) }
    let hole = holes.frames[0].box, cut = try await draw(holes, images)
    #expect(cut.isNear(hole.x + 12, hole.y + 12, 0xFFFFFF) && cut.isNear(hole.x + hole.width / 2, hole.y + 12, red))
  }

  @Test func printsHaveWhitePaperWithAShadowBelowThem() async throws {
    let maker = try maker(2) { maker in
      maker.setLayout(.booth)
      maker.design.background = 0xC9D8BD
    }
    let pixels = try await draw(maker, Dictionary(uniqueKeysWithValues: maker.chosen.map { ($0, picture(400, 400, red)) }))
    let frame = maker.frames[0], paper = try #require(frame.paper), middle = frame.box.x + frame.box.width / 2
    let bottom = frame.box.y + frame.box.height + paper.bottom
    #expect(pixels.isNear(middle, frame.box.y - paper.edge / 2, 0xFFFFFF), "above the first photo")
    #expect(pixels.isNear(middle, frame.box.y + frame.box.height + paper.edge / 2, 0xFFFFFF), "between the photos")
    let below = pixels.color(middle, bottom + 4).reduce(0, +), above = pixels.color(middle, frame.box.y - paper.edge - 4).reduce(0, +)
    #expect(below < above, "the light comes from above")
  }

  @Test func theTitleIsReadableInItsBandAndShrinksToFit() async throws {
    #expect(!CollageDrawing.isDark(0xFFFFFF) && CollageDrawing.isDark(0x18191C) && !CollageDrawing.isDark(0xF6C9C4))
    for (title, background, ink) in [("Iceland", UInt32(0xFFFFFF), UInt32(0x18191C)), (String(repeating: "Iceland ", count: 12), 0x18191C, 0xFFFFFF)] {
      let maker = try maker(2, title: title) { maker in
        maker.setLayout(.grid1)
        maker.design.background = background
      }
      let pixels = try await draw(maker, Dictionary(uniqueKeysWithValues: maker.chosen.map { ($0, picture(400, 400, red)) }))
      let box = maker.design.page.titleBox
      var inked: [Double] = []
      for x in stride(from: 1.0, to: 999, by: 1) {
        for y in stride(from: box.y, to: box.y + box.height, by: 2) where pixels.isNear(x, y, ink, within: 40) { inked.append(x) }
      }
      let left = try #require(inked.min()), right = try #require(inked.max())
      #expect(left >= box.x - 2 && right <= box.x + box.width + 2, "\(title) reaches from \(left) to \(right)")
      #expect(abs((left + right) / 2 - 500) < 6, "in the middle")
    }
  }

  @Test func aTitleOnThePhotosIsWhereItWasPutInItsColorSizeAndFont() async throws {
    for font in CollageMaker.TitleFont.allCases {
      let maker = try maker(2, title: "III") { maker in
        maker.setLayout(.grid1)
        maker.design.titleSize = 180
        maker.design.titleFont = font
        maker.design.titleColor = 0x20A040
        maker.moveTitle(to: Collage.Point(x: 0.3, y: 0.25))
      }
      let title = try #require(CollageDrawing.Title(maker.design)), box = title.box
      #expect(title.size == 180 && !title.hasShadow, "dark letters need no shadow")
      #expect(abs(box.x + box.width / 2 - 300) < 1 && abs(box.y + box.height / 2 - maker.design.page.height * 0.25) < 1)
      let pixels = try await draw(maker, Dictionary(uniqueKeysWithValues: maker.chosen.map { ($0, picture(400, 400, red)) }))
      let inked = stride(from: box.y, to: box.y + box.height, by: 3).contains { y in
        stride(from: box.x, to: box.x + box.width, by: 1).contains { pixels.isNear($0, y, green, within: 25) }
      }
      #expect(inked, "\(font)")
      #expect(pixels.isNear(300, box.y + box.height + 60, red), "nothing under it")
    }
  }

  @Test func lightLettersOnAPhotoHaveAShadowAndABandHoldsTheLargestOnes() throws {
    var design = try maker(2, title: "Oslo").design
    #expect(CollageDrawing.Title(design)?.hasShadow == false && CollageDrawing.Title(design)?.size == 60)
    design.titlePlace = .free
    #expect(CollageDrawing.Title(design)?.hasShadow == true)
    design.titlePlace = .above
    design.titleSize = 180
    design.ratio = 1.5
    let title = try #require(CollageDrawing.Title(design)), band = design.page.titleBox
    #expect(title.size < 180 && title.box.y >= band.y && title.box.y + title.box.height <= band.y + band.height)
    #expect(band.y + band.height < design.page.height / 3)
    design.title = "  "
    #expect(CollageDrawing.Title(design) == nil)
  }

  @Test func slantedPhotosShareNoCornerAndACenterpieceHasARingOfTheBackground() async throws {
    let slanted = try maker(2) { $0.setLayout(.slanted) }
    let images = Dictionary(uniqueKeysWithValues: slanted.chosen.map { ($0, picture(400, 400, red)) })
    let first = slanted.frames[0], outline = try #require(first.outline), leaning = try await draw(slanted, images)
    // High pages are cut by lines that lean sideways: one of the lower corners is higher than the other.
    let cut = try #require(outline.filter { $0.y < first.box.y + first.box.height - 5 }.max { $0.y < $1.y })
    #expect(leaning.isNear(min(max(cut.x, 20), 980), cut.y + 8, 0xFFFFFF), "the corner of its box is not the photo's")
    #expect(leaning.isNear(500, first.box.y + 100, red))
    let center = try maker(2) { maker in
      maker.setLayout(.centerpiece)
      maker.design.background = 0xBCD7E6
    }
    let round = center.frames[1], ring = try #require(round.rim), page = try await draw(center, images)
    let middle = round.box.y + round.box.height / 2
    #expect(page.isNear(round.box.x - ring / 2, middle, 0xBCD7E6) && page.isNear(round.box.x + 20, middle, red))
    #expect(page.isNear(round.box.x - ring - 20, middle, red))
  }

  /// A look changes the colors only: a photo that is moved and zoomed shows the same part of itself with one.
  @Test(arguments: [Collage.Layout.grid2, .portholes, .prints]) func aLookChangesTheColorsOfItsPhotoOnly(layout: Collage.Layout) async throws {
    let plain = try maker(2) { maker in
      maker.setLayout(layout)
      maker.zoom(at: 0, to: 2)
      maker.drag(at: 0, by: 0, 60)
    }
    var looked = plain
    looked.select(0)
    looked.setLook(CollageMaker.LookChoice(.mono))
    let images = [plain.chosen[0]: picture(400, 400, red, lower: green), plain.chosen[1]: picture(400, 400, blue)]
    let before = try await draw(plain, images), after = try await draw(looked, images)
    var gray = 0, same = 0, places = 0
    let first = plain.frames[0].box, second = plain.frames[1].box
    for x in stride(from: 5.0, to: Collage.pageWidth, by: 20) {
      for y in stride(from: 5.0, to: Collage.pageWidth / plain.design.ratio, by: 20) {
        places += 1
        let old = before.color(x, y), new = after.color(x, y)
        if zip(old, new).allSatisfy({ abs($0 - $1) < 8 }) { same += 1 }
        // Upper and lower half can still be told apart.
        if old.max()! - old.min()! > 60, new.max()! - new.min()! < 8 {
          gray += 1
          #expect(x > first.x - 40 && x < first.x + first.width + 40 && y > first.y - 40 && y < first.y + first.height + 40)
        }
      }
    }
    #expect(gray > 100 && gray + same > places - 60, "\(gray) gray and \(same) the same of \(places)")
    #expect(after.isNear(second.x + second.width / 2, second.y + second.height / 2, blue))
  }

  /// The edges get darker around the frame, not around the photo.
  @Test func aVignetteIsAroundWhatTheFrameShows() async throws {
    var maker = try maker(2) { $0.setLayout(.grid2) }
    maker.zoom(at: 0, to: 4)
    maker.setLook(CollageMaker.LookChoice(.noir))
    let gray: UInt32 = 0xA0A0A0
    let pixels = try await draw(maker, [maker.chosen[0]: picture(400, 400, gray), maker.chosen[1]: picture(400, 400, gray)])
    for frame in maker.frames {
      let middle = pixels.color(frame.box.x + frame.box.width / 2, frame.box.y + frame.box.height / 2)[0]
      let edge = pixels.color(frame.box.x + 6, frame.box.y + 6)[0]
      #expect(middle - edge > 25, "\(middle) \(edge)")
    }
  }

  @Test func whatIsDrawnLiesOverThePageAndItsTitle() async throws {
    let maker = try maker(2, title: "Oslo") { $0.setLayout(.grid2) }
    let images = [maker.chosen[0]: picture(400, 400, red), maker.chosen[1]: picture(400, 400, 0xE0E0E0)]
    let height = Collage.pageWidth / maker.design.ratio, second = maker.frames[1].box
    let light = (x: second.x + second.width / 2, y: second.y + second.height / 2)
    let marks = [
      MarkupMark(.box, points: [0.1, 0.05, 0.3, 0.15], color: "#22c55e", filled: true),
      MarkupMark(.highlighter, points: [light.x / Collage.pageWidth, light.y / height, light.x / Collage.pageWidth + 0.01, light.y / height], color: "#facc15", width: 60),
      MarkupMark(.text, points: [0.75, 0.1], width: 150, text: "🟦", font: .plain),
    ]
    let before = try await draw(maker, images), after = try await draw(maker, images, marks)
    #expect(after.isNear(0.2 * Collage.pageWidth, 0.1 * height, 0x22C55E))
    let marked = after.color(light.x, light.y)
    #expect(before.isNear(light.x, light.y, 0xE0E0E0) && marked[0] > 180 && marked[2] < 120, "\(marked)")
    let sticker = after.color(0.75 * Collage.pageWidth, 0.1 * height)
    #expect(sticker[2] > 180 && sticker[0] < 120, "\(sticker)")
    #expect(after.isNear(0.2 * Collage.pageWidth, 0.3 * height, red), "beside them the photo is as it was")
  }

  @Test func aPageOnScreenWorksALookOutOnceForEachChange() throws {
    var maker = try maker(3) { $0.setLayout(.grid1) }
    let images = maker.chosen.map { _ in picture(400, 400, red) }, looked = LookedPhotos()
    @MainActor func parts() -> [CGImage?] {
      let drawing = CollageDrawing(maker.design, maker.frames, width: 300)
      return maker.frames.indices.map { looked.part(drawing, maker, at: $0, images[$0], pixels: 3) }
    }
    #expect(parts().allSatisfy { $0 == nil } && looked.count == 0, "photos without a look are drawn as they are")
    maker.setLook(CollageMaker.LookChoice(.film))
    let first = try #require(parts()[0])
    let box = maker.frames[0].box
    #expect(looked.count == 3 && first.width == Int((box.width * 0.9).rounded()) && first.height == Int((box.height * 0.9).rounded()))
    _ = parts()
    #expect(looked.count == 3)
    maker.zoom(at: 1, to: 2)
    _ = parts()
    #expect(looked.count == 4, "only the one that changed")
  }

  @Test func asksForNoMorePixelsThanAFrameShows() throws {
    let maker = try maker(2) { $0.setLayout(.grid1) }
    let photo = maker.photos[0], frame = maker.frames[0], scale = CollageDrawing.savedWidth(maker.design.ratio) / Collage.pageWidth
    let once = CollageDrawing.side(of: photo, in: frame, .start, scale: scale)
    #expect(once == Int((max(frame.box.width, frame.box.height) * scale).rounded(.up)))
    let twice = CollageDrawing.side(of: photo, in: frame, Collage.View(x: 0.5, y: 0.5, zoom: 2), scale: scale)
    #expect(abs(twice - 2 * once) <= 1)
    #expect(CollageDrawing.savedWidth(1.5) == 3200 && CollageDrawing.savedWidth(9.0 / 16) == 1800)
  }
}

final class Shared<Value: Sendable>: Sendable {
  private let mutex: Mutex<Value>
  init(_ value: Value) { mutex = Mutex(value) }
  var value: Value { mutex.withLock { $0 } }
  func change(_ change: @Sendable (inout Value) -> Void) { mutex.withLock { change(&$0) } }
}
