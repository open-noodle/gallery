import CoreGraphics
import Foundation
import ImageIO
import Synchronization
import Testing
import zlib
@_spi(Bench) @testable import GalleryImages

private let folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
  .deletingLastPathComponent().appendingPathComponent("fixtures/images")

func imageFixture(_ name: String) throws -> Data { try Data(contentsOf: folder.appendingPathComponent(name)) }

/// Red, green, blue and white in the corners.
private func corners(_ image: CGImage) throws -> [[Int]] {
  let context = try #require(Bitmap.context(image.width, image.height))
  context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
  let pixels = try #require(context.data).assumingMemoryBound(to: UInt8.self)
  func at(_ x: Double, _ y: Double) -> [Int] {
    let px = Int(Double(image.width - 1) * x), py = Int(Double(image.height - 1) * y)
    let p = pixels + py * context.bytesPerRow + px * 4
    return [Int(p[2]), Int(p[1]), Int(p[0])]
  }
  return [at(0.2, 0.2), at(0.8, 0.2), at(0.2, 0.8), at(0.8, 0.8)]
}

private func isNear(_ a: [Int], _ b: [Int]) -> Bool { zip(a, b).allSatisfy { abs($0 - $1) < 60 } }

/// A PNG of one color, small as a file whatever its size is.
func pngBomb(_ width: Int, _ height: Int, interlaced: Bool, depth: Int = 1) throws -> Data {
  func number(_ n: Int) -> Data { withUnsafeBytes(of: UInt32(n).bigEndian) { Data($0) } }
  func chunk(_ type: String, _ data: Data) -> Data {
    let body = Data(type.utf8) + data
    let sum = body.withUnsafeBytes { crc32(0, $0.bindMemory(to: UInt8.self).baseAddress, uInt(body.count)) }
    return number(data.count) + body + number(Int(sum))
  }
  var stream = z_stream()
  #expect(deflateInit_(&stream, 9, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK)
  var packed = Data(), row = [UInt8](repeating: 0, count: 1 << 16), out = [UInt8](repeating: 0, count: 1 << 16)
  // The passes of an interlaced one have a little more than the rows of another.
  var left = (width * depth / 8 + 2) * height + (interlaced ? height * 8 + width : 0)
  while left > 0 || stream.avail_out == 0 {
    let n = min(left, row.count)
    left -= n
    row.withUnsafeMutableBufferPointer { input in
      stream.next_in = input.baseAddress
      stream.avail_in = uInt(n)
      repeat {
        out.withUnsafeMutableBufferPointer { output in
          stream.next_out = output.baseAddress
          stream.avail_out = uInt(output.count)
          deflate(&stream, left > 0 ? Z_NO_FLUSH : Z_FINISH)
          packed.append(output.baseAddress!, count: output.count - Int(stream.avail_out))
        }
      } while stream.avail_out == 0
    }
  }
  deflateEnd(&stream)
  let header = number(width) + number(height) + Data([UInt8(depth), 0, 0, 0, interlaced ? 1 : 0])
  return Data([0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10]) + chunk("IHDR", header) + chunk("IDAT", packed) + chunk("IEND", Data())
}

struct DecodeTests {
  /// All are 120 by 80, or turned into it.
  @Test(arguments: ["quad.jpg", "turned.jpg", "quad.png", "quad.webp", "quad.heic", "quad.avif", "animated.gif", "animated.webp"])
  func everyFormatHasItsColorsWhereTheyBelong(_ name: String) throws {
    let data = try imageFixture(name)
    let whole = try Decode.picture(data, side: 40, isSquare: false, .thumbnail)
    #expect(whole.width == 60 && whole.height == 40, "\(name): \(whole.width) by \(whole.height)")
    let square = try Decode.picture(data, side: 40, isSquare: true, .thumbnail)
    #expect(square.width == 40 && square.height == 40)
    let colors = [[255, 0, 0], [0, 255, 0], [0, 0, 255], [255, 255, 255]]
    if !name.hasPrefix("animated") {
      for image in [whole, square] {
        let found = try corners(image)
        #expect(zip(found, colors).allSatisfy(isNear), "\(name): \(found)")
      }
    }
    #expect(try Decode.picture(data, side: 4_000, isSquare: false, .thumbnail).width == 120, "never larger than it is")
  }

  @Test func jpegXl() throws {
    let image = try Decode.picture(try imageFixture("quad.jxl"), side: 8, isSquare: false, .thumbnail)
    #expect(image.width == 8 && image.height == 8)
  }

  @Test func aCamerasRawFileIsAnOriginalAndNoThumbnail() throws {
    let data = try imageFixture("turned.dng")
    #expect(throws: ImageError.undecodable) { try Decode.picture(data, side: 40, isSquare: true, .thumbnail) }
    #expect(throws: ImageError.undecodable) { try Decode.picture(data, side: 40, isSquare: true, .preview) }
    // Its raw data is not there, only a preview: what comes of it is the system's, but nothing may break.
    _ = try? Decode.picture(data, side: 40, isSquare: true, .original)
  }

  @Test func aPanoramaFitsIntoATexture() throws {
    let data = try pngBomb(12_000, 60, interlaced: false, depth: 8)
    #expect(try Decode.picture(data, side: 60, isSquare: false, .preview).width == Decode.longest)
    let cell = try Decode.picture(data, side: 60, isSquare: true, .preview)
    #expect(cell.width == 60 && cell.height == 60)
  }

  @Test(arguments: [(60_000, 60_000), (1_000_000, 1_000), (30_000, 10_000), (100, 1_000_000)], [false, true])
  func aSmallFileOfAnImmensePictureIsRefusedBeforeItIsRead(_ size: (Int, Int), _ interlaced: Bool) throws {
    let data = try pngBomb(size.0, size.1, interlaced: interlaced)
    #expect(data.count < 2_000_000)
    let start = ContinuousClock.now
    for limits in [DecodeLimits.thumbnail, .preview, .original] where size.0 * size.1 > limits.wholePixels {
      #expect(throws: ImageError.undecodable) { try Decode.picture(data, side: 300, isSquare: true, limits) }
    }
    // Not what the Mac is busy with, but orders of magnitude.
    #expect(ContinuousClock.now - start < .seconds(5))
  }

  @Test func aLargePhotoIsOne() throws {
    // 108 megapixels that can be read in part.
    #expect(DecodeLimits.original.pixels >= 200_000_000)
    let data = try pngBomb(12_000, 9_000, interlaced: false)
    #expect(try Decode.picture(data, side: 300, isSquare: true, .original).width == 300)
  }

  @Test func whatIsNoPictureIsNone() throws {
    let png = try imageFixture("quad.png")
    for data in [Data(), Data(repeating: 3, count: 100), png.prefix(png.count / 2), Data("<svg/>".utf8), Data("%PDF-1.4".utf8)] {
      #expect(throws: ImageError.undecodable) { try Decode.picture(data, side: 40, isSquare: false, .original) }
    }
    let big = png + Data(repeating: 0, count: DecodeLimits.thumbnail.bytes)
    #expect(throws: ImageError.undecodable) { try Decode.picture(big, side: 40, isSquare: false, .thumbnail) }
  }

  @Test func whatTheSystemCanReadAndNobodySendsIsNotRead() throws {
    // An icon, a PDF, a Photoshop file or a TIFF is no thumbnail of any server's.
    let context = try #require(Bitmap.context(8, 8))
    let image = try #require(context.makeImage())
    for type in ["public.tiff", "com.microsoft.bmp", "com.apple.icns", "public.jpeg-2000"] {
      let data = NSMutableData()
      guard let target = CGImageDestinationCreateWithData(data, type as CFString, 1, nil) else { continue }
      CGImageDestinationAddImage(target, image, nil)
      CGImageDestinationFinalize(target)
      guard data.length > 0 else { continue }
      #expect(throws: ImageError.undecodable, "\(type)") { try Decode.picture(data as Data, side: 4, isSquare: false, .preview) }
    }
  }
}

struct DecodeQueueTests {
  @Test func whatTakesTooLongIsGivenUpAndHoldsNobody() async throws {
    let queue = DecodeQueue(width: 1, patience: 0.05)
    let open = DispatchSemaphore(value: 0)
    let late = Task { try await queue.run { open.wait() } }
    await #expect(throws: ImageError.undecodable) { try await late.value }
    #expect(queue.stuck == 1 && queue.running == 0)
    #expect(try await queue.run { 7 } == 7)
    open.signal()
    for _ in 0..<2_000 where queue.stuck > 0 { try await Task.sleep(for: .milliseconds(1)) }
    #expect(queue.stuck == 0 && queue.running == 0)
  }

  @Test func manyThatTakeTooLongNeverMakeMoreThreadsThanAFew() async throws {
    let queue = DecodeQueue(width: 1, patience: 0.02)
    let open = DispatchSemaphore(value: 0)
    let began = Mutex(0)
    await withTaskGroup(of: Void.self) { group in
      for _ in 0..<12 {
        group.addTask {
          _ = try? await queue.run {
            began.withLock { $0 += 1 }
            open.wait()
          }
        }
      }
      for _ in 0..<500 where began.withLock({ $0 }) < 5 { try? await Task.sleep(for: .milliseconds(1)) }
      try? await Task.sleep(for: .milliseconds(100))
      #expect(began.withLock { $0 } <= 5)
      for _ in 0..<12 { open.signal() }
    }
    for _ in 0..<2_000 where queue.running + queue.stuck > 0 { try await Task.sleep(for: .milliseconds(1)) }
    #expect(queue.stuck == 0 && queue.running == 0)
  }

  @Test(.timeLimit(.minutes(1))) func oneThatWasCancelledBeforeItBeganNeverBegins() async throws {
    let queue = DecodeQueue(width: 1, patience: 60)
    let open = DispatchSemaphore(value: 0), began = Mutex(false)
    async let first: Void = queue.run { open.wait() }
    for _ in 0..<1_000 where queue.running == 0 { try await Task.sleep(for: .milliseconds(1)) }
    let second = Task { try await queue.run { began.withLock { $0 = true } } }
    try await Task.sleep(for: .milliseconds(20))
    second.cancel()
    await #expect(throws: CancellationError.self) { try await second.value }
    open.signal()
    _ = try await first
    #expect(try await queue.run { 1 } == 1)
    #expect(!began.withLock { $0 })
  }

  @Test(.timeLimit(.minutes(1))) func whoIsCancelledIsAnsweredOnce() async throws {
    let queue = DecodeQueue(width: 2, patience: 60)
    for i in 0..<200 {
      let task = Task { try await queue.run { i } }
      if i % 3 == 0 { await Task.yield() }
      task.cancel()
      _ = await task.result
    }
    #expect(try await queue.run { 1 } == 1)
  }
}
