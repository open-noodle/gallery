import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

struct ChangesTests {
  private static let timelineTables: Set<String> = [
    "remote_asset", "stack", "partner", "shared_space", "shared_space_asset", "shared_space_library", "shared_space_member",
    "shared_space_album_asset", "shared_space_album_link", "shared_space_album_hidden", "device_asset", "device_album",
    "device_album_choice", "device_album_asset",
  ]

  @Test func theTablesAQueryReadsIncludeThoseOfItsSubqueries() async throws {
    try await world { w in
      let statements = MainTimeline(account: w.session.account).statements
      let reads = try await w.db.read { sql in try statements.reduce(into: Set()) { $0.formUnion(try sql.tables($1).reads) } }
      #expect(reads == Self.timelineTables)
    }
  }

  @Test func aScreenHearsOfEveryTableTheTimelineReadsAndOfNoOther() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "peer", stack: "stack", library: "library")
      try await w.member("space")
      try await w.album("Trip")
      try await w.photo("photo")
      let photo = try await w.long("SELECT row_key FROM device_asset")
      let writes: [(String, () async throws -> Void)] = [
        ("remote_asset", { try await w.asset("another") }),
        ("stack", { try await w.stack("stack", cover: "theirs", owner: "peer") }),
        ("partner", { try await w.partner("partner") }),
        ("shared_space", { try await w.space("space", color: "red") }),
        ("shared_space_asset", { try await w.inSpace("space", "theirs") }),
        ("shared_space_library", { try await w.linkLibrary("space", "library") }),
        ("shared_space_member", { try await w.member("space", shown: false) }),
        ("shared_space_album_asset", { try await w.inAlbum("album", "theirs") }),
        ("shared_space_album_link", { try await w.linkAlbum("space", "album") }),
        ("shared_space_album_hidden", { try await w.hide("space", "album") }),
        ("device_asset", { try await w.photo("second") }),
        ("device_album", { try await w.album("Second") }),
        ("device_album_choice", { try await w.album("Trip", .selected) }),
        ("device_album_asset", { try await w.db.write { try $0.setAlbums(of: photo, to: [1]) } }),
      ]
      #expect(Set(writes.map(\.0)) == Self.timelineTables)
      let watcher = Watcher(w)
      _ = try await watcher.next()
      for (table, write) in writes {
        let version = w.db.version
        try await write()
        #expect(w.db.changes(since: version).tables?.contains(table) == true, "\(table)")
        await #expect(throws: Never.self, "no emission for \(table)") { _ = try await watcher.next() }
      }
      while await !watcher.isQuiet() {}
      try await w.upsert(.person, w.id("p"), 0, 0, w.id("viewer"), "P", nil, false, false, nil, nil)
      try await w.upsert(.remoteAlbumAsset, w.id("album"), w.id("theirs"))
      #expect(await watcher.isQuiet())
    }
  }

  /// Every table of the schema: SQLite's update hook, which other libraries use, is silent for those WITHOUT ROWID.
  @Test func everyTableIsAnnouncedAndNoOther() async throws {
    try await world { w in
      let columns = try await w.db.read { sql in
        try sql.query(
          "SELECT t.name, t.wr, c.name FROM pragma_table_list t, pragma_table_xinfo(t.name) c "
            + "WHERE t.schema = 'main' AND t.type = 'table' AND t.name NOT LIKE 'sqlite_%' AND c.cid = 1"
        ) { (table: $0.text(0), withoutRowid: $0.bool(1), column: $0.text(2)) }
      }
      #expect(columns.count == 44 && columns.filter(\.withoutRowid).count > 25, "\(columns.count)")
      try await fillAll(w)
      for (table, _, column) in columns {
        let version = w.db.version
        // The second column of any row, to itself: a change that breaks nothing.
        try await w.db.write { try $0.execute("UPDATE \(table) SET \(column) = \(column)") }
        #expect(w.db.changes(since: version).tables?.contains(table) == true, "\(table)")
      }
      for (table, withoutRowid, _) in columns where withoutRowid {
        let heard = Mutex(0)
        let updates = w.db.observe(["SELECT count(*) FROM \(table)"]) { try $0.long("SELECT count(*) FROM \(table)") }
        let task = Task { for try await _ in updates { heard.withLock { $0 += 1 } } }
        while heard.withLock({ $0 }) < 1 { try await Task.sleep(for: .milliseconds(1)) }
        try await w.db.write { try $0.execute("DELETE FROM \(table)") }
        try await within(.seconds(5)) { while heard.withLock({ $0 }) < 2 { try await Task.sleep(for: .milliseconds(1)) } }
        task.cancel()
      }
    }
  }

  /// One row in every table.
  private func fillAll(_ w: World) async throws {
    try await w.asset("asset")
    try await w.album("album", .selected)
    let row = try await w.photo("photo", in: "album")
    try await w.db.write { t in
      for table in RemoteTable.allCases where table != .remoteAsset { try t.upsert(table, anyValues(table, w)) }
      try t.noteAck(type: "a", ack: "b")
      try t.setServerDocument("config", of: w.session.account, to: "{}", now: 0)
      try t.setServerMediaTypes([".jpg"], of: w.session.account)
      try t.linkAlbum(w.session.account, "album", to: w.id("remote"))
      try t.execute("INSERT INTO device_hash_failure VALUES (?1, 'stalled', 1, 0)", row)
      try t.execute("INSERT INTO sync_held VALUES ('x', 0)")
      try t.patchFavorites([w.id("asset")], true, at: 0)
      try t.execute("INSERT INTO space_summary VALUES (?1, 3, NULL, 0)", w.id("space"))
      try t.execute("INSERT INTO remote_asset_gone VALUES (?1, ?2, ?3)", w.id("viewer"), Data(repeating: 1, count: 20), w.id("gone"))
    }
  }

  @Test func aWriteThatChangesNoRowIsNoChange() async throws {
    try await world { w in
      try await w.asset("a")
      let version = w.db.version
      try await w.db.write {
        try $0.execute("DELETE FROM person")
        try $0.execute("UPDATE remote_asset SET is_favorite = 1 WHERE name = 'nobody'")
        try $0.delete(.stack, w.id("none"))
        try $0.setFavorite(w.id("a"), false)
        try $0.setFavorite(w.id("not synced"), true)
      }
      #expect(w.db.version == version)
      try await w.db.write {
        try $0.execute("UPDATE remote_asset SET is_favorite = 1 WHERE name = 'nobody'")
        try $0.execute("DELETE FROM remote_asset")
        try $0.execute("DELETE FROM person")
      }
      #expect(w.db.changes(since: version).tables == ["remote_asset"])
    }
  }

  @Test func whatAForeignKeyTakesAlongIsAChangeToo() async throws {
    try await world { w in
      try await w.album("Trip")
      let row = try await w.photo("photo", in: "Trip")
      let version = w.db.version
      try await w.db.write { try $0.deleteDeviceAsset(row) }
      #expect(w.db.changes(since: version).tables?.isSuperset(of: ["device_asset", "device_album_asset"]) == true)
    }
  }

  @Test func aCommitCountsOnceWhateverItDid() async throws {
    try await world { w in
      let version = w.db.version
      try await w.db.write { for name in ["a", "b", "c"] { try $0.upsert(.sharedSpaceAsset, w.id("space"), w.id(name)) } }
      #expect(w.db.version == version + 1)
    }
  }

  private struct Boom: Error {}

  @Test func aFailedWriteChangesNothingAndSaysNothing() async throws {
    try await world { w in
      let version = w.db.version
      await #expect(throws: Boom.self) {
        try await w.db.write { transaction -> Void in
          try transaction.upsert(.sharedSpaceAsset, w.id("space"), w.id("a"))
          throw Boom()
        }
      }
      #expect(w.db.version == version)
      #expect(try await w.count(.sharedSpaceAsset) == 0)
      try await w.inSpace("space", "a")
      #expect(try await w.count(.sharedSpaceAsset) == 1)
    }
  }

  @Test func aWriteThatWaitsInACancelledTaskDoesNotBegin() async throws {
    try await world { w in
      let task = Task {
        withUnsafeCurrentTask { $0?.cancel() }
        try await w.inSpace("space", "a")
      }
      await #expect(throws: CancellationError.self) { try await task.value }
      #expect(try await w.count(.sharedSpaceAsset) == 0)
      try await w.inSpace("space", "b")
      #expect(try await w.count(.sharedSpaceAsset) == 1)
    }
  }

  @Test func aWriteThatGivesUpHalfwayIsRolledBack() async throws {
    try await world { w in
      let task = Task {
        try await w.db.write { transaction in
          try transaction.upsert(.sharedSpaceAsset, w.id("space"), w.id("a"))
          withUnsafeCurrentTask { $0?.cancel() }
          try Task.checkCancellation()
        }
      }
      await #expect(throws: CancellationError.self) { try await task.value }
      let count = try await w.count(.sharedSpaceAsset)
      #expect(count == 0)
    }
  }

  @Test func aCollectorThatFallsBehindStillLearnsEverythingOnce() async throws {
    try await world { w in
      let version = w.db.version
      try await w.asset("a")
      try await w.member("space")
      try await w.asset("b", favorite: true)
      let changes = w.db.changes(since: version)
      #expect(changes.tables?.subtracting(["row_sequence"]) == ["remote_asset", "shared_space_member"])
      #expect(changes.retiled == nil)
      for i in 0..<100 { try await w.inSpace("space", "asset \(i)") }
      #expect(w.db.changes(since: version).tables == nil)
      #expect(w.db.changes(since: version).touch(["anything"]))
      #expect(w.db.changes(since: w.db.version - 1).tables == ["shared_space_asset"])
      #expect(w.db.changes(since: w.db.version).tables == [])
    }
  }

  @Test func aSlowCollectorHoldsUpNoWriteAndHearsOfAllAtOnce() async throws {
    try await world { w in
      let seen = Mutex([Int64]())
      let updates = w.db.observe(["SELECT * FROM shared_space_asset"]) { try $0.long("SELECT count(*) FROM shared_space_asset") }
      let task = Task {
        for try await count in updates {
          seen.withLock { $0.append(count) }
          try await Task.sleep(for: .milliseconds(300))
        }
      }
      while seen.withLock({ $0.isEmpty }) { try await Task.sleep(for: .milliseconds(1)) }
      try await within(.seconds(10)) { for i in 0..<200 { try await w.inSpace("space", "asset \(i)") } }
      try await within(.seconds(10)) { while seen.withLock({ $0.last != 200 }) { try await Task.sleep(for: .milliseconds(5)) } }
      #expect(seen.withLock { $0.count } < 20)
      task.cancel()
    }
  }

  @Test func anObservationEndsWithItsTask() async throws {
    try await world { w in
      let updates = w.db.observe(["SELECT * FROM stack"]) { try $0.long("SELECT count(*) FROM stack") }
      let task = Task { for try await _ in updates {} }
      try await Task.sleep(for: .milliseconds(20))
      task.cancel()
      _ = try await within(.seconds(5)) { await task.result }
    }
  }

  @Test func aReadSeesOneCommitAndDoesNotWaitForAWrite() async throws {
    try await world { w in
      try await w.asset("a")
      let writing = DispatchSemaphore(value: 0)
      let finish = DispatchSemaphore(value: 0)
      let row = w.row("b")
      let write = Task {
        try await w.db.write { transaction in
          try transaction.upsertAssets([row], viewer: w.id("viewer"), now: 0, zone: w.zone)
          writing.signal()
          finish.wait()
        }
      }
      let version = w.db.version
      let during = try await w.db.read { sql in
        writing.wait()
        return try sql.long("SELECT count(*) FROM remote_asset")
      }
      #expect(during == 1)
      #expect(w.db.version == version)
      let counts = try await w.db.read { sql in
        let before = try sql.long("SELECT count(*) FROM remote_asset")
        finish.signal()
        for _ in 0..<5_000 where w.db.version == version { usleep(1000) }
        return [before, try sql.long("SELECT count(*) FROM remote_asset")]
      }
      #expect(counts == [1, 1])
      try await write.value
      #expect(try await w.count(.remoteAsset) == 2)
    }
  }

  @Test func aReaderCannotWriteAndNeitherCanAReadInsideAWrite() async throws {
    try await world { w in
      await expectRefused { try await w.db.read { try $0.execute("DELETE FROM sync_state") } }
      await expectRefused { try await w.db.write { try $0.read { try $0.execute("DELETE FROM sync_state") } } }
      let states = try await w.long("SELECT count(*) FROM sync_state")
      #expect(states == 1)
      #expect(try await w.db.write { try $0.read { try $0.isComplete(w.session) } } == false)
    }
  }

  @Test func moreReadsThanReadersWaitTheirTurn() async throws {
    try await world { w in
      try await w.asset("a")
      let sum = try await within(.seconds(20)) {
        try await withThrowingTaskGroup(of: Int64.self) { group in
          for _ in 0..<50 { group.addTask { try await w.count(.remoteAsset) } }
          return try await group.reduce(0, +)
        }
      }
      #expect(sum == 50)
    }
  }

  @Test func aReadThatIsCancelledWhileItWaitsForAConnectionTakesNoneWithIt() async throws {
    try await world { w in
      for round in 0..<200 {
        let reads = (0..<12).map { _ in Task { try await w.long("SELECT count(*) FROM device_asset") } }
        for _ in 0..<round % 20 { await Task.yield() }
        for (i, read) in reads.enumerated() where i % 2 == 0 { read.cancel() }
        for read in reads { _ = await read.result }
      }
      // All of them at once.
      let all = try await within(.seconds(10)) {
        try await withThrowingTaskGroup(of: Void.self) { group in
          let barrier = DispatchSemaphore(value: 0)
          let met = Mutex(0)
          for _ in 0..<3 {
            group.addTask {
              try await w.db.read { _ in
                if met.withLock({ $0 += 1; return $0 }) == 3 { for _ in 0..<3 { barrier.signal() } }
                _ = barrier.wait(timeout: .now() + 5)
              }
            }
          }
          try await group.waitForAll()
          return met.withLock { $0 }
        }
      }
      #expect(all == 3)
    }
  }

  @Test func aReadThatIsCancelledWhileItWaitsDoesNotWaitOn() async throws {
    try await world { w in
      let release = DispatchSemaphore(value: 0)
      let began = Mutex(0)
      let busy = (0..<3).map { _ in
        Task {
          try await w.db.read { _ in
            began.withLock { $0 += 1 }
            _ = release.wait(timeout: .now() + 10)
          }
        }
      }
      while began.withLock({ $0 }) < 3 { try await Task.sleep(for: .milliseconds(1)) }
      let waiting = Task { try await w.count(.remoteAsset) }
      try await Task.sleep(for: .milliseconds(20))
      waiting.cancel()
      await #expect(throws: CancellationError.self) { try await within(.seconds(3)) { try await waiting.value } }
      for _ in busy { release.signal() }
      for read in busy { try await read.value }
      #expect(try await w.count(.remoteAsset) == 0)
    }
  }

  @Test func aFailureSaysWhichStatementItWasAndNoValue() async throws {
    try await world { w in
      let failure = await #expect(throws: DatabaseError.self) {
        try await w.db.write { try $0.execute("INSERT INTO nowhere\nVALUES (?1)", "secret") }
      }
      #expect(failure?.statement == "INSERT INTO nowhere")
      #expect(failure.map { "\($0)" }?.contains("secret") == false)
      let bad = await #expect(throws: DatabaseError.self) { try await w.db.write { try $0.execute("UPDATE stack SET mark = ?1") } }
      #expect(bad?.message == "0 values")
      // The connection is as good as before.
      try await w.asset("a")
      #expect(try await w.timeline() == ["a"])
    }
  }

  @Test func theSameStatementRunsInsideItsOwnLoop() async throws {
    try await world { w in
      for name in ["a", "b", "c"] { try await w.inSpace("space", name) }
      let pairs = try await w.db.read { sql in
        let statement = "SELECT asset_id FROM shared_space_asset"
        return try sql.query(statement) { _ in try sql.query(statement) { $0.id(0) }.count }
      }
      #expect(pairs == [3, 3, 3])
    }
  }

  @Test func aClosedDatabaseSaysSoAndClosingWaitsForWhatRuns() async throws {
    try await world { w in
      let slow = Task { try await w.db.read { sql in usleep(50_000); return try sql.long("SELECT 7") } }
      try await Task.sleep(for: .milliseconds(10))
      await w.db.close()
      #expect(try await slow.value == 7)
      await expectRefused { try await w.asset("a") }
      await expectRefused { _ = try await w.count(.remoteAsset) }
      #expect(try FileManager.default.contentsOfDirectory(atPath: (w.path as NSString).deletingLastPathComponent) == ["core.sqlite"])
    }
  }
}
