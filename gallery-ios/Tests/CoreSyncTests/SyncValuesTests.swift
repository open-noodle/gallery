@testable import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// What a value becomes: known ones, missing ones and those of a later server.
struct SyncValuesTests {
  private func stored(_ type: SyncEntity, _ table: String, _ data: J...) async throws -> [J] {
    let folder = Folder()
    let rig = try await Rig(folder.url, "http://localhost:1/api")
    let viewer = Viewer(id: rig.session.account.userId, now: 1_000, zone: .gmt)
    let changes = try data.map { try type.read(Payload(try #require(JSONObject(parsing: $0.json)))) }
    try await rig.db.write { try $0.write(changes, viewer) }
    let rows = try await rig.rows(table)
    await rig.close()
    return rows
  }

  /// What is sent (nil: the field is left out) and what is kept.
  private func each(
    _ type: SyncEntity, _ table: String, _ column: String, _ field: String, _ base: J, _ expected: [(J?, String)],
    sourceLocation: SourceLocation = #_sourceLocation
  ) async throws {
    for (sent, kept) in expected {
      var data = base.without(field)
      if let sent { data = data.with(.object([field: sent])) }
      let row = try #require(try await stored(type, table, data).first)
      #expect(row[column]?.plain == kept, "\(type) \(field) \(String(describing: sent))", sourceLocation: sourceLocation)
    }
  }

  @Test func kindsVisibilitiesAndTheRestOfAnAsset() async throws {
    let base = asset("a")
    try await each(.AssetV2, "remote_asset", "type", "type", base, [
      ("IMAGE", "image"), ("VIDEO", "video"), ("AUDIO", "audio"), ("OTHER", "other"), ("SPLAT", "other"), (nil, "other"),
    ])
    // Unknown may be private.
    try await each(.AssetV2, "remote_asset", "visibility", "visibility", base, [
      ("timeline", "timeline"), ("archive", "archive"), ("hidden", "hidden"), ("locked", "locked"), ("vault", "hidden"), (nil, "timeline"),
    ])
    try await each(.AssetV1, "remote_asset", "duration_ms", "duration", base, [("0:00:12.345000", "12345"), (.null, "0"), ("soon", "0")])
    try await each(.AssetV2, "remote_asset", "duration_ms", "duration", base, [(12_345, "12345"), (.null, "null"), ("x", "null")])
  }

  @Test func anAssetWithoutItsBytesStillShows() async throws {
    let rows = try await stored(.AssetV2, "remote_asset", asset("a").without("checksum"), asset("b").with(["checksum": "***"]))
    #expect(rows.count == 2)
  }

  @Test func anAssetWithoutDatesIsFromNowAndStaysThere() async throws {
    let undated = asset("a").with(["fileCreatedAt": nil, "fileModifiedAt": nil, "localDateTime": nil])
    let row = try #require(try await stored(.AssetV2, "remote_asset", undated).first)
    #expect(row["created_at"] == 1000 && row["group_date"] == "1970-01-01")
    // One that had dates keeps them.
    let dated = try #require(try await stored(.AssetV2, "remote_asset", asset("a"), undated).first)
    #expect(dated["group_date"] == "2024-01-01")
  }

  @Test func rolesAndOrdersFallBackToTheLeast() async throws {
    try await each(.AlbumUserV1, "remote_album_user", "role", "role", ["albumId": id("a"), "userId": id("u")], [
      ("owner", "owner"), ("editor", "editor"), ("viewer", "viewer"), ("curator", "viewer"), (nil, "viewer"),
    ])
    // Kept: an unknown role of a space grants nothing.
    try await each(.SharedSpaceMemberV1, "shared_space_member", "role", "role", ["spaceId": id("s"), "userId": id("u")], [
      ("owner", "owner"), ("curator", "curator"), (nil, "viewer"),
    ])
    try await each(.AlbumV2, "remote_album", "order", "order", ["id": id("a")], [("asc", "asc"), ("desc", "desc"), ("random", "desc"), (nil, "desc")])
    try await each(.UserV1, "user", "avatar_color", "avatarColor", ["id": id("u")], [
      ("pink", "pink"), ("ultraviolet", "primary"), (.null, "primary"), (nil, "primary"),
    ])
    try await each(.AuthUserV2, "auth_user", "quota_size_in_bytes", "quotaSizeInBytes", ["id": id("u")], [(5, "5"), (.null, "0"), (nil, "0")])
  }

  @Test func memoriesOfEveryKindWithOrWithoutAYear() async throws {
    let base: J = ["id": id("m"), "ownerId": id("u"), "type": "x", "data": ["title": "Trip", "year": 2019, "share": 0.1]]
    try await each(.MemoryV2, "memory", "type", "type", base, [
      ("on_this_day", "onThisDay"), ("birthday", "birthday"), ("rule", "rule"), ("season", "unknown"), (nil, "unknown"),
    ])
    #expect(try await stored(.MemoryV2, "memory", base).first?["data"] == ["title": "Trip", "year": 2019, "share": 0.1])
    #expect(try await stored(.MemoryV2, "memory", base.without("data")).first?["data"] == [:])
  }

  @Test func anEditOfAnUnknownKindIsLeftOutAndStopsNothing() async throws {
    func edit(_ name: String, _ action: J) -> J { ["id": id(name), "assetId": id("a"), "action": action, "parameters": ["a": 1], "sequence": 1] }
    let rows = try await stored(.AssetEditV1, "asset_edit", edit("1", "crop"), edit("2", "trim"), edit("3", "mirror"), edit("4", "rotate"))
    #expect(rows.compactMap { $0["action"]?.string }.sorted() == ["crop", "mirror", "rotate"])
  }

  @Test func onlyThisAppsMetadataOfAnAssetIsKept() async throws {
    func metadata(_ key: J) -> J {
      ["assetId": id("a"), "key": key, "value": ["iCloudId": "i", "latitude": "1.5", "createdAt": J(noon), "adjustmentTime": "2024-01-02T00:00:00Z"]]
    }
    #expect(try await stored(.AssetMetadataV1, "remote_asset_cloud_id", metadata("other-app")).isEmpty)
    let row = try #require(try await stored(.AssetMetadataV1, "remote_asset_cloud_id", metadata("mobile-app")).first)
    #expect(row["cloud_id"] == "i" && row["latitude"] == 1.5 && row["longitude"] == .null)
    #expect(row["created_at"] == 1_704_110_400_000 && row["adjustment_time"] == 1_704_153_600_000)
  }

  @Test func aFaceOfTheFirstVersionIsAVisibleOne() async throws {
    let row = try #require(try await stored(.AssetFaceV1, "asset_face", ["id": id("f"), "assetId": id("a"), "sourceType": "machine-learning"]).first)
    #expect(row["is_visible"] == true && row["deleted_at"] == .null)
  }

  @Test func timesOfAnyCenturyAreStored() async throws {
    let row = try #require(try await stored(.AssetV2, "remote_asset", asset("a").with([
      "localDateTime": "1582-10-04T00:00:00.000Z", "fileCreatedAt": "0800-12-25T00:00:00.000Z",
    ])).first)
    #expect(row["group_date"] == "1582-10-04")
    #expect(row["created_at"]?.double == Double(epochDay(800, 12, 25) * 86_400_000))
  }

  // MARK: Preferences and releases

  @Test func preferencesOfAnyServer() {
    #expect(readPreferences("{}") == .init())
    #expect(readPreferences("no json") == .init())
    var expected = readPreferences("{}")
    expected.ratings = true
    expected.people = false
    expected.minimumFaces = 5
    expected.avatarColor = "pink"
    let text = #"{"ratings":{"enabled":true},"people":{"enabled":false,"minimumFaces":5},"avatar":{"color":"pink"},"tags":{"enabled":"later"},"memories":3}"#
    #expect(readPreferences(text) == expected)
  }

  @Test func releasesAreReadWhereTheyNameBothVersions() throws {
    let json = try #require(JSONObject(parsing: #"{"serverVersion":{"major":5,"minor":12,"patch":0},"releaseVersion":{"major":5,"minor":13,"patch":1,"prerelease":2}}"#))
    #expect(readRelease(json) == .init(running: "5.12.0", newest: "5.13.1-rc.2"))
    #expect(try readRelease(#require(JSONObject(parsing: #"{"serverVersion":{"major":5,"minor":12,"patch":0}}"#))) == nil)
  }
}
