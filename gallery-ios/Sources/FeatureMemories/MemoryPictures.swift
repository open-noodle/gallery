import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryImages

/// Pictures of memories. Their photos may have no row here, so they are asked for by what is known of them instead of by key.
@MainActor
public final class MemoryPictures {
  public enum Size: Hashable, Sendable {
    case card, screen
  }

  /// The shorter side in pixels. Throws what `ImageLoader.load` does.
  public typealias Load = @Sendable (PhotoFacts, ImagePurpose, _ side: Int) async throws -> CGImage

  private struct Slot: Hashable {
    let row: RowKey
    let version: Int64
    let size: Size

    init(_ photo: MemoryPhoto, _ size: Size) {
      row = photo.facts.ref.row
      version = photo.facts.contentVersion
      self.size = size
    }
  }

  /// A phone's screen has about 14 MB, a tablet's 22: what is seen, what is beside it, and the cards.
  static let budget = 120 << 20

  private let load: Load
  private var images: [Slot: CGImage] = [:]
  private var order: [Slot] = []
  private var bytes = 0
  private var running: [Slot: Task<CGImage?, Never>] = [:]
  private var hashes: [Slot: CGImage] = [:]
  private var epoch = 0

  public init(_ load: @escaping Load) { self.load = load }

  public convenience init(_ loader: ImageLoader) {
    self.init { try await loader.load(ImageRequest($0, $1, side: $2)).image }
  }

  /// The sharpest there is now. Nothing is read or asked for.
  public func peek(_ photo: MemoryPhoto, _ size: Size) -> CGImage? {
    if size == .screen, let image = images[Slot(photo, .screen)] { return image }
    return images[Slot(photo, .card)] ?? hash(photo)
  }

  public func has(_ photo: MemoryPhoto, _ size: Size) -> Bool { images[Slot(photo, size)] != nil }

  /// 0xRRGGBB, of the whole photo.
  public static func color(_ photo: MemoryPhoto) -> UInt32 { photo.facts.thumbHash.map { ThumbHash.average($0) } ?? 0x777777 }

  /// So small that it is a blur.
  public func blur(_ photo: MemoryPhoto) -> CGImage? { hash(photo) }

  private func hash(_ photo: MemoryPhoto) -> CGImage? {
    let slot = Slot(photo, .card)
    if let known = hashes[slot] { return known }
    guard let bytes = photo.facts.thumbHash, let image = ThumbHash.decode(bytes) else { return nil }
    if hashes.count >= 300 { hashes = [:] }
    hashes[slot] = image
    return image
  }

  /// Nil when it cannot be had now. Whoever wants the same waits for the same.
  public func get(_ photo: MemoryPhoto, _ size: Size, side: Int) async -> CGImage? {
    let slot = Slot(photo, size)
    if let image = images[slot] {
      touch(slot)
      return image
    }
    if let task = running[slot] { return await task.value }
    let facts = photo.facts, load = load, now = epoch
    let task = Task<CGImage?, Never> { try? await load(facts, size == .card ? .card : .preview, side) }
    running[slot] = task
    let image = await task.value
    guard now == epoch else { return image }
    running[slot] = nil
    if let image { keep(image, slot) }
    return image
  }

  /// Ahead of when it is wanted.
  public func warm(_ photo: MemoryPhoto, _ size: Size, side: Int) {
    let slot = Slot(photo, size)
    if images[slot] != nil || running[slot] != nil { return }
    Task { _ = await get(photo, size, side: side) }
  }

  /// A memory warning, or the app went to the background: no picture is kept.
  public func dropAll() {
    epoch += 1
    running.values.forEach { $0.cancel() }
    running = [:]
    images = [:]
    order = []
    bytes = 0
    hashes = [:]
  }

  private func touch(_ slot: Slot) {
    order.removeAll { $0 == slot }
    order.append(slot)
  }

  private func keep(_ image: CGImage, _ slot: Slot) {
    if images[slot] != nil { return }
    images[slot] = image
    order.append(slot)
    bytes += image.bytesPerRow * image.height
    while bytes > Self.budget, order.count > 1 {
      let old = order.removeFirst()
      if let gone = images.removeValue(forKey: old) { bytes -= gone.bytesPerRow * gone.height }
    }
  }
}
