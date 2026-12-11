@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// What goes wrong on the way, on the device and on the server (4.5, "Hash and upload"; 8.6).
@Suite(.timeLimit(.minutes(3)))
struct FailureTests {
  private func id(_ app: App, _ name: String) throws -> String { try #require(app.phone.visible().first { $0.name == name }).id }

  // The server and the line

  @Test func aDeadConnectionIsNoticedByAskingAndThePhotoGoesOutAgainInTheSameRun() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let count = Shared(0)
      cloud.before.value = { request in
        guard request.path == "/api/assets" else { return nil }
        count.change { $0 += 1 }
        return count.value == 1 ? Reply(hangsUp: true) : nil
      }
      let result = try await app.run()
      #expect(result.stop == .done && result.uploaded == 1)
      #expect(cloud.checks.count == 2 && cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func anAnswerThatGotLostIsNotSentAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.after.value = { request, reply in request.path == "/api/assets" ? Reply(hangsUp: true) : reply }
      let result = try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(result.stop == .done)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test(arguments: [
    #"{"id""#, "{}", "", #"{"id":"nothing"}"#,
  ])
  func aHalfAnswerIsAskedAboutAndNotBelieved(_ body: String) async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.after.value = { request, reply in
        request.path == "/api/assets"
          ? Reply(code: 201, headers: [("Content-Type", "application/json")], body: Data(body.utf8)) : reply
      }
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func aPhotoThatFailsWaitsLongerEachTimeAndIsNeverInTheWayOfOthers() async throws {
    try await app(["bad.HEIC", "good.HEIC"]) { app, cloud async throws in
      cloud.before.value = {
        $0.path == "/api/assets" && Form($0)?.fileName == "bad.HEIC" ? .json(#"{"message":"x"}"#, 500) : nil
      }
      try await app.run()
      #expect(cloud.uploads == ["good.HEIC"])
      var waits: [Int64] = []
      for _ in 0..<3 {
        let attempt = try #require(try await app.attempts().first)
        waits.append(attempt.nextAt - attempt.failedAt)
        #expect(try await app.run().failed == 0, "not before its time")
        app.later(attempt.nextAt - app.install.wall.value)
        try await app.run()
      }
      #expect(waits == waits.sorted() && Set(waits).count == 3, "\(waits)")
      #expect(try await app.totals().failing == [.failed: 1])
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(try await app.totals().backedUp == 2)
    }
  }

  @Test func aClockThatWasSetBackDoesNotStallAPhoto() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"no"}"#, 400) : nil }
      try await app.run()
      cloud.before.value = { _ in nil }
      #expect(try await app.run().uploaded == 0)
      app.later(-10_000_000)
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func aClockThatWasFarAheadDoesNotStallAPhotoEither() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.later(1_000_000_000_000)
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"no"}"#, 400) : nil }
      try await app.run()
      cloud.before.value = { _ in nil }
      app.later(-1_000_000_000_000)
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func oneTheServerRejectsWaitsForHoursWithTheServersWords() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"File is an Exiv2 metadata blob\u0007"}"#, 400) : nil }
      try await app.run()
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.nextAt - attempt.failedAt == Backoff.rejected)
      #expect(try await app.reason("a.HEIC") == .rejected(message: "File is an Exiv2 metadata blob", retryAt: attempt.nextAt))
      #expect(try await app.status().sentence == .failed(1))
    }
  }

  @Test func oneThatAProxyFindsTooLargeSaysSoWhateverTheProxysPage() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .page(413) : nil }
      try await app.run()
      guard case .tooLarge = try await app.reason("a.HEIC") else { return #expect(Bool(false)) }
    }
  }

  @Test func aServerThatFailsAtOnePhotoAfterTheOtherIsLeftAlone() async throws {
    try await app((0..<20).map { "\($0).HEIC" }) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      let result = try await app.run()
      #expect(result.stop == .blocked(.serverTrouble))
      #expect(cloud.server.sent("/api/assets").count < 12)
      #expect(try await app.status().reason == .serverTrouble)
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      #expect(try await app.run().uploaded == 20)
    }
  }

  @Test func withoutAServerNothingIsSentAndNothingIsHeldAgainstAPhoto() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      cloud.before.value = { _ in Reply(hangsUp: true) }
      let result = try await app.run()
      guard case .blocked = result.stop else { return #expect(Bool(false), "\(result.stop)") }
      #expect(try await app.attempts().allSatisfy { $0.error == nil })
      cloud.before.value = { _ in nil }
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func aLoginPageInBetweenIsNotTheServer() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .page() : nil }
      try await app.run()
      #expect(try await app.totals().backedUp == 0)
      #expect(cloud.of("anna").isEmpty)
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func aCheckThatLeavesSomeOutLeavesThemForLater() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      let left = app.sha1(bytes("a.HEIC"))
      cloud.after.value = { request, reply in
        guard request.path == "/api/assets/bulk-upload-check",
          let json = try? JSONSerialization.jsonObject(with: reply.body) as? [String: Any],
              let results = json["results"] as? [[String: Any]],
              let body = try? JSONSerialization.data(withJSONObject: ["results": results.filter { $0["id"] as? String != left }])
        else { return reply }
        return .json(String(decoding: body, as: UTF8.self))
      }
      try await app.run()
      #expect(cloud.uploads == ["b.HEIC"])
      #expect(try await app.attempts().first?.error == .failed)
      cloud.after.value = { $1 }
      app.later(Backoff.longest)
      try await app.run()
      #expect(Set(cloud.uploads) == ["a.HEIC", "b.HEIC"])
    }
  }

  // Quota

  @Test func aFullQuotaStopsAllAndRoomEndsThat() async throws {
    try await app(["a.HEIC", "b.HEIC", "c.HEIC"]) { app, cloud async throws in
      cloud.change { $0.quotas["anna"] = 20 }
      let result = try await app.run()
      #expect(result.stop == .blocked(.quotaFull))
      #expect(try await app.status().reason == .quotaFull)
      #expect(try await app.attempts().allSatisfy { $0.error == nil }, "it is nobody's fault")
      let sent = cloud.server.sent("/api/assets").count
      #expect(try await app.run().stop == .blocked(.quotaFull))
      #expect(cloud.server.sent("/api/assets").count == sent, "not asked again and again")
      cloud.change { $0.quotas["anna"] = 10_000 }
      #expect(try await app.run().uploaded == 2)
      #expect(try await app.totals().backedUp == 3)
    }
  }

  @Test func aFullQuotaStopsAlsoWhenTheServerDoesNotSayWhatIsLeft() async throws {
    try await app((0..<12).map { "\($0).HEIC" }) { app, cloud async throws in
      cloud.change { $0.quotas["anna"] = 0 }
      cloud.after.value = { [cloud] request, reply in
        let isFull = cloud.events.contains(.rejected("Quota has been exceeded!"))
        return request.path == "/api/users/me" && isFull ? .json(#"{"message":"x"}"#, 500) : reply
      }
      #expect(try await app.run().stop == .blocked(.quotaFull))
      #expect(cloud.server.sent("/api/assets").count <= 4, "those that were on their way")
    }
  }

  @Test func whatIsTooLargeForTheRoomThatIsLeftLetsSmallerOnesGo() async throws {
    try await app { app, cloud async throws in
      app.phone.add("small.HEIC", content: "s")
      app.phone.add("large.HEIC", content: String(repeating: "l", count: 500))
      try await app.scan()
      cloud.change { $0.quotas["anna"] = 100 }
      // The first run learns that the account is limited.
      _ = try await app.run()
      let result = try await app.run()
      #expect(result.stop == .blocked(.quotaFull))
      #expect(cloud.of("anna").map(\.name) == ["small.HEIC"])
      #expect(try await app.reason("large.HEIC") == .noRoom)
    }
  }

  // The photo

  @Test func aPhotoThatWasEditedBeforeItIsSentGoesBackToTheIndex() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      app.phone.edit(photo, "edited")
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == .changed)
      try await app.scan()
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"] && cloud.of("anna").map(\.sha1) == [sha1("edited")])
    }
  }

  @Test func anEditWhileItIsSentLeavesNoTornFile() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      app.phone.onLastByte { [phone = app.phone] _ in
        phone.onLastByte(nil)
        phone.edit(photo, "edited")
      }
      try await app.run()
      #expect(cloud.of("anna").isEmpty && cloud.server.sent("/api/assets").isEmpty, "the last boundary was not sent")
      try await app.scan()
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.of("anna").map(\.sha1) == [sha1("edited")])
    }
  }

  /// It was read before that, and the index has not heard of it.
  @Test(arguments: ["edited", "deleted"])
  func whatChangesBetweenReadingAndTheLastByteIsNeverWholeOnTheServer(_ how: String) async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      app.onStep.value = { [phone = app.phone, onStep = app.onStep] step in
        guard step == "upload photo: before" else { return }
        onStep.value = { _ in }
        if how == "edited" { phone.edit(photo, "edited") } else { phone.purge(photo) }
      }
      try await app.run()
      #expect(cloud.of("anna").isEmpty && cloud.server.sent("/api/assets").isEmpty)
      #expect(try await app.attempts().allSatisfy { $0.error == (how == "edited" ? .changed : .gone) })
    }
  }

  @Test func otherBytesThanWereHashedAreNoticedWhileTheyAreSentAndUploadedAsWhatTheyAre() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC"), other = String(repeating: "x", count: bytes("a.HEIC").count)
      app.phone.change { $0.photos[photo]?.content = other }
      try await app.run()
      #expect(cloud.server.sent("/api/assets").isEmpty, "no server keeps a torn file")
      #expect(try await app.attempts().first?.changes == 1)
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.of("anna").map(\.sha1) == [sha1(other)])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func aPhotoThatKeepsChangingIsTriedLessAndLessOften() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      var waits: [Int64] = []
      for n in 0..<4 {
        app.phone.onLastByte { [phone = app.phone] _ in
          phone.onLastByte(nil)
          phone.edit(photo, "edit \(n)")
        }
        try await app.run()
        let attempt = try #require(try await app.attempts().first)
        waits.append(attempt.nextAt - attempt.failedAt)
        #expect(attempt.changes == n + 1)
        try await app.scan()
        #expect(try await app.run().uploaded == 0, "at whatever version it is")
        app.later(attempt.nextAt - app.install.wall.value)
      }
      #expect(waits == [5_000, 20_000, 80_000, 320_000])
      try await app.run()
      #expect(cloud.of("anna").map(\.sha1) == [sha1("edit 3")])
    }
  }

  @Test func aChecksumMismatchOfTheServersIsThePhotosChange() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"Checksum mismatch"}"#, 400) : nil }
      try await app.run()
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == .changed && attempt.changes == 1 && attempt.phase == .failed)
      #expect(try await app.status().reason == nil, "not the server's trouble")
    }
  }

  @Test func aPhotoDeletedWhileItIsSentStopsAndIsGoneFromThePlanOnceTheIndexSaysSo() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      app.phone.onLastByte { [phone = app.phone] read in if read == photo { phone.purge(photo) } }
      try await app.run()
      #expect(cloud.of("anna").map(\.name) == ["b.HEIC"])
      try await app.scan()
      app.later(Backoff.longest)
      let result = try await app.run()
      #expect(result.stop == .done && result.failed == 0)
      #expect(try await app.totals().total == 1)
    }
  }

  @Test func whatTheIndexDropsWhileItIsOnItsWayStopsAtOnce() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      await app.engine.start()
      let photo = try id(app, "a.HEIC"), open = Latch()
      app.phone.onOpen { [phone = app.phone, index = app.index] _, _, _ in
        guard !open.isOpen else { return }
        open.open()
        phone.delete(photo)
        await index.refresh()
        while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(5)) }
      }
      let result = try await app.run()
      #expect(open.isOpen && cloud.of("anna").isEmpty && result.uploaded == 0)
    }
  }

  @Test func aPhotoThatGivesNoBytesIsGivenUpAndDoesNotKeepTheOthersWaiting() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(["a.HEIC", "b.HEIC"], limits: limits) { app, cloud async throws in
      let photo = try id(app, "b.HEIC"), left = Events()
      app.phone.onOpen { read, _, _ in
        guard read == photo else { return }
        left.add("hangs")
        while !Task.isCancelled { try? await Task.sleep(for: .milliseconds(5)) }
        throw CancellationError()
      }
      let running = Task { try await app.run() }
      await eventually("it hangs", within: 30) { left.all == ["hangs"] }
      for _ in 0..<3 {
        await eventually("it is watched", within: 30) {
          app.clock.sleeping.contains { $0 <= .seconds(30) } || !cloud.uploads.isEmpty
        }
        app.clock.advance(.seconds(30))
        try await Task.sleep(for: .milliseconds(50))
      }
      let result = try await running.value
      #expect(cloud.uploads == ["a.HEIC"] && result.failed == 1)
      #expect(try await app.reason("b.HEIC") == .unreadable)
    }
  }

  /// Photos of many megabytes, so that they do not fit into the buffers on the way.
  private struct Large: Originals {
    let inner: any Originals
    static let blocks = 24, block = Data(count: 1 << 20)

    func photo(_ key: DeviceKey) async throws -> OriginalPhoto? {
      try await inner.photo(key).map { OriginalPhoto(photo: $0.photo, cloudId: $0.cloudId) }
    }

    func read(
      _ key: DeviceKey, _ part: OriginalPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
      take: @escaping @Sendable (Data) throws -> Void
    ) async throws {
      try await onThread { for _ in 0..<Self.blocks { try take(Self.block) } }
    }
  }

  @Test func aServerThatTakesNothingIsGivenUpAndAskedAboutLater() async throws {
    let cloud = try await Cloud(), taken = Events()
    let deaf = try await RawServer { connection, request in
      func answer(_ body: String) async {
        _ = await connection.write(
          Data(
            "HTTP/1.1 200 X\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: \(body.utf8.count)\r\n\r\n\(body)"
              .utf8))
      }
      if request.hasPrefix("POST /api/assets/bulk") {
        // The body may come apart from its head.
        var text = request
        while text.range(of: #"[0-9a-f]{40}"#, options: .regularExpression) == nil, let more = await connection.read() {
          text += String(decoding: more, as: UTF8.self)
        }
        let id = text.range(of: #"[0-9a-f]{40}"#, options: .regularExpression).map { String(text[$0]) } ?? ""
        await answer(#"{"results":[{"id":"\#(id)","action":"accept"}]}"#)
      } else if request.hasPrefix("POST /api/assets") {
        taken.add("upload")
        // It listens no more, and does not hang up.
        try? await Task.sleep(for: .seconds(20))
      } else if request.contains("/users/me") {
        await answer(#"{"id":"\#(Cloud.id("anna"))"}"#)
      } else if request.contains("/ping") {
        await answer(#"{"res":"pong"}"#)
      } else {
        await answer("{}")
      }
    }
    let app = try await App(Install(), cloud, originals: { Large(inner: $0) })
    try await app.signIn(at: deaf.endpoint)
    app.phone.add("a.HEIC")
    try await app.scan()
    let sha = sha1((0..<Large.blocks).reduce(Data()) { data, _ in data + Large.block })
    try await app.db.write { try $0.execute("UPDATE device_asset SET checksum = ?1", sha) }
    try await app.choose()
    let running = Task { try await app.run(RunBudget(uploads: 1)) }
    await eventually("it is sent", within: 30) {
      taken.all.count == 1 && app.engine.running.value.contains { $0.step == .sending }
    }
    for _ in 0..<40 where try await app.attempts().first?.error == nil {
      app.clock.advance(.seconds(30))
      try await Task.sleep(for: .milliseconds(100))
    }
    let attempt = try #require(try await app.attempts().first)
    #expect(attempt.error == .failed && attempt.phase != .failed, "the server may have it, for all anybody knows")
    running.cancel()
    _ = try? await running.value
    #expect(app.engine.running.value.isEmpty)
    await app.close()
    cloud.stop()
  }

  @Test func accessThatEndsWhileItIsSentStopsWithThatReason() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      app.phone.onOpen { [phone = app.phone] _, _, _ in
        phone.access(.denied)
        throw PhotoReadError.noAccess
      }
      let result = try await app.run()
      #expect(result.stop == .blocked(.noPhotoAccess))
      #expect(try await app.attempts().allSatisfy { $0.error == nil }, "no photo is blamed")
      #expect(cloud.uploads.isEmpty)
      app.phone.onOpen(nil)
      app.phone.access(.full)
      try await app.scan()
      #expect(try await app.run().uploaded == 2)
    }
  }

  @Test func twoPhotosWithTheSameBytesAreOneUpload() async throws {
    try await app { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC", "c.HEIC"] { app.phone.add(name, content: "same") }
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads.count == 1 && cloud.server.sent("/api/assets").count == 1)
      #expect(try await app.totals().backedUp == 3)
    }
  }

  @Test func anInheritedChecksumThatIsWrongIsCorrectedByWhatWasRead() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app, "a.HEIC")
      try await app.db.write {
        try $0.execute("UPDATE device_asset SET inherited = 1, checksum = ?2 WHERE id = ?1", photo, sha1("of another device"))
      }
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.of("anna").map(\.sha1) == [sha1(bytes("a.HEIC"))])
    }
  }

  @Test func anInheritedChecksumThatIsRightCountsAsReadOnceItWasSent() async throws {
    try await app(["a.HEIC"]) { app, _ async throws in
      let photo = try id(app, "a.HEIC")
      try await app.db.write { try $0.execute("UPDATE device_asset SET inherited = 1 WHERE id = ?1", photo) }
      try await app.run()
      let totals = try await app.totals()
      #expect((totals.backedUp, totals.inherited) == (1, 0))
    }
  }

  // The disk

  @Test func aFullDiskStopsEverythingBeforeAnythingIsSent() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run(RunBudget(uploads: 0))
      try await app.journal.limit(full: true)
      let result = try await app.run()
      #expect(result.stop == .blocked(.deviceFull))
      #expect(cloud.server.sent("/api/assets").isEmpty)
      #expect(try await app.status().reason == .deviceFull)
      try await app.journal.limit(full: false)
      #expect(try await app.run().uploaded == 1)
      #expect(try await app.status().reason == nil)
    }
  }

  @Test func aDiskThatIsFullByTheTimeTheServerHasItDoesNotLoseTheAnswer() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.after.value = { [journal = app.journal] request, reply in
        if request.path == "/api/assets" { try? await journal.limit(full: true) }
        return reply
      }
      let result = try await app.run()
      #expect(result.stop == .blocked(.deviceFull))
      #expect(try await app.totals().backedUp == 0)
      cloud.after.value = { $1 }
      try await app.journal.limit(full: false)
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"], "asked, and not sent again")
      #expect(try await app.totals().backedUp == 1)
    }
  }
}
