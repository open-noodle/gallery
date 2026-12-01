import CoreAPI
import CoreModel
import Foundation
@testable import UITimeline

/// A library like the prototype's large one: newest first, two to two dozen photos a day and now and then a hundred more.
enum Make {
  static let today = Day.from(2026, 12, 1)

  static func rows(_ n: Int, seed: UInt32 = 12345) -> (keys: [Int64], days: [Int32]) {
    var keys = [Int64](), days = [Int32]()
    keys.reserveCapacity(n)
    days.reserveCapacity(n)
    var d = today, left = 0, seed = seed
    for i in 0..<n {
      if left == 0 {
        seed = seed &* 1_103_515_245 &+ 12345
        let r = Int((seed >> 16) & 0x7fff)
        left = r % 11 == 0 ? 120 + r % 180 : 2 + r % 22
        d -= 1 + (r % 7 == 0 ? 2 : 0)
      }
      left -= 1
      keys.append(Int64(i + 1))
      days.append(Int32(d))
    }
    return (keys, days)
  }

  static func index(_ keys: [Int64], _ days: [Int32], version: Int64 = 1, flags: [UInt32]? = nil) -> TimelineIndex {
    TimelineIndex(
      IndexSnapshot(
        version: version, keysLow: keys, days: days,
        colors: keys.map { 0xFF00_0000 | UInt32(truncatingIfNeeded: $0 &* 2_654_435_761) & 0xFFFFFF },
        flags: flags ?? [UInt32](repeating: TileFlags([.onServer]).rawValue, count: keys.count)
      ))
  }

  static func index(_ n: Int) -> TimelineIndex {
    let r = rows(n)
    return index(r.keys, r.days)
  }

  static func days(_ counts: [Int]) -> TimelineIndex {
    var keys: [Int64] = [], days: [Int32] = []
    for (k, n) in counts.enumerated() {
      for _ in 0..<n {
        keys.append(Int64(keys.count + 1))
        days.append(Int32(today - k * 20))
      }
    }
    return index(keys, days)
  }
}

struct Screen {
  let name: String, width: Double, height: Double, head: Double, foot: Double
  static let all = [
    Screen(name: "iPhone", width: 402, height: 874, head: 140, foot: 130),
    Screen(name: "iPhone landscape", width: 750, height: 402, head: 78, foot: 90),
    Screen(name: "iPad", width: 834, height: 1210, head: 110, foot: 180)
  ]
}

/// The five things that happen to a list while it is on screen.
enum Change: CaseIterable {
  case insertOne, insertMany, merge, deleteAbove, deleteOnScreen, reset, reorder

  func apply(_ old: TimelineIndex, at: Int) -> TimelineIndex {
    let s = old.snapshot
    var keys = s.keysLow, days = s.days
    switch self {
    case .insertOne, .insertMany:
      let n = self == .insertOne ? 1 : 137
      keys.insert(contentsOf: (0..<n).map { 9_000_000 + Int64($0) }, at: 0)
      days.insert(contentsOf: [Int32](repeating: days.first ?? 0, count: n), at: 0)
    case .merge:
      // The server knows them now: other flags, the same keys in the same places.
      var flags = s.flags
      for i in 0..<min(40, flags.count) { flags[i] = TileFlags([.onServer, .onDevice]).rawValue }
      return TimelineIndex(s.with(version: s.version + 1, colors: s.colors, flags: flags), after: old)
    case .deleteAbove:
      let n = min(5, max(0, at - 200))
      keys.removeSubrange(n..<n + min(23, max(0, at - 200)))
      days.removeSubrange(n..<n + min(23, max(0, at - 200)))
    case .deleteOnScreen:
      let i = min(keys.count - 1, at + 11)
      keys.remove(at: i)
      days.remove(at: i)
    case .reset:
      keys = keys.map { $0 + 50_000_000 }
    case .reorder:
      // A photo on screen gets another date, and two others of a day change places.
      let i = min(keys.count - 1, at + 7), k = keys.remove(at: i)
      days.remove(at: i)
      keys.append(k)
      days.append((days.last ?? 0) - 1)
      if at + 13 < keys.count { keys.swapAt(at + 12, at + 13) }
    }
    return Make.index(keys, days, version: s.version + 1)
  }
}
