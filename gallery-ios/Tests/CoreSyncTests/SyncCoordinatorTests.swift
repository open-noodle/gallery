@testable import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Testing

/// What is only this core's, beyond the suite every core has to pass.
@Suite(.serialized) struct SyncCoordinatorTests {
  typealias Scene = SyncConformanceTests.Scene<CoreHere>

  private func scene(_ timings: SyncTimings = SyncTimings(), _ body: @escaping @Sendable (Scene) async throws -> Void) async throws {
    let server = try await SyncServerModel(uuid("viewer"))
    let scene = try await Scene(server, CoreHere(timings: timings))
    do {
      try await within(120) { try await body(scene) }
    } catch {
      server.stop()
      await scene.core.close()
      throw error
    }
    server.stop()
    await scene.core.close()
  }

  @Test func theTimingsAreThoseOfTheSpec() {
    let timings = SyncTimings()
    #expect(timings.uploadsQuiet == .seconds(5) && timings.uploadsLongest == .seconds(10))
  }

  @Test func aConfigEventAndEveryNewConnectionSayThatTheServerMayHaveChanged() async throws {
    try await scene { s in
      try await s.signIn()
      s.core.front(true)
      try await s.until("connected") { s.core.serverChanges.value == 1 && s.server.sockets > 0 }
      s.server.emit("on_config_update", [:])
      try await s.until("config") { s.core.serverChanges.value == 2 }
    }
  }

  @Test func aNewReleaseIsSaid() async throws {
    try await scene { s in
      try await s.connected()
      #expect(s.core.sync.release.value == nil)
      s.server.emit("on_new_release", ["isAvailable": true])
      s.server.emit("on_new_release", [
        "isAvailable": true, "serverVersion": ["major": 5, "minor": 12, "patch": 0],
        "releaseVersion": ["major": 5, "minor": 13, "patch": 0, "prerelease": nil],
      ])
      try await s.until("said") { s.core.sync.release.value == ServerRelease(running: "5.12.0", newest: "5.13.0") }
      try await s.core.session.signOut()
      try await s.until("another session's") { s.core.sync.release.value == nil }
    }
  }

  @Test func theServersPingsAreAnsweredAndASilentConnectionIsMadeAnew() async throws {
    try await scene { s in
      s.server.set { $0.handshake = #"{"pingInterval":200,"pingTimeout":200}"# }
      try await s.signIn()
      s.core.front(true)
      try await s.until("connected") { s.server.sockets > 0 }
      s.server.send("2")
      try await s.until("pong") { s.server.received.contains("3") }
      let before = s.server.received.filter { $0.hasPrefix("40") }.count
      try await s.until("a new connection") { s.server.received.filter { $0.hasPrefix("40") }.count > before }
    }
  }

  @Test func aConnectionTheServerEndsInItsProtocolIsMadeAnew() async throws {
    for end in ["1", "41", #"44{"message":"no"}"#] {
      try await scene { s in
        try await s.signIn()
        s.core.front(true)
        try await s.until("connected") { s.server.sockets > 0 }
        let before = s.server.asked("/api/socket.io/").count
        s.server.send(end)
        try await s.until("again after \(end)") { s.server.asked("/api/socket.io/").count > before }
      }
    }
  }

  @Test func eventsThatAreNoneAreLeftOut() {
    #expect(ServerEvents.event(#"["on_config_update"]"#)?.name == "on_config_update")
    #expect(ServerEvents.event(#"12["a",{"x":1}]"#)?.data?.int("x") == 1)
    #expect(ServerEvents.event(#"["a","text"]"#)?.data == nil)
    for text in ["", "[]", "{}", "[3]", "oops"] { #expect(ServerEvents.event(Substring(text)) == nil, "\(text)") }
  }

  @Test func theHandshakeFollowsNoRedirect() async throws {
    let other = try await SyncServerModel()
    let elsewhere = other.address
    let server = try await SyncServerModel()
    server.set { $0.refusal = ModelAnswer(code: 302, location: elsewhere + "/socket.io/") { _ in } }
    let folder = Folder()
    let rig = try await Rig(folder.url, server.address)
    let heard = Shared(0)
    await ServerEvents(rig.connection).listen(rig.session) { _ in heard.change { $0 += 1 } }
    #expect(heard.value == 0 && other.requests.isEmpty)
    #expect(server.asked("/api/socket.io/").count == 1)
    await rig.close()
    server.stop()
    other.stop()
  }

  @Test func aFailedSyncIsTriedAgainByItself() async throws {
    var timings = SyncTimings()
    timings.firstRetry = .seconds(4)
    try await scene(timings) { s in
      s.mine("a")
      s.broken()
      try await s.signIn()
      s.core.front(true)
      try await s.until("it broke off") { s.status.error != nil }
      // What the new connection asks for breaks off as well; after that nothing asks any more.
      try await Task.sleep(for: .milliseconds(2_500))
      s.model.transmitAll()
      try await s.until("again") { s.status.completedAt != nil }
    }
  }

  @Test func aCancelledSyncIsNoError() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      s.core.front(true)
      try await s.until("a") { try await s.names() == ["a"] && !s.status.isRunning }
      let hold = s.server.holdStreams()
      let running = Task { await s.core.sync.sync() }
      try await s.until("hanging") { s.server.held > 0 }
      try await s.core.session.signOut()
      #expect(await !running.value)
      #expect(s.status.error == nil)
      #expect(!s.status.isRunning)
      hold.release()
    }
  }

  /// Whoever stops waiting stops nothing.
  @Test func aCallerThatIsCancelledEndsNoSync() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      let hold = s.server.holdStreams()
      let first = Task { await s.core.sync.sync() }, second = Task { await s.core.sync.sync() }
      try await s.until("the stream is open") { s.server.held > 0 }
      first.cancel()
      #expect(await !first.value)
      #expect(s.status.isRunning)
      hold.release()
      #expect(await second.value)
      #expect(try await s.names() == ["a"])
      #expect(s.model.streamed.count == 1)
    }
  }

  /// (`failed_sync_resume_test.dart`)
  @Test func aCancelledSyncSaysNothingAboutTheOneThatCameAfterIt() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      let hold = s.server.holdStreams()
      let first = Task { await s.core.sync.sync() }
      try await s.until("hanging") { s.server.held > 0 }
      s.server.holdNoStreams()
      let second = s.server.holdStreams()
      // Gives the hanging one up and starts another, as coming to the front does.
      let again = Task { await s.core.sync.resync() }
      #expect(await !first.value)
      try await s.until("the next one runs") { s.server.held > 1 }
      #expect(s.status.isRunning && s.status.error == nil)
      second.release()
      #expect(await again.value)
      hold.release()
      try await s.until("over") { !s.status.isRunning }
    }
  }

  @Test func progressCountsLines() async throws {
    try await scene { s in
      s.mine("a", "b", "c")
      // Also when it starts before anyone has noticed the sign-in.
      for i in 1...30 {
        try await s.signIn()
        s.model.forgetCheckpoints()
        _ = await s.core.sync.sync()
        // Three photos and the end.
        #expect(s.status.received == 4, "sign-in \(i)")
        try await s.core.session.signOut()
      }
    }
  }

  @Test func daysOfPhotosWithoutAWallClockFollowTheZoneNowAndAtTheStart() async throws {
    try await scene { s in
      let rig = s.core.rig
      let session = try await s.signIn()
      let late = try #require(parseTime("2024-01-01T23:30:00Z"))
      try await rig.db.write {
        try $0.startSession(session)
        try $0.refreshDays(zone: .gmt)
        let row = RemoteAssetRow(
          id: remoteId("late"), ownerId: session.account.userId, checksum: Data([1]), name: "x", type: "image", visibility: "timeline",
          createdAt: late, updatedAt: late
        )
        try $0.upsertAssets([row], viewer: session.account.userId, now: 0, zone: .gmt)
      }
      let day: @Sendable () async throws -> J? = { try await s.rows("remote_asset").first?["group_date"] }
      #expect(try await day() == "2024-01-01")
      s.core.zone.set(try #require(TimeZone(identifier: "Asia/Tokyo")))
      try await s.until("the day in Tokyo") { try await day() == "2024-01-02" }
      // The phone lands while the app is not running.
      try await s.restart()
      try await s.until("the day in UTC") { try await day() == "2024-01-01" }
    }
  }

  /// Another session's upload must not show up here, and a read of it must not either.
  @Test func anEventOfAnEndedSessionIsNotStored() async throws {
    try await scene { s in
      try await s.signIn()
      s.core.front(true)
      try await s.until("connected") { s.server.sockets > 0 }
      s.server.emit("AssetUploadReadyV2", s.uploadReady("late"))
      try await Task.sleep(for: .milliseconds(500))
      try await s.core.session.signOut()
      try await Task.sleep(for: .seconds(6))
      #expect(try await s.rows("remote_asset").isEmpty)
    }
  }

  /// A failed call would fall back to the version's rules, and the resync after a reset would drop what only a declaration brings.
  @Test func aResetWhileFeaturesCannotBeReadDropsNothingTheServerStillHas() async throws {
    try await scene { s in
      s.server.set { $0.types = allTypes }
      let model = OnlyWhatIsAskedFor(s.model)
      s.server.set { $0.streams = model }
      model.inner.put("SharedSpaceAlbumFolderV1", ["id": id("folder"), "spaceId": id("space"), "name": "Trips"])
      try await s.signIn()
      #expect(await s.core.sync.sync())
      #expect(try await s.rows("shared_space_album_folder").count == 1)
      s.server.set { $0.features = .json(["message": "later"], 500) }
      model.inner.pendingReset = true
      #expect(await s.core.sync.sync())
      #expect(try await s.rows("shared_space_album_folder").count == 1)
      // Also after a restart.
      try await s.restart()
      model.inner.pendingReset = true
      #expect(await s.core.sync.sync())
      #expect(try await s.rows("shared_space_album_folder").count == 1)
    }
  }

  /// A page of a captive portal for everything: no success, nothing stored, and no sign-out.
  @Test func aCaptivePortalChangesNothing() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      #expect(await s.core.sync.sync())
      let portal = ModelAnswer.text("<html>Sign in to this Wi-Fi</html>", 200, type: "text/html")
      s.server.set {
        $0.streams = Script([portal])
        $0.features = portal
        $0.ping = portal
      }
      #expect(await !s.core.sync.sync())
      #expect(kind(s.status.error) == "unreachable")
      #expect(s.status.completedAt != nil)
      #expect(try await s.names() == ["a"])
      guard case .active = s.core.session.state.value else {
        Issue.record("signed out")
        return
      }
    }
  }

  /// A server that is too old for sync, or no Immich at all, is said so, and what is here stays.
  @Test func aServerWithoutSyncIsUnsupported() async throws {
    try await scene { s in
      s.mine("a")
      try await s.signIn()
      #expect(await s.core.sync.sync())
      s.server.script(.json(["message": "Cannot POST /api/sync/stream"], 404))
      #expect(await !s.core.sync.sync())
      #expect(kind(s.status.error) == "unsupported")
      #expect(try await s.names() == ["a"])
    }
  }
}

/// Streams the rows a request asked for, as the server does; `Model` sends all it has.
final class OnlyWhatIsAskedFor: Streams {
  let inner: Model
  init(_ inner: Model) { self.inner = inner }

  func stream(_ types: [String], reset: Bool) -> ModelAnswer {
    let known = Set(types.compactMap(SyncRequest.init).flatMap { $0.brings.map(\.rawValue) } + ["SyncCompleteV1", "SyncResetV1"])
    inner.transmit { body in
      .lines(body.split(separator: "\n").filter { text in
        ((try? J(parsing: String(text)))?["type"]?.string).map(known.contains) ?? false
      }.map { $0 + "\n" }.joined())
    }
    return inner.stream(types, reset: reset)
  }

  func acked(_ acks: [String]) { inner.acked(acks) }
}
