import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Testing
@testable import FeatureCreate

struct CreationDrawingTests {
  private let red: UInt32 = 0xC02020, blue: UInt32 = 0x2040C0, green: UInt32 = 0x20A040

  private func recipe(_ make: Creation.Make, _ look: CreationLook = .none, years: [Int] = [2014, 2026], place: String? = nil) -> Creation.Picture {
    let photos = years.enumerated().map { Creation.Photo(id: remote($0.offset + 1), year: $0.element) }
    return Creation.Picture(make: make, look: look, photos: photos, place: place)
  }

  private func drawing(_ picture: Creation.Picture, _ width: Double, _ height: Double) throws -> CreationDrawing {
    try #require(CreationDrawing(picture, sizes: picture.photos.map { _ in Collage.Size(width, height) }))
  }

  @Test func aSinglePhotoKeepsItsShapeAndGetsTheLook() async throws {
    let drawing = try drawing(recipe(.styled, .noir, years: [2026]), 300, 400), image = picture(300, 400, red, lower: green)
    let pixels = try Pixels(try await drawing.jpeg { _, _ in image })
    #expect(pixels.width == 2400 && pixels.height == 3200)
    let above = pixels.color(500, 100), below = pixels.color(500, 1200)
    for color in [above, below] { #expect(color.max()! - color.min()! <= 4, "black and white") }
    #expect(below[0] > above[0] + 20, "the green half is lighter, and still the lower one")
  }

  @Test func aThenAndNowHasTheYearOnEachPhoto() async throws {
    let drawing = try drawing(recipe(.thenAndNow), 300, 400), images = [picture(300, 400, red), picture(300, 400, blue)]
    let pixels = try Pixels(try await drawing.jpeg { index, _ in images[index] })
    #expect(pixels.width == 3200)
    let design = try #require(drawing.design)
    for (index, frame) in Collage.frames(design.layout, count: 2, page: design.page).enumerated() {
      let box = frame.box, color = [red, blue][index], top = box.y + box.height - 92
      #expect(pixels.isNear(box.x + box.width / 2, box.y + 60, color))
      #expect(pixels.isNear(box.x + 44, top + 34, 0xFFFFFF), "the pill")
      #expect(pixels.isNear(box.x + 24 + 260, top + 34, color), "and beside it")
      let isWritten = stride(from: box.x + 44, to: box.x + 150, by: 1).contains { pixels.isNear($0, top + 34, 0x18191C, within: 60) }
      #expect(isWritten, "the year")
    }
  }

  @Test(arguments: [(300, 400, 540, 960), (400, 300, 960, 540)]) func aFilmIsItsFirstPhotoWithAStripOfFilmInItsCorner(_ width: Int, _ height: Int, _ wide: Int, _ high: Int) async throws {
    let photos = (1...8).map { Creation.Photo(id: remote($0), year: 2026, width: width, height: height) }
    let drawing = try #require(CreationDrawing(.init(make: .film, look: .none, photos: photos), sizes: [Collage.Size(Double(width), Double(height))]))
    let asked = Shared<[Int]>([]), first = picture(width, height, red, lower: blue)
    let image = try await drawing.image(width: 900) { index, _ in
      asked.change { $0.append(index) }
      return first
    }
    #expect(asked.value == [0] && image.width == wide && image.height == high && abs(drawing.ratio - Double(wide) / Double(high)) < 0.001)
    // Places are those of a page, which is so many wide.
    let pixels = try Pixels(image), unit = Collage.pageWidth / Double(wide), x = Collage.pageWidth / 2, y = Double(high) / 2 * unit
    #expect(pixels.isNear(x, 160 * unit, red) && pixels.isNear(x, (Double(high) - 160) * unit, blue), "the right way up")
    #expect(!pixels.isNear(x, y, 0xFFFFFF), "nothing asks to be played")
    let side = 540 * 0.16 * unit, left = Collage.pageWidth - side * 1.35, top = side * 0.35
    #expect(pixels.isNear(left + side * 0.5, top + side * 0.34, 0xFFFFFF) && pixels.isNear(left + side * 0.25, top + side * 0.26, 0xFFFFFF))
    #expect(pixels.color(left + side * 0.5, top + side * 0.1).allSatisfy { $0 < 100 }, "dark around it")
  }

  @Test func aStripIsOnPink() async throws {
    let picture = recipe(.strip, years: [2026, 2026, 2026]), drawing = try drawing(picture, 400, 400), image = FeatureCreateTests.picture(400, 400, red)
    let pixels = try Pixels(try await drawing.jpeg { _, _ in image })
    #expect(pixels.isNear(6, 6, 0xF6C9C4))
  }

  @Test func asksOnlyForThePixelsItShows() async throws {
    let drawing = try drawing(recipe(.styled, years: [2026]), 3000, 4000), asked = Shared<[Int]>([]), image = picture(30, 40, red)
    let small = try await drawing.image(width: 300) { _, side in
      asked.change { $0.append(side) }
      return image
    }
    #expect(small.width == 300 && small.height == 400)
    #expect(asked.value == [300])
  }

  /// The system reads the file back, so this does not repeat what the writer believes about the format.
  @Test func aFlipbookIsAGifInTheShapeOfItsFirstPhoto() async throws {
    let colors = [red, green, blue, 0xF0F0EB, 0x181818], shapes = [(300, 400), (300, 400), (400, 300), (300, 400), (300, 400)]
    let picture = recipe(.flipbook, years: Array(repeating: 2026, count: 5))
    let drawing = try #require(CreationDrawing(picture, sizes: shapes.map { Collage.Size(Double($0.0), Double($0.1)) }))
    let images = zip(colors, shapes).map { FeatureCreateTests.picture($1.0, $1.1, $0, lower: 0x808080) }
    let frames = try await drawing.frames { index, _ in images[index] }
    #expect(frames.allSatisfy { $0.width == 600 && $0.height == 800 })

    let data = try await CreationDrawing.gif(frames), file = try #require(CGImageSourceCreateWithData(data as CFData, nil))
    #expect(CGImageSourceGetType(file) as String? == "com.compuserve.gif")
    #expect(CGImageSourceGetCount(file) == 8)
    let about = try #require(CGImageSourceCopyProperties(file, nil) as? [CFString: Any])
    #expect((about[kCGImagePropertyGIFDictionary] as? [CFString: Any])?[kCGImagePropertyGIFLoopCount] as? Int == 0, "over and over")
    for (at, index) in [0, 1, 2, 3, 4, 3, 2, 1].enumerated() {
      let about = try #require(CGImageSourceCopyPropertiesAtIndex(file, at, nil) as? [CFString: Any])
      let one = about[kCGImagePropertyGIFDictionary] as? [CFString: Any]
      #expect(one?[kCGImagePropertyGIFUnclampedDelayTime] as? Double == 0.14)
      let pixels = Pixels(try #require(CGImageSourceCreateImageAtIndex(file, at, nil)))
      #expect(pixels.isNear(500, 200, colors[index], within: 8), "photo \(index) at \(at)")
      #expect(pixels.isNear(500, 1100, 0x808080, within: 8), "its lower half is the lower one")
    }
  }

  @Test func needsAShapeForEveryPhoto() {
    #expect(CreationDrawing(recipe(.collage), sizes: [Collage.Size(4, 3)]) == nil)
    #expect(CreationDrawing(recipe(.collage), sizes: [Collage.Size(4, 3), Collage.Size(0, 3)]) == nil)
    #expect(CreationDrawing(recipe(.styled, years: []), sizes: []) == nil)
  }
}
