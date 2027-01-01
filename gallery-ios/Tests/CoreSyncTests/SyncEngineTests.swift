@testable import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Testing

struct SyncEngineTests {
  private struct DiskFull: Error {}

  private static func put(_ server: SyncServerModel, _ names: String...) { names.forEach { server.model.put("AssetV2", asset($0)) } }

  private static func gone(_ server: SyncServerModel, _ name: String) {
    server.model.remove("X", [:]) { $1.json.contains(uuid(name)) }
    server.model.forgetDeletions()
  }

  private static func facts(_ server: SyncServer) async throws -> SyncServerFacts {
    try #require(SyncServerFacts.of(version: try await server.version(), features: try await server.features()))
  }

  // MARK: Write, then acknowledge

  @Test func whatIsAcknowledgedIsInTheDatabaseAndNothingAfterItIs() async throws {
    try await rig { server, rig in
      let seen = Shared<[String]>([])
      server.set {
        $0.beforeAck = { acks in
          let names = (try? await rig.names()) ?? []
          seen.change { $0.append("\(acks.joined(separator: ",")) \(names.joined())") }
          return nil
        }
      }
      server.script([assetLine("a", 1) + assetLine("b", 2) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(seen.value == ["AssetV2|2 ab", "PartnerAssetV2|1 abp", "AssetV2|3 abcp", "SyncCompleteV1|999 abcp"])
    }
  }

  @Test func aRunTheDatabaseRefusesIsNotAcknowledgedAndNothingAfterItIsWritten() async throws {
    let faults = Faults(inside: { if $0 == "writing PartnerAssetV2" { throw DiskFull() } })
    try await rig(faults: faults) { server, rig in
      let script = server.script([assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete()])
      let error = await failure { try await rig.sync() }
      #expect(error is DiskFull)
      #expect(script.acks == ["AssetV2|1"])
      let namesNow = try await rig.names()
      #expect(namesNow == ["a"])
      #expect(try await !rig.isComplete())
    }
  }

  @Test func anAcknowledgementTheServerDoesNotTakeEndsTheStreamThere() async throws {
    try await rig { server, rig in
      server.set { $0.beforeAck = { $0[0].hasPrefix("PartnerAssetV2") ? .json([:], 500) : nil } }
      let script = server.script([assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete()])
      let error = await failure { try await rig.sync() }
      #expect(kind(error) == "unreachable")
      #expect(script.acks == ["AssetV2|1"])
      #expect(try await rig.names() == ["a", "p"])
      let unsent = try await rig.db.read { try $0.unsentAcks() }
      #expect(unsent["PartnerAssetV2"] == "PartnerAssetV2|1" && Set(unsent.keys).isSubset(of: ["PartnerAssetV2", "AssetV2"]))
    }
  }

  @Test func theSameLinesAgainChangeNothing() async throws {
    let body = assetLine("a", 1) + line("AssetExifV1", exif("a"), "AssetExifV1|1")
      + line("AssetDeleteV1", ["assetId": id("x")], "AssetDeleteV1|1") + complete()
    try await rig { server, rig in
      server.script([body, body])
      try await rig.sync()
      let before = try await rig.tables()
      try await rig.sync()
      #expect(try await rig.tables() == before)
    }
  }

  @Test func aSyncThatBringsNothingWakesNoScreen() async throws {
    try await rig { server, rig in
      Self.put(server, "a")
      try await rig.sync()
      try await rig.sync()
      let version = rig.db.version
      try await rig.sync()
      #expect(rig.db.changes(since: version).tables?.subtracting(["sync_ack", "sync_state"]) == [])
    }
  }

  // MARK: AI stars

  @Test func aStarComesAndGoesWithTheAssetAndAServerThatDoesNotSayLeavesIt() async throws {
    for (type, name) in [("AssetV2", "mine"), ("PartnerAssetV2", "theirs"), ("SharedSpaceAssetCreateV1", "shared")] {
      try await rig { server, rig in
        func body(_ star: Bool?) -> String {
          var data = asset(name)
          if let star { data["isAiStarred"] = .bool(star) }
          return line(type, data, "\(type)|1") + complete()
        }
        func starred() async throws -> [String] {
          try await rig.db.read { try $0.query("SELECT name FROM remote_asset WHERE is_ai_starred = 1") { $0.text(0) } }
        }
        server.script([body(true), body(nil), body(false)])
        try await rig.sync()
        #expect(try await starred() == ["\(name).jpg"], "\(type)")
        try await rig.sync()
        #expect(try await starred() == ["\(name).jpg"], "\(type), an older server")
        try await rig.sync()
        #expect(try await starred() == [], "\(type), cleared")
      }
    }
  }

  // MARK: Complete or not

  @Test func aStreamThatJustEndsIsNoSuccessRemovesNothingAndProvesNothing() async throws {
    try await rig { server, rig in
      let script = server.script([assetLine("a", 1) + assetLine("theirs", 2, owner: "peer")])
      let result = try await rig.sync()
      #expect(result == .incomplete)
      #expect(script.acks == ["AssetV2|2"])
      #expect(try await rig.names() == ["a", "theirs"])
      #expect(try await !rig.isComplete())
    }
  }

  @Test func aCompleteStreamRemovesWhatNoPathReaches() async throws {
    try await rig { server, rig in
      server.script([assetLine("a", 1) + assetLine("theirs", 2, owner: "peer") + complete()])
      try await rig.sync()
      #expect(try await rig.names() == ["a"])
      #expect(try await rig.isComplete())
    }
  }

  /// Larger than a step of the engine.
  @Test func pruningGoesOnUntilItIsDone() async throws {
    try await rig { server, rig in
      server.script([(1...10).map { assetLine("theirs \($0)", $0, owner: "peer") }.joined() + complete()])
      try await rig.sync()
      #expect(try await rig.names() == [])
    }
  }

  /// What a prune that failed left is taken by the next, though that brings nothing itself.
  @Test func pruningThatFailedIsDoneByTheNextSync() async throws {
    let fails = Shared(true)
    try await rig(faults: Faults(at: { if $0 == "pruned", fails.value { throw DiskFull() } })) { server, rig in
      server.script([(1...10).map { assetLine("theirs \($0)", $0, owner: "peer") }.joined() + complete(), complete()])
      let error = await failure { try await rig.sync() }
      #expect(error is DiskFull)
      #expect(try await !rig.names().isEmpty)
      fails.value = false
      try await rig.sync()
      #expect(try await rig.names() == [])
    }
  }

  // MARK: What cannot be read

  @Test func aTypeOfALaterServerLeavesItsRowsOnTheServerAndTakesNothingAway() async throws {
    try await rig { server, rig in
      let script = server.script([
        line("FutureThingV9", [:], "FutureThingV9|1") + assetLine("a", 1) + assetLine("by a path we cannot read", 2, owner: "peer") + complete(),
      ])
      let result = try await rig.sync()
      #expect(result == .complete(held: ["FutureThingV9"]))
      #expect(script.acks == ["AssetV2|2"])
      #expect(try await rig.names() == ["a", "by a path we cannot read"])
      #expect(try await rig.isComplete(), "what is here counts")
    }
  }

  @Test func anUnreadableLineIsAskedForAgainAndEverythingAfterItShows() async throws {
    try await rig { server, rig in
      Self.put(server, "a")
      server.model.put("AssetV2", asset("bad").without("ownerId"))
      Self.put(server, "c")
      let result = try await rig.sync()
      #expect(result == .complete(held: ["AssetV2"]))
      #expect(try await rig.names() == ["a", "c"])
      #expect(server.model.checkpoints["AssetV2"] == 1)
      #expect(server.model.checkpoints["SyncCompleteV1"] == nil)
      // The server of a version that sends it right.
      Self.put(server, "bad")
      let next = try await rig.sync()
      #expect(next == .complete(held: []))
      #expect(try await rig.names() == ["a", "bad", "c"])
    }
  }

  // MARK: Reset

  @Test func aResetShowsTheOldUntilTheNewIsCompleteThenOnlyTheNew() async throws {
    try await rig { server, rig in
      let model = server.model
      Self.put(server, "kept", "gone")
      model.put("AssetExifV1", exif("gone"), "assetId")
      model.put("SharedSpaceMemberV1", ["spaceId": id("s"), "userId": J(server.userId), "role": "viewer"], "spaceId", "userId")
      try await rig.sync()
      model.remove("AssetDeleteV1", ["assetId": id("gone")]) { $0.hasPrefix("Asset") && $1.json.contains(uuid("gone")) }
      model.remove("X", [:]) { type, _ in type == "SharedSpaceMemberV1" }
      // A month later the server has forgotten what it deleted.
      model.forgetDeletions()
      model.pendingReset = true
      Self.put(server, "new")
      let visible = Shared<[[String]]>([])
      server.set {
        $0.beforeAck = { _ in
          let names = (try? await rig.names()) ?? []
          visible.change { $0.append(names) }
          return nil
        }
      }
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(visible.value.first == ["gone", "kept"])
      #expect(visible.value[visible.value.count - 2] == ["gone", "kept", "new"])
      #expect(try await rig.names() == ["kept", "new"])
      #expect(try await rig.rows("remote_exif").isEmpty)
      #expect(try await rig.rows("shared_space_member").isEmpty)
      #expect(model.streamed.count == 3, "one for the reset, one for everything")
    }
  }

  @Test func aResyncThatStopsHalfWayGoesOnWhereItStoppedAndOnlyThenRemoves() async throws {
    try await rig { server, rig in
      Self.put(server, "a", "b", "gone")
      try await rig.sync()
      Self.gone(server, "gone")
      server.model.pendingReset = true
      // The stream breaks before its end.
      server.model.transmit { body in .lines(body.split(separator: "\n").filter { !$0.contains("SyncCompleteV1") }.map { $0 + "\n" }.joined()) }
      let result = try await rig.sync()
      #expect(result == .incomplete)
      #expect(try await rig.names() == ["a", "b", "gone"])
      #expect(try await !rig.isComplete())
      server.model.transmitAll()
      try await rig.sync()
      #expect(try await rig.names() == ["a", "b"])
      #expect(try await rig.isComplete())
    }
  }

  @Test func aServerThatAsksForAResetAgainAndAgainIsNotAskedForEver() async throws {
    try await rig { server, rig in
      let script = server.script([resetLine, resetLine, resetLine])
      let error = await failure { try await rig.sync() }
      #expect(kind(error) == "bug")
      #expect(script.asked.count == 2)
      let isCompleteNow = try await rig.isComplete()
      #expect(!isCompleteNow)
    }
  }

  @Test func aFullResyncOfOurOwnKeepsWhatIsHere() async throws {
    try await rig { server, rig in
      Self.put(server, "a")
      try await rig.sync()
      Self.gone(server, "a")
      Self.put(server, "b")
      try await rig.engine.forget(rig.session)
      #expect(try await rig.names() == ["a"])
      #expect(try await !rig.isComplete())
      try await rig.sync()
      #expect(try await rig.names() == ["b"])
    }
  }

  // MARK: Whose rows, whose checkpoints

  @Test func theFirstStreamOfASessionAsksTheServerToStartOverLaterOnesDoNot() async throws {
    try await rig { server, rig in
      let script = server.script([assetLine("a", 1) + complete(), complete(), complete()])
      try await rig.sync()
      try await rig.sync()
      #expect(script.asked.map(\.reset) == [true, false])
    }
  }

  /// The server's checkpoints are of rows this file never had: without a reset only changes would come.
  @Test func aDatabaseThatWasLostStartsOver() async throws {
    let server = try await SyncServerModel()
    server.set { $0.types = allTypes }
    Self.put(server, "a")
    let (first, second) = (Folder(), Folder())
    let before = try await Rig(first.url, server.address)
    try await before.sync()
    await before.close()
    let after = try await Rig(second.url, server.address, stored: before.store.value)
    try await after.sync()
    #expect(try await after.names() == ["a"])
    await after.close()
    server.stop()
  }

  @Test func theSameUserSignedInAgainKeepsWhatIsHereAndDropsWhatIsGone() async throws {
    try await rig { server, rig in
      Self.put(server, "kept", "gone")
      try await rig.sync()
      let again = try await Rig.signIn(rig.sessions, server.userId, server.address, token: "another")
      #expect(again.generation > rig.session.generation)
      Self.gone(server, "gone")
      server.model.forgetCheckpoints()
      #expect(try await rig.names() == ["gone", "kept"])
      let answering = rig.server(of: again)
      _ = try await rig.engine.sync(again, answering, try await Self.facts(answering))
      #expect(try await rig.names() == ["kept"])
      #expect(try await rig.db.read { try $0.isComplete(again) })
    }
  }

  @Test func anotherUserSeesNothingOfTheLastOnes() async throws {
    try await rig { server, rig in
      Self.put(server, "secret")
      try await rig.sync()
      let other = try await Rig.signIn(rig.sessions, uuid("other"), server.address)
      #expect(rig.ended.value == [.replaced])
      #expect(try await rig.names() == [])
      #expect(try await rig.db.read { try !$0.isComplete(other) })
    }
  }

  @Test func aSessionThatEndsStopsItsSyncBeforeAnythingIsWiped() async throws {
    let reached = Latch()
    let faults = Faults(at: {
      if $0 == "written AssetV2" {
        reached.open()
        try await Task.sleep(for: .seconds(60))
      }
    })
    try await rig(faults: faults) { server, rig in
      let script = server.script([assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + complete()])
      let outcome = Task { try await rig.sessions.run(rig.session, work: { try await rig.sync() }, commit: { _ in }) }
      await reached.wait()
      #expect(try await rig.names() == ["a"])
      try await rig.sessions.signOut()
      #expect(try await outcome.value == .dropped)
      #expect(try await rig.names() == [])
      #expect(script.acks == [], "nothing of it was acknowledged")
    }
  }

  /// It is still writing what it had read, and older rows must not come after newer ones.
  @Test func aCancelledSyncHasWrittenItsLastBeforeTheNextBegins() async throws {
    let reached = Latch(), gate = Latch()
    let faults = Faults(at: {
      if $0 == "written AssetV2", !reached.isOpen {
        reached.open()
        await gate.wait(30)
      }
    })
    try await rig(faults: faults) { server, rig in
      let script = server.script([assetLine("a", 1) + complete(), complete()])
      let first = Task { try await rig.sync() }
      await reached.wait()
      first.cancel()
      let second = Task { try await rig.sync() }
      try await Task.sleep(for: .milliseconds(500))
      #expect(script.asked.count == 1)
      gate.open()
      let result = try await second.value
      #expect(result == .complete(held: []))
      #expect(script.asked.count == 2)
      let cancelled = await first.result
      #expect(throws: (any Error).self) { try cancelled.get() }
    }
  }

  @Test func aSyncThatIsCancelledWhileItWaitsNeverBegins() async throws {
    let reached = Latch(), gate = Latch()
    let faults = Faults(at: {
      if $0 == "written AssetV2", !reached.isOpen {
        reached.open()
        await gate.wait(30)
      }
    })
    try await rig(faults: faults) { server, rig in
      let script = server.script([assetLine("a", 1) + complete(), complete()])
      let first = Task { try await rig.sync() }
      await reached.wait()
      let second = Task { try await rig.sync() }
      try await Task.sleep(for: .milliseconds(300))
      second.cancel()
      let cancelled = await second.result
      #expect(throws: CancellationError.self) { try cancelled.get() }
      gate.open()
      _ = try await first.value
      #expect(script.asked.count == 1)
    }
  }

  @Test func aBrokenConnectionIsReportedAndTheNextSyncHasTheRest() async throws {
    try await rig { server, rig in
      Self.put(server, "a", "b")
      server.model.transmit { body in
        let lines = body.split(separator: "\n")
        return .lines(lines[0] + "\n" + lines[1].prefix(20))
      }
      let result = try await rig.sync()
      #expect(result == .incomplete)
      #expect(try await rig.names() == ["a"])
      server.model.transmitAll()
      try await rig.sync()
      #expect(try await rig.names() == ["a", "b"])
      #expect(server.model.streamed.last?.filter { $0.contains("AssetV2") && $0.contains("\"id\"") }.count == 1, "only what was missing came again")
    }
  }

  @Test func aGarbledStreamFailsWithWhatCameBeforeItKept() async throws {
    try await rig { server, rig in
      server.script([assetLine("a", 1) + "oops\n"])
      let error = await failure { try await rig.sync() }
      #expect(error is BrokenStream)
      let namesNow = try await rig.names()
      #expect(namesNow == ["a"])
    }
  }

  // MARK: Single types: Immich 4

  @Test func oneTypesRowsAreSentAgainFromTheStart() async throws {
    try await rig { server, rig in
      let ocr: J = ["id": id("text"), "assetId": id("a"), "text": "old"]
      let reset = line("SyncPendingResetV1", ["type": "AssetOcrV1"], "SyncPendingResetV1|AssetOcrV1")
      let script = server.script([
        line("AssetOcrV1", ocr, "AssetOcrV1|1") + complete(),
        assetLine("a", 1) + reset + line("AssetOcrV1", ocr.with(["id": id("new")]), "AssetOcrV1|2") + complete(),
      ])
      try await rig.sync()
      try await rig.sync()
      #expect(try await rig.rows("asset_ocr").map { $0["id"] } == [id("new")])
      #expect(script.asked[1].acks == ["AssetV2|1", "SyncPendingResetV1|AssetOcrV1", "AssetOcrV1|2", "SyncCompleteV1|999"])
    }
  }

  @Test func aResetOfATypeThisVersionDoesNotKnowIsLeftForOneThatDoes() async throws {
    try await rig { server, rig in
      let script = server.script([line("SyncPendingResetV1", ["type": "AssetsV9"], "SyncPendingResetV1|AssetsV9") + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: ["SyncPendingResetV1"]))
      #expect(script.acks == [])
    }
  }

  // MARK: Older servers

  /// A type a server does not know fails the whole stream with 400, on every one before 5.8. What is asked for has to fit each.
  @Test(arguments: ["3.0.1", "3.4.2", "5.0.1", "5.1.0", "5.2.0", "5.2.2", "5.5.0", "5.6.0"])
  func anOlderServerGetsNoTypeItWouldRefuse(_ version: String) async throws {
    let parts = version.split(separator: ".").compactMap { Int($0) }
    let spaceAlbums = ["SharedSpaceAlbumsV1", "SharedSpaceAlbumLinksV1", "SharedSpaceAlbumToAssetsV1", "SharedSpaceAlbumAssetsV1", "SharedSpaceAlbumAssetExifsV1"]
    var refused: Set<String> = ["SharedSpaceAlbumFoldersV1", "AssetFavoritesV1", "SharedSpaceStacksV1", "AuthUsersV2", "MemoriesV2", "AssetFacesV3"]
    if parts[0] < 5 { refused.formUnion(["SharedSpacesV1", "SharedSpaceMembersV1", "LibrariesV1", "SharedSpaceLibrariesV1"]) }
    if parts[0] < 5 || parts[1] < 2 { refused.formUnion(spaceAlbums) }
    if parts[0] < 5 || parts[1] < 6 { refused.insert("SharedSpaceAlbumHiddensV1") }
    let unknown = refused
    final class Strict: Streams {
      let unknown: Set<String>
      init(_ unknown: Set<String>) { self.unknown = unknown }
      func stream(_ types: [String], reset: Bool) -> ModelAnswer {
        let wrong = types.filter(unknown.contains)
        return wrong.isEmpty ? .lines(assetLine("a", 1) + complete()) : .json(["message": "each value in types must be one of…: \(wrong.joined())"], 400)
      }
      func acked(_: [String]) {}
    }
    try await rig { server, rig in
      server.set {
        $0.version = (parts[0], parts[1], parts[2])
        $0.types = nil
        $0.streams = Strict(unknown)
      }
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      // And one that refuses all the same is reported in its words, with what is here kept.
      server.script(.json(["message": "each value in types must be one of…"], 400))
      let error = await failure { try await rig.sync() }
      #expect(kind(error) == "validation(each value in types must be one of…)")
      #expect(try await rig.names() == ["a"])
      #expect(try await rig.isComplete())
    }
  }
}

extension Sql {
  /// Acks the server has not been told of yet.
  fileprivate func unsentAcks() throws -> [String: String] {
    Dictionary(uniqueKeysWithValues: try query("SELECT type, ack FROM sync_ack WHERE sent = 0") { ($0.text(0), $0.text(1)) })
  }
}
