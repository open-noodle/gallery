import CoreGraphics
import CoreModel
import Synchronization

/// Whole pictures, uncropped, for cards. Independent of the grid's loader.
public final class Covers: Sendable {
  public enum Size: Int, Hashable, Sendable {
    case small, large
    /// Pixels of the shorter side.
    public var short: Int { self == .large ? 900 : 360 }
  }

  public static let budget = 96 << 20

  private struct Slot: Hashable {
    let key: RowKey
    let size: Size
  }

  private struct State {
    var images: [Slot: CGImage] = [:]
    var order: [Slot] = []
    var bytes = 0
  }

  private let source: any ThumbnailSource
  private let state = Mutex(State())

  public init(_ source: any ThumbnailSource) { self.source = source }

  public func peek(_ key: RowKey, _ size: Size) -> CGImage? { state.withLock { $0.images[Slot(key: key, size: size)] } }

  public func clear() { state.withLock { $0 = State() } }

  public func load(_ key: RowKey, _ size: Size) async -> CGImage? {
    if let i = peek(key, size) { return i }
    guard let i = await source.picture(key, short: size.short) else { return nil }
    let slot = Slot(key: key, size: size)
    state.withLock { s in
      guard s.images[slot] == nil else { return }
      s.images[slot] = i
      s.order.append(slot)
      s.bytes += i.bytesPerRow * i.height
      while s.bytes > Covers.budget, s.order.count > 1 {
        if let old = s.images.removeValue(forKey: s.order.removeFirst()) { s.bytes -= old.bytesPerRow * old.height }
      }
    }
    return i
  }
}
