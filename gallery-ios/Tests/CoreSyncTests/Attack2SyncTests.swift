@testable import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// What a broken or hostile server, or a machine that answers instead of it, could do to the sync.
@Suite(.serialized)
struct Attack2SyncTests {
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

  // MARK: Numbers that end the app

  @Test(arguments: ["-9223372036854775808:0:0", "0:-9223372036854775808:0", "-4294967296:-4294967296:0", "0:0:-1e300", "0:0:inf"])
  func noDurationEndsTheApp(_ text: String) {
    _ = parseDuration(text)
    #expect(parseDuration("0:0:1") == 1000)
  }

  @Test(arguments: [
    #"{"pingInterval":9223372036854775807,"pingTimeout":9223372036854775807}"#, #"{"pingInterval":-9223372036854775808,"pingTimeout":-1}"#,
    #"{"pingInterval":0,"pingTimeout":0}"#, #"{"pingInterval":"x"}"#, "", "[]", #"{"pingInterval":1e300}"#,
  ])
  func noHandshakeEndsTheAppOrKeepsADeadConnection(_ handshake: String) {
    #expect((1...600_000).contains(ServerEvents.patience(handshake)))
  }

  // MARK: Answers that do not end

  /// A refusal whose reason never ends: whoever waits for the sync waits for ever. Its reason is waited for 3 s in the app, a
  /// fifth of that here.
  @Test func aRefusalThatNeverEndsIsARefusal() async throws {
    try await rig(errorPatience: .milliseconds(600)) { server, rig in
      for code in [400, 500, 401] {
        server.script(ModelAnswer(code: code, type: "application/json") { sink in
          try await sink.write(#"{"message":"#)
          try await Task.sleep(for: .seconds(60))
        })
        let error = try await within(30) { await failure { try await rig.server.stream([.UsersV1], reset: false) } }
        #expect(kind(error) != nil && !(error is TookTooLong), "\(code)")
      }
    }
  }

  // MARK: Types nobody knows

  /// Each is noted once, and what is noted has a size.
  @Test func aFloodOfTypesNobodyKnowsIsNoSync() async throws {
    let flood = (1...3_000).map { line("Type\($0)V1", [:], "Type\($0)V1|1") }.joined()
    try await rig { server, rig in
      server.script([flood + complete()])
      let error = await failure { try await rig.sync() }
      #expect(error is BrokenStream)
      #expect(rig.logged.value.count < 600)
    }
    try await rig { server, rig in
      server.script([line(String(repeating: "x", count: 1_000_000), [:], "x|1") + complete()])
      #expect(await failure { try await rig.sync() } is BrokenStream)
      #expect(rig.logged.value.allSatisfy { $0.count < 1_000 })
    }
  }

  @Test func unreadableLinesOfOneTypeAreSaidOnce() async throws {
    let lines = (1...2_000).map { line("AssetV2", ["id": "no id \($0)"], "AssetV2|\($0)") }.joined()
    try await rig { server, rig in
      server.script([lines + complete()])
      let result = try await rig.sync()
      #expect(result == .complete(held: ["AssetV2"]))
      #expect(rig.logged.value.filter { $0.contains("AssetV2") }.count <= 2, "\(rig.logged.value.count)")
    }
  }

  // MARK: What is remembered of the server

  /// JSON of somebody else's, or of a server that is not well, is not what this one declares.
  @Test(arguments: ["{}", #"{"status":"ok"}"#, #"{"syncRequestTypes":"x"}"#, #"{"syncRequestTypes":[]}"#, #"{"syncRequestTypes":[1]}"#])
  func whatIsRememberedOfAServerIsNotReplacedByLess(_ features: String) async throws {
    try await scene { s in
      s.mine("a")
      s.server.set { $0.types = allTypes }
      let model = OnlyWhatIsAskedFor(s.server.model)
      s.server.set { $0.streams = model }
      model.inner.put("SharedSpaceAlbumFolderV1", ["id": id("folder"), "spaceId": id("space"), "name": "Trips"])
      try await s.signIn()
      #expect(await s.core.sync.sync())
      #expect(try await s.rows("shared_space_album_folder").count == 1)
      s.server.set { $0.features = .text(features) }
      model.inner.pendingReset = true
      _ = await s.core.sync.sync()
      #expect(try await s.rows("shared_space_album_folder").count == 1, "still the server's")
      // And after it is gone again.
      s.server.set { $0.features = .json(["message": "x"], 500) }
      model.inner.pendingReset = true
      _ = await s.core.sync.sync()
      #expect(try await s.rows("shared_space_album_folder").count == 1)
    }
  }

  /// A server that declares fewer types than before is taken at its word, as long as it declares some.
  @Test func aServerThatWasDowngradedIsBelieved() async throws {
    try await scene { s in
      s.server.set { $0.types = allTypes }
      try await s.signIn()
      #expect(await s.core.sync.sync())
      s.server.set { $0.types = ["AssetsV2", "UsersV1"] }
      #expect(await s.core.sync.sync())
      let asked = s.server.asked("/api/sync/stream").last?.json["types"]?.items.compactMap(\.string) ?? []
      #expect(!asked.contains("SharedSpacesV1"))
    }
  }

  // MARK: Another address

  /// The stream came from one address; what it brought is not acknowledged at another.
  @Test func nothingIsAcknowledgedAtAnAddressTheStreamDidNotComeFrom() async throws {
    let other = try await SyncServerModel()
    try await rig { server, rig in
      let moved = Latch()
      rig.onStep.value = { step in
        guard step == "written AssetV2", !moved.isOpen else { return }
        _ = try? await rig.sessions.update(rig.session) { secret in
          secret.endpoint = other.address
          secret.origins.insert(ServerURL(other.address)!.origin)
        }
        moved.open()
      }
      server.script([assetLine("a", 1) + complete()])
      _ = await failure { try await rig.sync() }
      #expect(moved.isOpen)
      #expect(other.asked("/api/sync/ack").isEmpty)
    }
    other.stop()
  }

  // MARK: Waking up

  /// Nothing else asks for the sync that an event asked for.
  @Test func aSyncThatAnEventAskedForAndThatFailedIsTriedAgain() async throws {
    var timings = SyncTimings()
    timings.firstRetry = .milliseconds(500)
    timings.longestRetry = .milliseconds(500)
    try await scene(timings) { s in
      try await s.connected()
      s.broken()
      s.mine("late")
      s.server.emit("on_asset_update", [:])
      try await s.until("it broke off") { s.status.error != nil }
      s.model.transmitAll()
      try await s.until("and came in the end") { s.status.error == nil && s.status.completedAt != nil && !s.status.isRunning }
    }
  }

  /// A connection that opens and ends at once is not made anew every second.
  @Test func aServerThatHangsUpAtOnceIsAskedLessAndLess() async throws {
    var timings = SyncTimings()
    timings.firstReconnect = .milliseconds(20)
    try await scene(timings) { s in
      try await s.signIn()
      s.core.front(true)
      try await s.until("connected") { s.server.sockets > 0 }
      let end = ContinuousClock.now + .seconds(4)
      while ContinuousClock.now < end {
        if s.server.sockets > 0 { s.server.dropSockets() }
        try await Task.sleep(for: .milliseconds(5))
      }
      let asked = s.server.asked("/api/socket.io/").count
      #expect((1...14).contains(asked), "\(asked)")
    }
  }

  // MARK: At once

  /// Whoever is answered twice ends the app, and whoever is not waits for ever.
  @Test func everyWaiterIsAnsweredOnceHoweverItIsCancelled() async throws {
    try await within(60) {
      for round in 0..<1_500 {
        let body = BodyStream()
        let reader = Task { try await body.next() }
        let others = [
          Task.detached { body.received(Data("x".utf8)) }, Task.detached { body.finished(round % 2 == 0 ? nil : URLError(.cancelled)) },
          Task.detached { reader.cancel() },
        ]
        for task in others { await task.value }
        _ = await reader.result

        let lock = SyncLock(), inside = Shared(0)
        await withTaskGroup(of: Void.self) { group in
          for i in 0..<4 {
            group.addTask {
              let task = Task {
                try await lock.withLock {
                  inside.change { $0 += 1 }
                  #expect(inside.value == 1)
                  await Task.yield()
                  inside.change { $0 -= 1 }
                }
              }
              if (i + round) % 3 == 0 { task.cancel() }
              _ = await task.result
            }
          }
        }
        let work = Task<Int, Never> {
          await Task.yield()
          return 1
        }
        let waiting = Task { await work.valueUnlessCancelled }
        if round % 2 == 0 { await Task.yield() }
        waiting.cancel()
        _ = await waiting.value
      }
    }
  }

  /// Events of one account while another one signs in.
  @Test func nothingOfASessionThatIsOverIsStoredWhoeverIsFaster() async throws {
    let folder = Folder()
    let rig = try await Rig(folder.url, "http://127.0.0.1:1/api", user: nil)
    let coordinator = SyncCoordinator(
      rig.sessions, rig.connection, rig.db, rig.cache, foreground: rig.foreground, zone: LiveValue(.gmt), log: rig.log
    )
    for round in 0..<40 {
      let user = round % 2 == 0 ? "alice" : "bob", next = round % 2 == 0 ? "bob" : "alice"
      let session = try await Rig.signIn(rig.sessions, uuid(user), "http://127.0.0.1:1/api")
      let stores = (0..<4).map { i in
        Task {
          let data = JSONObject(parsing: asset("\(user)-\(round)-\(i)", user).json) ?? .empty
          return await coordinator.store(session, [try SyncEntity.AssetV2.read(Payload(data))], read: coordinator.eventsRead)
        }
      }
      if round % 3 == 0 { await Task.yield() }
      try await Rig.signIn(rig.sessions, uuid(next), "http://127.0.0.1:1/api")
      for task in stores { _ = try await task.value }
      let owners = Set(try await rig.rows("remote_asset").compactMap { $0["owner_id"]?.string })
      #expect(!owners.contains(uuid(user)), "\(round)")
    }
    await coordinator.stop()
    await rig.close()
  }

  // MARK: Events

  /// More than anyone uploads: the sync brings them, and they need not be kept.
  @Test func aFloodOfEventsIsNotCollected() async throws {
    let most = Shared(0), dropped = Shared(0)
    let batcher = Batcher<Int>(quiet: .milliseconds(50), longest: .milliseconds(100), most: 10, onDropped: { dropped.change { $0 += 1 } }) { batch in
      most.change { $0 = max($0, batch.count) }
    }
    for i in 1...1_000 { batcher.add(i) }
    try await Task.sleep(for: .milliseconds(400))
    await batcher.stop()
    #expect(most.value <= 10 && dropped.value > 0)
  }

  @Test func anEventOfMegabytesIsASyncAndNothingElse() {
    let huge = #"["AssetUploadReadyV2",{"asset":{"a":""# + String(repeating: "x", count: 900_000) + #""}}]"#
    let event = ServerEvents.event(Substring(huge))
    #expect(event == nil || event?.data == nil)
  }
}
