import CoreAPI
import Foundation

/// How often an index may be read again.
struct Pace: Sendable {
  /// The next build begins no sooner than this many times what the last one took (4.3).
  var rest = 5
  /// Nor sooner than this: every new snapshot is also work for the screen that shows it, however fast it was read.
  var least = Duration.milliseconds(200)
  var now: @Sendable () -> Duration = { ContinuousClock.now - Pace.origin }
  var sleep: @Sendable (Duration) async throws -> Void = { try await Task.sleep(for: $0) }

  private static let origin = ContinuousClock.now
}

/// The index of one query, kept like the database: one build at a time, however many commits there were, and patches where only
/// tiles changed. The pace holds for both, each for itself, so a sync or a hash run cannot keep a core busy; what the user asked
/// for (`refresh`) is read at once.
actor IndexFeed {
  private let db: CoreDatabase
  private let query: any DatabaseTimeline
  private let pace: Pace
  private let asked = LiveValue(0)
  private var answered = 0
  private var tables: Set<String>?
  private var seen: Int64 = 0
  private var buildAt: Duration?
  private var patchAt: Duration?
  private(set) var last: IndexSnapshot?
  private(set) var builds = 0
  private(set) var patches = 0

  init(_ db: CoreDatabase, _ query: any DatabaseTimeline, _ pace: Pace = Pace()) {
    self.db = db
    self.query = query
    self.pace = pace
  }

  nonisolated func refresh() { asked.update { $0 += 1 } }

  /// The next snapshot that shows something else than the last one. Throws when the caller is cancelled. For one caller at a time.
  func next() async throws -> IndexSnapshot {
    let tables = try await readTables()
    while true {
      try Task.checkCancellation()
      let now = db.version, request = asked.value, before = last, changes = db.changes(since: seen)
      let isAsked = request != answered
      guard before == nil || isAsked || changes.touch(tables) else {
        seen = now
        await first([{ [db] in await db.next(after: now) }, { [asked] in _ = await asked.first { $0 != request } }])
        continue
      }
      let canPatch = before != nil && !isAsked && changes.retiled != nil && query.isPatchable
        && changes.tables?.allSatisfy { assetTables.contains($0) || !tables.contains($0) } == true
      if before != nil, !isAsked {
        let rest = ((canPatch ? patchAt : buildAt) ?? .zero) - pace.now()
        if rest > .zero {
          // More may have come meanwhile, so what to do is decided anew.
          await first([{ [pace] in try? await pace.sleep(rest) }, { [asked] in _ = await asked.first { $0 != request } }])
          continue
        }
      }
      let start = pace.now(), query = query
      var patched: IndexSnapshot?
      if canPatch, let before, let rows = changes.retiled {
        patched = try await db.read { try query.retiled($0, before, rows: rows, version: now) }
      }
      let next: IndexSnapshot
      if let patched {
        next = patched
        patches += 1
      } else {
        next = try await db.read { try query.snapshot($0, version: now) }
        builds += 1
      }
      let end = pace.now(), free = end + max((end - start) * pace.rest, pace.least)
      if patched != nil { patchAt = free } else { buildAt = free }
      seen = now
      answered = request
      last = next
      if let before, next.shows(before) { continue }
      return next
    }
  }

  private func readTables() async throws -> Set<String> {
    if let tables { return tables }
    let statements = query.statements
    let read = try await db.read { sql in try statements.reduce(into: Set<String>()) { $0.formUnion(try sql.tables($1).reads) } }
    tables = read
    return read
  }

  /// Returns when one of them has, or the caller is cancelled.
  private nonisolated func first(_ ways: [@Sendable () async -> Void]) async {
    await withTaskGroup(of: Void.self) { group in
      for way in ways { group.addTask { await way() } }
      await group.next()
      group.cancelAll()
    }
  }
}

extension DatabaseTimeline {
  /// An album of the photo library shows a server's row with the tile of its file.
  var isPatchable: Bool { !(self is DeviceAlbumTimeline) }
}

extension IndexSnapshot {
  /// The same tiles in the same places.
  func shows(_ other: IndexSnapshot) -> Bool {
    count == other.count && keysLow == other.keysLow && keysHigh == other.keysHigh && days == other.days && flags == other.flags
      && colors == other.colors
  }
}
