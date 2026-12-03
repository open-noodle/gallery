import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The sync status page (29.2): what it counts, and the reset that leaves the database as after installing.
struct ResetTests {
  /// A little of everything: remote rows, acks, device photos with and without a checksum, albums, choices, a link, a token.
  private func fill(_ w: World) async throws {
    try await w.db.write { [w] in try $0.startSession(w.session) }
    try await w.asset("on server")
    try await w.remoteAlbum("trip", "on server")
    try await w.upsert(.memory, w.id("memory"), 0, nil, w.id("viewer"), "onThisDay", "{}", false, 0, nil, nil, nil)
    try await w.album("Holiday", .selected)
    try await w.photo("hashed", in: "Holiday")
    try await w.photo("waiting", checksum: .some(nil))
    try await w.db.write { [w] t in
      try t.execute("INSERT INTO sync_ack VALUES ('AssetV1', 'ack', 0)")
      try t.execute("INSERT INTO device_album_link VALUES (?1, 'Holiday', ?2, 1)", try t.accountId(w.session.account), w.id("trip"))
      try t.setChangeToken(Data("token".utf8))
    }
  }

  private func rows(_ w: World) async throws -> [String: Int64] {
    try await w.db.read { sql in
      let tables = try sql.query("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%'") { $0.text(0) }
      return try Dictionary(uniqueKeysWithValues: tables.map { ($0, try sql.long("SELECT count(*) FROM \"\($0)\"")) })
    }
  }

  @Test func theCountsAreEveryRowOfTheirTables() async throws {
    try await world { w in
      #expect(try await w.db.read { try $0.storedCounts() } == StoredCounts())
      try await fill(w)
      var expected = StoredCounts()
      expected.devicePhotos = 2
      expected.serverPhotos = 1
      expected.deviceAlbums = 1
      expected.serverAlbums = 1
      expected.memories = 1
      expected.hashed = 1
      #expect(try await w.db.read { try $0.storedCounts() } == expected)
    }
  }

  @Test func aResetEmptiesEveryTableAndKeepsTheSchemaAndTheRowNumbers() async throws {
    try await world { w in
      try await fill(w)
      let before = try await rows(w)
      #expect(before.filter { $0.value > 0 }.count > 10, "the fill reaches many tables")
      let next = try await w.db.read { try $0.long("SELECT next FROM row_sequence") }
      try await w.db.write { try $0.wipeAll() }
      let after = try await rows(w)
      #expect(Set(after.keys) == Set(before.keys))
      for (table, count) in after { #expect(count == (Transaction.keptRows.contains(table) ? 1 : 0), "\(table)") }
      #expect(try await w.db.read { try $0.long("SELECT next FROM row_sequence") } == next)
      #expect(try await w.db.read { try $0.changeToken() } == nil)
      let state = try await w.db.read {
        try $0.single("SELECT account, generation, completed_at FROM sync_state") { [$0.isNull(0), $0.isNull(1), $0.isNull(2)] }
      }
      #expect(state == [true, true, true])
      #expect(try await w.db.read { try $0.storedCounts() } == StoredCounts())
      // Usable as a new one: the next photo gets a number of its own.
      #expect(try await w.photo("new") >= next)
    }
  }

  #if DEBUG
    @Test func theExportIsACopyOfWhatWasCommitted() async throws {
      try await world { w in
        try await fill(w)
        let folder = URL(fileURLWithPath: w.path).deletingLastPathComponent()
        let exporter = CoreDatabase.exporter(w.path, into: folder)
        #expect(exporter != nil, "debug builds have it")
        guard let exporter else { return }
        let target = try await exporter()
        #expect(target.deletingLastPathComponent() == folder)
        let copy = try await CoreDatabase.open(path: target.path, readers: 1)
        let counts = try await copy.read { try $0.storedCounts() }
        await copy.close()
        #expect(counts == (try await w.db.read { try $0.storedCounts() }))
        // The original is left as it was.
        #expect(try await w.db.read { try $0.storedCounts() }.devicePhotos == 2)
      }
    }
  #endif
}
