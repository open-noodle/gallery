@testable import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// Each entity type in turn cannot be read, with and without a reset: what it could have brought is not known to be gone.
struct SyncHeldTests {
  static let control: Set<SyncEntity> = [.SyncAckV1, .SyncResetV1, .SyncCompleteV1]
  static let names = FixtureNames()

  /// The people of spaces, which the recordings of fixtures/sync do not have: the Flutter app that records them leaves these
  /// types alone (specs/2026-12-04-space-people-sync-design.md). Android's lines.
  static let spacePeople: String = {
    let face = { (id: String) in
      #"{"id":"\#(id)","assetId":"asset-1","personId":null,"imageWidth":4032,"imageHeight":3024,"boundingBoxX1":1,"boundingBoxY1":2,"#
        + #""boundingBoxX2":3,"boundingBoxY2":4,"sourceType":"machine-learning","deletedAt":null,"isVisible":true}"#
    }
    let lines = [
      ("SharedSpacePersonV1", #"{"id":"space-person-1","spaceId":"space-1","name":"Zoë","birthDate":"1990-07-21","isHidden":false,"type":"person","identityId":"identity-1","representativeFaceId":"face-s1","faceCount":2,"assetCount":2,"createdAt":"2026-07-01T17:11:03.809Z","updatedAt":"2026-07-04T00:24:20.922Z"}"#),
      ("SharedSpacePersonBackfillV1", #"{"id":"space-person-2","spaceId":"space-1","name":"","birthDate":null,"isHidden":true,"type":"pet","identityId":null,"representativeFaceId":null,"faceCount":1,"assetCount":1,"createdAt":"2026-07-01T17:11:03.809Z","updatedAt":"2026-07-04T00:24:20.922Z"}"#),
      ("SharedSpaceAssetFaceCreateV1", face("face-s1")),
      ("SharedSpaceAssetFaceUpdateV1", face("face-s2")),
      ("SharedSpaceAssetFaceBackfillV1", face("face-s3")),
      ("SharedSpacePersonFaceV1", #"{"spaceId":"space-1","personId":"space-person-1","assetFaceId":"face-s1"}"#),
      ("SharedSpacePersonFaceBackfillV1", #"{"spaceId":"space-1","personId":"space-person-2","assetFaceId":"face-s3"}"#),
      ("SharedSpacePersonAliasV1", #"{"personId":"space-person-1","userId":"user-1","alias":"Mum"}"#),
      ("FaceIdentityFavoriteV1", #"{"identityId":"identity-1"}"#),
      ("PersonIdentityV1", #"{"personId":"person-1","identityId":"identity-1"}"#),
    ]
    return lines.enumerated().map { i, line in #"{"type":"\#(line.0)","data":\#(line.1),"ack":"\#(line.0)|\#(800 + i)"}"# + "\n" }.joined()
  }()

  /// One line of every type there is, which leaves a row in every table (fixtures/sync).
  static let everything: String = {
    let text = Repo.fixture("fresh_sync_basics/sync-1-stream-1.ndjson") + Repo.fixture("every_entity_type/sync-1-stream-1.ndjson")
      + spacePeople
    let lines = ((try? names.translate(text)) ?? "").split(separator: "\n")
    return lines.filter { !$0.contains("\"SyncCompleteV1\"") && !$0.contains("DeleteV1\"") }.map { $0 + "\n" }.joined()
  }()

  private static func unreadable(_ type: String) -> String { line(type, [:], "\(type)|900") }

  private struct Scene: Sendable {
    let server: SyncServerModel
    let rig: Rig

    @discardableResult
    func sync(_ body: String...) async throws -> SyncResult {
      server.script(body)
      return try await rig.sync()
    }

    func counts() async throws -> [RemoteTable: Int64] {
      try await rig.db.read { sql in
        Dictionary(uniqueKeysWithValues: try RemoteTable.allCases.map { ($0, try sql.long("SELECT count(*) FROM \($0.table)")) })
      }
    }

    func here() async throws -> [RemoteTable: Int64] { try await counts().filter { $0.value > 0 } }

    func stale() async throws -> [RemoteTable: Int64] {
      try await rig.db.read { sql in Dictionary(uniqueKeysWithValues: try RemoteTable.allCases.map { ($0, try sql.staleRows($0)) }) }
    }

    func isResetting() async throws -> Bool { try await rig.db.read { try $0.long("SELECT resetting FROM sync_state") } == 1 }
    func planned() async throws -> Bool { try await rig.isComplete() }
    func held() async throws -> [String: Bool] { try await rig.db.read { try $0.heldTypes() } }
    func mark() async throws -> Int64 { try await rig.db.read { try $0.long("SELECT mark FROM sync_state") } }
    var acks: [String] { (server.settings.streams as? Script)?.acks ?? [] }
  }

  private static func scene(_ body: @Sendable (Scene) async throws -> Void) async throws {
    try await scene(from: nil, body)
  }

  /// Over a copy of the database that one sync of `everything` left, made once for all the cases that begin there: each one
  /// syncing it again took 47 s of the suite.
  private static func synced(_ body: @Sendable (Scene) async throws -> Void) async throws {
    try await scene(from: try await firstSync.value.url, body)
  }

  private static let firstSync = Task<Folder, any Error> {
    let folder = Folder()
    let server = try await SyncServerModel(names.id("user-1"))
    server.set { $0.types = allTypes }
    let rig = try await Rig(folder.url, server.address, user: server.userId, steps: 5)
    server.script([everything + complete()])
    let result = try await rig.sync()
    await rig.close()
    server.stop()
    guard result == .complete(held: []) else { throw SeedFailed(result: result) }
    return folder
  }

  private struct SeedFailed: Error { let result: SyncResult }

  private static func scene(from seed: URL?, _ body: @Sendable (Scene) async throws -> Void) async throws {
    let server = try await SyncServerModel(names.id("user-1"))
    server.set { $0.types = allTypes }
    let folder = Folder()
    if let seed {
      for name in try FileManager.default.contentsOfDirectory(atPath: seed.path) where name.hasPrefix("core.sqlite") {
        try FileManager.default.copyItem(at: seed.appendingPathComponent(name), to: folder.url.appendingPathComponent(name))
      }
    }
    let rig = try await Rig(folder.url, server.address, user: server.userId, steps: 5)
    let scene = Scene(server: server, rig: rig)
    if seed != nil {
      // What the first sync left: a row in every table, and a sync of this session that is complete.
      #expect(try await scene.counts().filter { $0.value == 0 }.isEmpty)
      #expect(try await scene.planned())
    }
    try await body(scene)
    await rig.close()
    server.stop()
  }

  /// Which of my photos the server has, with which bytes, in the trash or not. Nothing else stops the backup.
  static let stopBackup: Set<String> = ["AssetV1", "AssetV2", "AssetDeleteV1", "SyncPendingResetV1"]

  /// What each type can bring, and what hangs on that. Written here, not taken from the code.
  private static let aboutAssets: Set<RemoteTable> = [
    .remoteAsset, .remoteExif, .remoteAssetCloudId, .assetEdit, .assetOcr, .assetFace, .stack, .remoteAlbumAsset, .memoryAsset,
    .sharedSpaceAsset, .sharedSpaceAlbumAsset,
  ]

  private static func expectedToStay(_ type: SyncEntity) -> Set<RemoteTable> {
    let name = type.rawValue
    func starts(_ prefixes: String...) -> Bool { prefixes.contains { name.hasPrefix($0) } }
    if name.contains("Delete") || ["AssetFavoriteV1", "SyncPendingResetV1"].contains(name) { return [] }
    if name.contains("Exif") { return [.remoteExif] }
    if starts("AuthUser") { return [.authUser] }
    if name == "UserV1" { return [.user] }
    if name == "PartnerV1" { return [.partner] }
    if name.contains("Stack") { return [.stack] }
    if name == "AssetEditV1" { return [.assetEdit] }
    if name == "AssetMetadataV1" { return [.remoteAssetCloudId] }
    if name == "AssetOcrV1" { return [.assetOcr] }
    if starts("AssetFace", "SharedSpaceAssetFace") { return [.assetFace] }
    if ["SharedSpacePersonV1", "SharedSpacePersonBackfillV1"].contains(name) {
      return [.sharedSpacePerson, .sharedSpacePersonFace, .sharedSpacePersonAlias]
    }
    if starts("SharedSpacePersonFace") { return [.sharedSpacePersonFace] }
    if starts("SharedSpacePersonAlias") { return [.sharedSpacePersonAlias] }
    if name == "FaceIdentityFavoriteV1" { return [.faceIdentityFavorite] }
    if name == "PersonIdentityV1" { return [.personIdentity] }
    if starts("SharedSpaceAlbumToAsset") { return [.sharedSpaceAlbumAsset] }
    if starts("SharedSpaceToAsset") { return [.sharedSpaceAsset] }
    if starts("AlbumToAsset") { return [.remoteAlbumAsset] }
    if starts("MemoryToAsset") { return [.memoryAsset] }
    if starts("SharedSpaceAlbumAsset", "SharedSpaceAsset", "LibraryAsset", "AlbumAsset", "PartnerAsset") || ["AssetV1", "AssetV2"].contains(name) {
      return aboutAssets
    }
    if starts("AlbumUser") { return [.remoteAlbumUser] }
    if ["AlbumV1", "AlbumV2", "AlbumV3"].contains(name) { return [.remoteAlbum, .remoteAlbumAsset, .remoteAlbumUser] }
    if ["MemoryV1", "MemoryV2"].contains(name) { return [.memory, .memoryAsset] }
    if name == "PersonV1" { return [.person] }
    if name == "UserMetadataV1" { return [.userMetadata] }
    if name == "LibraryV1" { return [.library, .sharedSpaceLibrary] }
    if starts("SharedSpaceLibrary") { return [.sharedSpaceLibrary] }
    if starts("SharedSpaceMember") { return [.sharedSpaceMember] }
    if starts("SharedSpaceAlbumLink") { return [.sharedSpaceAlbumLink] }
    if starts("SharedSpaceAlbumFolder") { return [.sharedSpaceAlbumFolder] }
    if starts("SharedSpaceAlbumHidden") { return [.sharedSpaceAlbumHidden] }
    if ["SharedSpaceAlbumV1", "SharedSpaceAlbumBackfillV1"].contains(name) {
      return [.sharedSpaceAlbum, .sharedSpaceAlbumAsset, .sharedSpaceAlbumLink, .sharedSpaceAlbumHidden]
    }
    if name == "SharedSpaceV1" {
      return [
        .sharedSpace, .sharedSpaceMember, .sharedSpaceAsset, .sharedSpaceLibrary, .sharedSpaceAlbumLink, .sharedSpaceAlbumFolder,
        .sharedSpaceAlbumHidden, .sharedSpacePerson, .sharedSpacePersonFace,
      ]
    }
    Issue.record("what may \(name) bring?")
    return []
  }

  @Test func whatTheRecordingLeavesIsARowInEveryTable() async throws {
    try await Self.scene { s in
      try await s.sync(Self.everything + complete())
      let counts = try await s.counts()
      #expect(counts.filter { $0.value == 0 }.isEmpty)
    }
  }

  @Test(arguments: SyncEntity.allCases.filter { !control.contains($0) })
  func inAResyncWhatAHeldTypeCouldHaveBroughtStaysStaleAndEverythingElseThatIsGoneGoes(_ type: SyncEntity) async throws {
    try await Self.synced { s in
      let name = type.rawValue
      let before = try await s.counts()
      // Nothing comes back, but one line that cannot be read.
      let result = try await s.sync(resetLine, Self.unreadable(name) + complete())
      #expect(result == .complete(held: [name]))
      let stay = Self.expectedToStay(type)
      #expect(try await s.here() == before.filter { stay.contains($0.key) })
      #expect(try await s.stale() == s.counts())
      #expect(try await s.isResetting() == !stay.isEmpty)
      #expect(try await s.planned() == !Self.stopBackup.contains(name))
      #expect(try await s.held() == [name: Self.stopBackup.contains(name)])
      #expect(s.acks == ["SyncResetV1|0"])
      // A version, or a server, that can: what is still not there is gone.
      let next = try await s.sync(complete())
      #expect(next == .complete(held: []))
      #expect(try await s.here().isEmpty)
      #expect(try await !s.isResetting())
      #expect(try await s.planned())
      #expect(try await s.held().isEmpty)
    }
  }

  @Test(arguments: SyncEntity.allCases.filter { !control.contains($0) })
  func withoutAResyncNothingGoesWhateverIsHeld(_ type: SyncEntity) async throws {
    try await Self.synced { s in
      let name = type.rawValue
      let before = try await s.counts()
      try await s.sync(Self.unreadable(name) + complete())
      #expect(try await s.counts() == before)
      #expect(try await !s.isResetting())
      #expect(try await s.planned() == !Self.stopBackup.contains(name))
      #expect(s.acks == [])
      try await s.sync(complete())
      #expect(try await s.planned())
    }
  }

  @Test(arguments: [
    ("FutureThingV9", false), ("AssetV3", true), ("AssetDeleteV2", true), ("AssetExifV2", false), ("SyncShiftV1", true), ("MemoryV3", false),
  ])
  func aTypeOfALaterServerMayHaveBroughtAnything(_ type: String, _ stops: Bool) async throws {
    try await Self.synced { s in
      let before = try await s.counts()
      try await s.sync(resetLine, Self.unreadable(type) + complete())
      #expect(try await s.counts() == before)
      #expect(try await s.isResetting())
      #expect(try await s.planned() == !stops)
    }
  }

  @Test func twoHeldTypesKeepWhatEitherCouldHaveBrought() async throws {
    try await Self.synced { s in
      try await s.sync(resetLine, Self.unreadable("MemoryV2") + Self.unreadable("UserV1") + complete())
      #expect(try await Set(s.here().keys) == [.memory, .memoryAsset, .user])
    }
  }

  /// What a resync brought before it broke off is not sent again, and what was held is not known to be gone: the sweep at the
  /// end takes neither.
  @Test func aResyncThatBrokeOffKeepsWhatIsNotSentAgainAndWhatWasHeld() async throws {
    try await Self.synced { s in
      let lines = Self.everything.split(separator: "\n").map { $0 + "\n" }
      let users = lines.filter { $0.contains("\"type\":\"UserV1\"") }.joined()
      let before = try await s.counts()
      let broken = try await s.sync(resetLine, users + Self.unreadable("AssetV2"))
      #expect(broken == .incomplete)
      #expect(try await s.counts() == before)
      // The users were acknowledged and do not come again; the photos still cannot be read.
      let held = try await s.sync(Self.unreadable("AssetV2") + complete())
      #expect(held == .complete(held: ["AssetV2"]))
      let kept = Self.aboutAssets.union([.user])
      #expect(try await s.here() == before.filter { kept.contains($0.key) })
      #expect(try await !s.planned())
      // Once more, and nothing changes while it stays that way.
      try await s.sync(Self.unreadable("AssetV2") + complete())
      #expect(try await s.here() == before.filter { kept.contains($0.key) })
      try await s.sync(complete())
      #expect(try await Set(s.here().keys) == [.user])
      #expect(try await s.planned())
    }
  }

  /// The list in the code is what the readers really do.
  @Test func aTypeBringsExactlyTheTablesItPutsRowsInto() async throws {
    let lines = Self.everything.split(separator: "\n").compactMap { try? J(parsing: String($0)) }
    for type in SyncEntity.allCases {
      let line = lines.first { $0["type"]?.string == type.rawValue }
      #expect(line != nil || type.rawValue.contains("Delete") || Self.control.contains(type) || type == .SyncPendingResetV1, "\(type) has a line")
      var written: Set<RemoteTable> = []
      if let data = line?["data"] {
        let change = try type.read(Payload(try #require(JSONObject(parsing: data.json))))
        let folder = Folder()
        let rig = try await Rig(folder.url, "http://localhost:1/api")
        let viewer = Viewer(id: rig.session.account.userId, now: 0, zone: .gmt)
        try await rig.db.write { try $0.write([change], viewer) }
        written = try await rig.db.read { sql in
          Set(try RemoteTable.allCases.filter { try sql.long("SELECT count(*) FROM \($0.table)") > 0 })
        }
        await rig.close()
      }
      #expect(type.brings == written, "\(type)")
    }
  }

  @Test func aStreamThatBreaksOffChangesNothingAboutWhatIsHeld() async throws {
    try await Self.synced { s in
      try await s.sync(Self.unreadable("AssetV2") + complete())
      #expect(try await !s.planned())
      try await s.sync(line("UserV1", ["id": J(Self.names.id("user-9"))], "UserV1|5"))
      #expect(try await !s.planned())
      #expect(try await Set(s.held().keys) == ["AssetV2"])
    }
  }

  // MARK: A month without an acknowledged end

  private static let day: Int64 = 86_400_000

  @Test func whileSomethingIsHeldAMonthAwayStartsOverOnceAsTheServerWouldHaveAskedFor() async throws {
    try await Self.synced { s in
      // The server's own reset, after which it has no end of a sync of ours to count from.
      try await s.sync(resetLine, Self.everything + Self.unreadable("MemoryV2") + complete())
      var marks = [try await s.mark()]
      for days: Int64 in [0, 1, 29, 31, 0, 0, 32, 0] {
        s.rig.now.change { $0 += days * Self.day }
        try await s.sync(Self.everything + Self.unreadable("MemoryV2") + complete())
        marks.append(try await s.mark())
      }
      #expect(zip(marks, marks.dropFirst()).map { $1 - $0 } == [0, 0, 0, 1, 0, 0, 1, 0])
    }
  }

  @Test func aMonthAwayStartsOverOnceEvenWhenTheResyncBreaksOffAgainAndAgain() async throws {
    try await Self.scene { s in
      try await s.sync(Self.everything + Self.unreadable("MemoryV2") + complete())
      s.rig.now.change { $0 += 30 * Self.day + 1 }
      let before = try await s.mark()
      for _ in 1...3 { try await s.sync(Self.everything) }
      #expect(try await s.mark() == before + 1)
      for _ in 1...2 { try await s.sync(Self.everything + Self.unreadable("MemoryV2") + complete()) }
      #expect(try await s.mark() == before + 1)
    }
  }

  @Test func withAnAcknowledgedEndTheServerDecides() async throws {
    try await Self.synced { s in
      s.rig.now.change { $0 += 60 * Self.day }
      let before = try await s.mark()
      try await s.sync(complete())
      #expect(try await s.mark() == before)
    }
  }
}

extension Sql {
  /// Rows a reset marked and no sync has brought again.
  fileprivate func staleRows(_ table: RemoteTable) throws -> Int64 {
    try long("SELECT count(*) FROM \(table.table) WHERE mark < \(CoreDB.mark)")
  }
}
