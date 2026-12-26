import CoreGraphics
import CoreModel
import Foundation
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

  @Test func needsAShapeForEveryPhoto() {
    #expect(CreationDrawing(recipe(.collage), sizes: [Collage.Size(4, 3)]) == nil)
    #expect(CreationDrawing(recipe(.collage), sizes: [Collage.Size(4, 3), Collage.Size(0, 3)]) == nil)
    #expect(CreationDrawing(recipe(.styled, years: []), sizes: []) == nil)
  }
}
