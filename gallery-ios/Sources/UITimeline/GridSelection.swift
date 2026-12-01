import CoreModel

/// What is selected, by key, with the sweep that is under way. Every change returns the keys that flipped, so a sweep over
/// thousands of photos only touches the ones it crosses.
struct GridSelection {
  private(set) var chosen = Set<RowKey>()

  private struct Sweep {
    let from: RowKey
    let on: Bool
    var range: Range<Int>
    var to: Int
    /// What the photos it crossed were before.
    var was: [RowKey: Bool] = [:]
  }

  private var sweep: Sweep?
  var sweeping: Bool { sweep != nil }
  /// Where the sweep has got to.
  var reached: Int? { sweep?.to }

  func contains(_ k: RowKey) -> Bool { chosen.contains(k) }

  private mutating func put(_ k: RowKey, _ on: Bool) -> Bool {
    on ? chosen.insert(k).inserted : chosen.remove(k) != nil
  }

  mutating func set(_ k: RowKey, _ on: Bool) -> [RowKey] { put(k, on) ? [k] : [] }

  mutating func toggle(_ k: RowKey) -> [RowKey] { set(k, !chosen.contains(k)) }

  /// Selects them all, or none when they all are.
  mutating func toggle(_ r: Range<Int>, _ index: TimelineIndex) -> [RowKey] {
    let keys = r.map { index.key($0) }
    let on = !keys.allSatisfy { chosen.contains($0) }
    return keys.filter { put($0, on) }
  }

  mutating func all(_ index: TimelineIndex) {
    sweep = nil
    var s = Set<RowKey>(minimumCapacity: index.size)
    for i in 0..<index.size { s.insert(index.key(i)) }
    chosen = s
  }

  mutating func clear() -> [RowKey] {
    sweep = nil
    let was = Array(chosen)
    chosen = []
    return was
  }

  // MARK: sweeping

  mutating func begin(_ i: Int, on: Bool, _ index: TimelineIndex) -> [RowKey] {
    sweep = Sweep(from: index.key(i), on: on, range: i..<i, to: i)
    return move(i, i, index)
  }

  /// Nil when nothing is under way or it is where it was.
  mutating func sweep(to i: Int, _ index: TimelineIndex) -> [RowKey]? {
    guard let s = sweep, s.to != i, let from = index.find(s.from) else { return nil }
    return move(from, i, index)
  }

  private mutating func move(_ from: Int, _ to: Int, _ index: TimelineIndex) -> [RowKey] {
    guard var s = sweep else { return [] }
    sweep = nil // so that the copy in hand is the only one
    let now = min(from, to)..<max(from, to) + 1, old = s.range
    var out: [RowKey] = []
    for i in old where !now.contains(i) {
      let k = index.key(i)
      if put(k, s.was[k] ?? false) { out.append(k) }
    }
    for i in now where !old.contains(i) {
      let k = index.key(i)
      if s.was[k] == nil { s.was[k] = chosen.contains(k) }
      if put(k, s.on) { out.append(k) }
    }
    s.range = now
    s.to = to
    sweep = s
    return out
  }

  mutating func end() { sweep = nil }

  /// What the first finger started to select was not meant.
  mutating func cancel() -> [RowKey] {
    guard let s = sweep else { return [] }
    sweep = nil
    return s.was.compactMap { put($0.key, $0.value) ? $0.key : nil }
  }

  // MARK: a new snapshot

  /// Drops what is gone and returns it. A sweep goes on from the photo it started at, or ends when that went, or went far
  /// from the others: it must never reach across a library. A photo that left its range because the list changed, and not
  /// because the finger moved, stays as the sweep had it.
  mutating func adopt(_ index: TimelineIndex, from old: TimelineIndex) -> (vanished: Set<RowKey>, flipped: [RowKey]) {
    let gone = chosen.filter { index.find($0) == nil }
    chosen.subtract(gone)
    guard var s = sweep else { return (gone, []) }
    sweep = nil
    guard let from = index.find(s.from) else { return (gone, []) }
    let first = s.from == old.key(s.range.lowerBound) ? s.range.lowerBound : s.range.upperBound - 1
    let moved = stride(from: s.range.lowerBound, to: s.range.upperBound, by: max(1, s.range.count / 9)).compactMap { k in
      index.find(old.key(k)).map { $0 - k }
    }.sorted()
    let shift = moved.isEmpty ? from - first : moved[moved.count / 2]
    guard abs(from - first - shift) <= Place.reach else { return (gone, []) }
    // The last photo it reached that stayed with the others.
    var to = from
    for k in stride(from: s.to, through: first, by: s.to > first ? -1 : 1) {
      if let n = index.find(old.key(k)), abs(n - k - shift) <= Place.reach {
        to = n
        break
      }
    }
    s.range = from..<from
    s.was = s.was.filter { index.find($0.key) != nil }
    sweep = s
    return (gone, move(from, to, index))
  }
}
