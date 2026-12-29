import CoreModel
import Foundation
import Testing
@testable import CoreDB

extension Sql {
  /// Schema as text, whitespace and order aside: what "the same database" means here.
  func schema() throws -> [String] {
    try query("SELECT type || ' ' || name || ': ' || coalesce(sql, '') FROM sqlite_schema ORDER BY type, name") {
      $0.text(0).replacing(/--[^\n]*/, with: "").replacing(/\s+/, with: " ").trimmingCharacters(in: .whitespaces)
    }
  }
}

struct SchemaTests {
  private func file(_ body: (Sql) throws -> Void) throws {
    let path = FileManager.default.temporaryDirectory.appendingPathComponent("schema-\(UUID().uuidString).db").path
    defer { try? FileManager.default.removeItem(atPath: path) }
    try body(Sql(path: path))
  }

  // Migrations

  @Test func everyVersionStillBuildsWhatItBuiltWhenItShipped() throws {
    for version in 1...Migrations.core.latest {
      try file { sql in
        try Migrations.core.run(sql, upTo: version)
        let built = try sql.schema()
        let frozen = frozenSchemas[version]?.split(separator: "\n").map(String.init) ?? []
        #expect(Set(built).subtracting(frozen).isEmpty, "not frozen:\n\(Set(built).subtracting(frozen).sorted().joined(separator: "\n"))")
        #expect(Set(frozen).subtracting(built).isEmpty)
        #expect(built == frozen)
      }
    }
  }

  @Test func aDatabaseOfAnyVersionThatShippedMigratesToTheSameOneAFreshInstallHas() throws {
    try harness(.core) { frozenSchemas[$0] ?? "" }
  }

  /// The history does not tell of burst frames that were always there: the next scan looks at everything.
  @Test func bursts() throws {
    try file { sql in
      try Migrations.core.run(sql, upTo: 8)
      try sql.execute("UPDATE device_state SET change_token = x'01'")
      try Migrations.core.run(sql)
      #expect(try sql.changeToken() == nil)
    }
  }

  private struct Different: Error {}

  /// Builds version N from its frozen copy, not from the scripts, then migrates and compares.
  private func harness(_ migrations: Migrations, _ snapshot: (Int) -> String) throws {
    var fresh: [String] = []
    try file { sql in
      try migrations.run(sql)
      fresh = try sql.schema()
    }
    for version in 1...migrations.latest {
      try file { sql in
        let lines = snapshot(version).split(separator: "\n").map { $0.split(separator: ": ", maxSplits: 1).last.map(String.init) ?? "" }
        for statement in lines.filter({ $0.hasPrefix("CREATE TABLE") }) + lines.filter({ $0.hasPrefix("CREATE") && !$0.hasPrefix("CREATE TABLE") }) {
          try sql.execute(statement)
        }
        try sql.execute("PRAGMA user_version = \(version)")
        try migrations.run(sql)
        guard try sql.schema() == fresh, try sql.long("PRAGMA user_version") == Int64(migrations.latest) else { throw Different() }
      }
    }
  }

  private let v1 = "CREATE TABLE a (x INTEGER);\nINSERT INTO a VALUES (7);"
  private let v2 = "ALTER TABLE a ADD COLUMN y TEXT;\nUPDATE a SET y = 'semi;colon'; -- comment; with one"

  @Test func theHarnessPassesARightMigrationAndFailsAWrongSnapshot() throws {
    let one = "table a: CREATE TABLE a (x INTEGER)"
    let two = "table a: CREATE TABLE a (x INTEGER, y TEXT)"
    try harness(Migrations(scripts: [v1, v2])) { $0 == 1 ? one : two }
    #expect(throws: (any Error).self) { try harness(Migrations(scripts: [v1, v2])) { $0 == 1 ? "table a: CREATE TABLE a (z TEXT)" : two } }
    #expect(throws: Different.self) {
      try harness(Migrations(scripts: [v1, v2])) { $0 == 1 ? one : "\(two)\nindex i: CREATE INDEX i ON a (x)" }
    }
  }

  @Test func onlyWhatHasNotRunRunsDataStaysAndAScriptThatFailsLeavesTheVersionBeforeIt() throws {
    try file { sql in
      try Migrations(scripts: [v1]).run(sql)
      try Migrations(scripts: [v1, v2]).run(sql)
      #expect(try sql.query("SELECT x || y FROM a") { $0.text(0) } == ["7semi;colon"])
      let broken = Migrations(scripts: [v1, v2, "CREATE TABLE b (x);\nINSERT INTO nowhere VALUES (1);\nCREATE TABLE c (x);"])
      #expect(throws: DatabaseError.self) { try broken.run(sql) }
      #expect(try sql.long("PRAGMA user_version") == 2)
      #expect(try sql.long("SELECT count(*) FROM sqlite_schema WHERE name IN ('b', 'c')") == 0)
    }
  }

  @Test func aNewerDatabaseIsRefusedAndLeftAlone() throws {
    try file { sql in
      try Migrations(scripts: [v1, v2]).run(sql)
      #expect(throws: NewerDatabaseError(found: 2, known: 1)) { try Migrations(scripts: [v1]).run(sql) }
      #expect(try sql.long("SELECT count(*) FROM a") == 1)
    }
  }

  @Test func aMigrationThatLeavesDanglingReferencesFails() throws {
    try file { sql in
      let script = "CREATE TABLE p (x INTEGER PRIMARY KEY);\nCREATE TABLE c (y REFERENCES p (x));\nINSERT INTO c VALUES (1);"
      #expect(throws: DatabaseError.self) { try Migrations(scripts: [script]).run(sql) }
    }
  }

  // The schema itself

  @Test func remoteTableIsTheSchema() async throws {
    try await world { w in
      let remote = try await w.texts("SELECT name FROM sqlite_schema WHERE type = 'table' AND sql LIKE '%mark INTEGER NOT NULL%' AND name <> 'sync_state'")
      #expect(remote.sorted() == RemoteTable.allCases.map(\.table).sorted())
      for table in RemoteTable.allCases {
        let columns = try await w.db.read {
          try $0.query("SELECT name, type, \"notnull\", pk FROM pragma_table_info('\(table.table)')") {
            (name: $0.text(0), type: $0.text(1), nullable: !$0.bool(2), pk: $0.int(3))
          }
        }
        #expect(Set(columns.map(\.name)) == Set(table.columns.map(\.name) + ["mark"]), "\(table)")
        for column in table.columns {
          let stored = try #require(columns.first { $0.name == column.name })
          let type = switch column.kind {
          case .id, .bytes: "BLOB"
          case .text, .enum, .json: "TEXT"
          case .real: "REAL"
          case .int, .bool, .time, .day: "INTEGER"
          }
          #expect(stored.type == type, "\(table).\(column.name)")
          #expect(column.nullable == (stored.nullable && column.name != "row_key"), "\(table).\(column.name)")
        }
        // remote_asset is keyed by row_key inside; its id is unique.
        let key = columns.filter { $0.pk > 0 }.sorted { $0.pk < $1.pk }.map(\.name)
        #expect(key == (table == .remoteAsset ? ["row_key"] : table.key), "\(table)")
      }
    }
  }

  @Test func remoteTablesHaveNoForeignKeysAndNoRemoteTableIsReferenced() async throws {
    try await world { w in
      let references = try await w.db.read {
        try $0.query("SELECT m.name, f.\"table\" FROM sqlite_schema m JOIN pragma_foreign_key_list(m.name) f WHERE m.type = 'table'") {
          [$0.text(0), $0.text(1)]
        }
      }
      let remote = Set(RemoteTable.allCases.map(\.table))
      #expect(references.filter { !remote.isDisjoint(with: $0) }.isEmpty)
      #expect(references.count == 8, "\(references)")
    }
  }

  @Test func everyTableIsStrict() async throws {
    try await world { w in
      let loose = try await w.texts(
        "SELECT name FROM pragma_table_list WHERE schema = 'main' AND type = 'table' AND strict = 0 AND name NOT LIKE 'sqlite_%'"
      )
      #expect(loose == [])
    }
  }

  @Test func theConnectionIsWhatItClaimsToBe() async throws {
    try await world(durability: .disk) { w in
      func pragma(_ name: String) async throws -> [String] {
        [try await w.texts("PRAGMA \(name)").first ?? "", try await w.db.write { try $0.sql.single("PRAGMA \(name)") { $0.text(0) } ?? "" }]
      }
      #expect(try await pragma("journal_mode") == ["wal", "wal"])
      #expect(try await pragma("synchronous") == ["2", "2"])
      #expect(try await pragma("fullfsync") == ["1", "1"])
      #expect(try await pragma("checkpoint_fullfsync") == ["1", "1"])
      #expect(try await pragma("foreign_keys") == ["1", "1"])
      #expect(try await pragma("query_only") == ["1", "0"])
      // What the package bundles (Sources/CSQLite/README.md). Plans are pinned in tests: look at them before raising it.
      #expect(try await w.texts("SELECT sqlite_version()") == ["3.54.1"])
      let options = try await w.texts("PRAGMA compile_options")
      for option in [
        "THREADSAFE=2", "ENABLE_STAT4", "OMIT_LOAD_EXTENSION", "DQS=0", "DEFAULT_MEMSTATUS=0", "OMIT_SHARED_CACHE", "OMIT_DEPRECATED",
      ] { #expect(options.contains(option), "\(option)") }
      #expect(!options.contains { $0.contains("FTS") || $0.contains("RTREE") })
    }
  }

  @Test func aFolderForDatabasesIsOutOfBackups() throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("folder-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: folder) }
    for _ in 1...2 {
      try CoreDatabase.prepareFolder(folder)
      #expect(try folder.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true)
    }
  }

  @Test func aFileThatIsNoDatabaseIsAnError() async throws {
    let path = FileManager.default.temporaryDirectory.appendingPathComponent("broken-\(UUID().uuidString).db").path
    defer { try? FileManager.default.removeItem(atPath: path) }
    try Data(repeating: 7, count: 9000).write(to: URL(fileURLWithPath: path))
    await expectRefused { _ = try await CoreDatabase.open(path: path) }
    await expectRefused { _ = try await CoreDatabase.open(path: "/nowhere/at/all.db") }
  }

  @Test func whatIsStoredIsThereAfterReopening() async throws {
    try await world(durability: .disk) { w in
      try await w.asset("a")
      let copy = try await CoreDatabase.open(path: w.path)
      #expect(try await copy.read { try $0.long("SELECT count(*) FROM remote_asset") } == 1)
      await copy.close()
    }
  }

  @Test func anAssetsBytesAreUniquePerOwnerAndPerOwnerAndLibrary() async throws {
    try await world { w in
      func insert(_ row: Int, _ name: String, _ owner: String, _ library: String?) async throws {
        try await w.db.write {
          try $0.execute(
            "INSERT INTO remote_asset (row_key, id, owner_id, checksum, name, type, visibility, created_at, updated_at, is_favorite, "
              + "is_edited, library_id, group_day, color, mark) VALUES (?1, ?2, ?3, x'01', 'n', 'image', 'timeline', 0, 0, 0, 0, ?4, 0, 0, 1)",
            row, w.id(name), w.id(owner), library.map(w.id)
          )
        }
      }
      try await insert(1, "a", "me", nil)
      try await insert(2, "b", "me", "library")
      try await insert(3, "c", "me", "other library")
      try await insert(4, "d", "you", nil)
      for library in [nil, "library"] { await expectRefused { try await insert(5, "e", "me", library) } }
    }
  }

  @Test func assetsDoNotGoThroughTheGenericWrite() async throws {
    try await world { w in await expectRefused { try await w.upsert(.remoteAsset, w.id("a")) } }
  }
}
