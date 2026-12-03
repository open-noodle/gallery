@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver
import Synchronization
import Testing

/// What the share extension is given (31.1): who is signed in, and where it may send by itself a key that can only upload.
@Suite(.timeLimit(.minutes(2)))
struct ShareGrantTests {
  private final class Keys: Sendable {
    /// The permissions each key was asked for.
    let made = Mutex<[[String]]>([])
    let deleted = Mutex<[String]>([])
    /// Keys on the server, by id: name.
    let held = Mutex<[String: String]>([:])
    let refuses = Mutex(false)
  }

  private func rig(
    canSend: Bool = true, makesKeys: Bool = true, _ body: (App, Cloud, ShareGrantKeeper, ShareGrants, Keys) async throws -> Void
  ) async throws {
    let cloud = try await Cloud(isGallery: true), app = try await App(Install(), cloud), keys = Keys()
    cloud.before.value = { request in
      guard request.path.hasPrefix("/api/api-keys") else { return nil }
      switch request.method {
      case "GET":
        let list = keys.held.withLock { $0.map { ["id": $0.key, "name": $0.value] } }
        return .json(String(decoding: (try? JSONSerialization.data(withJSONObject: list)) ?? Data(), as: UTF8.self))
      case "DELETE":
        let id = String(request.path.split(separator: "/").last ?? "")
        keys.deleted.withLock { $0.append(id) }
        keys.held.withLock { _ = $0.removeValue(forKey: id) }
        return Reply(code: 204)
      default:
        if keys.refuses.withLock({ $0 }) { return .json(#"{"message":"Cannot POST /api/api-keys"}"#, 404) }
        let body = request.json, id = "00000000-0000-0001-0000-0000000000\(String(format: "%02d", keys.made.withLock { $0.count }))"
        let asked = body["permissions"] as? [String] ?? []
        keys.made.withLock { $0.append(asked) }
        keys.held.withLock { $0[id] = body["name"] as? String }
        return .json(#"{"secret":"upload-only","apiKey":{"id":"\#(id)"}}"#, 201)
      }
    }
    let ids = (0..<10).map { "/\(String(format: "00000000-0000-0001-0000-0000000000%02d", $0))" } + ["/00000000-0000-0001-0000-0000000000ff"]
    for path in [""] + ids {
      cloud.server["/api/api-keys\(path)"] = { [before = cloud.before] request in await before.value(request) ?? Reply(code: 404) }
    }
    let grants = ShareGrants(file: app.install.folder.url.appendingPathComponent("group/share-grant.json"), vault: GrantVault())
    let keeper = ShareGrantKeeper(ShareGrantKeeper.Parts(
      grants: grants, engine: app.engine, secret: { [sessions = app.sessions] in sessions.secret }, canSend: { _ in canSend },
      headers: { _ in [CustomHeader("x-proxy", "p")] }, language: { "de" }, name: "Gallery share", makesKeys: makesKeys
    ))
    try await body(app, cloud, keeper, grants, keys)
    await app.close()
    cloud.stop()
  }

  /// Until the owner decides, the app makes no key on the server: nothing is asked, and the extension still gets its grant.
  @Test func theUploadKeyIsOffUntilTheOwnerDecides() async throws {
    #expect(!ShareUploadKeys.isOn, "turned on: the owner agreed to keys in their list (31); update this test with the decision")
    try await rig(makesKeys: false) { app, cloud, keeper, grants, keys in
      try await app.signIn()
      await keeper.refresh()
      let grant = try #require(grants.grant())
      #expect(grants.key(for: grant) == nil && keys.made.withLock { $0.isEmpty })
      #expect(keys.deleted.withLock { $0.isEmpty } && keys.held.withLock { $0.isEmpty })
    }
  }

  @Test func signedOutThereIsNoGrantAndSignedInOneWithAKeyThatCanOnlyUpload() async throws {
    try await rig { app, _, keeper, grants, keys in
      await keeper.refresh()
      #expect(grants.grant() == nil)
      try await app.signIn()
      await keeper.refresh()
      let grant = try #require(grants.grant())
      #expect(grant.account == app.account && grant.generation == app.session.generation && grant.language == "de")
      #expect(!grant.endpoint.contains("token") && grant.endpoint.hasSuffix("/api"))
      let key = try #require(grants.key(for: grant), "\(app.logged.all)")
      #expect(key.secret == "upload-only" && key.headers == [CustomHeader("x-proxy", "p")])
      #expect(keys.made.withLock { $0 } == [["asset.upload"]])
      // Nothing of the session's own secret is in the grant or the key.
      let written = try String(decoding: JSONEncoder().encode(grant), as: UTF8.self) + key.secret
      #expect(!written.contains(app.token))
      // Asked again, nothing new is made.
      await keeper.refresh()
      #expect(keys.made.withLock { $0.count } == 1)
    }
  }

  @Test func aNewSessionTakesBackTheKeysThisDeviceMadeBefore() async throws {
    try await rig { app, _, keeper, grants, keys in
      try await app.signIn()
      await keeper.refresh()
      let first = try #require(grants.anyKey()?.1.id)
      keys.held.withLock { $0["00000000-0000-0001-0000-0000000000ff"] = "somebody else's" }
      try await app.signIn()
      await keeper.refresh()
      #expect(keys.deleted.withLock { $0 } == [first])
      #expect(keys.held.withLock { Set($0.values) } == ["somebody else's", "Gallery share \(try await app.journal.deviceId().prefix(8))"])
      #expect(grants.key(for: try #require(grants.grant()))?.id != first)
    }
  }

  @Test func whereTheExtensionMayNotSendItGetsNoKey() async throws {
    try await rig(canSend: false) { app, _, keeper, grants, keys in
      try await app.signIn()
      await keeper.refresh()
      let grant = try #require(grants.grant())
      #expect(grants.key(for: grant) == nil && keys.made.withLock { $0.isEmpty })
    }
  }

  @Test func aServerThatMakesNoKeysStillGetsAGrant() async throws {
    try await rig { app, _, keeper, grants, keys in
      keys.refuses.withLock { $0 = true }
      try await app.signIn()
      await keeper.refresh()
      #expect(grants.grant() != nil && grants.anyKey() == nil)
    }
  }

  @Test func aGrantOfAnotherSessionGivesNoKey() async throws {
    try await rig { app, _, keeper, grants, _ in
      try await app.signIn()
      await keeper.refresh()
      let grant = try #require(grants.grant())
      let older = ShareGrant(
        account: grant.account, generation: grant.generation - 1, endpoint: grant.endpoint, server: grant.server, user: grant.user,
        deviceId: grant.deviceId, language: nil)
      #expect(grants.key(for: older) == nil)
      try await app.sessions.signOut()
      await keeper.refresh()
      #expect(grants.grant() == nil && grants.anyKey() == nil)
    }
  }
}

private final class GrantVault: SecretVault, @unchecked Sendable {
  private let items = Mutex<[String: Data]>([:])
  func read(_ name: String) throws -> Data? { items.withLock { $0[name] } }
  func write(_ name: String, _ value: Data) throws { items.withLock { $0[name] = value } }
  func delete(_ name: String) throws { items.withLock { $0[name] = nil } }
  func wipe() throws { items.withLock { $0 = [:] } }
}
