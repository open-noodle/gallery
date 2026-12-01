import CoreModel

/// Which photos the main timeline shows: everything, what is in no space, or what came through spaces.
public enum LibraryView: String, CaseIterable, Codable, Sendable { case both, personal, spaces }

/// What a tile draws without asking for details. Stored in the database: a bit never changes its meaning.
public struct TileFlags: OptionSet, Hashable, Sendable {
  public let rawValue: Int32
  public init(rawValue: Int32) { self.rawValue = rawValue }

  public static let video = TileFlags(rawValue: 1)
  public static let motion = TileFlags(rawValue: 2)
  public static let favorite = TileFlags(rawValue: 4)
  public static let edited = TileFlags(rawValue: 8)
  public static let stack = TileFlags(rawValue: 16)
  public static let onServer = TileFlags(rawValue: 32)
  public static let onDevice = TileFlags(rawValue: 64)
}

/// Every photo of a timeline in order, as parallel arrays, never changed once published (spec 4.3). `days` are days since
/// 1970, `colors` opaque ARGB or 0 where unknown, `flags` raw `TileFlags`. `sectionStarts` are the positions at which
/// `days` changes, 0 first. No high words means they are all 0.
public final class IndexSnapshot: Sendable {
  public let version: Int64
  public let size: Int
  public let keysHigh: [Int64]?
  public let keysLow: [Int64]
  public let days: [Int32]
  public let colors: [UInt32]
  public let flags: [Int32]
  public let sectionStarts: [Int32]

  public init(
    version: Int64, keysHigh: [Int64]? = nil, keysLow: [Int64], days: [Int32], colors: [UInt32], flags: [Int32], sectionStarts: [Int32]
  ) {
    precondition(days.count == keysLow.count && colors.count == keysLow.count && flags.count == keysLow.count)
    precondition(keysHigh == nil || keysHigh?.count == keysLow.count)
    self.version = version
    size = keysLow.count
    self.keysHigh = keysHigh
    self.keysLow = keysLow
    self.days = days
    self.colors = colors
    self.flags = flags
    self.sectionStarts = sectionStarts
  }

  /// With the section starts read off the days.
  public convenience init(version: Int64, keysHigh: [Int64]? = nil, keysLow: [Int64], days: [Int32], colors: [UInt32], flags: [Int32]) {
    var starts: [Int32] = []
    days.withUnsafeBufferPointer { d in
      for i in d.indices where i == 0 || d[i] != d[i - 1] { starts.append(Int32(i)) }
    }
    self.init(version: version, keysHigh: keysHigh, keysLow: keysLow, days: days, colors: colors, flags: flags, sectionStarts: starts)
  }

  public static let empty = IndexSnapshot(version: 0, keysLow: [], days: [], colors: [], flags: [])

  public func key(_ position: Int) -> RowKey { RowKey(high: keysHigh?[position] ?? 0, low: keysLow[position]) }
  public func tile(_ position: Int) -> TileFlags { TileFlags(rawValue: flags[position]) }

  /// The same photos in the same places with other tiles. The unchanged arrays are shared.
  public func with(version: Int64, colors: [UInt32], flags: [Int32]) -> IndexSnapshot {
    IndexSnapshot(
      version: version, keysHigh: keysHigh, keysLow: keysLow, days: days, colors: colors, flags: flags, sectionStarts: sectionStarts
    )
  }

  /// Nil when `key` is not here. A scan: for one anchor or the open photo, not for a selection.
  public func position(of key: RowKey) -> Int? {
    keysLow.withUnsafeBufferPointer { low in
      for i in low.indices where low[i] == key.low && (keysHigh?[i] ?? 0) == key.high { return i }
      return nil
    }
  }
}
