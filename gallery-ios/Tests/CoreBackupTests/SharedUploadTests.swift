@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver
import Testing

/// What was shared into the app (31.1, 31.2) goes through the journal, the server's check and the rules of a manual upload.
@Suite(.timeLimit(.minutes(2)))
struct SharedUploadTests {
  private func inbox(_ app: App) -> ShareInbox { ShareInbox(app.install.folder.url.appendingPathComponent("group/Share")) }

  private func shared(_ app: App, joins: Bool = false) -> SharedUploads {
    SharedUploads(app.engine, inbox(app)) { _, _ in nil }
  }

  /// A hand-over of `files` (name, content), as the extension leaves it.
  @discardableResult
  private func handOver(
    _ app: App, _ files: [(String, String)], account: AccountKey? = nil, isSent: Bool = false
  ) throws -> ShareManifest {
    let inbox = inbox(app)
    let draft = try inbox.draft(account ?? app.account) { .max }
    for (name, content) in files {
      let source = app.install.folder.url.appendingPathComponent(UUID().uuidString)
      try Data(content.utf8).write(to: source)
      _ = try draft.add(
        source, name: name, kind: name.hasSuffix(".mov") ? .video : .image,
        fields: ShareForm.fields(deviceId: "device", date: Date(), isPairedVideo: false)
      )
    }
    return try draft.commit(isSent: isSent)
  }

  private func leftovers(_ app: App) -> [String] {
    (try? FileManager.default.contentsOfDirectory(atPath: inbox(app).root.path)) ?? []
  }

  private func accepted(_ app: App) async throws -> Set<String> {
    Set(try await app.journal.accepted(app.account).map { hex($0.sha1) })
  }

  @Test func whatWasSharedIsUploadedNotedInTheJournalAndNothingOfItStays() async throws {
    try await app { app, cloud async throws in
      try handOver(app, [("a.jpg", "shared a"), ("b.mov", "shared b")])
      let shared = shared(app)
      await shared.run()
      #expect(Set(cloud.uploads) == ["a.jpg", "b.mov"])
      #expect(try await accepted(app) == [app.sha1("shared a"), app.sha1("shared b")])
      #expect(leftovers(app).isEmpty)
      #expect(shared.uploads.value.map(\.state) == [.uploaded, .uploaded])
    }
  }

  @Test func takenUpTwiceAtOnceItIsUploadedOnce() async throws {
    try await app { app, cloud async throws in
      try handOver(app, [("a.jpg", "shared a")])
      let shared = shared(app)
      async let one: Void = shared.run()
      async let two: Void = shared.run()
      _ = await (one, two)
      // A second process, as after the app was started again.
      await self.shared(app).run()
      #expect(cloud.uploads == ["a.jpg"] && leftovers(app).isEmpty)
    }
  }

  @Test func aProcessThatEndedBetweenTheCopyAndTheUploadLeavesItForTheNext() async throws {
    try await app { app, cloud async throws in
      // The copy was committed and nothing more happened: the extension or the app ended.
      try handOver(app, [("a.jpg", "shared a")])
      #expect(cloud.uploads.isEmpty)
      await shared(app).run()
      #expect(cloud.uploads == ["a.jpg"] && leftovers(app).isEmpty)
    }
  }

  @Test func aProcessThatEndedAfterTheUploadButBeforeItWroteItDownDoesNotSendAgain() async throws {
    try await app { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a")])
      let inbox = inbox(app)
      // The server has it; the process ended before the hand-over said so.
      cloud.store("anna", "shared a", name: "a.jpg")
      #expect(inbox.end(manifest.id, manifest.items[0]) == nil)
      await shared(app).run()
      #expect(cloud.uploads.isEmpty && cloud.checks == [app.sha1("shared a")])
      #expect(try await accepted(app) == [app.sha1("shared a")] && leftovers(app).isEmpty)
    }
  }

  @Test func whatTheSystemSentIsTakenFromItsAnswerAndNotSentAgain() async throws {
    try await app { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a"), ("b.jpg", "shared b")], isSent: true)
      let id = "00000000-0000-0001-0000-0000000000aa"
      try inbox(app).write(ShareOutcome(code: 201, body: Data(#"{"id":"\#(id)","status":"created"}"#.utf8)), manifest.id, file: "0")
      // The system said nothing that counts about the other one: the app sends it.
      try inbox(app).write(ShareOutcome(code: nil, body: Data()), manifest.id, file: "1")
      await shared(app).run()
      #expect(cloud.uploads == ["b.jpg"])
      let journal = try await app.journal.accepted(app.account)
      #expect(journal.first { hex($0.sha1) == app.sha1("shared a") }?.id == RemoteId(id))
      #expect(leftovers(app).isEmpty)
    }
  }

  @Test func whatTheSystemStillSendsWaitsForIt() async throws {
    try await app { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a")], isSent: true)
      let shared = SharedUploads(app.engine, inbox(app)) { _, _ in
        StillSending()
      }
      await shared.run()
      #expect(cloud.uploads.isEmpty && leftovers(app) == [manifest.id])
      #expect(shared.uploads.value.map(\.state) == [.withTheSystem])
    }
  }

  @Test func whatTheServerRefusesFailsOnceAndNothingOfItStays() async throws {
    try await app { app, cloud async throws in
      try handOver(app, [("a.txt", "not a photo")])
      let shared = shared(app)
      await shared.run()
      #expect(cloud.uploads.isEmpty && leftovers(app).isEmpty)
      guard case .failed = shared.uploads.value.first?.state else { Issue.record("\(shared.uploads.value)"); return }
      await shared.run()
      #expect(cloud.events.filter { if case .rejected = $0 { true } else { false } }.count == 1)
    }
  }

  @Test func bytesThatChangedOnTheDiskAreNeverSent() async throws {
    // Stock Immich does not compare the bytes with the checksum it was told, so the app has to.
    try await app(isGallery: false) { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a")])
      let url = inbox(app).form(manifest.id, manifest.items[0])
      var form = try Data(contentsOf: url)
      form[Int(manifest.items[0].offset)] ^= 1
      try form.write(to: url)
      let shared = shared(app)
      await shared.run()
      #expect(cloud.uploads.isEmpty && cloud.of("anna").isEmpty && leftovers(app).isEmpty)
      guard case .failed = shared.uploads.value.first?.state else { Issue.record("\(shared.uploads.value)"); return }
    }
  }

  @Test func aConnectionThatDropsWhileItGoesLeavesItForLaterInsteadOfFailingIt() async throws {
    try await app { app, cloud async throws in
      // More than the body keeps in memory, so the reader is still writing when the line drops.
      let manifest = try handOver(app, [("a.jpg", String(repeating: "shared a ", count: 1 << 21))])
      cloud.server.cuts("/api/assets")
      let shared = shared(app)
      await shared.run()
      #expect(cloud.uploads.isEmpty && leftovers(app) == [manifest.id])
      #expect(inbox(app).end(manifest.id, manifest.items[0]) == nil)
      #expect(shared.uploads.value.map(\.state) == [.waiting])
      cloud.server.cuts("/api/assets", false)
      // The broken line counts the server as away until a probe hears it again: here it does.
      app.connection.reach?.answered()
      await shared.run()
      #expect(cloud.uploads == ["a.jpg"] && leftovers(app).isEmpty)
      #expect(shared.uploads.value.map(\.state) == [.uploaded])
    }
  }

  @Test func progressThatComesAfterTheEndDoesNotUndoIt() async throws {
    try await app { app, _ async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a"), ("b.jpg", "shared b")])
      let shared = shared(app)
      let (a, b) = (manifest.items[0], manifest.items[1])
      await shared.set(manifest.id, a, .uploaded)
      await shared.set(manifest.id, b, .failed("no"))
      await shared.set(manifest.id, a, .sending(sent: 3))
      await shared.set(manifest.id, b, .sending(sent: 3))
      #expect(shared.uploads.value.map(\.state) == [.uploaded, .failed("no")])
    }
  }

  @Test func readingWaitsForTheConnectionOnAThreadOfItsOwnNotOneOfTheTasks() async throws {
    try await app { app, _ async throws in
      let manifest = try handOver(app, [("a.jpg", String(repeating: "shared a ", count: 1 << 19))])
      let item = manifest.items[0], url = inbox(app).form(manifest.id, item)
      let sha1 = try #require(Data(hex: item.sha1))
      // Bodies nobody takes from: every reader waits for room. More of them than the tasks have threads.
      let bodies = (0..<(ProcessInfo.processInfo.activeProcessorCount * 2)).map { _ in
        UploadBody(length: item.formLength(manifest.boundary))
      }
      let readers = bodies.map { body in Task.detached { try await SharedUploads.feed(url, item, sha1, body) } }
      defer { bodies.forEach { $0.end() } }
      let ran = DispatchSemaphore(value: 0)
      Task.detached { ran.signal() }
      // Waited for on a thread of its own: if the readers held every thread of the tasks, nothing else would run.
      let isRunning = await withCheckedContinuation { done in
        DispatchQueue.global().async {
          let isRunning = ran.wait(timeout: .now() + 10) == .success
          if !isRunning { bodies.forEach { $0.end() } }
          done.resume(returning: isRunning)
        }
      }
      #expect(isRunning)
      bodies.forEach { $0.end() }
      for reader in readers { _ = try? await reader.value }
    }
  }

  @Test func whileTheServerCannotBeReachedItWaitsAndGoesLater() async throws {
    try await app { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a")])
      app.connection.link.update { $0?.state = .unreachable }
      let shared = shared(app)
      await shared.run()
      #expect(cloud.uploads.isEmpty && leftovers(app) == [manifest.id] && shared.reason.value == .serverUnreachable)
      app.connection.link.update { $0?.state = .reachable }
      await shared.run()
      #expect(cloud.uploads == ["a.jpg"] && leftovers(app).isEmpty && shared.reason.value == nil)
    }
  }

  @Test func anotherAccountsHandOverIsNeverSent() async throws {
    try await app { app, cloud async throws in
      try handOver(app, [("a.jpg", "shared a")], account: AccountKey(userId: Cloud.id("ben"), local: "there"))
      await shared(app).run()
      #expect(cloud.uploads.isEmpty && leftovers(app).isEmpty)
    }
  }

  @Test func signingOutLeavesNothingInTheGroupNeitherHandOversNorTheGrant() async throws {
    try await app { app, cloud async throws in
      try handOver(app, [("a.jpg", "shared a")])
      // One being copied right now goes too.
      _ = try inbox(app).draft(app.account) { .max }
      let grants = ShareGrants(file: app.install.folder.url.appendingPathComponent("group/share-grant.json"), vault: Vault())
      let grant = ShareGrant(
        account: app.account, generation: app.session.generation, endpoint: "https://x/api", server: "x", user: "anna",
        deviceId: "d", language: nil)
      try grants.write(grant, key: ShareKey(id: "k", secret: "s", headers: []))
      let shared = shared(app)
      try await app.sessions.signOut()
      // What the app's session end hook does (`App/Sharing.swift`).
      try grants.clear()
      await shared.clear()
      #expect(leftovers(app).isEmpty && grants.grant() == nil && grants.anyKey() == nil)
      await shared.run()
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func signedOutNothingGoesAndItWaits() async throws {
    try await app { app, cloud async throws in
      let manifest = try handOver(app, [("a.jpg", "shared a")])
      try await app.sessions.signOut()
      await shared(app).run()
      #expect(cloud.uploads.isEmpty && leftovers(app) == [manifest.id])
    }
  }
}

/// A session that the system still sends everything of.
private struct StillSending: ShareSession {
  func running() async -> Set<String> { Set((0..<ShareLimits.items).map { "\($0)" }) }
  func woken(_ done: @escaping @Sendable () -> Void) { done() }
  func release() {}
  func cancel() {}
}

private final class Vault: SecretVault, @unchecked Sendable {
  private var items: [String: Data] = [:]
  func read(_ name: String) throws -> Data? { items[name] }
  func write(_ name: String, _ value: Data) throws { items[name] = value }
  func delete(_ name: String) throws { items[name] = nil }
  func wipe() throws { items = [:] }
}
