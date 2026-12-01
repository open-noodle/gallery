import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The reader of exported Flutter databases (7.8), against tables made from Drift's own description of its schema.
struct FlutterDatabaseTests {
  private struct Sample {
    let sql: Sql

    func album(_ id: String, _ selection: Int, shared: Bool = false) throws {
      try sql.execute(
        "INSERT INTO local_album_entity (id, name, updated_at, backup_selection, is_ios_shared_album) VALUES (?1, ?1, ?2, ?3, ?4)",
        id, noon, selection, shared
      )
    }

    func asset(_ id: String, _ checksum: String?, adjusted: String? = nil, cloud: String? = nil) throws {
      try sql.execute("""
        INSERT INTO local_asset_entity
          (name, type, created_at, updated_at, id, checksum, is_favorite, orientation, playback_style, adjustment_time, i_cloud_id)
        VALUES (?1 || '.jpg', 1, ?2, ?2, ?1, ?3, 0, 0, 1, ?4, ?5)
        """, id, noon, checksum.map { sha1($0).base64EncodedString() }, adjusted, cloud)
    }
  }

  private struct Schema: Decodable {
    struct Entity: Decodable { let data: Table }
    struct Table: Decodable {
      let name: String?
      let columns: [Column]?
    }
    struct Column: Decodable {
      let name: String
      let moor_type: String
      let nullable: Bool
    }
    let entities: [Entity]
  }

  private func sample(_ version: Int = 42, _ fill: (Sample) throws -> Void) throws -> String {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .deletingLastPathComponent()
    let file = repo.appendingPathComponent("mobile/drift_schemas/main/drift_schema_v42.json")
    let schema = try JSONDecoder().decode(Schema.self, from: Data(contentsOf: file))
    let path = FileManager.default.temporaryDirectory.appendingPathComponent("flutter-\(UUID().uuidString).sqlite").path
    let sql = try Sql(path: path)
    for table in schema.entities.map(\.data) {
      guard let name = table.name, ["local_asset_entity", "local_album_entity"].contains(name) else { continue }
      let columns = (table.columns ?? []).map { column in
        let type = ["string": "TEXT", "double": "REAL"][column.moor_type] ?? "INTEGER"
        return "\"\(column.name)\" \(type)\(column.nullable ? "" : " NOT NULL")"
      }
      try sql.script("CREATE TABLE \(name) (\(columns.joined(separator: ", ")))")
    }
    try sql.script("PRAGMA user_version = \(version)")
    try fill(Sample(sql: sql))
    return path
  }

  private func compared(_ w: World, _ fill: (Sample) throws -> Void) async throws -> FlutterComparison {
    try await w.db.compare(FlutterDatabase(path: sample(42, fill)), w.session.account)
  }

  @Test func checksumsChoicesAndCloudIdsAreRead() throws {
    let flutter = try FlutterDatabase(path: sample {
      try $0.album("recents", 0)
      try $0.album("trip", 1)
      try $0.album("family", 2, shared: true)
      try $0.asset("a", "a", adjusted: "2024-01-01T12:00:00.000Z", cloud: "x:y:z")
      try $0.asset("b", nil, adjusted: "2024-01-01T13:00:00.000 +01:00")
    })
    #expect(flutter.version == 42)
    let albums: [FlutterDatabase.Album] = [
      .init(id: "family", name: "family", selection: .excluded, isShared: true), .init(id: "recents", name: "recents", selection: .selected, isShared: false),
      .init(id: "trip", name: "trip", selection: .none, isShared: false),
    ]
    let assets: [FlutterDatabase.Asset] = [
      .init(id: "a", name: "a.jpg", adjustedAt: millis(noon) / 1000, checksum: sha1("a"), cloudId: "x:y:z"),
      .init(id: "b", name: "b.jpg", adjustedAt: millis(noon) / 1000, checksum: nil, cloudId: nil),
    ]
    #expect(try flutter.albums() == albums)
    #expect(try flutter.assets() == assets)
  }

  @Test func theSameIsEqualAndWhatThisAppHasBeyondItIsNoDifference() async throws {
    try await world { w in
      try await w.album("recents", .selected, kind: .library)
      try await w.album("trip")
      for name in ["a", "b", "c"] { try await w.photo(name) }
      let result = try await compared(w) {
        try $0.album("recents", 0)
        try $0.album("trip", 1)
        try $0.asset("a", "bytes of a")
        try $0.asset("b", nil)
      }
      #expect(result.isEqual, "\(result)")
      #expect(result.description.hasPrefix("EQUAL"))
      #expect(result.sameHash == 1 && result.onlyWeHashed == 1 && result.sameChoices == 2)
      #expect(result.onlyHere == ["c.jpg (c)"])
    }
  }

  @Test func everyDifferenceIsOne() async throws {
    let cases: [((Sample) throws -> Void, KeyPath<FlutterComparison, [String]>, [String])] = [
      ({ try $0.asset("a", "other") }, \.different, ["a.jpg (a)"]),
      ({ try $0.asset("gone", nil) }, \.onlyInFlutter, ["gone.jpg (gone)"]),
      ({ try $0.album("recents", 2) }, \.otherChoices, ["recents: excluded there, selected here"]),
      ({ try $0.album("other", 0) }, \.otherChoices, ["other: selected there, none here"]),
      ({ try $0.asset("a", nil, cloud: "x:y:z") }, \.otherCloudIds, ["a.jpg (a)"]),
    ]
    for (fill, list, expected) in cases {
      try await world { w in
        try await w.album("recents", .selected, kind: .library)
        try await w.photo("a")
        let result = try await compared(w, fill)
        #expect(!result.isEqual)
        #expect(result[keyPath: list] == expected, "\(result)")
      }
    }
    try await world { w in
      try await w.photo("a", checksum: .some(nil))
      let result = try await compared(w) { try $0.asset("a", "a") }
      #expect(!result.isEqual && result.onlyFlutterHashed == 1)
    }
  }

  @Test func aPhotoEditedSinceIsNoDifferenceAndOneInheritedIsCountedApart() async throws {
    try await world { w in
      try await w.photo("a")
      let edited = w.photoRow("b", adjusted: "2024-02-01T12:00:00.700Z"), same = w.photoRow("c", adjusted: "2024-02-01T12:00:00.700Z")
      try await w.db.write { transaction in
        for photo in [edited, same] {
          let row = try transaction.putDeviceAsset(photo, zone: w.zone)
          _ = try transaction.setChecksum(row, photo.version, sha1: sha1("new"))
        }
        try transaction.execute("UPDATE device_asset SET inherited = 1 WHERE id = 'c'")
      }
      let result = try await compared(w) {
        try $0.asset("a", "bytes of a")
        try $0.asset("b", "old", adjusted: "2024-01-01T12:00:00.000Z")
        // The Flutter app cuts the time to seconds.
        try $0.asset("c", "new", adjusted: "2024-02-01T12:00:00.000Z")
      }
      #expect(result.isEqual, "\(result)")
      #expect(result.changedSince == 1 && result.sameHash == 2 && result.inherited == 1)
    }
  }

  @Test func choicesCanBeTakenOverForThisAccount() async throws {
    try await world { w in
      try await w.album("recents", .selected, kind: .library)
      let flutter = try FlutterDatabase(path: sample {
        try $0.album("recents", 1)
        try $0.album("trip", 0)
        try $0.album("screens", 2)
      })
      try await w.db.takeChoices(flutter, w.session.account)
      let mine = try await w.db.compare(flutter, w.session.account)
      #expect(mine.otherChoices.isEmpty)
      #expect(try await w.db.compare(flutter, AccountKey(userId: w.id("other"), local: "here")).otherChoices.count == 2)
    }
  }

  @Test func anExportOfAnotherSchemaIsRefusedAndByName() throws {
    let path = try sample(50) { try $0.sql.script("ALTER TABLE local_asset_entity RENAME COLUMN checksum TO sha1") }
    #expect(throws: FlutterDatabase.Unknown(description: "schema 50 has no [\"checksum\"] in local_asset_entity")) { try FlutterDatabase(path: path) }
    #expect(throws: DatabaseError.self) {
      try FlutterDatabase(path: sample { _ in }).sql.execute("DELETE FROM local_asset_entity")
    }
  }

  /// `FLUTTER_DB=export.sqlite OUR_DB=core.sqlite swift test --filter realDatabases`, on copies.
  @Test(.enabled(if: ProcessInfo.processInfo.environment["FLUTTER_DB"] != nil)) func realDatabases() async throws {
    let environment = ProcessInfo.processInfo.environment
    let db = try await CoreDatabase.open(path: try #require(environment["OUR_DB"]))
    let account = try await db.read {
      try $0.single("SELECT a.user_id, a.local FROM sync_state s JOIN account a ON a.id = s.account") {
        AccountKey(userId: $0.id(0), local: $0.text(1))
      }
    }
    print(try await db.compare(FlutterDatabase(path: try #require(environment["FLUTTER_DB"])), account))
    await db.close()
  }
}
