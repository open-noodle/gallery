import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// The viewer's locked photos (30), as Flutter's locked folder lists them (`timeline.repository.dart` `locked`): their own, not in
/// the trash, each one, without a device copy.
public struct LockedTimeline: DatabaseTimeline {
  private let owner: RemoteId

  public init(owner: RemoteId) { self.owner = owner }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot {
    var out = IndexBuilder(expected: 0)
    try sql.each(Self.photos, [owner]) { out.add($0.long(0), Tile($0.long(1))) }
    return out.build(version: version)
  }

  static let photos = """
    SELECT r.row_key, r.tile FROM remote_asset r
    WHERE r.deleted_at IS NULL AND r.visibility = 'locked' AND r.owner_id = ?1
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// What of the locked folder may be read, and only while it is open: a list that is empty while it is closed and is made anew at
/// each opening, so that nothing read in one outlives it, and facts that are none while it is closed.
public final class DatabaseLockedPhotos: Sendable {
  private let db: CoreDatabase
  private let timelines: DatabaseTimelines
  private let isOpen: LiveValue<Bool>

  public init(_ db: CoreDatabase, _ timelines: DatabaseTimelines, isOpen: LiveValue<Bool>) {
    self.db = db
    self.timelines = timelines
    self.isOpen = isOpen
  }

  public func source() -> any TimelineSource {
    let timelines = timelines
    return WhileOpen(isOpen) { timelines.open(.main(.both)) { LockedTimeline(owner: $0) } }
  }

  /// Of the owner's locked photos among `rows`, marked as locked so that no cache keeps them.
  public func facts(_ rows: [RowKey], of owner: RemoteId) async throws -> [RowKey: PhotoFacts] {
    guard isOpen.value, !rows.isEmpty else { return [:] }
    let found = try await db.read { try $0.photoFacts(rows, lockedOf: owner) }
    // Closed while it was read.
    return isOpen.value ? found : [:]
  }

  /// What names the pictures of photos that were just locked, whatever they are now: what was kept of them before has to go.
  public func formerPictures(of ids: [RemoteId]) async throws -> [PhotoFacts] {
    if ids.isEmpty { return [] }
    return try await db.read { sql in
      try ids.compactMap { id in
        try sql.single(Self.former, id) { row -> PhotoFacts? in
          guard let ref = AssetRef(row: RowKey(low: row.long(0)), remote: id) else { return nil }
          let thumbHash = row.blobOrNil(3).map { [UInt8]($0) }
          return PhotoFacts(ref: ref, kind: row.text(1) == "video" ? .video : .image, isEdited: row.bool(2), thumbHash: thumbHash)
        } ?? nil
      }
    }
  }

  static let former = "SELECT r.row_key, r.type, r.is_edited, r.thumb_hash FROM remote_asset r WHERE r.id = ?1"

  private final class WhileOpen: TimelineSource {
    private let isOpen: LiveValue<Bool>
    private let make: @Sendable () -> any TimelineSource
    private let current = Mutex<(any TimelineSource)?>(nil)

    init(_ isOpen: LiveValue<Bool>, _ make: @escaping @Sendable () -> any TimelineSource) {
      self.isOpen = isOpen
      self.make = make
    }

    var scope: TimelineScope { .main(.both) }

    func refresh() { current.withLock { $0 }?.refresh() }

    func states() -> AsyncStream<TimelineState> {
      let (states, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
      let task = Task { [self] in
        var reading: Task<Void, Never>?
        for await open in isOpen.values() {
          reading?.cancel()
          reading = nil
          current.withLock { $0 = nil }
          guard open else {
            put.yield(.ready(.empty))
            continue
          }
          // A source of its own each time: what the last one read is gone with it.
          let source = make()
          current.withLock { $0 = source }
          reading = Task { [isOpen] in
            for await state in source.states() where isOpen.value { put.yield(state) }
          }
        }
        reading?.cancel()
        current.withLock { $0 = nil }
        put.finish()
      }
      put.onTermination = { _ in Task.detached { task.cancel() } }
      return states
    }
  }
}
