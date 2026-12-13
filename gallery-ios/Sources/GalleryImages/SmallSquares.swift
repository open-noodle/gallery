import CoreGraphics
import CoreModel
import Synchronization

/// 64 px squares of photos seen lately, so another density starts from pictures and not from colors. Any thread.
public final class SmallSquares: Sendable {
  public static let side = 64
  public static let budget = 64 << 20

  private struct Entry {
    let image: CGImage
    var seen = false
  }

  // A clock: what was looked at since the hand last passed is spared once.
  private struct State {
    var entries: [RowKey: Entry] = [:]
    var order: [RowKey] = []
    var hand = 0
    var bytes = 0
  }

  private let state = Mutex(State())
  private let budget: Int

  public init(budget: Int = SmallSquares.budget) { self.budget = budget }

  public func get(_ key: RowKey) -> CGImage? {
    state.withLock {
      guard let i = $0.entries.index(forKey: key) else { return nil }
      $0.entries.values[i].seen = true
      return $0.entries.values[i].image
    }
  }

  public func has(_ key: RowKey) -> Bool { state.withLock { $0.entries[key] != nil } }
  public var bytes: Int { state.withLock { $0.bytes } }

  public func clear() { state.withLock { $0 = State() } }

  public func drop(_ key: RowKey) {
    state.withLock { if let e = $0.entries.removeValue(forKey: key) { $0.bytes -= SmallSquares.cost(e.image) } }
  }

  private static func cost(_ i: CGImage) -> Int { i.bytesPerRow * i.height }

  public func keep(_ key: RowKey, _ img: CGImage) {
    if has(key) { return }
    var i = img
    if img.width > 70, let c = Bitmap.context(SmallSquares.side, SmallSquares.side) {
      c.interpolationQuality = .low
      c.draw(img, in: CGRect(x: 0, y: 0, width: SmallSquares.side, height: SmallSquares.side))
      i = c.makeImage() ?? img
    }
    state.withLock { s in
      guard s.entries[key] == nil else { return }
      s.entries[key] = Entry(image: i)
      s.order.append(key)
      s.bytes += SmallSquares.cost(i)
      while s.bytes > budget, s.hand < s.order.count {
        let k = s.order[s.hand]
        s.hand += 1
        guard let e = s.entries[k] else { continue }
        if e.seen && k != key {
          s.entries[k]?.seen = false
          s.order.append(k)
        } else {
          s.entries[k] = nil
          s.bytes -= SmallSquares.cost(e.image)
        }
      }
      if s.hand > 4096 {
        s.order.removeFirst(s.hand)
        s.hand = 0
      }
    }
  }
}
