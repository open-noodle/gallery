@testable import CoreAPI
@testable import CoreSync
import CoreModel
import Foundation
import Synchronization
import Testing

/// What becomes of a change the user asks for: requests go out, what shows changes, and nothing takes that back.
@Suite(.serialized)
struct MutationConformanceTests {
  /// A device whose photos may be deleted, when a test says so.
  final class FakeDevice: DeviceDeletion {
    struct State {
      var isAllowed = false
      var answer: @Sendable ([DeviceKey]) -> CopyDeletion = { CopyDeletion(deleted: Set($0)) }
      var asked: [(String, [DeviceKey])] = []
      var whenAsked: @Sendable () -> Void = {}
    }

    let state = Mutex(State())
    var isAllowed: Bool { state.withLock { $0.isAllowed } }
    var asked: [String] { state.withLock { $0.asked.map(\.0) } }

    private func ask(_ what: String, _ copies: [DeviceKey]) -> CopyDeletion {
      let (answer, told) = state.withLock { state in
        state.asked.append((what, copies))
        return (state.answer, state.whenAsked)
      }
      told()
      return answer(copies)
    }

    func deleteEverywhere(_ copies: [DeviceKey]) async -> CopyDeletion { ask("everywhere", copies) }

    func check(_ copies: [DeviceKey]) async -> CheckedCopies {
      state.withLock { $0.asked.append(("check", copies)) }
      let version = DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: "")
      return CheckedCopies(sure: Dictionary(uniqueKeysWithValues: copies.map { ($0, version) }))
    }

    func remove(_ checked: CheckedCopies) async -> CopyDeletion { ask("remove", Array(checked.sure.keys)) }
  }

  final class Scene: Sendable {
    let server: SyncServerModel
    let assets: AssetServerModel
    let core: OurCore
    let mutations: SyncedMutations
    let device = FakeDevice()
    let capabilities = Shared(Capabilities([.viewerFavorites, .trash], loaded: true))
    let changed = Shared(0)
    private let folder = Folder()

    init(_ server: SyncServerModel) async throws {
      self.server = server
      assets = AssetServerModel(server)
      core = try await OurCore(folder.url, server.address, KeptSession(), SyncTimings())
      mutations = SyncedMutations(
        core.rig.sessions, core.rig.connection, core.rig.db, log: core.rig.log, device: device,
        capabilities: { [capabilities] in capabilities.value }, step: 3, onChanged: { [changed] in changed.change { $0 += 1 } }
      )
    }

    func signIn() async throws { try await Rig.signIn(core.rig.sessions, uuid("viewer"), server.address) }

    func photos(_ names: [String]) async throws {
      names.forEach { assets.asset($0) }
      try await signIn()
      #expect(await core.sync.sync())
    }

    func perform(_ mutation: Mutation) async -> MutationResult { await mutations.start(mutation).value }

    private func rows() async throws -> [J] { try await core.tables()["remote_asset"]?.items ?? [] }

    private func names(_ fits: (J) -> Bool) async throws -> Set<String> {
      Set(try await rows().filter(fits).compactMap { $0["name"]?.string })
    }

    func timeline() async throws -> Set<String> { try await names { $0["visibility"] == "timeline" && $0["deleted_at"] == .null } }
    func archive() async throws -> Set<String> { try await names { $0["visibility"] == "archive" && $0["deleted_at"] == .null } }
    func locked() async throws -> Set<String> { try await names { $0["visibility"] == "locked" } }
    func trash() async throws -> Set<String> { try await names { $0["visibility"] != "hidden" && $0["deleted_at"] != .null } }
    func favorites() async throws -> Set<String> { try await names { $0["is_favorite"] == true } }
    func field(_ name: String, _ field: String) async throws -> J? { try await rows().first { $0["name"] == J(name) }?[field] }

    func until(_ what: Comment, _ fits: () async throws -> Bool) async throws {
      let end = ContinuousClock.now + .seconds(15)
      while try await !fits() {
        guard ContinuousClock.now < end else {
          Issue.record(what)
          throw TookTooLong()
        }
        try await Task.sleep(for: .milliseconds(5))
      }
    }
  }

  private func scene(_ body: @escaping @Sendable (Scene) async throws -> Void) async throws {
    let server = try await SyncServerModel(uuid("viewer"))
    server.set { $0.types = allTypes }
    let scene = try await Scene(server)
    do {
      try await within(60) { try await body(scene) }
    } catch {
      await scene.core.close()
      server.stop()
      throw error
    }
    await scene.core.close()
    server.stop()
  }

  private func ids(_ names: String...) -> [RemoteId] { names.map(remoteId) }
  private let many = "abcdefgh".map(String.init)

  // MARK: What is asked for, and what shows

  @Test func archivingTakesPhotosOutOfTheTimelineAtOnceAndCanBeTakenBack() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      let result = await s.perform(.archive(ids("a", "c")))
      #expect(s.assets.calls == [#"PUT /assets {"ids":["a","c"],"visibility":"archive"}"#])
      #expect(result.done == ids("a", "c") && result.isSuccess)
      #expect(try await s.timeline() == ["b"])
      #expect(try await s.archive() == ["a", "c"])
      let undo = try #require(result.undo)
      #expect(undo == .unarchive(ids("a", "c")))
      let back = await s.perform(undo)
      #expect(try await s.timeline() == ["a", "b", "c"])
      #expect(back.undo == .archive(ids("a", "c")))
      #expect(s.changed.value == 2)
    }
  }

  @Test func theTrashWhatComesOutOfItAndWhatIsDeletedForGood() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      let trashed = await s.perform(.trash(ids("a", "b")))
      #expect(try await s.timeline() == ["c"])
      #expect(try await s.trash() == ["a", "b"])
      #expect(trashed.undo == .restore(ids("a", "b")))
      let restored = await s.perform(.restore(ids("a")))
      #expect(try await s.timeline() == ["a", "c"])
      #expect(restored.undo == .trash(ids("a")))
      let deleted = await s.perform(.deleteForGood(ids("b")))
      #expect(try await s.trash() == [])
      #expect(deleted.undo == nil)
      #expect(s.assets.calls == [
        #"DELETE /assets {"force":false,"ids":["a","b"]}"#, #"POST /trash/restore/assets {"ids":["a"]}"#,
        #"DELETE /assets {"force":true,"ids":["b"]}"#,
      ])
      #expect(await s.core.sync.sync())
      #expect(try await s.timeline() == ["a", "c"])
    }
  }

  @Test func aServerThatIsSlowToDeleteDoesNotBringPhotosBackIntoTheTrash() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      s.assets.deletesLater()
      _ = await s.perform(.deleteForGood(ids("a")))
      for _ in 0..<2 { #expect(await s.core.sync.sync()) }
      #expect(try await s.timeline() == ["b"])
      #expect(try await s.trash() == [])
    }
  }

  @Test(.tags(.fork)) func aFavoriteIsTheViewersOwnForAnyonesPhoto() async throws {
    try await scene { [self] s in
      s.assets.asset("theirs", owner: "peer")
      s.server.model.put(
        "PartnerV1", ["sharedById": id("peer"), "sharedWithId": id("viewer"), "inTimeline": true], "sharedById"
      )
      try await s.photos(["a"])
      let result = await s.perform(.favorite(ids("a", "theirs"), true))
      #expect(s.assets.calls == [#"PUT /assets/favorites {"ids":["a","theirs"],"isFavorite":true}"#])
      #expect(result.undo == nil && result.isSuccess)
      #expect(try await s.favorites() == ["a", "theirs"])
      #expect(await s.core.sync.sync())
      #expect(try await s.favorites() == ["a", "theirs"])
      _ = await s.perform(.favorite(ids("theirs"), false))
      #expect(try await s.favorites() == ["a"])
    }
  }

  @Test func onAServerWithoutThatItGoesTheOlderWay() async throws {
    try await scene { [self] s in
      s.capabilities.value = Capabilities([.trash], loaded: true)
      try await s.photos(["a"])
      _ = await s.perform(.favorite(ids("a"), true))
      #expect(s.assets.calls == [#"PUT /assets {"ids":["a"],"isFavorite":true}"#])
      #expect(try await s.favorites() == ["a"])
    }
  }

  @Test func lockedPhotosAreNowhereAndUnlockingCanBeTakenBack() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      let locked = await s.perform(.lock(ids("a")))
      #expect(try await s.timeline() == ["b"])
      #expect(try await s.locked() == ["a"])
      #expect(locked.undo == nil, "unlocking takes the PIN")
      let unlocked = await s.perform(.unlock(ids("a")))
      #expect(try await s.timeline() == ["a", "b"])
      #expect(unlocked.undo == .lock(ids("a")))
      #expect(s.assets.calls == [
        #"PUT /assets {"ids":["a"],"visibility":"locked"}"#, #"PUT /assets {"ids":["a"],"visibility":"timeline"}"#,
      ])
    }
  }

  @Test func stackingAndUnstacking() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      let made = await s.perform(.stack(ids("b", "a")))
      #expect(made.isSuccess && made.undo == nil)
      let stack = try await s.field("a", "stack_id")
      #expect(stack == id("stack 1"))
      #expect(try await s.field("b", "stack_id") == stack)
      #expect(try await s.core.tables()["stack"]?.items.first?["primary_asset_id"] == id("b"), "the first is the cover")
      _ = await s.perform(.unstack(ids("a"), stacks: [remoteId("stack 1")]))
      #expect(try await s.field("b", "stack_id") == .null)
      #expect(s.assets.calls == [#"POST /stacks {"assetIds":["b","a"]}"#, #"DELETE /stacks {"ids":["stack 1"]}"#])
      #expect(await s.core.sync.sync())
      #expect(try await s.field("a", "stack_id") == .null)
    }
  }

  @Test func anotherCover() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      _ = await s.perform(.stack(ids("b", "a")))
      func cover() async throws -> J? { try await s.core.tables()["stack"]?.items.first?["primary_asset_id"] }
      #expect(try await cover() == id("b"))
      let done = await s.perform(.setStackCover(remoteId("a"), stack: remoteId("stack 1")))
      #expect(done.isSuccess && done.undo == nil)
      #expect(try await cover() == id("a"))
      #expect(s.assets.calls.last == #"PUT /stacks/stack 1 {"primaryAssetId":"a"}"#)
      #expect(await s.core.sync.sync())
      #expect(try await cover() == id("a"))
    }
  }

  // MARK: In steps, and what fails

  @Test func manyPhotosGoInStepsAndEachStepShowsWhenItIsConfirmed() async throws {
    try await scene { [self] s in
      try await s.photos(many)
      let go = Shared(false)
      s.assets.delay { call in
        guard call.contains(#""d""#) else { return }
        while !go.value { try? await Task.sleep(for: .milliseconds(5)) }
      }
      let task = s.mutations.start(.archive(many.prefix(7).map(remoteId)))
      try await s.until("the first step") { try await s.timeline() == ["d", "e", "f", "g", "h"] }
      go.value = true
      #expect(await task.value.done.count == 7)
      #expect(try await s.timeline() == ["h"])
      #expect(s.assets.calls.count == 3)
    }
  }

  @Test func onePhotoThatIsRefusedDoesNotHoldBackTheOthers() async throws {
    try await scene { [self] s in
      s.assets.asset("theirs", owner: "peer")
      try await s.photos(["a", "b", "c", "d"])
      let result = await s.perform(.archive(ids("a", "theirs", "b", "c", "d")))
      #expect(Set(result.done) == Set(ids("a", "b", "c", "d")))
      #expect(Set(result.failed.keys) == Set(ids("theirs")))
      guard case .validation = result.error else { Issue.record("\(String(describing: result.error))"); return }
      #expect(try await s.archive() == ["a", "b", "c", "d"])
      #expect(result.undo == .unarchive(result.done), "only what was done is taken back")
    }
  }

  @Test func whatIsWrongWithTheRequestIsWrongForEachAndIsAskedOnce() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      s.assets.instead { _ in .json(["message": "visibility must be one of the following"], 400) }
      let result = await s.perform(.archive(ids("a", "b", "c")))
      #expect(s.assets.calls.count == 1)
      #expect(result.failed.count == 3 && result.undo == nil && result.done.isEmpty)
      #expect(try await s.timeline() == ["a", "b", "c"])
    }
  }

  @Test func aSelectionThatIsRefusedAltogetherIsNotAskedForOneByOneWithoutEnd() async throws {
    try await scene { s in
      try await s.photos(["a"])
      s.assets.instead { _ in .json(["message": "Not found or no asset.update access"], 400) }
      let result = await s.perform(.archive((0..<900).map { remoteId("stranger \($0)") }))
      #expect(result.failed.count == 900)
      #expect(s.assets.calls.count <= 300 + 250, "\(s.assets.calls.count)")
    }
  }

  @Test func whenTheServerGoesAwayWhatWasDoneIsDoneAndTheRestFailedAndNothingIsAskedAgainLater() async throws {
    try await scene { [self] s in
      try await s.photos(many)
      s.assets.instead { $0.contains(#""d""#) ? .json(["message": "busy"], 500) : nil }
      let result = await s.perform(.archive(many.prefix(7).map(remoteId)))
      #expect(result.done == ids("a", "b", "c"))
      #expect(Set(result.failed.keys) == Set(ids("d", "e", "f", "g")))
      guard case .unreachable = result.error else { Issue.record("\(String(describing: result.error))"); return }
      #expect(try await s.timeline() == ["d", "e", "f", "g", "h"])
      #expect(s.assets.calls.count == 2, "the rest was not tried")
      s.assets.instead { _ in nil }
      #expect(await s.core.sync.sync())
      #expect(s.assets.calls.count == 2)
      #expect(s.assets.field("d", "visibility") == "timeline")
    }
  }

  @Test func nobodySignedIn() async throws {
    try await scene { [self] s in
      let result = await s.perform(.archive(ids("a")))
      guard case .unauthorized = result.failed[remoteId("a")] else { Issue.record("not refused"); return }
      #expect(s.assets.calls.isEmpty)
    }
  }

  @Test func whatIsConfirmedAfterTheSessionEndedIsNotWrittenIntoTheNextOnesTables() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      let go = Shared(false)
      s.assets.delay { _ in while !go.value { try? await Task.sleep(for: .milliseconds(5)) } }
      let task = s.mutations.start(.archive(ids("a", "b")))
      try await s.until("asked") { !s.assets.calls.isEmpty }
      let ending = Task { try await s.core.session.signOut() }
      try await s.until("ended") { s.core.session.state.value == .signedOut }
      go.value = true
      try await ending.value
      #expect(await task.value.done.isEmpty)
      try await s.signIn()
      #expect(s.assets.calls.count == 1)
      #expect(try await s.core.tables()["remote_asset"] == nil)
    }
  }

  // MARK: Whatever else goes on

  @Test func itGoesOnWhenTheScreenThatAskedIsGone() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      let go = Shared(false)
      s.assets.delay { _ in while !go.value { try? await Task.sleep(for: .milliseconds(5)) } }
      let screen = Task { await s.perform(.archive(ids("a"))) }
      try await s.until("asked") { !s.assets.calls.isEmpty }
      screen.cancel()
      go.value = true
      try await s.until("done") { try await s.timeline() == ["b"] }
    }
  }

  @Test func theLastWordOnAPhotoIsTheLastOneAskedForAndOtherPhotosDoNotWait() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      let go = Shared(false)
      s.assets.delay { call in
        guard call.contains("archive") else { return }
        while !go.value { try? await Task.sleep(for: .milliseconds(5)) }
      }
      let archive = s.mutations.start(.archive(ids("a")))
      let back = s.mutations.start(.unarchive(ids("a")))
      let favorite = s.mutations.start(.favorite(ids("b"), true))
      #expect(await favorite.value.isSuccess)
      #expect(!s.assets.calls.contains { $0.contains("timeline") }, "the second waits for the first")
      go.value = true
      _ = await (archive.value, back.value)
      #expect(s.assets.field("a", "visibility") == "timeline")
      #expect(try await s.timeline() == ["a", "b"])
    }
  }

  @Test func aSyncThatWasUnderWayDoesNotBringBackWhatWasArchivedTrashedOrLiked() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c", "d"])
      // Read before the changes, sent after them.
      for name in ["a", "b", "c"] { s.assets.change(name, ["isEdited": true]) }
      let hold = s.server.holdStreams()
      let sync = Task { await s.core.sync.sync() }
      try await s.until("the stream is open") { s.server.held > 0 }
      _ = await s.perform(.archive(ids("a")))
      _ = await s.perform(.trash(ids("b")))
      _ = await s.perform(.favorite(ids("c"), true))
      _ = await s.perform(.deleteForGood(ids("d")))
      s.server.holdNoStreams()
      hold.release()
      #expect(await sync.value)
      #expect(try await s.field("c", "is_edited") == true, "what the stream brought besides is here")
      for _ in 0..<3 {
        #expect(try await s.timeline() == ["c"])
        #expect(try await s.archive() == ["a"])
        #expect(try await s.trash() == ["b"])
        #expect(try await s.favorites() == ["c"])
        #expect(await s.core.sync.sync())
      }
    }
  }

  @Test func whatAnotherDeviceDoesAfterwardsIsSeen() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      _ = await s.perform(.archive(ids("a")))
      s.assets.change("a", ["visibility": "timeline"])
      #expect(await s.core.sync.sync())
      #expect(try await s.timeline() == ["a", "b"])
    }
  }

  // MARK: The device's own photos

  private let copy = DeviceKey("copy")

  @Test func noPhotoOfTheDeviceIsAskedForWhileThatIsOff() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      for mutation in [Mutation.trash(ids("a"), copies: [copy]), .lock(ids("b"), copies: [copy]), .deleteForGood(ids("c"), copies: [copy])] {
        let result = await s.perform(mutation)
        #expect(result.isSuccess && result.copiesDeleted == 0 && result.copiesKept == 1)
      }
      for mutation in [Mutation.removeCopies([copy]), .deleteDevicePhotos([copy])] {
        let result = await s.perform(mutation)
        guard case .unsupported = result.error else { Issue.record("\(mutation)"); return }
        #expect(result.copiesDeleted == 0 && result.copiesKept == 1)
      }
      #expect(s.device.asked.isEmpty)
      #expect(try await s.timeline() == [])
    }
  }

  @Test func theDeviceComesFirstAndWhoDeclinesDeclinesTheServersTrashToo() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      s.device.state.withLock {
        $0.isAllowed = true
        $0.answer = { _ in CopyDeletion(declined: true) }
      }
      let declined = await s.perform(.trash(ids("a"), copies: [copy]))
      #expect(declined.declined && !declined.isSuccess && declined.done.isEmpty && declined.undo == nil)
      #expect(s.assets.calls.isEmpty)
      s.device.state.withLock {
        $0.answer = { CopyDeletion(deleted: Set($0)) }
        $0.whenAsked = { #expect(s.assets.calls.isEmpty) }
      }
      let result = await s.perform(.trash(ids("a"), copies: [copy]))
      #expect(result.copiesDeleted == 1 && result.copiesKept == 0)
      #expect(s.device.asked == ["everywhere", "everywhere"])
      #expect(try await s.timeline() == ["b"])
    }
  }

  /// A copy the device says is already gone deleted nothing here, and nobody declined: the server's half goes on.
  @Test func copiesAlreadyGoneAreNoRefusalAndTheServersHalfGoesOn() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      s.device.state.withLock {
        $0.isAllowed = true
        $0.answer = { _ in CopyDeletion() }
      }
      let trashed = await s.perform(.trash(ids("a"), copies: [copy]))
      #expect(!trashed.declined && trashed.isSuccess && trashed.done == ids("a") && trashed.undo != nil)
      let deleted = await s.perform(.deleteForGood(ids("b"), copies: [copy]))
      #expect(!deleted.declined && deleted.isSuccess && deleted.done == ids("b"))
      #expect(try await s.timeline() == ["c"])
    }
  }

  /// Deleting everywhere for good asks the system first, as the trash does, and who declines keeps the server's photo.
  @Test func deletingForGoodAsksTheDeviceFirstAndWhoDeclinesKeepsTheServersPhoto() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b"])
      s.device.state.withLock {
        $0.isAllowed = true
        $0.answer = { _ in CopyDeletion(declined: true) }
      }
      let declined = await s.perform(.deleteForGood(ids("a"), copies: [copy]))
      #expect(declined.declined && !declined.isSuccess && declined.done.isEmpty && declined.copiesKept == 1)
      #expect(s.assets.calls.isEmpty)
      #expect(try await s.timeline() == ["a", "b"])
      s.device.state.withLock {
        $0.answer = { CopyDeletion(deleted: Set($0)) }
        $0.whenAsked = { #expect(s.assets.calls.isEmpty) }
      }
      let gone = await s.perform(.deleteForGood(ids("a"), copies: [copy]))
      #expect(gone.isSuccess && gone.done == ids("a") && gone.copiesDeleted == 1 && gone.copiesKept == 0)
      #expect(s.device.asked == ["everywhere", "everywhere"])
      #expect(try await s.timeline() == ["b"])
    }
  }

  @Test func lockingAsksTheServerFirstAndKeepsTheCopiesWhenItRefuses() async throws {
    try await scene { [self] s in
      try await s.photos(["a", "b", "c"])
      s.device.state.withLock {
        $0.isAllowed = true
        $0.whenAsked = { #expect(s.assets.calls.count == 1) }
      }
      s.assets.forgetCalls()
      let locked = await s.perform(.lock(ids("b"), copies: [copy]))
      #expect(locked.copiesDeleted == 1)
      #expect(s.device.asked == ["check", "remove"], "a locked photo's copy goes only where the server has its bytes")
      s.assets.forgetCalls()
      s.assets.instead { _ in .json(["message": "no"], 403) }
      let refused = await s.perform(.lock(ids("c"), copies: [copy]))
      #expect(refused.copiesDeleted == 0 && refused.copiesKept == 1)
      #expect(s.device.asked == ["check", "remove", "check"])
    }
  }
}
