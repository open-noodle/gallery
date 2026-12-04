import CoreAPI
import CoreModel
import Synchronization

extension IndexSnapshot {
  /// With the section starts read off the days.
  public convenience init(
    version: Int64, keysHigh: [Int64]? = nil, keysLow: [Int64], days: [Int32], colors: [UInt32], flags: [UInt32],
    shapes: [UInt16]? = nil
  ) {
    var starts: [Int32] = []
    for i in days.indices where i == 0 || days[i] != days[i - 1] { starts.append(Int32(i)) }
    self.init(
      version: version, keysHigh: keysHigh, keysLow: keysLow, days: days, colors: colors, flags: flags, sectionStarts: starts,
      shapes: shapes)
  }
}

/// A snapshot with what the grid reads off it: where months and years start, and where a key is. Immutable. Made off the
/// main thread: at 200,000 photos the table behind `find` takes milliseconds.
public final class TimelineIndex: Sendable {
  public let snapshot: IndexSnapshot
  /// Positions where a day, a month, a year starts.
  let dayStarts: [Int], monthStarts: [Int], yearStarts: [Int]
  private let table = Mutex<KeyTable?>(nil)

  public init(_ snapshot: IndexSnapshot, prepared: Bool = true) {
    self.snapshot = snapshot
    dayStarts = snapshot.sectionStarts.map(Int.init)
    var months: [Int] = [], years: [Int] = []
    var last = Int.min
    for i in dayStarts {
      let m = Day.month(Int(snapshot.days[i]))
      if m == last { continue }
      if months.isEmpty || m / 12 != last / 12 { years.append(i) }
      months.append(i)
      last = m
    }
    monthStarts = months
    yearStarts = years
    if prepared { _ = keys }
  }

  /// What comes after `old`. When only tiles changed, everything read off the places is shared.
  public init(_ snapshot: IndexSnapshot, after old: TimelineIndex) {
    self.snapshot = snapshot
    let o = old.snapshot
    if o.count == snapshot.count, o.keysLow == snapshot.keysLow, o.keysHigh == snapshot.keysHigh, o.days == snapshot.days {
      dayStarts = old.dayStarts
      monthStarts = old.monthStarts
      yearStarts = old.yearStarts
      let t = old.table.withLock { $0 }
      table.withLock { $0 = t }
    } else {
      let n = TimelineIndex(snapshot)
      dayStarts = n.dayStarts
      monthStarts = n.monthStarts
      yearStarts = n.yearStarts
      let t = n.keys
      table.withLock { $0 = t }
    }
  }

  public static let empty = TimelineIndex(.empty)

  public var size: Int { snapshot.count }
  public func key(_ i: Int) -> RowKey { snapshot.key(i) }
  public func day(_ i: Int) -> Int { Int(snapshot.days[i]) }
  public func month(_ i: Int) -> Int { Day.month(day(i)) }
  public func tile(_ i: Int) -> TileFlags { snapshot.tile(i) }
  /// 0xRRGGBB. Unknown is the gray of a photo without a hash.
  func color(_ i: Int) -> UInt32 {
    let c = snapshot.colors[i]
    return c == 0 ? 0x777777 : c & 0xFFFFFF
  }

  func starts(_ by: Grouping) -> [Int] {
    switch by {
    case .day: dayStarts
    case .month: monthStarts
    case .year: yearStarts
    }
  }

  private var keys: KeyTable {
    table.withLock {
      if let t = $0 { return t }
      let t = KeyTable(snapshot)
      $0 = t
      return t
    }
  }

  /// Where a photo is now. Nil when it is gone.
  public func find(_ key: RowKey) -> Int? { keys.find(key, snapshot) }
}

/// Open addressing over positions. No key is stored twice: they stay in the snapshot.
private final class KeyTable: Sendable {
  private let slots: [Int32]
  private let mask: Int

  init(_ s: IndexSnapshot) {
    var n = 16
    while n < s.count * 2 { n *= 2 }
    var slots = [Int32](repeating: -1, count: n)
    let mask = n - 1
    slots.withUnsafeMutableBufferPointer { out in
      s.keysLow.withUnsafeBufferPointer { low in
        for i in low.indices {
          var at = KeyTable.mix(s.keysHigh?[i] ?? 0, low[i]) & mask
          while out[at] >= 0 { at = (at + 1) & mask }
          out[at] = Int32(i)
        }
      }
    }
    self.slots = slots
    self.mask = mask
  }

  private static func mix(_ high: Int64, _ low: Int64) -> Int {
    var z = UInt64(bitPattern: low) &+ UInt64(bitPattern: high) &* 0x9E37_79B9_7F4A_7C15
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return Int(truncatingIfNeeded: (z ^ (z >> 31)) >> 1)
  }

  func find(_ k: RowKey, _ s: IndexSnapshot) -> Int? {
    var at = KeyTable.mix(k.high, k.low) & mask
    while slots[at] >= 0 {
      let i = Int(slots[at])
      if s.keysLow[i] == k.low && (s.keysHigh?[i] ?? 0) == k.high { return i }
      at = (at + 1) & mask
    }
    return nil
  }
}
