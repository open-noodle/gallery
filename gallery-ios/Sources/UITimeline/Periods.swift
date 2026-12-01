import CoreModel
import Foundation

/// What a tile or a card shows beyond the snapshot. Nothing here moves anything.
public struct TileDetail: Hashable, Sendable {
  public enum Upload: Hashable, Sendable {
    case none
    /// Under way; media time it started at, and how long it is expected to take.
    case running(since: Double, seconds: Double)
    case finished(at: Double)
    case failed
  }

  public var seconds: Int?
  /// Photos in its stack, itself included.
  public var stack = 0
  public var place: String?
  public var wide = false
  public var upload = Upload.none
  public init() {}
}

/// Asked only for what is on screen, on the main thread: what is not known yet is nil, and comes with `refreshTiles`.
@MainActor
public protocol TimelineDetails: AnyObject {
  func detail(_ key: RowKey) -> TileDetail?
}

/// A run of photos: one month, or one year. `end` is exclusive.
struct Period: Hashable {
  let start: Int, end: Int, month: Int
  var count: Int { end - start }
  var year: Int { month / 12 }
  func contains(_ i: Int) -> Bool { i >= start && i < end }
}

/// The months and years of a snapshot, and which photos stand for them.
@MainActor
final class Periods {
  let index: TimelineIndex
  let months: [Period]
  let years: [Period]
  private weak var details: (any TimelineDetails)?
  private let hash: (RowKey) -> [UInt8]?
  private var picks: [[Int]: [Int]] = [:]
  private var known: [Period: String] = [:]
  /// Something a card shows was not known yet, so it was not kept.
  private(set) var isWaiting = false

  init(_ index: TimelineIndex, _ details: (any TimelineDetails)?, hash: @escaping (RowKey) -> [UInt8]?) {
    self.index = index
    self.details = details
    self.hash = hash
    func runs(_ starts: [Int]) -> [Period] {
      starts.indices.map { k in
        Period(start: starts[k], end: k + 1 < starts.count ? starts[k + 1] : index.size, month: index.month(starts[k]))
      }
    }
    months = runs(index.monthStarts)
    years = runs(index.yearStarts)
  }

  /// What cards wait for may be there now.
  func restart() { isWaiting = false }

  /// The most colorful photo of each of n equal slices, so a card shows the whole period and not its first burst.
  func highlights(_ p: Period, _ n: Int) -> [Int] {
    let id = [p.start, p.end, n]
    if let x = picks[id] { return x }
    let c = min(n, p.count)
    var out: [Int] = []
    var isKnown = true
    for k in 0..<c {
      let a = p.start + p.count * k / c, b = max(a + 1, p.start + p.count * (k + 1) / c)
      var best = a, score: Float = -9
      for i in stride(from: a, to: b, by: max(1, (b - a) / 40)) {
        let h = HSV(index.color(i))
        let detail = details?.detail(index.key(i))
        if details != nil, detail == nil { isKnown = false }
        let wide = detail?.wide == true
        let s = h.s + (1 - abs(h.v - 0.6)) * 0.6 + (wide ? 0.25 : 0) - (index.tile(i).contains(.video) ? 0.6 : 0)
        if s > score {
          score = s
          best = i
        }
      }
      // The same picture twice in one card reads as a mistake.
      let h = hash(index.key(best))
      if h == nil || !out.contains(where: { hash(index.key($0)) == h }) { out.append(best) }
    }
    if isKnown { picks[id] = out } else { isWaiting = true }
    return out
  }

  func places(_ p: Period) -> String {
    if let x = known[p] { return x }
    var n: [String: Int] = [:]
    var isKnown = true
    for i in stride(from: p.start, to: p.end, by: max(1, p.count / 400)) {
      let detail = details?.detail(index.key(i))
      if details != nil, detail == nil { isKnown = false }
      if let c = detail?.place { n[c, default: 0] += 1 }
    }
    let t = n.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(2).map(\.key).joined(
      separator: " · ")
    if isKnown { known[p] = t } else { isWaiting = true }
    return t
  }
}

struct HSV {
  var h: Float, s: Float, v: Float

  init(_ c: UInt32) {
    let r = Float((c >> 16) & 255) / 255, g = Float((c >> 8) & 255) / 255, b = Float(c & 255) / 255
    let mx = max(r, g, b), mn = min(r, g, b), d = mx - mn
    v = mx
    s = mx == 0 ? 0 : d / mx
    if d == 0 {
      h = 0
    } else if mx == r {
      h = ((g - b) / d).truncatingRemainder(dividingBy: 6)
    } else if mx == g {
      h = (b - r) / d + 2
    } else {
      h = (r - g) / d + 4
    }
    if h < 0 { h += 6 }
  }
}
