import CoreAPI
import CoreModel
import Foundation

/// A timeline that is read from the database.
public protocol DatabaseTimeline: Sendable {
  /// What the snapshot depends on, for `CoreDatabase.observe`.
  var statements: [String] { get }
  func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot
}

extension DatabaseTimeline {
  /// `snapshot` with new flags and colors for `rows`, which are known to show exactly where they did (`Changes.retiled`). Nil
  /// when one of them does not any more and the index has to be read again.
  public func retiled(_ sql: Sql, _ snapshot: IndexSnapshot, rows: Set<Int64>, version: Int64) throws -> IndexSnapshot? {
    var colors = snapshot.colors
    var flags = snapshot.flags
    var wanted = RowSet()
    for row in rows { wanted.insert(row) }
    // Not the row's own: whether a device photo matches, and which spaces hold it.
    let kept = TileFlags.onDevice.union(.spaceBits).rawValue
    for (position, key) in snapshot.keysLow.enumerated() where wanted.contains(key) {
      let table = flags[position] & TileFlags.onServer.rawValue != 0 ? "remote_asset" : "device_asset"
      let statement = "SELECT tile FROM \(table) WHERE row_key = ?1"
      guard let tile = try sql.single(statement, key, row: { Tile($0.long(0)) }) else { return nil }
      colors[position] = tile.color
      flags[position] = tile.flags | flags[position] & kept
    }
    return snapshot.with(version: version, colors: colors, flags: flags)
  }
}

/// The main timeline: `spaceMergedAsset` of mobile/lib/data/db/main/query/shared_space_timeline.drift, whose notes on the partner
/// trap, the library view and the #1041 hide apply. `account` is nil before anyone signed in, when nothing shows: no album is selected yet.
///
/// The Drift query asks, per asset and in time order, which of its space paths show: several lookups per asset at random places
/// of indexes on 16-byte ids. Here each leg is a query of its own in the order of those ids, which walks two indexes side by
/// side, and leaves a set of row keys; then the assets are read once, in time order, from one index. OracleTests hold the two
/// to the same answer.
public struct MainTimeline: DatabaseTimeline {
  private let account: AccountKey?
  private let view: LibraryView

  public init(account: AccountKey?, view: LibraryView = .both) {
    self.account = account
    self.view = view
  }

  public var statements: [String] {
    [
      Self.remote, Self.device, Self.copies, Self.excludedRows, Self.selectedRows, Self.recentsSelected,
      Self.directPaths, Self.albumPaths, Self.libraryPaths, Self.spaces,
    ]
  }

  /// Both halves come in order, so they are merged as the larger one is read: nothing is sorted, no object is made per row.
  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    let viewer = account?.userId ?? Self.nobody
    let paths = try SpacePaths(sql, viewer, view)
    try Task.checkCancellation()
    let device = try DevicePhotos(sql, viewer, account, view, paths)
    var out = IndexBuilder(expected: Int(try sql.long("SELECT count(*) FROM remote_asset")) + device.count)
    var next = 0
    var row = 0
    try sql.each(Self.remote, [viewer]) {
      if row & 0xFFF == 0 { try Task.checkCancellation() }
      row += 1
      let packed = $0.long(0)
      let key = packed >> 2
      guard paths.shows(key, owner: packed & 3) else { return }
      let tile = Tile($0.long(1))
      // The instant is only looked at where a device photo could come in between.
      while next < device.count, device.isBefore(next, key, tile, createdAt: $0.long(2)) {
        out.add(device.keys[next], device.tiles[next], shape: device.shapes[next])
        next += 1
      }
      out.add(
        key, tile, more: (device.copied.contains(key) ? TileFlags.onDevice.rawValue : 0) | paths.badges.flags(key),
        shape: Shape.of($0.long(3)))
    }
    while next < device.count {
      out.add(device.keys[next], device.tiles[next], shape: device.shapes[next])
      next += 1
    }
    return out.build(version: version)
  }

  fileprivate static let mine: Int64 = 0
  fileprivate static let partners: Int64 = 1
  fileprivate static let others: Int64 = 2

  /// No user has the zero id.
  static let nobody = RemoteId(high: 0, low: 0)

  /// Partners of the viewer (?1) who share into the timeline.
  static let owners = "(SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"

  /// The key and whose it is come as one number: a column costs a call per row. Nothing but the timeline is displayed: not
  /// locked, archived, hidden or trashed assets, on whatever path.
  static let remote = """
    SELECT (r.row_key << 2) | CASE WHEN r.owner_id = ?1 THEN 0 WHEN r.owner_id IN \(owners) THEN 1 ELSE 2 END, r.tile,
      r.created_at, r.shape
    FROM remote_asset r
    LEFT JOIN stack s ON s.id = r.stack_id
    WHERE r.deleted_at IS NULL AND r.visibility = 'timeline'
    AND \(coverOrFlat)
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """

  // The paths from an asset into the viewer's spaces, and whether the viewer lets each into the timeline. CROSS JOIN and
  // INDEXED BY keep them in the order of the asset's id: without statistics the planner would start from the spaces.

  static let directPaths = """
    SELECT r.row_key, m.show_in_timeline, sa.space_id
    FROM shared_space_asset sa INDEXED BY shared_space_asset_asset
    CROSS JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
    CROSS JOIN remote_asset r ON r.id = sa.asset_id
    """

  /// Hidden with its space or, by this viewer, on its own. The link's own flag is only about the space's page.
  static let albumPaths = """
    SELECT r.row_key, m.show_in_timeline = 1 AND NOT EXISTS (
      SELECT 1 FROM shared_space_album_hidden h
      WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
    ), l.space_id
    FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
    CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
    CROSS JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
    CROSS JOIN remote_asset r ON r.id = aa.asset_id
    """

  static let libraryPaths = """
    SELECT r.row_key, m.show_in_timeline, sl.space_id
    FROM shared_space_library sl
    CROSS JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
    CROSS JOIN remote_asset r ON r.library_id = sl.library_id
    """

  /// Whether an asset `r`, with its stack `s`, is somebody else's and shows in the viewer's (?1) timeline: what `SpacePaths.shows`
  /// says over the three paths above, asked of one asset. SharedBackupTests hold the two to the same answer.
  static let showsOfOthers = """
    r.owner_id <> ?1 AND r.deleted_at IS NULL AND r.visibility = 'timeline' AND \(coverOrFlat) AND (
      r.owner_id IN \(owners)
      OR EXISTS (
        SELECT 1 FROM shared_space_asset sa INDEXED BY shared_space_asset_asset
        CROSS JOIN shared_space_member m ON m.space_id = sa.space_id AND m.user_id = ?1
        WHERE sa.asset_id = r.id AND m.show_in_timeline = 1
      )
      OR EXISTS (
        SELECT 1 FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
        CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id
        CROSS JOIN shared_space_member m ON m.space_id = l.space_id AND m.user_id = ?1
        WHERE aa.asset_id = r.id AND m.show_in_timeline = 1 AND NOT EXISTS (
          SELECT 1 FROM shared_space_album_hidden h
          WHERE h.space_id = l.space_id AND h.album_id = l.album_id AND h.user_id = ?1
        )
      )
      OR EXISTS (
        SELECT 1 FROM shared_space_library sl INDEXED BY shared_space_library_library
        CROSS JOIN shared_space_member m ON m.space_id = sl.space_id AND m.user_id = ?1
        WHERE sl.library_id = r.library_id AND m.show_in_timeline = 1
      )
    )
    """

  /// Any path at all, into anyone's space: what the personal view leaves out.
  static let anyPaths = """
    SELECT r.row_key FROM shared_space_asset sa INDEXED BY shared_space_asset_asset
    CROSS JOIN remote_asset r ON r.id = sa.asset_id
    UNION ALL
    SELECT r.row_key FROM shared_space_album_asset aa INDEXED BY shared_space_album_asset_asset
    CROSS JOIN remote_asset r ON r.id = aa.asset_id
    UNION ALL
    SELECT r.row_key FROM shared_space_library sl CROSS JOIN remote_asset r ON r.library_id = sl.library_id
    """

  static let spaces = """
    SELECT s.id, s.color FROM shared_space s JOIN shared_space_member m ON m.space_id = s.id AND m.user_id = ?1
    """

  /// Photos in an album the account (?1) excluded.
  static let excludedRows = """
    SELECT m.row_key FROM device_album_choice c
    CROSS JOIN device_album a ON a.id = c.album_id
    CROSS JOIN device_album_asset m ON m.album_key = a.album_key
    WHERE c.account = ?1 AND c.selection = 'excluded'
    """

  /// Photos in an album the account (?1) selected. Recents lists none: see `recentsSelected`.
  static let selectedRows = """
    SELECT m.row_key FROM device_album_choice c
    CROSS JOIN device_album a ON a.id = c.album_id
    CROSS JOIN device_album_asset m ON m.album_key = a.album_key
    WHERE c.account = ?1 AND c.selection = 'selected'
    """

  /// Whether the account (?1) selected Recents, which holds every photo that is not shared.
  static let recentsSelected = """
    SELECT count(*) FROM device_album_choice c CROSS JOIN device_album a ON a.id = c.album_id
    WHERE c.account = ?1 AND c.selection = 'selected' AND a.kind = 'library'
    """

  /// Device photos with the bytes of a server row, with that row, and the second of two photos with the same bytes, in the
  /// order of the checksum. The third column: the photo does not show. A server row of the viewer or a partner stands for it
  /// whatever its visibility, or the device copy of a locked photo would show; of two photos the first stored one shows. The last
  /// column is the server row of anyone else that could show: it stands for the photo only where one of the viewer's spaces shows
  /// it (#1455).
  static let copies = """
    SELECT d.row_key, r.row_key, r.owner_id = ?1 OR r.owner_id IN \(owners) OR EXISTS (
      SELECT 1 FROM device_asset e WHERE e.checksum = d.checksum AND e.row_key < d.row_key AND \(isSelectedForBackup("e"))
    ),
    CASE WHEN r.owner_id <> ?1 AND r.owner_id NOT IN \(owners) AND r.deleted_at IS NULL AND r.visibility = 'timeline'
      AND \(coverOrFlat) THEN r.row_key END
    FROM device_asset d INDEXED BY device_asset_checksum
    LEFT JOIN remote_asset r ON r.checksum = d.checksum
    LEFT JOIN stack s ON s.id = r.stack_id
    WHERE d.checksum IS NOT NULL
    """

  static let device = """
    SELECT (d.row_key << 1) | d.is_shared, d.tile, d.created_at, d.shape FROM device_asset d
    ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC
    """
}

/// Whether a device photo is listed in an album the account (?2) chose so. Recents lists nothing.
func isIn(_ row: String, _ selection: String) -> String {
  """
  EXISTS (
    SELECT 1 FROM device_album_asset m INDEXED BY device_album_asset_row WHERE m.row_key = \(row).row_key AND m.album_key IN (
      SELECT a.album_key FROM device_album_choice c CROSS JOIN device_album a ON a.id = c.album_id
      WHERE c.account = ?2 AND c.selection = '\(selection)'
    )
  )
  """
}

/// A stack shows through its cover, and flat while the cover is not here.
let coverOrFlat = """
  (
    r.stack_id IS NULL
    OR r.id = s.primary_asset_id
    OR NOT EXISTS (SELECT 1 FROM remote_asset cover WHERE cover.id = s.primary_asset_id)
  )
  """

/// The `tile` column.
struct Tile {
  let packed: Int64

  init(_ packed: Int64) { self.packed = packed }

  var day: Int32 { Int32(truncatingIfNeeded: packed >> 40) }
  var flags: UInt32 { UInt32(truncatingIfNeeded: packed) & 0x7FFF }
  var color: UInt32 { packed & 0x8000 == 0 ? 0 : UInt32(truncatingIfNeeded: packed >> 16) & 0xFF_FFFF | 0xFF00_0000 }
}

/// Which server rows show, as sets of row keys, and the spaces they are in.
struct SpacePaths {
  private let view: LibraryView
  private var shown = RowSet()
  private var hidden = RowSet()
  private var any = RowSet()
  private(set) var badges = SpaceBadges()

  init(_ sql: Sql, _ viewer: RemoteId, _ view: LibraryView) throws {
    self.view = view
    if view == .personal {
      try sql.each(MainTimeline.anyPaths, []) { any.insert($0.long(0)) }
      return
    }
    badges = try SpaceBadges(sql, viewer)
    for paths in [MainTimeline.directPaths, MainTimeline.albumPaths, MainTimeline.libraryPaths] {
      try sql.each(paths, [viewer]) {
        let row = $0.long(0)
        if $0.bool(1) { shown.insert(row) } else { hidden.insert(row) }
        badges.add(row, $0.withBytes(2) { RemoteId(bytes: $0) })
      }
    }
  }

  /// The viewer's own photo disappears only when every path it has is hidden. A partner's is never taken away by the viewer's
  /// hides. Anyone's shows through a path that shows.
  func shows(_ row: Int64, owner: Int64) -> Bool {
    switch view {
    case .both: owner == MainTimeline.partners || owner == MainTimeline.mine && !hidden.contains(row) || shown.contains(row)
    case .personal: owner == MainTimeline.mine && !any.contains(row)
    case .spaces: shown.contains(row)
    }
  }
}

/// The viewer's spaces each photo is in, hidden from the timeline or not (`space_badge.provider.dart`). Nearly all are in one or
/// none, so one small array holds that and a dictionary the rest.
struct SpaceBadges {
  private var numbers: [RemoteId: UInt16] = [:]
  private var colors: [SpaceColor?] = []
  private var first: [UInt16] = []
  private var more: [Int64: Set<UInt16>] = [:]

  init() {}

  init(_ sql: Sql, _ viewer: RemoteId) throws {
    try sql.each(MainTimeline.spaces, [viewer]) {
      guard colors.count < Int(UInt16.max) else { return }
      colors.append(SpaceColor(wire: $0.textOrNil(1)))
      numbers[$0.id(0)] = UInt16(colors.count)
    }
  }

  mutating func add(_ row: Int64, _ space: RemoteId?) {
    guard let space, let number = numbers[space], let row = Int(exactly: row), row >= 0 else { return }
    if row >= first.count { first.append(contentsOf: repeatElement(0, count: max(row + 1, first.count * 2, 4096) - first.count)) }
    if first[row] == 0 {
      first[row] = number
    } else if first[row] != number {
      more[Int64(row), default: []].insert(number)
    }
  }

  func flags(_ row: Int64) -> UInt32 {
    guard let at = Int(exactly: row), at < first.count, first[at] != 0 else { return 0 }
    let others = more.isEmpty ? 0 : more[row]?.count ?? 0
    return TileFlags(spaces: 1 + others, color: colors[Int(first[at]) - 1]).rawValue
  }
}

/// The device photos that show, in order: those selected for backup (`selectedForBackup`), as in the Flutter app. And the server
/// rows that some photo is a copy of.
private struct DevicePhotos {
  private(set) var copied = RowSet()
  private(set) var keys: [Int64] = []
  private(set) var tiles: [Tile] = []
  private var created: [Int64] = []
  private(set) var shapes: [UInt16] = []

  var count: Int { keys.count }

  init(_ sql: Sql, _ viewer: RemoteId, _ account: AccountKey?, _ view: LibraryView, _ paths: SpacePaths) throws {
    let id = try account.flatMap { try sql.accountId($0) }
    var covered = RowSet()
    try sql.each(MainTimeline.copies, [viewer, id]) {
      if !$0.isNull(1) { copied.insert($0.long(1)) }
      if $0.bool(2) || !$0.isNull(3) && paths.shows($0.long(3), owner: MainTimeline.others) { covered.insert($0.long(0)) }
    }
    if view == .spaces { return }
    try sql.each(MainTimeline.excludedRows, [id]) { covered.insert($0.long(0)) }
    var selected = RowSet()
    try sql.each(MainTimeline.selectedRows, [id]) { selected.insert($0.long(0)) }
    let hasRecents = try sql.single(MainTimeline.recentsSelected, id) { $0.long(0) > 0 } ?? false
    try sql.each(MainTimeline.device, []) {
      let packed = $0.long(0)
      let key = packed >> 1
      let isInRecents = packed & 1 == 0
      if covered.contains(key) || !(hasRecents && isInRecents || selected.contains(key)) { return }
      keys.append(key)
      tiles.append(Tile($0.long(1)))
      created.append($0.long(2))
      shapes.append(Shape.of($0.long(3)))
    }
  }

  func isBefore(_ position: Int, _ key: Int64, _ tile: Tile, createdAt: @autoclosure () -> Int64) -> Bool {
    let days = tiles[position].day - tile.day
    if days != 0 { return days > 0 }
    let at = createdAt()
    return created[position] != at ? created[position] > at : keys[position] > key
  }
}

/// The generated `shape` column: already height over width times `IndexSnapshot.Shape.unit`, or 0.
enum Shape {
  static func of(_ column: Int64) -> UInt16 { UInt16(clamping: column) }
}

struct IndexBuilder {
  private var keys: [Int64] = []
  /// Stays empty until a shape is known: lists that do not read them keep none.
  private var shapes: [UInt16] = []
  private var days: [Int32] = []
  private var colors: [UInt32] = []
  private var flags: [UInt32] = []
  private var sections: [Int32] = []

  init(expected: Int) {
    keys.reserveCapacity(expected)
    days.reserveCapacity(expected)
    colors.reserveCapacity(expected)
    flags.reserveCapacity(expected)
  }

  mutating func add(_ key: Int64, _ tile: Tile, more: UInt32 = 0, shape: UInt16 = 0) {
    if shape != 0 && shapes.isEmpty { shapes = Array(repeating: 0, count: keys.count) }
    if !shapes.isEmpty || shape != 0 { shapes.append(shape) }
    let day = tile.day
    if days.last != day { sections.append(Int32(keys.count)) }
    keys.append(key)
    days.append(day)
    colors.append(tile.color)
    flags.append(tile.flags | more)
  }

  func build(version: Int64) -> IndexSnapshot {
    IndexSnapshot(
      version: version, keysLow: keys, days: days, colors: colors, flags: flags, sectionStarts: sections,
      shapes: shapes.isEmpty ? nil : shapes)
  }
}

/// Row keys as bits. They come from one small sequence, so this is a few dozen kilobytes and stays in the cache.
struct RowSet {
  private var bits: [UInt64] = Array(repeating: 0, count: 4096)

  mutating func insert(_ row: Int64) {
    guard row >= 0 else { return }
    let word = Int(row >> 6)
    if word >= bits.count { bits.append(contentsOf: repeatElement(0, count: max(word + 1, bits.count * 2) - bits.count)) }
    bits[word] |= 1 << UInt64(row & 63)
  }

  func contains(_ row: Int64) -> Bool {
    let word = Int(row >> 6)
    return word >= 0 && word < bits.count && bits[word] & 1 << UInt64(row & 63) != 0
  }
}
