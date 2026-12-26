import CoreGraphics
import CoreModel
import Foundation
import ImageIO
import Observation
import Synchronization

/// The uploaded stickers that marks show, by their ids.
public final class StickerPictures: Sendable {
  public static let shared = StickerPictures()
  private let all = Mutex<[String: CGImage]>([:])

  public subscript(_ id: String) -> CGImage? { all.withLock { $0[id] } }

  /// False when it is no picture.
  @discardableResult
  public func add(_ data: Data, as id: String) -> Bool {
    guard let made = Self.decoded(data, longest: OwnStickers.mostEdge) else { return false }
    all.withLock { $0[id] = made }
    return true
  }

  /// In the colours a browser draws in, turned as the file says.
  static func decoded(_ data: Data, longest: Int) -> CGImage? {
    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceThumbnailMaxPixelSize: longest,
      kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
    ]
    guard let source = CGImageSourceCreateWithData(data as CFData, nil),
          let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary),
          let context = CGContext(
            data: nil, width: image.width, height: image.height, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpace(name: CGColorSpace.sRGB)!,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    context.draw(image, in: CGRect(x: 0, y: 0, width: image.width, height: image.height))
    return context.makeImage()
  }
}

/// The stickers someone uploaded, the newest first. They are on the server, so every device has them.
@MainActor @Observable public final class OwnStickers {
  /// The server takes no larger one, in pixels and as base64.
  nonisolated static let mostEdge = 512, mostLetters = 1_200_000

  struct NoPicture: Error {}

  @ObservationIgnored private let calls: StickerCalls
  public private(set) var ids: [String] = []
  /// The server knows them; until it has answered nothing is offered.
  public private(set) var isKnown = false
  private(set) var small: [String: CGImage] = [:]

  init(_ calls: StickerCalls) { self.calls = calls }

  public func load() async {
    guard let all = try? await calls.list() else { return }
    ids = all
    isKnown = true
  }

  /// Its picture to choose it by.
  func loadSmall(_ id: String) async {
    guard small[id] == nil, let data = try? await calls.picture(id) else { return }
    small[id] = await Task.detached { StickerPictures.decoded(data, longest: 160) }.value
  }

  /// Fetches it, so that it can be drawn.
  func prepare(_ id: String) async throws {
    if StickerPictures.shared[id] != nil { return }
    let data = try await calls.picture(id)
    guard await Task.detached(operation: { StickerPictures.shared.add(data, as: id) }).value else { throw NoPicture() }
  }

  /// Any picture a phone has, made small enough.
  func upload(_ file: Data) async throws -> String {
    guard let png = await Task.detached(operation: { Self.png(file) }).value else { throw NoPicture() }
    let id = try await calls.add(png)
    await Task.detached { _ = StickerPictures.shared.add(png, as: id) }.value
    ids = [id] + ids.filter { $0 != id }
    return id
  }

  /// Photos it is on keep it.
  func remove(_ id: String) async throws {
    try await calls.remove(id)
    ids.removeAll { $0 == id }
  }

  nonisolated static func png(_ file: Data, mostLetters: Int = mostLetters) -> Data? {
    var edge = Double(mostEdge)
    while edge >= 1 {
      guard let image = StickerPictures.decoded(file, longest: Int(edge)) else { return nil }
      let out = NSMutableData()
      guard let made = CGImageDestinationCreateWithData(out, "public.png" as CFString, 1, nil) else { return nil }
      CGImageDestinationAddImage(made, image, nil)
      guard CGImageDestinationFinalize(made) else { return nil }
      if (out.count + 2) / 3 * 4 <= mostLetters { return out as Data }
      edge *= 0.8
    }
    return nil
  }
}
