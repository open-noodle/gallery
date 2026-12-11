import CoreAPI
@testable import CoreDB
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// The process dies at every step of a sync, between any two commits, inside any of them, before and after any request. What a
/// new process makes of what is left has to be what an undisturbed one has. (`mobile/integration_test/background_sync_*`.)
struct SyncDeathTests {
  private struct Killed: Error {}

  private static func model(_ model: Model) {
    model.put("UserV1", ["id": id("viewer"), "name": "Viewer", "email": ""])
    for name in ["a", "b", "c", "d"] { model.put("AssetV2", asset(name)) }
    model.put("AssetV2", asset("still", "viewer", ["livePhotoVideoId": id("motion")]))
    model.put("AssetV2", asset("motion", "viewer", ["type": "VIDEO"]))
    model.put("PartnerV1", ["sharedById": id("partner"), "sharedWithId": id("viewer"), "inTimeline": true], "sharedById")
    model.put("PartnerAssetV2", asset("theirs", "partner"))
    for name in ["a", "theirs"] { model.put("AssetExifV1", exif(name), "assetId") }
    model.put("AlbumV2", ["id": id("album"), "name": "Album"])
    model.put("AlbumToAssetV1", ["albumId": id("album"), "assetId": id("a")], "albumId", "assetId")
    model.put("SharedSpaceV1", ["id": id("space"), "createdById": id("peer"), "name": "Space"])
    model.put("SharedSpaceAssetCreateV1", asset("shared", "peer"))
    model.put("SharedSpaceToAssetV1", ["spaceId": id("space"), "assetId": id("shared")], "spaceId", "assetId")
    model.put("MemoryToAssetV2", ["memoryId": id("memory"), "assetId": id("a")], "memoryId", "assetId")
    model.put("AssetMetadataV1", ["assetId": id("a"), "key": "mobile-app", "value": ["iCloudId": "cloud"]], "assetId")
    model.put("AssetFavoriteV1", ["assetId": id("shared")], "assetId")
  }

  /// What happens between two syncs.
  enum Between: String, CaseIterable, Sendable {
    case nothingYet, updatesAndDeletions, aReset

    /// How often the process dies, at least.
    var steps: Int {
      switch self {
      case .nothingYet: 43
      case .updatesAndDeletions: 20
      case .aReset: 45
      }
    }

    func happens(to model: Model) {
      switch self {
      case .nothingYet: return
      case .updatesAndDeletions:
        model.put("AssetV2", asset("a", "viewer", ["isFavorite": true]))
        model.remove("AssetDeleteV1", ["assetId": id("b")]) { $1["id"] == id("b") }
        model.remove("PartnerDeleteV1", ["sharedById": id("partner"), "sharedWithId": id("viewer")]) { type, _ in type == "PartnerV1" || type == "PartnerAssetV2" }
        model.remove("SharedSpaceDeleteV1", ["spaceId": id("space")]) { type, _ in type.hasPrefix("SharedSpace") }
        model.remove("AssetFavoriteDeleteV1", ["assetId": id("shared")]) { type, _ in type == "AssetFavoriteV1" }
      case .aReset:
        model.remove("X", [:]) { $1.json.contains(uuid("b")) || $1.json.contains(uuid("space")) }
        model.forgetDeletions()
        model.pendingReset = true
        for i in 1...4 { model.put("AssetV2", asset("new \(i)")) }
      }
    }
  }

  @Test(arguments: Between.allCases) func aKillAtAnyStepLeavesNothingBehindThatARestartDoesNotSetRight(_ between: Between) async throws {
    let (tables, steps) = try await Self.run(between, killAt: nil)
    #expect(steps.count >= between.steps, "\(steps)")
    for step in steps.indices {
      let (after, _) = try await Self.run(between, killAt: step)
      #expect(after == tables, "killed at step \(step), \(steps[step])")
    }
  }

  /// A process that really ends, with the database as the app opens it: inside a write, after it, and after its acknowledgement.
  @Test(arguments: ["writing AssetV2", "written AssetV2", "acked AssetV2", "written SyncCompleteV1"])
  func aProcessThatEndsLeavesNothingBehindThatARestartDoesNotSetRight(_ step: String) async throws {
    let server = try await SyncServerModel()
    server.set { $0.types = allTypes }
    Self.model(server.model)
    let (dead, fresh) = (Folder(), Folder())
    let (path, address) = (dead.url.path, server.address)
    await #expect(processExitsWith: .exitCode(9)) { [path = path as String, address = address as String, step = step as String] in
      let kill: @Sendable (String) -> Void = { if $0 == step { _exit(9) } }
      let rig = try await Rig(
        URL(fileURLWithPath: path), address, durability: .disk, faults: Faults(at: { kill($0) }, inside: { kill($0) })
      )
      try await rig.sync()
    }
    // The session the dead process had made; its store is in no file here.
    let session = StoredSession(
      .active(Session(account: AccountKey(userId: remoteId("viewer"), local: "here"), generation: 1)), lastGeneration: 1,
      secret: SessionSecret(endpoint: address, token: "token", user: SignedInUser(name: "Viewer", email: "viewer@test.local"))
    )
    let after = try await Rig(dead.url, address, stored: session, durability: .disk)
    let result = try await after.sync()
    #expect(result == .complete(held: []))
    server.model.forgetCheckpoints()
    let undisturbed = try await Rig(fresh.url, address)
    try await undisturbed.sync()
    let (found, expected) = (try await after.tables(), try await undisturbed.tables())
    #expect(found == expected && expected != [:])
    await after.close()
    await undisturbed.close()
    server.stop()
  }

  /// Syncs, changes the server, and syncs again with a kill in the second sync; or in the first when nothing changes.
  private static func run(_ between: Between, killAt: Int?) async throws -> (J, [String]) {
    let server = try await SyncServerModel()
    server.set { $0.types = allTypes }
    let (folder, copy) = (Folder(), Folder())
    model(server.model)
    var stored = StoredSession()
    if between != .nothingYet {
      let rig = try await Rig(folder.url, server.address)
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      stored = rig.store.value
      await rig.close()
      between.happens(to: server.model)
    }
    let steps = Shared<[String]>([])
    let step: @Sendable (String) throws -> Void = { name in
      if steps.value.count > killAt ?? .max { throw Killed() }
      steps.change { $0.append(name) }
      if steps.value.count - 1 == killAt { throw Killed() }
    }
    let rig = try await Rig(folder.url, server.address, stored: stored, faults: Faults(at: step, inside: step))
    var died = false
    do {
      try await rig.sync()
    } catch is Killed {
      died = true
    }
    #expect(died == (killAt != nil))
    guard died else {
      let tables = try await rig.tables()
      await rig.close()
      server.stop()
      return (tables, steps.value)
    }
    // The files as they are, without the goodbye of a close.
    for file in ["core.sqlite", "core.sqlite-wal"] {
      let from = folder.url.appendingPathComponent(file)
      if FileManager.default.fileExists(atPath: from.path) { try FileManager.default.copyItem(at: from, to: copy.url.appendingPathComponent(file)) }
    }
    await rig.close()
    let after = try await Rig(copy.url, server.address, stored: rig.store.value)
    let result = try await after.sync()
    #expect(result == .complete(held: []))
    let tables = try await after.tables()
    await after.close()
    server.stop()
    return (tables, steps.value)
  }
}
