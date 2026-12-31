import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// Recorded ids are words; here they are UUIDs. So are some checksums, which become bytes that name them.
final class FixtureNames: Sendable {
  private let words = Mutex<[RemoteId: String]>([:])

  func id(_ word: String) -> String {
    let id = uuid(word)
    words.withLock { $0[remoteId(word)] = word }
    return id
  }

  func of(_ id: RemoteId) -> String { words.withLock { $0[id] } ?? "\(id)" }

  func bytes(_ bytes: Data) -> String {
    bytes.first == 0 ? String(decoding: bytes.dropFirst(), as: UTF8.self) : bytes.base64EncodedString()
  }

  func translate(_ body: String) throws -> String {
    try body.split(separator: "\n").map { text in
      var line = try J(parsing: String(text))
      line["data"] = .object((line["data"]?.fields ?? [:]).reduce(into: [:]) { data, field in
        let (name, value) = field
        guard let text = value.string else { return data[name] = value }
        if name == "id" || (name.hasSuffix("Id") && name != "oauthId") {
          data[name] = .text(id(text))
        } else if name == "checksum" || name == "thumbhash" {
          data[name] = Data(base64Encoded: text) == nil ? .text((Data([0]) + Data(text.utf8)).base64EncodedString()) : value
        } else {
          data[name] = value
        }
      })
      return line.json + "\n"
    }.joined()
  }
}

/// Every stream recorded from the Flutter app, into this one: the same requests, acknowledgements and tables (fixtures/sync).
struct SyncFixtureTests {
  static let scenarios = ((try? FileManager.default.contentsOfDirectory(atPath: Repo.fixtures.path)) ?? [])
    .filter { FileManager.default.fileExists(atPath: Repo.fixtures.appendingPathComponent($0 + "/scenario.json").path) }.sorted()

  @Test func everyScenarioIsHere() { #expect(Self.scenarios.count == 21) }

  @Test(arguments: scenarios) func replay(_ scenario: String) async throws {
    let file = Repo.json("gallery-android/fixtures/sync/\(scenario)/scenario.json")
    let names = FixtureNames()
    let user = names.id(try #require(file["currentUserId"]?.string))
    let server = try await SyncServerModel(user)
    let version = try #require(file["server"]?["version"]?.string).split(separator: ".").compactMap { Int($0) }
    let declared = file["server"]?["syncRequestTypes"] ?? .null
    server.set {
      $0.version = (version[0], version[1], version[2])
      $0.types = declared.isNull ? nil : declared.items.compactMap(\.string)
      $0.peopleStatistics = file["server"]?["peopleStatistics"].map { $0 == .bool(true) }
    }
    let folder = Folder()
    let rig = try await Rig(folder.url, server.address, user: user)
    let syncs = try #require(file["syncs"]?.items)
    #expect(!syncs.isEmpty)
    for (i, sync) in syncs.enumerated() {
      let bodies = try (sync["streams"]?.items ?? []).map { try names.translate(Repo.fixture("\(scenario)/\($0.plain)")) }
      let script = server.script(bodies)
      let result = try await rig.sync()
      let expected = try Expectation.of(scenario, i, sync, bodies)
      let isComplete = if case .complete = result { true } else { false }
      #expect(isComplete == expected.isComplete, "\(scenario), sync \(i + 1): complete")
      #expect(script.asked.map(\.types) == expected.types, "\(scenario), sync \(i + 1): types")
      #expect(script.asked.map(\.acks) == expected.acks, "\(scenario), sync \(i + 1): acks")
      guard let tables = expected.tables else { continue }
      let found = try await CoreSyncTests.tables(rig.db, id: names.of, bytes: names.bytes)
      #expect(Set(found.fields.keys) == Set(tables.keys), "\(scenario), sync \(i + 1): tables")
      for (table, rows) in tables { #expect(found[table]?.items == rows, "\(scenario), sync \(i + 1): \(table)") }
    }
    await rig.close()
    server.stop()
  }

  struct Expectation {
    var isComplete: Bool
    let types: [[String]]
    var acks: [[String]]
    /// Nil where the tables are compared after the next complete sync: the stale rows are still there.
    var tables: [String: [J]]?

    /// What the recording says, changed where a tag of it says this app differs, as fixtures/sync/README.md lists it.
    static func of(_ scenario: String, _ sync: Int, _ recorded: J, _ bodies: [String]) throws -> Expectation {
      let expected = try #require(recorded["expected"])
      let tags = Set((recorded["tags"]?.items ?? []).compactMap(\.string))
      let requests = expected["requests"]?.items ?? []
      func strings(_ name: String) -> [[String]] { requests.map { ($0[name]?.items ?? []).compactMap(\.string) } }
      let tables = (expected["tables"]?.fields ?? [:]).mapValues { $0["rows"]?.items ?? [] }.filter { !$0.value.isEmpty }
      var out = Expectation(
        // Rule 5: no SyncCompleteV1, no success, whatever the recording says.
        isComplete: expected["returned"] == true && bodies.last?.contains("\"SyncCompleteV1\"") == true,
        types: strings("types"), acks: strings("acks"), tables: tags.contains("flutter-only") ? nil : tables
      )
      if tags.isDisjoint(with: ["native-differs", "native-undefined"]) { return out }
      switch (scenario, sync) {
      // Rule 2: its memory link is stored, not parked.
      case ("incomplete_stream", _):
        out.isComplete = false
        out.tables?["memory_asset"] = [link("memory-1", "asset-1")]
      // Rule 6: the old rows stay.
      case ("reset_stream_incomplete", 1):
        out.isComplete = false
        out.tables = nil
      // Rule 2: a link is stored as it arrives, with or without its memory.
      case ("memory_links_before_memories", _):
        out.isComplete = true
        out.tables?["memory_asset"]?.append(link("memory-never", "asset-1"))
      // Rule 3: what this version cannot read is held back and everything else goes on.
      case ("unknown_entity_type", _):
        out.isComplete = false
        out.acks = [["AuthUserV2|1", "UserV1|2"]]
        out.tables = known(scenario)
      default:
        Issue.record("\(scenario), sync \(sync + 1) is tagged \(tags): say here what this app does instead")
      }
      return out
    }

    private static func link(_ memory: String, _ asset: String) -> J { ["asset_id": J(asset), "memory_id": J(memory)] }

    /// The rows of the lines that can be read, from the scenario that records the same lines and nothing else.
    private static func known(_ scenario: String) -> [String: [J]] {
      let lines = Repo.fixture("\(scenario)/sync-1-stream-1.ndjson").split(separator: "\n").compactMap { try? J(parsing: String($0)) }
      let users = Set(lines.filter { $0["type"] == "UserV1" }.compactMap { $0["data"]?["id"]?.string })
      let basics = Repo.json("gallery-android/fixtures/sync/fresh_sync_basics/scenario.json")
      let tables = basics["syncs"]?.items.first?["expected"]?["tables"]
      func rows(_ table: String, _ ids: Set<String>) -> [J] {
        (tables?[table]?["rows"]?.items ?? []).filter { ids.contains($0["id"]?.string ?? "") }
      }
      return ["auth_user": rows("auth_user", ["user-1"]), "user": rows("user", users)]
    }
  }

  @Test func theRecordingsHaveRowsForEveryTableThereIs() {
    let schema = Repo.json("gallery-android/fixtures/sync/canonical-schema.json")["tables"]?.fields ?? [:]
    var seen: Set<String> = []
    for scenario in Self.scenarios {
      let file = Repo.json("gallery-android/fixtures/sync/\(scenario)/scenario.json")
      for sync in file["syncs"]?.items ?? [] { seen.formUnion((sync["expected"]?["tables"]?.fields ?? [:]).keys) }
    }
    // The Flutter app that records them leaves the people of spaces alone; `SyncHeldTests.spacePeople` has their lines.
    let nativeOnly: Set<String> = [
      "shared_space_person", "shared_space_person_face", "shared_space_person_alias", "face_identity_favorite", "person_identity",
    ]
    #expect(seen == Set(RemoteTable.allCases.map(\.table)).subtracting(nativeOnly))
    #expect(seen.isSubset(of: schema.keys))
    #expect(nativeOnly.isSubset(of: schema.keys), "the shared schema has them, as Android's")
  }
}
