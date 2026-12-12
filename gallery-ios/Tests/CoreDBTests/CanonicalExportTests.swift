import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// Against gallery-android/fixtures/sync: the tables the Flutter app ended up with, written here and exported again, are the same
/// tables.
struct CanonicalExportTests {
  private static let fixtures = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appendingPathComponent("gallery-android/fixtures/sync")

  private static func json(_ path: String) throws -> [String: Any] {
    try JSONSerialization.jsonObject(with: Data(contentsOf: fixtures.appendingPathComponent(path))) as! [String: Any]
  }

  /// Table names, columns and keys are the shared schema's.
  @Test func theRegistryIsTheCanonicalSchema() throws {
    var tables = try Self.json("canonical-schema.json")["tables"] as! [String: [String: Any]]
    tables["settings"] = nil
    #expect(Set(tables.keys) == Set(RemoteTable.allCases.map(\.table)))
    for table in RemoteTable.allCases {
      let expected = try #require(tables[table.table])
      #expect(Set(expected["columns"] as! [String]) == Set(table.columns.compactMap(\.canonical)), "\(table)")
      #expect(Set(expected["primaryKey"] as! [String]) == Set(table.key), "\(table)")
    }
  }

  private static let scenarios = (try? FileManager.default.contentsOfDirectory(atPath: fixtures.path))?.sorted()
    .filter { FileManager.default.fileExists(atPath: fixtures.appendingPathComponent("\($0)/scenario.json").path) } ?? []

  // That all 21 are here is `SyncFixtureTests.everyScenarioIsHere`'s: the same folder.

  @Test(arguments: scenarios)
  func everyRecordedSnapshotSurvivesARoundTrip(_ scenario: String) async throws {
    let syncs = try Self.json("\(scenario)/scenario.json")["syncs"] as? [[String: Any]] ?? []
    for sync in syncs {
      let recorded = ((sync["expected"] as? [String: Any])?["tables"] as? [String: [String: Any]] ?? [:])
        .mapValues { $0["rows"] as! [[String: Any]] }.filter { !$0.value.isEmpty }
      let expected = recorded.mapValues { rows in rows.map { $0.mapValues(canonical) } }
      try await world { w in
        for (name, rows) in recorded {
          let table = try #require(RemoteTable(rawValue: name))
          for row in rows { try await write(w, table, row) }
        }
        let exported = try await w.db.read { try $0.canonicalExport(idText: w.name, bytesText: text) }
        #expect(exported.keys == expected.keys)
        for (name, rows) in expected { #expect(exported[name]?.map(normal) == rows.map(normal), "\(name)") }
      }
    }
  }

  /// JSON is compared as a value, numbers by their value.
  private func normal(_ row: [String: CanonicalValue]) -> [String: String] {
    row.mapValues { value in
      switch value {
      case .null: "null"
      case .bool(let value): "\(value)"
      case .int(let value): "\(Double(value))"
      case .real(let value): "\(value)"
      case .text(let value): "\"\(value)\""
      case .json(let value):
        (try? JSONSerialization.jsonObject(with: Data(value.utf8), options: .fragmentsAllowed)).flatMap {
          try? JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys, .fragmentsAllowed])
        }.map { String(decoding: $0, as: UTF8.self) } ?? "broken"
      }
    }
  }

  private func canonical(_ value: Any) -> CanonicalValue {
    switch value {
    case is NSNull: .null
    case let value as NSNumber where CFGetTypeID(value) == CFBooleanGetTypeID(): .bool(value.boolValue)
    case let value as NSNumber: CFNumberIsFloatType(value) ? .real(value.doubleValue) : .int(value.int64Value)
    case let value as String: .text(value)
    default: .json(String(decoding: (try? JSONSerialization.data(withJSONObject: value)) ?? Data(), as: UTF8.self))
    }
  }

  /// Servers send base64. Some recorded checksums are plain words: stored after a zero byte, to be named again.
  private func bytes(_ text: String) -> Data { Data(base64Encoded: text) ?? Data([0]) + Data(text.utf8) }

  private func text(_ bytes: Data) -> String { bytes.first == 0 ? String(decoding: bytes.dropFirst(), as: UTF8.self) : bytes.base64EncodedString() }

  private func write(_ w: World, _ table: RemoteTable, _ row: [String: Any]) async throws {
    func text(_ name: String) -> String? { row[name] as? String }
    func number(_ name: String) -> Int64? { (row[name] as? NSNumber)?.int64Value }
    if table == .remoteAsset {
      var asset = RemoteAssetRow(
        id: w.id(text("id")!), ownerId: w.id(text("owner_id")!), checksum: bytes(text("checksum")!), name: text("name")!, type: text("type")!,
        visibility: text("visibility")!, createdAt: number("created_at"), updatedAt: number("updated_at")
      )
      asset.uploadedAt = number("uploaded_at")
      asset.localDateTime = number("local_date_time")
      asset.deletedAt = number("deleted_at")
      asset.width = number("width").map(Int.init)
      asset.height = number("height").map(Int.init)
      asset.durationMs = number("duration_ms")
      asset.isFavorite = row["is_favorite"] as! Bool
      asset.isEdited = row["is_edited"] as! Bool
      asset.livePhotoVideoId = text("live_photo_video_id").map(w.id)
      asset.stackId = text("stack_id").map(w.id)
      asset.libraryId = text("library_id").map(w.id)
      asset.thumbHash = text("thumb_hash").map(bytes)
      return try await w.put(asset)
    }
    let values = table.columns.map { column -> (any Bindable)? in
      guard let name = column.canonical, let value = row[name], !(value is NSNull) else { return nil }
      switch column.kind {
      case .id: return w.id(value as! String)
      case .text: return value as! String
      case .enum: return table == .sharedSpaceAlbum && name == "order" ? (number(name) == 0 ? "asc" : "desc") : value as! String
      case .json: return String(decoding: (try? JSONSerialization.data(withJSONObject: value, options: .fragmentsAllowed)) ?? Data(), as: UTF8.self)
      case .int, .time, .day: return number(name)
      case .real: return (value as! NSNumber).doubleValue
      case .bool: return value as! Bool
      case .bytes: return bytes(value as! String)
      }
    }
    try await w.db.write { try $0.upsert(table, values) }
  }

  // Without the fixtures

  @Test func valuesArePrintedAsTheMappingSaysRowsSortedByTheirKey() async throws {
    try await world { w in
      try await w.upsert(.sharedSpaceMember, w.id("b"), w.id("viewer"), "owner", Int64(1_700_000_000_123), true)
      try await w.upsert(.sharedSpaceMember, w.id("a"), w.id("viewer"), "viewer", 0, false)
      try await w.upsert(.userMetadata, w.id("viewer"), "preferences", "{\"a\":1}")
      try await w.upsert(.sharedSpaceAlbum, w.id("asc"), "x", nil, nil, 0, 0, true, "asc")
      try await w.upsert(.sharedSpaceAlbum, w.id("desc"), "x", nil, nil, 0, 0, true, "desc")
      try await w.remoteAlbum("album")
      try await w.asset("asset", at: "2024-01-01T23:30:00Z", local: "2024-01-02T00:30:00Z", thumbHash: Data([1, 2, 3]))
      let export = try await w.db.read { try $0.canonicalExport(idText: w.name) }
      #expect(Set(export.keys) == ["shared_space_member", "user_metadata", "shared_space_album", "remote_album", "remote_asset"])
      #expect(export["shared_space_member"] == [
        ["space_id": .text("a"), "user_id": .text("viewer"), "role": .text("viewer"), "joined_at": .int(0), "show_in_timeline": .bool(false)],
        [
          "space_id": .text("b"), "user_id": .text("viewer"), "role": .text("owner"), "joined_at": .int(1_700_000_000_123),
          "show_in_timeline": .bool(true),
        ],
      ])
      #expect(export["user_metadata"]?[0]["value"] == .json("{\"a\":1}"))
      #expect(export["shared_space_album"]?.map { $0["order"] } == [.int(0), .int(1)])
      #expect(export["remote_album"]?[0]["order"] == .text("desc"))
      let asset = try #require(export["remote_asset"]?.first)
      #expect(asset["group_date"] == .text("2024-01-02"))
      #expect(asset["checksum"] == .text(sha1("bytes of asset").base64EncodedString()))
      #expect(asset["thumb_hash"] == .text("AQID"))
      #expect(asset["stack_id"] == .null)
      #expect(Set(asset.keys).isDisjoint(with: ["row_key", "color", "mark", "tile", "group_day"]))
      let plain = try await w.db.read { try $0.canonicalExport() }
      #expect(plain["remote_asset"]?[0]["id"] == .text(w.id("asset").description))
    }
  }

  /// Dart, Kotlin and the fixtures sort by UTF-16 unit, Swift by meaning.
  @Test func textSortsByUTF16Unit() async throws {
    try await world { w in
      for key in ["z", "é", "e\u{301}", "\u{FF5E}", "🙂", "a"] { try await w.upsert(.userMetadata, w.id("viewer"), key, "{}") }
      let keys = try await w.db.read { try $0.canonicalExport(idText: w.name) }["user_metadata"]?.map { $0["key"] }
      #expect(keys == ["a", "e\u{301}", "z", "é", "🙂", "\u{FF5E}"].map { .text($0) })
    }
  }
}
