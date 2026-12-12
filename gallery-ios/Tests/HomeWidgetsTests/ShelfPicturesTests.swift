import CoreGraphics
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import HomeWidgets

/// Decoding in the extension (35.3): to fill the widget, never past twice its longer side, and only what the app wrote.
struct ShelfPicturesTests {
  @Test func aPanoramaIsDecodedAtTwiceTheWidgetsLongerSideAtMost() {
    // Filling a small widget with a 10:1 panorama would take 5100 pixels.
    #expect(ShelfPictures.decodeSide(width: 20000, height: 2000, target: CGSize(width: 510, height: 510)) == 1020)
    // A photo of the widget's shape needs no more than the widget.
    #expect(ShelfPictures.decodeSide(width: 3000, height: 2000, target: CGSize(width: 1092, height: 728)) == 1092)
    #expect(ShelfPictures.decodeSide(width: 2000, height: 3000, target: CGSize(width: 1092, height: 510)) == 1638)
    #expect(ShelfPictures.decodeSide(width: 0, height: 10, target: CGSize(width: 10, height: 10)) == 1)
  }

  @Test(arguments: WidgetPlannerTests.families)
  func whatIsDecodedHasTheWidgetsShape(_ family: String, _ pixels: CGSize) throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: folder) }
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let file = folder.appendingPathComponent("a.jpg")
    try #require(ShelfPictures.encode(makePicture(width: 4000, height: 3000))).write(to: file)
    let image = try #require(ShelfPictures.decode(file, target: pixels), "\(family)")
    #expect(abs(Double(image.width) / Double(image.height) - pixels.width / pixels.height) < 0.02, "\(family)")
    #expect(max(image.width, image.height) <= Int(max(pixels.width, pixels.height)) * 2)
  }

  @Test func whatTheAppCannotHaveWrittenIsNotDecoded() throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: folder) }
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    let large = folder.appendingPathComponent("large.jpg")
    let out = NSMutableData()
    let target = try #require(CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil))
    CGImageDestinationAddImage(target, makePicture(width: 3000, height: 200), nil)
    #expect(CGImageDestinationFinalize(target))
    try (out as Data).write(to: large)
    #expect(ShelfPictures.decode(large, target: CGSize(width: 100, height: 100)) == nil)
    let bytes = folder.appendingPathComponent("bytes.jpg")
    try Data(count: ShelfBounds.standard.bytesPerPicture + 1).write(to: bytes)
    #expect(ShelfPictures.decode(bytes, target: CGSize(width: 100, height: 100)) == nil)
    #expect(ShelfPictures.decode(folder.appendingPathComponent("none.jpg"), target: CGSize(width: 100, height: 100)) == nil)
  }
}
