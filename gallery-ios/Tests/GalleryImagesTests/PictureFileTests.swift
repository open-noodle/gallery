import CoreGraphics
import CoreImage
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import GalleryImages

/// Files of pictures made here.
enum Made {
  static func image(_ w: Int, _ h: Int) throws -> CGImage {
    let c = try #require(Bitmap.context(w, h))
    c.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1))
    c.fill(CGRect(x: 0, y: 0, width: w, height: h / 2))
    return try #require(c.makeImage())
  }

  static func file(_ type: UTType, _ images: [CGImage], each: [CFString: Any] = [:], all: [CFString: Any] = [:]) throws -> Data {
    let data = NSMutableData()
    let out = try #require(CGImageDestinationCreateWithData(data, type.identifier as CFString, images.count, nil))
    CGImageDestinationSetProperties(out, all as CFDictionary)
    for i in images { CGImageDestinationAddImage(out, i, each as CFDictionary) }
    try #require(CGImageDestinationFinalize(out))
    return data as Data
  }

  static func gif(frames: Int, delay: Double = 0.2, loops: Int = 0) throws -> Data {
    try file(
      .gif, (0..<frames).map { _ in try image(40, 30) }, each: [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: delay]],
      all: [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFLoopCount: loops]])
  }

  /// A JPEG that says it is this large, and is not.
  static func boast(_ w: Int, _ h: Int, progressive: Bool = false) throws -> Data {
    var data = try file(.jpeg, [image(16, 16)], each: [kCGImagePropertyJFIFDictionary: [kCGImagePropertyJFIFIsProgressive: progressive]])
    let at = try #require(data.indices.first { data[$0] == 0xFF && [0xC0, 0xC2].contains(data[$0 + 1]) })
    #expect((data[at + 1] == 0xC2) == progressive)
    for (k, v) in [h >> 8, h & 255, w >> 8, w & 255].enumerated() { data[at + 5 + k] = UInt8(v) }
    return data
  }
}

/// Decoding within limits, whatever a file says of itself (15.2, 15.4).
struct PictureFileTests {
  @Test func aPictureIsDecodedAsLargeAsItIsNeeded() throws {
    let file = PictureFile(try Made.file(.jpeg, [Made.image(400, 300)]))
    let small = try #require(file.decode(long: 100))
    #expect((small.width, small.height) == (100, 75))
    let whole = try #require(file.decode(long: 9999))
    #expect((whole.width, whole.height) == (400, 300), "never larger than it is")
  }

  @Test func aTurnedPictureIsShownUpright() throws {
    let file = PictureFile(try Made.file(.jpeg, [Made.image(400, 300)], each: [kCGImagePropertyOrientation: 6]))
    let info = try #require(file.info)
    #expect((info.width, info.height) == (300, 400) && info.ratio == 0.75)
    let image = try #require(file.decode(long: 200))
    #expect((image.width, image.height) == (150, 200))
  }

  @Test(arguments: [UTType.jpeg, .png, .heic, .gif, .tiff, .bmp])
  func formatsOfTheSystem(_ type: UTType) throws {
    #expect(PictureFile(try Made.file(type, [Made.image(64, 48)])).decode(long: 32)?.width == 32)
  }

  @Test func noPictureIsLargerThanTheLimits() {
    func limited(_ w: Int, _ h: Int) -> Int { PictureFile.limited(99_999, .init(width: w, height: h, frames: 1, isSafe: true)) }
    #expect(limited(6000, 4000) == 6000, "24 megapixels are whole")
    let large = Double(limited(16000, 12500))
    #expect(large * large * 12500 / 16000 <= Double(PictureFile.mostPixels) && large > 5500)
    #expect(limited(30000, 1000) == PictureFile.mostSide, "a panorama")
    #expect(PictureFile.limited(1290, .init(width: 6000, height: 4000, frames: 1, isSafe: true)) == 1290)
  }

  @Test func aFileThatSaysItIsHugeIsNotDecoded() throws {
    let file = PictureFile(try Made.boast(9_000, 9_000, progressive: true))
    #expect(file.info?.width == 9_000 && file.info?.isSafe == false, "a progressive one is held in memory whole")
    #expect(file.decode(long: 100) == nil && file.animation(long: 100) == nil)
    #expect(PictureFile(try Made.boast(9_000, 9_000)).info?.isSafe == true)
    #expect(PictureFile(try Made.boast(7_000, 7_000, progressive: true)).info?.isSafe == true)
    // ImageIO does not believe files that say much more, so what is decided about them is asked directly.
    func safe(_ w: Int, _ h: Int, parts: Bool = false, frames: Int = 1) -> Bool { PictureFile.isSafe(w, h, inParts: parts, frames: frames) }
    #expect(safe(16_320, 12_240, parts: true), "a phone's 200 megapixels")
    #expect(!safe(16_320, 12_240) && !safe(16_000, 16_000, parts: true) && !safe(.max, 2, parts: true))
    #expect(safe(500, 500, frames: 5_000) && !safe(500, 500, frames: 5_001))
    #expect(PictureFile(Data("<html>".utf8)).info == nil && PictureFile(Data()).decode(long: 10) == nil)
  }

  @Test func aCutFileShowsWhatThereIsOrNothing() throws {
    let whole = try Made.file(.jpeg, [Made.image(800, 600)])
    #expect(PictureFile(whole.prefix(10)).decode(long: 100) == nil, "no picture without its header")
    let half = try #require(PictureFile(whole.prefix(whole.count / 2)).decode(long: 100), "the top of it")
    #expect((half.width, half.height) == (100, 75))
  }

  @Test func aPictureThatMovesHasFramesTimesAndLoops() throws {
    let file = PictureFile(try Made.gif(frames: 3, delay: 0.2, loops: 2))
    let moving = try #require(file.animation(long: 100))
    #expect(moving.frames == 3 && moving.loops == 2 && abs(moving.delay(1) - 0.2) < 0.001)
    #expect(moving.image(2)?.width == 40 && moving.image(0)?.height == 30)
    #expect(try #require(PictureFile(try Made.gif(frames: 2)).animation(long: 10)).loops == nil)
    #expect(PictureFile(try Made.gif(frames: 1)).animation(long: 100) == nil)
    #expect(PictureFile(try Made.file(.tiff, [Made.image(9, 9), Made.image(9, 9)])).animation(long: 9) == nil, "pages, not frames")
  }

  @Test func whatIsTooFastIsShownAsBrowsersDo() throws {
    let moving = try #require(PictureFile(try Made.gif(frames: 2, delay: 0)).animation(long: 100))
    #expect(moving.delay(0) == 0.1)
  }

  @Test func itIsDecodedForTheBoxItHasToFill() {
    #expect(PictureFile.long(1.5, in: CGSize(width: 1200, height: 2600)) == 1200)
    #expect(PictureFile.long(0.5, in: CGSize(width: 1200, height: 2600)) == 2400)
    #expect(PictureFile.long(0.5, in: CGSize(width: 1200, height: 1000)) == 1000)
    #expect(PictureFile.long(.nan, in: CGSize(width: 12, height: 10)) == 12)
  }

  /// What is brighter than white is kept for the viewer and only there.
  @Test func aPictureWithMoreThanWhiteKeepsItWhenAsked() throws {
    let bright = CIImage(color: CIColor(red: 3, green: 3, blue: 3, colorSpace: CGColorSpace(name: CGColorSpace.extendedLinearSRGB)!)!)
      .cropped(to: CGRect(x: 0, y: 0, width: 64, height: 64))
    let plain = CIImage(color: .white).cropped(to: CGRect(x: 0, y: 0, width: 64, height: 64))
    let space = try #require(CGColorSpace(name: CGColorSpace.displayP3))
    let data = try CIContext().heifRepresentation(of: plain, format: .RGBA8, colorSpace: space, options: [.hdrImage: bright])
    let file = PictureFile(try #require(data))
    let hdr = try #require(file.decode(long: 64, hdr: true)), sdr = try #require(file.decode(long: 64))
    func isBright(_ i: CGImage) throws -> Bool {
      let space = try #require(i.colorSpace)
      return CGColorSpaceUsesExtendedRange(space) || CGColorSpaceUsesITUR_2100TF(space)
    }
    #expect(try isBright(hdr))
    #expect(try !isBright(sdr))
  }
}
