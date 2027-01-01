@testable import CoreAPI
import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// Every change against real servers (see `SyncEndToEndTests`): what is written here when the server has confirmed it has to be
/// what the server itself then streams.
@Suite(.serialized, .enabled(if: testServers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct MutationEndToEndTests {
  typealias Variant = SyncEndToEndTests.Variant
  typealias Api = SyncEndToEndTests.Api
  private let e2e = SyncEndToEndTests()

  /// The server sets them itself.
  private static let times: Set<String> = ["updated_at", "deleted_at"]

  private struct App: Sendable {
    let rig: Rig
    let mutations: SyncedMutations
    let e2e: SyncEndToEndTests
    let server: Variant

    func well(_ mutation: Mutation, sourceLocation: SourceLocation = #_sourceLocation) async -> MutationResult {
      let result = await mutations.start(mutation).value
      #expect(result.isSuccess && result.failed.isEmpty, "\(server.name) \(mutation.name): \(String(describing: result.error))", sourceLocation: sourceLocation)
      return result
    }

    func asset(_ id: String) async throws -> J? { try await e2e.assets(rig)[id] }
    func patches() async throws -> Int64 { try await rig.db.read { try $0.long("SELECT count(*) FROM patch") } }

    /// It is so now, and after the server has said how it is.
    func stays(_ ids: [String], sourceLocation: SourceLocation = #_sourceLocation, _ fits: ([J?]) -> Bool) async throws {
      func all() async throws -> [J?] {
        var out: [J?] = []
        for id in ids { out.append(try await asset(id)) }
        return out
      }
      let before = try await all()
      #expect(fits(before), "\(before)", sourceLocation: sourceLocation)
      for _ in 0..<2 {
        try await e2e.syncs(rig)
        let after = try await all()
        #expect(fits(after), "\(server.name): \(after)", sourceLocation: sourceLocation)
        for (a, b) in zip(before, after) {
          let strip = { (j: J?) in j.map { J.object($0.fields.filter { !MutationEndToEndTests.times.contains($0.key) }) } }
          #expect(strip(a) == strip(b), "\(server.name)", sourceLocation: sourceLocation)
        }
      }
      #expect(try await patches() == 0, "nothing is left to settle", sourceLocation: sourceLocation)
    }
  }

  private func app(_ user: Api, _ body: (App) async throws -> Void) async throws {
    let folder = Folder(), rig = try await e2e.app(user, folder)
    let features = try await user.call("GET", "/server/features")
    let declared = features["syncRequestTypes"]?.items.contains("AssetFavoritesV1") ?? false
    let capabilities = Capabilities(declared ? [.viewerFavorites, .trash] : [.trash], loaded: true)
    let mutations = SyncedMutations(rig.sessions, rig.connection, rig.db, log: rig.log, capabilities: { capabilities }, step: 2)
    let app = App(rig: rig, mutations: mutations, e2e: e2e, server: user.server)
    do {
      try await e2e.settles(rig)
      try await body(app)
    } catch {
      await rig.close()
      throw error
    }
    await rig.close()
  }

  private func ids(_ names: String...) -> [RemoteId] { names.compactMap { RemoteId($0) } }

  @Test(arguments: SyncEndToEndTests.variants) func favoriteArchiveAndTrashAndBack(_ server: Variant) async throws {
    let me = try await e2e.newUser(server, "me")
    let a = try await me.upload("a"), b = try await me.upload("b")
    try await app(me) { app in
      _ = await app.well(.favorite(ids(a, b), true))
      try await app.stays([a, b]) { $0.allSatisfy { $0?["is_favorite"] == true } }
      _ = await app.well(.favorite(ids(b), false))
      try await app.stays([a, b]) { $0.map { $0?["is_favorite"] } == [true, false] }
      let archived = await app.well(.archive(ids(a, b)))
      try await app.stays([a, b]) { $0.allSatisfy { $0?["visibility"] == "archive" } }
      #expect(try await me.call("GET", "/assets/\(a)")["visibility"] == "archive")
      _ = await app.well(try #require(archived.undo))
      try await app.stays([a, b]) { $0.allSatisfy { $0?["visibility"] == "timeline" } }
      let trashed = await app.well(.trash(ids(a)))
      try await app.stays([a]) { $0[0]?["deleted_at"] != .null }
      _ = await app.well(try #require(trashed.undo))
      try await app.stays([a]) { $0[0]?["deleted_at"] == .null }
    }
  }

  @Test(arguments: SyncEndToEndTests.variants) func whatIsLockedAndWhatIsDeletedForGood(_ server: Variant) async throws {
    let me = try await e2e.newUser(server, "me")
    let a = try await me.upload("a"), b = try await me.upload("b")
    try await app(me) { app in
      _ = await app.well(.lock(ids(a)))
      try await app.stays([a]) { $0[0]?["visibility"] == "locked" }
      // Without the PIN the server knows no locked photo.
      #expect(await app.mutations.start(.unlock(ids(a))).value.failed.count == 1)
      #expect(try await app.asset(a)?["visibility"] == "locked")
      _ = await app.well(.trash(ids(b)))
      _ = await app.well(.deleteForGood(ids(b)))
      #expect(try await app.asset(b) == nil)
      for _ in 1...120 {
        try await app.e2e.syncs(app.rig)
        let here = try await app.asset(b)
        #expect(here == nil || here?["visibility"] == "hidden", "\(server.name): not back in the trash")
        if here == nil, try await app.patches() == 0 { return }
        try await Task.sleep(for: .milliseconds(500))
      }
      Issue.record("\(server.name) never deleted it")
    }
  }

  @Test(arguments: SyncEndToEndTests.variants) func someoneElsesPhotoAmongOnesOwn(_ server: Variant) async throws {
    let me = try await e2e.newUser(server, "me"), peer = try await e2e.newUser(server, "peer")
    let a = try await me.upload("a"), b = try await me.upload("b"), theirs = try await peer.upload("theirs")
    try await peer.call("POST", "/partners", ["sharedWithId": J(me.userId)])
    try await me.call("PUT", "/partners/\(peer.userId)", ["inTimeline": true])
    try await app(me) { app in
      let archived = await app.mutations.start(.archive(ids(a, theirs, b))).value
      #expect(Set(archived.done) == Set(ids(a, b)) && Set(archived.failed.keys) == Set(ids(theirs)), "\(server.name)")
      try await app.stays([a, b]) { $0.allSatisfy { $0?["visibility"] == "archive" } }
      let liked = await app.mutations.start(.favorite(ids(theirs), true)).value
      if server.name == "gallery" {
        #expect(liked.isSuccess)
        try await app.stays([theirs]) { $0[0]?["is_favorite"] == true }
        #expect(try await peer.call("GET", "/assets/\(theirs)")["isFavorite"] == false, "it is mine, not theirs")
      } else {
        #expect(Set(liked.failed.keys) == Set(ids(theirs)), "\(server.name) takes it for own photos only")
        #expect(try await app.asset(theirs)?["is_favorite"] == false)
      }
    }
  }

  @Test(arguments: SyncEndToEndTests.variants) func stacks(_ server: Variant) async throws {
    let me = try await e2e.newUser(server, "me")
    let a = try await me.upload("a"), b = try await me.upload("b"), c = try await me.upload("c")
    try await app(me) { app in
      _ = await app.well(.stack(ids(b, a)))
      let stack = try #require(try await app.asset(a)?["stack_id"]?.string)
      try await app.stays([a, b, c]) { $0.map { $0?["stack_id"] } == [J(stack), J(stack), .null] }
      #expect(try await app.rig.rows("stack").first?["primary_asset_id"] == J(b))
      _ = await app.well(.setStackCover(try #require(RemoteId(a)), stack: try #require(RemoteId(stack))))
      #expect(try await app.rig.rows("stack").first?["primary_asset_id"] == J(a))
      try await app.e2e.syncs(app.rig)
      #expect(try await app.rig.rows("stack").first?["primary_asset_id"] == J(a), "\(server.name)")
      // One of a stack brings the stack along.
      _ = await app.well(.stack(ids(c, a)))
      let next = try #require(try await app.asset(c)?["stack_id"]?.string)
      try await app.e2e.syncs(app.rig)
      for photo in [a, c] { #expect(try await app.asset(photo)?["stack_id"] == J(next), "\(server.name)") }
      _ = await app.well(.unstack(ids(a, c), stacks: ids(next)))
      try await app.stays([a, c]) { $0.allSatisfy { $0?["stack_id"] == .null } }
    }
  }
}
