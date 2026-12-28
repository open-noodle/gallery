import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Testing
@testable import FeatureEditor

/// The colour preview against the server's arithmetic (`AdjustPainter`, held to the server's own cases in `ImageAdjustTests` and
/// `EditorFixtureTests`), so that no colour management comes between: every one of 4,096 colours and, where `GALLERY_FX` names the prototype's `fx` folder, its photos.
struct AdjustPreviewTests {
  static let settings: [ImageAdjust] = [
    ImageAdjust(exposure: 50), ImageAdjust(exposure: -60), ImageAdjust(contrast: 50), ImageAdjust(contrast: -50),
    ImageAdjust(saturation: 100), ImageAdjust(saturation: -100), ImageAdjust(saturation: -50), ImageAdjust(invert: true),
    ImageAdjust(exposure: 100, contrast: -50), ImageAdjust(exposure: 20, contrast: 30, saturation: -50, invert: true),
    ImageAdjust(exposure: -40, invert: true), ImageAdjust(exposure: 33, contrast: 77, saturation: 61),
    ImageAdjust(exposure: -100, contrast: 100, saturation: -100, invert: true),
    Look.golden.adjust(strength: 100), Look.film.adjust(strength: 60), Look.noir.adjust(strength: 100, invert: true),
  ]

  /// Sixteen levels of each channel, 0 to 255.
  static func cube() -> CGImage {
    var bytes = [UInt8](repeating: 255, count: 64 * 64 * 4)
    for i in 0..<4096 {
      let r = i % 16, g = (i / 16) % 16, b = i / 256
      bytes[i * 4] = UInt8(r * 17)
      bytes[i * 4 + 1] = UInt8(g * 17)
      bytes[i * 4 + 2] = UInt8(b * 17)
    }
    return image(bytes, 64, 64)
  }

  static func image(_ bytes: [UInt8], _ w: Int, _ h: Int) -> CGImage {
    let ctx = CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    bytes.withUnsafeBytes { ctx.data!.copyMemory(from: $0.baseAddress!, byteCount: bytes.count) }
    return ctx.makeImage()!
  }

  /// RGBA bytes as stored, without colour management.
  static func pixels(_ image: CGImage) -> [UInt8] {
    let w = image.width, h = image.height
    let ctx = CGContext(
      data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4, space: image.colorSpace ?? CGColorSpace(name: CGColorSpace.sRGB)!,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)!
    ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
    let p = ctx.data!.bindMemory(to: UInt8.self, capacity: w * h * 4)
    return Array(UnsafeBufferPointer(start: p, count: w * h * 4))
  }

  /// The largest difference of any channel of any pixel.
  static func worst(_ source: CGImage, _ adjust: ImageAdjust) throws -> Int {
    let preview = try #require(AdjustPreview.draw(source, adjust))
    let a = pixels(source), b = pixels(preview)
    #expect(a.count == b.count)
    var worst = 0
    var expected = a
    let painter = AdjustPainter(adjust, width: source.width, height: source.height)
    expected.withUnsafeMutableBufferPointer { painter.paint($0.baseAddress!, bytesPerRow: source.width * 4, rows: 0..<source.height) }
    for i in 0..<a.count where i % 4 != 3 { worst = max(worst, abs(Int(expected[i]) - Int(b[i]))) }
    return worst
  }

  @Test(arguments: settings)
  func everyColourWithinOneLevel(_ adjust: ImageAdjust) throws {
    #expect(try Self.worst(Self.cube(), adjust) <= 1, "\(adjust)")
  }

  @Test func neutralIsTheSamePicture() {
    let cube = Self.cube()
    #expect(AdjustPreview.draw(cube, .neutral) === cube)
  }

  /// A white bar across the middle of a grey photo, straightened: its right end goes down with a clockwise turn.
  @Test func straighteningTurnsClockwiseAndFillsTheFrame() throws {
    var bytes = [UInt8](repeating: 60, count: 80 * 60 * 4)
    for y in 28..<32 { for x in 0..<80 { for c in 0..<3 { bytes[(y * 80 + x) * 4 + c] = 255 } } }
    let out = Self.pixels(try #require(AdjustPreview.draw(Self.image(bytes, 80, 60), ImageAdjust(straighten: 15))))
    func light(_ x: Int) -> Int { (0..<60).max { out[($0 * 80 + x) * 4] < out[($1 * 80 + x) * 4] }! }
    #expect(light(75) > 36 && light(4) < 24)
    #expect(stride(from: 0, to: out.count, by: 4).allSatisfy { out[$0] >= 55 }, "no black corner")
  }

  @Test func whatNobodyWaitsForIsNotDrawn() async {
    let cube = Self.cube(), preview = AdjustPreview()
    let task = Task { () -> Bool in
      while !Task.isCancelled { await Task.yield() }
      return await preview.image(cube, ImageAdjust(exposure: 20)) == nil
    }
    task.cancel()
    #expect(await task.value)
  }

  /// Run with `GALLERY_FX=/path/to/gallery-ios/Bench/fx`: the first ten photos, each setting.
  @Test func realPhotosWithinOneLevel() throws {
    guard let folder = ProcessInfo.processInfo.environment["GALLERY_FX"] else { return }
    let dir = URL(fileURLWithPath: folder).appendingPathComponent("p")
    let names = try FileManager.default.contentsOfDirectory(atPath: dir.path).sorted().prefix(10)
    var seen = 0, worst = 0
    for name in names {
      guard let src = CGImageSourceCreateWithURL(dir.appendingPathComponent(name) as CFURL, nil),
            let photo = CGImageSourceCreateImageAtIndex(src, 0, nil) else { continue }
      seen += 1
      for adjust in Self.settings { worst = max(worst, try Self.worst(photo, adjust)) }
    }
    #expect(seen > 0)
    #expect(worst <= 1, "worst \(worst) over \(seen) photos")
  }
}
