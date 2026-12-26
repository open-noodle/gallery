import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Testing
@testable import UIEditing
@testable import FeatureEditor

/// The file a photo of this device becomes: every tool in the server's order, and what its file says of itself.
struct DeviceCopyTests {
  static let red: [UInt8] = [255, 0, 0], green: [UInt8] = [0, 255, 0], blue: [UInt8] = [0, 0, 255], white: [UInt8] = [255, 255, 255]

  /// Four colours: red and green above blue and white.
  static func quarters(_ w: Int = 80, _ h: Int = 40) -> CGImage {
    var bytes: [UInt8] = []
    for y in 0..<h { for x in 0..<w { bytes += (y < h / 2 ? (x < w / 2 ? red : green) : (x < w / 2 ? blue : white)) + [255] } }
    return AdjustPreviewTests.image(bytes, w, h)
  }

  static func file(_ image: CGImage, _ facts: [CFString: Any] = [:], type: String = "public.png") -> Data {
    let out = NSMutableData(), to = CGImageDestinationCreateWithData(out, type as CFString, 1, nil)!
    CGImageDestinationAddImage(to, image, facts as CFDictionary)
    CGImageDestinationFinalize(to)
    return out as Data
  }

  /// The colours in the middle of the four quarters, by rows.
  static func corners(_ image: CGImage) -> [[UInt8]] {
    let canvas = PhotoCanvas.canvas(image, image.width, image.height)!
    canvas.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    let p = canvas.data!.assumingMemoryBound(to: UInt8.self)
    return [(1, 1), (3, 1), (1, 3), (3, 3)].map { x, y in
      let at = y * image.height / 4 * canvas.bytesPerRow + x * image.width / 4 * 4
      return [p[at], p[at + 1], p[at + 2]]
    }
  }

  static func decoded(_ data: Data) -> (CGImage, [CFString: Any]) {
    let source = CGImageSourceCreateWithData(data as CFData, nil)!
    return (CGImageSourceCreateImageAtIndex(source, 0, nil)!, CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as! [CFString: Any])
  }

  @Test func itIsMirroredThenTurnedClockwise() throws {
    var t = TransformDraft(size: PixelSize(width: 80, height: 40))
    func made() throws -> CGImage { try #require(DeviceCopy.draw(Self.quarters(), .neutral, t)) }
    #expect(Self.corners(try made()) == [Self.red, Self.green, Self.blue, Self.white])
    t.rotate(clockwise: true)
    let turned = try made()
    #expect(turned.width == 40 && turned.height == 80)
    #expect(Self.corners(turned) == [Self.blue, Self.red, Self.white, Self.green])
    t.flip(.horizontal)
    #expect(Self.corners(try made()) == [Self.red, Self.blue, Self.green, Self.white], "mirrored as it is seen")
    t.rotate(clockwise: true)
    #expect(Self.corners(try made()) == [Self.green, Self.red, Self.white, Self.blue])
  }

  @Test func theCropIsCutFromTheUnturnedPhoto() throws {
    var t = TransformDraft(size: PixelSize(width: 80, height: 40))
    t.crop = UnitRect(x: 0.5, y: 0, width: 0.5, height: 0.5)
    let made = try #require(DeviceCopy.draw(Self.quarters(), .neutral, t))
    #expect(made.width == 40 && made.height == 20 && Set(Self.corners(made)) == [Self.green])
    // The same part of a photo that was too large to be read whole.
    let small = try #require(DeviceCopy.draw(Self.quarters(40, 20), .neutral, t))
    #expect(small.width == 20 && small.height == 10 && Set(Self.corners(small)) == [Self.green])
  }

  /// What is saved is what the editor showed: the same drawing on all of the photo.
  @Test func theColoursAreThePreviews() throws {
    let photo = AdjustPreviewTests.cube(), look = Look.golden.adjust(strength: 100)
    let made = try #require(DeviceCopy.draw(photo, look, TransformDraft(size: PixelSize(width: 64, height: 64))))
    let shown = try #require(AdjustPreview.draw(photo, look))
    #expect(made.dataProvider?.data == shown.dataProvider?.data)
    #expect(made.dataProvider?.data != photo.dataProvider?.data)
  }

  @Test func whenWhereAndHowItWasTakenStays() throws {
    let facts: [CFString: Any] = [
      kCGImagePropertyOrientation: 6,
      kCGImagePropertyTIFFDictionary: [kCGImagePropertyTIFFMake: "Apple", kCGImagePropertyTIFFModel: "iPhone", kCGImagePropertyTIFFOrientation: 6] as [CFString: Any],
      kCGImagePropertyExifDictionary: [
        kCGImagePropertyExifDateTimeOriginal: "2024:06:01 10:20:30", kCGImagePropertyExifOffsetTimeOriginal: "+02:00",
        kCGImagePropertyExifFNumber: 1.8,
      ] as [CFString: Any],
      kCGImagePropertyGPSDictionary: [
        kCGImagePropertyGPSLatitude: 64.5, kCGImagePropertyGPSLatitudeRef: "N", kCGImagePropertyGPSLongitude: 21.25,
        kCGImagePropertyGPSLongitudeRef: "W",
      ] as [CFString: Any],
    ]
    let original = Self.file(Self.quarters(), facts, type: "public.jpeg")
    #expect(DeviceCopy.size(original) == PixelSize(width: 40, height: 80), "as it is shown")
    let size = try #require(DeviceCopy.size(original))
    let written = try #require(DeviceCopy.jpeg(original, .neutral, TransformDraft(size: size), taken: .now))
    let (image, p) = Self.decoded(written)
    #expect(image.width == 40 && image.height == 80, "the pixels are turned")
    #expect(p[kCGImagePropertyOrientation] as? Int ?? 1 == 1, "so the file says no turn")
    let tiff = try #require(p[kCGImagePropertyTIFFDictionary] as? [CFString: Any])
    #expect(tiff[kCGImagePropertyTIFFModel] as? String == "iPhone" && tiff[kCGImagePropertyTIFFOrientation] as? Int ?? 1 == 1)
    let exif = try #require(p[kCGImagePropertyExifDictionary] as? [CFString: Any])
    #expect(exif[kCGImagePropertyExifDateTimeOriginal] as? String == "2024:06:01 10:20:30")
    #expect(exif[kCGImagePropertyExifOffsetTimeOriginal] as? String == "+02:00")
    #expect(exif[kCGImagePropertyExifFNumber] as? Double == 1.8)
    #expect(exif[kCGImagePropertyExifPixelXDimension] as? Int == 40)
    let gps = try #require(p[kCGImagePropertyGPSDictionary] as? [CFString: Any])
    #expect(gps[kCGImagePropertyGPSLatitude] as? Double == 64.5 && gps[kCGImagePropertyGPSLongitudeRef] as? String == "W")
  }

  /// A screenshot's file has no date: without one it would be a photo of today.
  @Test func aFileWithoutADateGetsTheLibrarys() throws {
    let zone = try #require(TimeZone(secondsFromGMT: -5 * 3600))
    let taken = Date(timeIntervalSince1970: 1_700_000_000)
    let made = try #require(DeviceCopy.jpeg(
      Self.file(Self.quarters()), ImageAdjust(exposure: 20), TransformDraft(size: PixelSize(width: 80, height: 40)), taken: taken, zone: zone))
    let exif = try #require(Self.decoded(made).1[kCGImagePropertyExifDictionary] as? [CFString: Any])
    #expect(exif[kCGImagePropertyExifDateTimeOriginal] as? String == "2023:11:14 17:13:20")
    #expect(exif[kCGImagePropertyExifOffsetTimeOriginal] as? String == "-05:00")
  }

  @Test func whatIsNoPictureIsRefused() {
    #expect(DeviceCopy.size(Data("no picture".utf8)) == nil && DeviceCopy.picture(Data(), longest: 100) == nil)
    #expect(DeviceCopy.jpeg(Data([1, 2, 3]), .neutral, TransformDraft(size: PixelSize(width: 1, height: 1)), taken: .now) == nil)
  }

  @Test func theNameSaysItIsEdited() {
    func name(_ s: String) -> String { PhotoHere(key: DeviceKey("d"), name: s, taken: .now).editedName }
    #expect(name("IMG_1234.HEIC") == "IMG_1234_edited.jpg")
    #expect(name("IMG_1234_edited.jpg") == "IMG_1234_edited.jpg")
    #expect(name("holiday.2024.png") == "holiday.2024_edited.jpg" && name("") == "photo.jpg")
  }
}
