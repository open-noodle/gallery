import CoreModel

/// A space's color, by the server's name for it. The raw value is in `TileFlags`.
public enum SpaceColor: UInt32, CaseIterable, Sendable {
  case primary = 1, pink, red, yellow, blue, green, purple, orange, gray, amber

  public init?(wire: String?) {
    guard let wire, let color = Self.allCases.first(where: { "\($0)" == wire }) else { return nil }
    self = color
  }
}

/// What a tile draws without asking for details. Bits 0 to 14 are stored in the database: one never changes its meaning. The
/// others are worked out when a snapshot is built.
public struct TileFlags: OptionSet, Hashable, Sendable {
  public let rawValue: UInt32
  public init(rawValue: UInt32) { self.rawValue = rawValue }

  public static let video = TileFlags(rawValue: 1)
  public static let motion = TileFlags(rawValue: 2)
  public static let favorite = TileFlags(rawValue: 4)
  public static let edited = TileFlags(rawValue: 8)
  public static let stack = TileFlags(rawValue: 16)
  public static let onServer = TileFlags(rawValue: 32)
  public static let onDevice = TileFlags(rawValue: 64)
  /// An animated image. The server says GIF for all of them.
  public static let gif = TileFlags(rawValue: 128)
  /// A model picked it.
  public static let aiStar = TileFlags(rawValue: 256)

  /// The viewer's spaces that hold the photo: how many, 15 meaning "or more", and the color if it is exactly one.
  public init(spaces: Int, color: SpaceColor?) {
    self.init(rawValue: UInt32(min(max(spaces, 0), 15)) << 16 | (spaces == 1 ? (color?.rawValue ?? 0) << 20 : 0))
  }

  public static let spaceBits = TileFlags(rawValue: 0xFF << 16)
  public var spaces: Int { Int(rawValue >> 16 & 15) }
  public var spaceColor: SpaceColor? { SpaceColor(rawValue: rawValue >> 20 & 15) }
}

/// Every photo of a timeline in order, as parallel arrays, never changed once published. `days` are days since 1970,
/// `colors` opaque ARGB or 0 where unknown. `sectionStarts` are the positions at which `days` changes, 0 first. No `keysHigh`
/// means they are all 0.
public final class IndexSnapshot: Sendable {
  public let version: Int64
  public let keysHigh: [Int64]?
  public let keysLow: [Int64]
  public let days: [Int32]
  public let colors: [UInt32]
  public let flags: [UInt32]
  public let sectionStarts: [Int32]
  /// Each photo's height over its width, times `Shape.unit`; 0 where it is not known. Nil when none is known: then every
  /// photo is taken for a square.
  public let shapes: [UInt16]?

  public var count: Int { keysLow.count }

  public init(
    version: Int64, keysHigh: [Int64]? = nil, keysLow: [Int64], days: [Int32], colors: [UInt32], flags: [UInt32],
    sectionStarts: [Int32], shapes: [UInt16]? = nil
  ) {
    let count = keysLow.count
    precondition(days.count == count && colors.count == count && flags.count == count && (keysHigh?.count ?? count) == count)
    precondition((shapes?.count ?? count) == count)
    self.version = version
    self.keysHigh = keysHigh
    self.keysLow = keysLow
    self.days = days
    self.colors = colors
    self.flags = flags
    self.sectionStarts = sectionStarts
    self.shapes = shapes
  }

  /// A photo's height over its width, as `shapes` keeps it: 1/4 to 4, wider and taller ones as the nearest of those.
  public enum Shape {
    public static let unit = 4096.0
    public static func encode(width: Int64, height: Int64) -> UInt16 {
      guard width > 0, height > 0 else { return 0 }
      let ratio: Double = min(4, max(0.25, Double(height) / Double(width)))
      return UInt16(ratio * unit)
    }
  }

  /// Height over width; nil where it is not known.
  public func shape(_ position: Int) -> Double? {
    guard let shapes, shapes[position] != 0 else { return nil }
    return Double(shapes[position]) / Shape.unit
  }

  public static let empty = IndexSnapshot(version: 0, keysLow: [], days: [], colors: [], flags: [], sectionStarts: [])

  public func key(_ position: Int) -> RowKey { RowKey(high: keysHigh?[position] ?? 0, low: keysLow[position]) }
  public func tile(_ position: Int) -> TileFlags { TileFlags(rawValue: flags[position]) }

  /// The same photos in the same places with other tiles. The unchanged arrays are shared.
  public func with(version: Int64, colors: [UInt32], flags: [UInt32]) -> IndexSnapshot {
    IndexSnapshot(
      version: version, keysHigh: keysHigh, keysLow: keysLow, days: days, colors: colors, flags: flags, sectionStarts: sectionStarts,
      shapes: shapes
    )
  }

  /// Nil when `key` is not here. A scan: for one anchor or the open photo, not for a selection.
  public func position(of key: RowKey) -> Int? {
    keysLow.withUnsafeBufferPointer { lows in
      lows.indices.first { lows[$0] == key.low && (keysHigh?[$0] ?? 0) == key.high }
    }
  }
}
