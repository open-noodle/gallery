@testable import CoreAPI
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import Foundation
import Synchronization
import Testing

/// Reading `/sync/stream`: lines to runs, whatever the network does to them.
@Suite(.serialized)
struct SyncStreamTests {
  private func reading(
    _ body: ModelAnswer, _ limits: SyncServer.Limits = .init(), _ test: @escaping @Sendable (Rig, SyncServerModel) async throws -> Void
  ) async throws {
    try await rig(limits: limits) { server, rig in
      server.script(body)
      try await test(rig, server)
    }
  }

  private static func open(_ rig: Rig) async throws -> RunStream { try await rig.server.stream([.UsersV1], reset: false) }

  private static func runs(_ rig: Rig) async throws -> [Run] {
    let stream = try await open(rig)
    var runs: [Run] = []
    while let run = try await stream.next() { runs.append(run) }
    return runs
  }

  private static func text(_ run: Run) -> String {
    "\(run.entity) x\(run.changes.count) \(run.acks.map(\.ack).joined(separator: ", "))"
  }

  /// The runs before it, and the failure.
  private static func untilFailure(_ rig: Rig) async -> ([String], (any Error)?) {
    let seen = Shared<[String]>([])
    let error = await failure {
      let stream = try await open(rig)
      while let run = try await stream.next() { seen.change { $0.append(text(run)) } }
    }
    return (seen.value, error)
  }

  @Test func linesComeOutWholeWhateverTheChunks() async throws {
    let name = "Ünï Çödé 用户 🙂"
    let body = assetLine(name, 1) + "\n" + line("AssetV2", asset("b"), "AssetV2|2").replacingOccurrences(of: "\n", with: "\r\n") + complete()
    for size in [1, 2, 3, 7, 64, 100_000] {
      try await reading(.lines(body, size: size)) { rig, _ in
        let runs = try await Self.runs(rig)
        #expect(runs.map(Self.text) == ["AssetV2 x2 AssetV2|2", "SyncCompleteV1 x1 SyncCompleteV1|999"])
        guard case let .asset(row) = runs[0].changes[0] else {
          Issue.record("no asset")
          return
        }
        #expect(row.name == "\(name).jpg")
      }
    }
  }

  /// As chunks of HTTP arrive together, the pieces are tried without it.
  @Test func linesOfAnyPieces() {
    let text = "a\n\nüü\r\n🙂 and more\nlast"
    for size in 1...12 {
      var lines = Lines()
      var found: [String] = []
      let bytes = Data(text.utf8)
      for start in stride(from: 0, to: bytes.count, by: size) {
        lines.append(Data(bytes[start..<min(start + size, bytes.count)]))
        while let line = lines.next() { found.append(String(decoding: line, as: UTF8.self)) }
      }
      #expect(found == ["a", "", "üü", "🙂 and more"], "\(size)")
      #expect(lines.rest == 4, "\(size)")
    }
  }

  @Test func aRunEndsWhereTheTypeChangesAndIsAcknowledgedWithItsLastLine() async throws {
    let body = assetLine("a", 1) + assetLine("b", 2) + assetLine("c", 1, "PartnerAssetV2") + assetLine("d", 3) + complete()
    try await reading(.lines(body)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == [
        "AssetV2 x2 AssetV2|2", "PartnerAssetV2 x1 PartnerAssetV2|1", "AssetV2 x1 AssetV2|3", "SyncCompleteV1 x1 SyncCompleteV1|999",
      ])
    }
  }

  @Test func aRunEndsAfterSoManyLinesOrSoManyBytes() async throws {
    let body = (1...10).map { assetLine("a\($0)", $0) }.joined()
    try await reading(.lines(body), .init(lines: 4)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == ["AssetV2 x4 AssetV2|4", "AssetV2 x4 AssetV2|8", "AssetV2 x2 AssetV2|10"])
    }
    try await reading(.lines(body), .init(bytes: assetLine("a1", 1).utf8.count + 10)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(\.changes.count) == [2, 2, 2, 2, 2])
    }
  }

  @Test func theLimitsAreThoseOfTheSpec() {
    let limits = SyncServer.Limits()
    #expect(limits.lines == 5_000 && limits.bytes == 4_000_000 && limits.doubtAfter == .seconds(15))
  }

  @Test func aLineThatTheEndCutOffIsNone() async throws {
    try await reading(.lines(assetLine("a", 1) + String(assetLine("b", 2).dropLast()))) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == ["AssetV2 x1 AssetV2|1"])
    }
  }

  @Test func anEmptyStreamIsNoRun() async throws {
    try await reading(.lines("")) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.isEmpty)
    }
  }

  /// `URLSession` may drop what came in the same moment as the break (measured); it is not acknowledged and comes again.
  @Test func whatCameWholeBeforeTheConnectionBrokeIsKept() async throws {
    let whole = assetLine("a", 1) + assetLine("b", 2)
    try await reading(ModelAnswer(length: 1_000_000) { sink in
      try await sink.write(whole + #"{"type":"Asse"# + String(repeating: "x", count: 100_000))
      try await Task.sleep(for: .milliseconds(500))
      throw Gone()
    }) { rig, _ in
      let (runs, error) = await Self.untilFailure(rig)
      #expect(runs == ["AssetV2 x2 AssetV2|2"])
      #expect(error is BrokenStream)
    }
  }

  /// `URLSession` takes chunks without the last one for a whole body (measured, macOS 26), so a broken connection may look like
  /// the server's own end. Only `SyncCompleteV1` makes a stream whole.
  @Test func aBodyWithoutItsLastChunkIsNoWholeStream() async throws {
    let whole = assetLine("a", 1) + assetLine("b", 2)
    try await reading(ModelAnswer { sink in
      try await sink.write(whole + #"{"type":"SyncCompleteV1","data":{},"ack":"SyncComp"#)
      throw Gone()
    }) { rig, _ in
      let result = try? await rig.sync()
      let names = try await rig.names()
      #expect(result == nil || result == .incomplete)
      #expect(names == ["a", "b"])
      #expect(try await !rig.isComplete())
    }
  }

  @Test(arguments: ["<html>\n", "[1]\n", "{\"type\":\n", "{\"data\":{}}\n", "null\n", "{\"type\":3}\n"])
  func aLineThatIsNoneOfTheServersFailsTheStreamAfterWhatCameBeforeIt(_ garbage: String) async throws {
    try await reading(.lines(assetLine("a", 1) + garbage + assetLine("b", 2) + complete())) { rig, _ in
      let (runs, error) = await Self.untilFailure(rig)
      #expect(runs == ["AssetV2 x1 AssetV2|1"])
      #expect(error is BrokenStream)
    }
  }

  @Test func aLineWithoutAnEndIsGivenUpOn() async throws {
    try await reading(.lines(assetLine("a", 1) + String(repeating: "x", count: 17_000_000), size: 1 << 16)) { rig, _ in
      let (runs, error) = await Self.untilFailure(rig)
      #expect(runs == ["AssetV2 x1 AssetV2|1"])
      #expect(why(error) == "an endless line")
    }
  }

  @Test func anAnswerThatIsNoStreamSaysWhy() async throws {
    let expected: [(ModelAnswer, String)] = [
      (.json(["message": "Invalid input"], 400), "validation(Invalid input)"),
      (.json(["message": ["a", "b"]], 400), "validation(a\nb)"),
      (.json(["message": "Sync endpoints cannot be used with API keys"], 403), "forbidden"),
      (.json(["message": "Cannot POST /api/sync/stream"], 404), "unsupported"),
      (.text("", 500), "unreachable"), (.text("", 503), "unreachable"),
      (.text("<html>Sign in to this Wi-Fi</html>", 200, type: "text/html"), "unreachable"),
      (.text("", 511), "unreachable"),
    ]
    for (answer, error) in expected {
      try await reading(answer) { rig, _ in #expect(kind(await Self.untilFailure(rig).1) == error, "\(answer.code)") }
    }
  }

  /// A captive portal answers for everything, or sends elsewhere; nothing it says is stored, and nothing of ours follows it.
  @Test func aCaptivePortalIsNotTheServer() async throws {
    let other = try await SyncServerModel()
    let elsewhere = other.address
    try await rig { server, rig in
      let portal = ModelAnswer.text("<html>Sign in to this Wi-Fi</html>", 200, type: "text/html; charset=utf-8")
      server.script(portal)
      #expect(kind(await failure { try await rig.sync() }) == "unreachable")
      #expect(rig.connection.link.value?.state == .unreachable)
      // As long as it is known not to answer, nothing is sent.
      let before = server.requests.count
      #expect(kind(await failure { try await rig.server.stream([.UsersV1], reset: false) }) == "unreachable")
      #expect(server.requests.count == before)
      #expect(try await rig.names().isEmpty)
      server.set { $0.ping = portal }
      #expect(await !rig.connection.check())
      server.set { $0.ping = SyncServerModel.alive }
      #expect(await rig.connection.check())
      server.script([assetLine("a", 1) + complete()])
      try await rig.sync()
      #expect(try await rig.names() == ["a"])
      server.script(ModelAnswer(code: 302, location: elsewhere) { _ in })
      #expect(kind(await failure { try await rig.sync() }) == "unreachable")
      #expect(other.requests.isEmpty)
    }
    other.stop()
  }

  // MARK: Types and lines that cannot be read

  @Test func aTypeOfALaterServerIsHeldBackAndOnlyThatType() async throws {
    let body = assetLine("a", 1) + line("FutureThingV9", [:], "FutureThingV9|7") + line("SyncAckV1", [:], "FutureThingV9|8")
      + line("SyncAckV1", [:], "PartnerAssetBackfillV2|3") + assetLine("b", 2) + complete()
    try await reading(.lines(body)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == [
        "AssetV2 x1 AssetV2|1", "SyncAckV1 x2 PartnerAssetBackfillV2|3", "AssetV2 x1 AssetV2|2", "SyncCompleteV1 x1 ",
      ])
      #expect(runs.last?.held == ["FutureThingV9"])
      #expect(rig.logged.value.contains { $0.contains("FutureThingV9") })
    }
  }

  @Test func aLineThatCannotBeReadHoldsItsTypeBackFromThereOnAndTheRestGoesOn() async throws {
    let unreadable = line("AssetV2", asset("x").without("id"), "AssetV2|2")
    let body = assetLine("a", 1) + unreadable + assetLine("b", 3) + line("AssetExifV1", exif("a"), "AssetExifV1|9") + complete()
    try await reading(.lines(body)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == [
        "AssetV2 x1 AssetV2|1", "AssetV2 x1 ", "AssetExifV1 x1 AssetExifV1|9", "SyncCompleteV1 x1 ",
      ])
    }
  }

  /// Whatever its acknowledgement says it is.
  @Test func aLineOfAHeldTypeAcknowledgesNothing() async throws {
    let body = line("AssetV2", [:], "AssetV2|1") + line("AssetV2", asset("a"), "UserV1|9") + line("UserV1", ["id": id("u")], "UserV1|8")
    try await reading(.lines(body)) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == ["AssetV2 x1 ", "UserV1 x1 UserV1|8"])
    }
  }

  @Test func checkpointsOfSeveralTypesInARowAreAllKeptTheNewestOfEach() async throws {
    let acks = ["AlbumUserBackfillV1|1", "PartnerStackBackfillV1|5", "AlbumUserBackfillV1|2"]
    try await reading(.lines(acks.map { line("SyncAckV1", [:], $0) }.joined())) { rig, _ in
      let runs = try await Self.runs(rig)
      #expect(runs.map { $0.acks.map(\.ack) } == [["PartnerStackBackfillV1|5", "AlbumUserBackfillV1|2"]])
    }
  }

  // MARK: Pace

  /// Writes as fast as it is let, and counts.
  private static func endless(_ written: Shared<Int>, _ stopped: Latch) -> ModelAnswer {
    ModelAnswer { sink in
      do {
        while true {
          written.change { $0 += 1 }
          try await sink.write(assetLine("a", written.value))
        }
      } catch {
        stopped.open()
        throw error
      }
    }
  }

  @Test func nothingIsReadAheadOfASlowDatabaseAndTheServerWaits() async throws {
    let written = Shared(0)
    try await reading(Self.endless(written, Latch()), .init(lines: 100)) { rig, _ in
      let stream = try await Self.open(rig)
      #expect(try await stream.next()?.changes.count == 100)
      // What fits into the buffers, and then nothing more.
      var before = -1
      while before != written.value {
        before = written.value
        try await Task.sleep(for: .seconds(1))
      }
      #expect(before > 100 && before < 100_000, "\(before) lines")
      // It goes on from there.
      for _ in 1...before / 100 { #expect(try await stream.next()?.changes.count == 100) }
      stream.cancel()
    }
  }

  @Test func cancellingEndsTheCallAtOnceAlsoBetweenTwoLines() async throws {
    let stopped = Latch()
    try await reading(Self.endless(Shared(0), stopped), .init(lines: 10)) { rig, _ in
      let first = Latch()
      let task = Task {
        let stream = try await Self.open(rig)
        defer { stream.cancel() }
        while try await stream.next() != nil { first.open() }
      }
      await first.wait()
      task.cancel()
      _ = await task.result
      await stopped.wait()
      #expect(stopped.isOpen, "the server noticed")
    }
    // Headers and a line, then silence.
    let over = Latch()
    try await reading(Self.silent(after: assetLine("a", 1), until: over)) { rig, _ in
      let task = Task {
        let stream = try await Self.open(rig)
        defer { stream.cancel() }
        while try await stream.next() != nil {}
      }
      try await Task.sleep(for: .milliseconds(500))
      task.cancel()
      let result = await task.result
      #expect(throws: CancellationError.self) { try result.get() }
      over.open()
    }
  }

  private static func silent(after body: String, until: Latch, then rest: String = "") -> ModelAnswer {
    ModelAnswer { sink in
      try await sink.write(body)
      await until.wait(60)
      try await sink.write(rest)
    }
  }

  @Test func aServerThatThinksLongIsWaitedForWhileItAnswersOtherwise() async throws {
    let done = Latch()
    try await reading(Self.silent(after: assetLine("a", 1), until: done, then: complete()), .init(doubtAfter: .milliseconds(100))) { rig, server in
      Task {
        try? await Task.sleep(for: .milliseconds(1_500))
        done.open()
      }
      let runs = try await Self.runs(rig)
      #expect(runs.map(Self.text) == ["AssetV2 x1 AssetV2|1", "SyncCompleteV1 x1 SyncCompleteV1|999"])
      #expect(server.asked("/api/server/ping").count > 2)
    }
  }

  /// Before the first line, too: there is no header of the answer yet.
  @Test func aServerThatThinksBeforeItsFirstLineIsWaitedFor() async throws {
    // Says nothing until it was asked whether it is there.
    let server = try await SyncServerModel()
    let asked = Latch()
    server.script(ModelAnswer(before: { await asked.wait(60) }) { try await $0.write(complete()) })
    let folder = Folder()
    let rig = try await Rig(folder.url, server.address, timers: SystemTimers())
    let watch = Task {
      while server.asked("/api/server/ping").isEmpty { try await Task.sleep(for: .milliseconds(20)) }
      asked.open()
    }
    let runs = try await Self.runs(rig)
    #expect(runs.map(Self.text) == ["SyncCompleteV1 x1 SyncCompleteV1|999"])
    try await watch.value
    await rig.close()
    server.stop()
  }

  @Test func aServerThatIsGoneIsGivenUpOn() async throws {
    let over = Latch()
    try await reading(Self.silent(after: assetLine("a", 1), until: over), .init(doubtAfter: .milliseconds(100))) { rig, server in
      _ = try await rig.server.version()
      server.set { $0.ping = .text("", 502) }
      let (runs, error) = await Self.untilFailure(rig)
      over.open()
      #expect(runs == ["AssetV2 x1 AssetV2|1"])
      #expect(error is BrokenStream)
    }
  }

  /// `URLSession` gives a request up after a time of its own; a stream has none.
  @Test func noTimeLimitOfTheSystemEndsASilentStream() async throws {
    let folder = Folder()
    let server = try await SyncServerModel()
    server.script(ModelAnswer { sink in
      try await sink.write(assetLine("a", 1))
      try await Task.sleep(for: .seconds(2))
      try await sink.write(complete())
    })
    let network = FakeNetwork()
    let log = FileLog(folder: folder.url, redactor: Redactor())
    let store = KeptSession()
    let sessions = try await SessionManager.restore(store, hooks: []) { _ in }
    let wire = Wire(ClientIdentity(version: "1", deviceModel: "m"), log, nil, network, anchors: .init()) { $0.timeoutIntervalForRequest = 0.5 }
    let connection = ServerConnection(sessions, wire, network, foreground: LiveValue(false), log: log) { _ in [] }
    let session = try await Rig.signIn(sessions, uuid("viewer"), server.address)
    let stream = try await SyncServer(connection, session) { _, _ in }.stream([.UsersV1], reset: false)
    var lines = 0
    while let run = try await stream.next() { lines += run.changes.count }
    #expect(lines == 2)
    server.stop()
  }

  /// A byte at a time is no silence.
  @Test func aSlowTrickleIsReadToItsEnd() async throws {
    let body = assetLine("a", 1) + complete()
    try await reading(ModelAnswer { sink in
      for byte in body.utf8 {
        try await sink.write(String(decoding: [byte], as: UTF8.self))
        try await Task.sleep(for: .milliseconds(3))
      }
    }, .init(doubtAfter: .seconds(1))) { rig, _ in
      let result = try await rig.sync()
      #expect(result == .complete(held: []))
      #expect(try await rig.names() == ["a"])
    }
  }

  @Test func theEndOfTheSessionEndsItsStream() async throws {
    let over = Latch()
    try await reading(Self.silent(after: assetLine("a", 1), until: over)) { rig, _ in
      let task = Task { await Self.untilFailure(rig) }
      try await Task.sleep(for: .milliseconds(500))
      try await rig.sessions.signOut()
      #expect(await task.value.1 is BrokenStream)
      over.open()
    }
  }

  @Test func theRequestSaysWhatItIs() async throws {
    try await reading(.lines("")) { rig, server in
      _ = try await Self.runs(rig)
      let asked = try #require(server.asked("/api/sync/stream").first)
      #expect(asked.method == "POST" && asked.json == ["types": ["UsersV1"]])
      #expect(asked.header("Accept") == "application/jsonlines+json" && asked.header("Content-Type") == "application/json")
      #expect(asked.header("x-gallery-app") != nil && asked.header("Cookie")?.contains("immich_access_token=token") == true)
    }
  }
}
