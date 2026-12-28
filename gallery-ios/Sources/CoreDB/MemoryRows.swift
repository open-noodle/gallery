import CoreAPI
import CoreModel
import Foundation

/// Memories of the database (`memory.repository.dart`). One none of whose photos is in the timeline is none.
public struct DatabaseMemories: SyncedMemories {
  private let db: CoreDatabase
  private let onFailure: @Sendable (any Error) -> Void

  /// `onFailure` is for the log.
  public init(_ db: CoreDatabase, onFailure: @escaping @Sendable (any Error) -> Void = { _ in }) {
    self.db = db
    self.onFailure = onFailure
  }

  public func lane(of account: AccountKey, on day: CalendarDay) async throws -> [Memory] {
    try await db.read { try $0.memories(laneStatement, account.userId, midnight(day)) }
  }

  public func all(of account: AccountKey, by day: CalendarDay, saved: Bool) async throws -> [Memory] {
    try await db.read { try $0.memories(allStatement, account.userId, midnight(day), saved) }
  }

  public func one(of account: AccountKey, _ id: RemoteId) async throws -> Memory? {
    try await db.read { try $0.memories(oneStatement, account.userId, id) }.first
  }

  public func known(_ photos: [RemoteId]) async throws -> KnownPhotos {
    if photos.isEmpty { return KnownPhotos() }
    return try await db.read { try $0.knownPhotos(photos) }
  }

  public func space(with photo: RemoteId, for user: RemoteId) async throws -> RemoteId? {
    try await db.read { try $0.single(spaceStatement, photo, user) { $0.id(0) } }
  }

  /// Not when a photo itself changes, which happens all the time while a sync runs.
  public func memoryChanges() -> AsyncStream<Void> { changes([membershipStatement]) }

  public func photoChanges() -> AsyncStream<Void> { changes([knownStatement] + photoFactsStatements) }

  private func changes(_ statements: [String]) -> AsyncStream<Void> {
    let (changes, put) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let observed = db.observe(statements) { _ in }
    let task = Task { [onFailure] in
      var isFirst = true
      do {
        for try await _ in observed {
          if !isFirst { put.yield() }
          isFirst = false
        }
      } catch {
        if !Task.isCancelled { onFailure(error) }
      }
      put.finish()
    }
    // Not in here, where whoever cancelled the reader holds a lock.
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return changes
  }
}

/// The server and the Flutter app compare a date with the midnight of the viewer's day, written as if it were UTC.
private func midnight(_ day: CalendarDay) -> Int64 { Int64(day.number) * 86_400_000 }

extension Sql {
  private struct Line {
    let id: RemoteId, type: String, data: String, isSaved: Bool, memoryAt: Int64, photo: RemoteId, showAt: Int64?, isSeen: Bool
  }

  fileprivate func memories(_ statement: String, _ args: (any Bindable)?...) throws -> [Memory] {
    let lines = try query(statement, args) {
      Line(id: $0.id(0), type: $0.text(1), data: $0.text(2), isSaved: $0.bool(3), memoryAt: $0.long(4), photo: $0.id(5), showAt: $0.longOrNil(6), isSeen: $0.bool(7))
    }
    var order: [Line] = [], photos: [RemoteId: [RemoteId]] = [:]
    for line in lines {
      if photos[line.id] == nil { order.append(line) }
      photos[line.id, default: []].append(line.photo)
    }
    let known = try knownPhotos(Array(Set(lines.map(\.photo)))).shown
    return order.compactMap { line in
      Memory(
        id: line.id, kind: MemoryKind(named: line.type), data: Data(line.data.utf8), isSaved: line.isSaved, memoryAt: line.memoryAt,
        showAt: line.showAt, isSeen: line.isSeen,
        photos: (photos[line.id] ?? []).compactMap { known[$0] }
      )
    }
  }

  fileprivate func knownPhotos(_ ids: [RemoteId]) throws -> KnownPhotos {
    if ids.isEmpty { return KnownPhotos() }
    var known = KnownPhotos(), rows: [(id: RemoteId, row: RowKey, taken: Int64?)] = []
    let list = "[" + ids.map { id in "\"" + "\(id)".filter { $0 != "-" } + "\"" }.joined(separator: ",") + "]"
    try each(knownStatement, [list]) { row in
      if row.bool(2) {
        rows.append((row.id(0), RowKey(low: row.long(1)), row.longOrNil(3)))
      } else {
        known.gone.insert(row.id(0))
      }
    }
    let facts = try photoFacts(rows.map(\.row))
    for row in rows { if let facts = facts[row.row] { known.shown[row.id] = MemoryPhoto(facts, localDateTime: row.taken) } }
    return known
  }
}

private let columns = """
  SELECT m.id, m.type, m.data, m.is_saved, m.memory_at, r.id, m.show_at, m.seen_at IS NOT NULL
  FROM memory m JOIN memory_asset l ON l.memory_id = m.id
  JOIN remote_asset r ON r.id = l.asset_id AND r.deleted_at IS NULL AND r.visibility = 'timeline'
  WHERE m.owner_id = ?1 AND m.deleted_at IS NULL
  """ + " "

private let order = " ORDER BY m.memory_at DESC, m.id, r.created_at, r.row_key"

/// Not before it is to be shown, and not after its last day.
private let laneStatement =
  columns + "AND (m.show_at IS NULL OR m.show_at <= ?2) AND (m.hide_at IS NULL OR m.hide_at >= ?2)" + order

private let allStatement = columns + "AND (m.show_at IS NULL OR m.show_at <= ?2) AND (NOT ?3 OR m.is_saved)" + order

private let oneStatement = columns + "AND m.id = ?2" + order

private let membershipStatement = "SELECT 1 FROM memory m JOIN memory_asset l ON l.memory_id = m.id AND l.mark > m.mark"

private let knownStatement = """
  SELECT r.id, r.row_key, r.deleted_at IS NULL AND r.visibility = 'timeline', r.local_date_time
  FROM json_each(?1) k CROSS JOIN remote_asset r ON r.id = unhex(k.value)
  """

/// What was added to a space itself comes first, as in the Flutter app, then its libraries, then albums it shows.
private let spaceStatement = """
  SELECT space FROM (
    SELECT sa.space_id AS space, 1 AS path FROM shared_space_asset sa
    CROSS JOIN remote_asset r ON r.id = sa.asset_id AND r.deleted_at IS NULL
    WHERE sa.asset_id = ?1
    UNION ALL
    SELECT sl.space_id, 2 FROM remote_asset r CROSS JOIN shared_space_library sl ON sl.library_id = r.library_id
    WHERE r.id = ?1 AND r.deleted_at IS NULL
    UNION ALL
    SELECT l.space_id, 3 FROM shared_space_album_asset aa
    CROSS JOIN shared_space_album_link l ON l.album_id = aa.album_id AND l.show_in_timeline = 1
    CROSS JOIN remote_asset r ON r.id = aa.asset_id AND r.deleted_at IS NULL
    WHERE aa.asset_id = ?1
  )
  JOIN shared_space_member m ON m.space_id = space AND m.user_id = ?2
  ORDER BY path, space LIMIT 1
  """
