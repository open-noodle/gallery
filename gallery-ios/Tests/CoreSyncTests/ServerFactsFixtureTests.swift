import CoreModel
import CoreREST
@testable import CoreSync
import Foundation
import Testing

/// What a server is, can do and is asked for, by what it says of itself (gallery-android/fixtures/server_facts).
struct ServerFactsFixtureTests {
  static let file = Repo.json("gallery-android/fixtures/server_facts/server_facts.json")

  /// The names of the fixture. Three of them are no capability here: the features and the facts say them.
  static let names: [Capability: String] = [
    .sharedSpaces: "sharedSpaces", .spaceAlbums: "spaceAlbums", .trash: "trash", .smartSearch: "smartSearch", .map: "map",
    .memories: "memories", .declaredSyncTypes: "declaredSyncTypes", .viewerFavorites: "viewerFavorites", .albumEditors: "albumEditors",
    .spaceAlbumFolders: "spaceAlbumFolders", .spaceAlbumHiding: "spaceAlbumHiding", .lockedFolder: "lockedFolder", .albumPinning: "albumPinning",
  ]

  @Test func everyCapabilityHasItsName() { #expect(Set(Self.names.keys) == Set(Capability.allCases)) }

  @Test(arguments: file["cases"]?.items.compactMap { $0["id"]?.string } ?? []) func replay(_ id: String) throws {
    let steps = try #require(Self.file["cases"]?.items.first { $0["id"]?.string == id }?["steps"]?.items)
    #expect(!steps.isEmpty)
    for step in steps {
      let server = try #require(Self.file["datasets"]?[step["input"]?["server"]?["dataset"]?.string ?? ""])
      #expect(Set(server.fields.keys).isSubset(of: ["version", "featureLevel", "features"]))
      let expected = try #require(step["expected"]), fn = try #require(step["fn"]?.string)
      let sent = server["features"].flatMap { $0.isNull ? J?.none : $0 }, level = server["featureLevel"]?.double.map { Int($0) }
      let facts = ServerFacts(
        version: server["version"]?.string.flatMap { ServerVersion($0) },
        features: try sent.map { try JSONDecoder().decode(ServerFeatures.self, from: Data($0.json.utf8)) }, featureLevel: level)
      switch fn {
      case "kind": #expect("\(facts.kind)" == expected["kind"]?.string)
      case "capabilities":
        var has = Set(Self.names.filter { facts.capabilities.contains($0.key) }.values)
        if facts.knowsSpaceLinks { has.insert("spaceLinks") }
        if facts.editorSupport.edits { has.insert("assetEdits") }
        if facts.capabilities.loaded, facts.features?.dataSaverVideo == true { has.insert("dataSaverVideo") }
        if facts.capabilities.loaded, facts.features?.spatialScene == true { has.insert("spatialScene") }
        #expect(has == Set(expected["has"]?.items.compactMap(\.string) ?? []))
        #expect(.bool(facts.capabilities.loaded) == expected["loaded"])
      case "editor":
        let has = facts.editorSupport
        #expect(J.object([
          "transform": .bool(has.edits), "adjust": .bool(has.adjust), "trim": .bool(has.trim), "othersPhotos": .bool(has.asksWhoMayEdit),
        ]) == expected)
      case "requestTypes":
        let version = facts.version.map { "{\"major\":\($0.major),\"minor\":\($0.minor),\"patch\":\($0.patch),\"featureLevel\":\(level ?? 0)}" } ?? "{}"
        let asked = SyncServerFacts.of(
          version: try #require(JSONObject(parsing: version)), features: sent.flatMap { JSONObject(parsing: $0.json) }
        ).map { requestTypes($0).map(\.rawValue) }
        #expect(asked.map { J($0) } ?? .null == expected["types"])
      default: Issue.record("\(fn) is not run here")
      }
    }
  }
}
