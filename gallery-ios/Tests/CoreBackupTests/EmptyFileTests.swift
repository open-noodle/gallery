@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// A photo whose reading ends well and gives no bytes. The server refuses such a file ("File is empty"), and five refusals in a
/// row read as a server in trouble, so it is not sent: it is a photo that could not be read, which is looked at again later.
@Suite(.timeLimit(.minutes(2)))
struct EmptyFileTests {
  private func id(_ app: App, _ name: String) throws -> String { try #require(app.phone.visible().first { $0.name == name }).id }

  /// The library has it as it was, and gives no bytes of it: no change in the history, so it is the same version.
  private func empty(_ app: App, _ names: [String], video: Bool = false) throws {
    for name in names {
      let id = try id(app, name)
      app.phone.change { if video { $0.photos[id]?.video = "" } else { $0.photos[id]?.content = "" } }
    }
  }

  private func fill(_ app: App, _ name: String, _ content: String) throws {
    let id = try id(app, name)
    app.phone.change { $0.photos[id]?.content = content }
  }

  private static let broken = (0..<8).map { "empty\($0).HEIC" }
  private static let fine = ["a.HEIC", "b.HEIC", "c.HEIC"]

  /// The newest are uploaded first, so the empty ones are added last.
  @Test(arguments: [false, true])
  func moreThanFiveInARowDoNotStopTheBackup(_ hashedBefore: Bool) async throws {
    try await app(Self.fine) { app, cloud async throws in
      for name in Self.broken { app.phone.add(name, content: hashedBefore ? "was \(name)" : "") }
      try await app.scan()
      // Emptied after it was hashed; or hashed empty, as an earlier build of the app did.
      if hashedBefore { try empty(app, Self.broken) }
      let result = try await app.run()
      #expect(result.stop == .done)
      #expect(Set(cloud.uploads) == Set(Self.fine))
      #expect(!cloud.events.contains { if case .rejected = $0 { true } else { false } }, "nothing empty was sent")
      #expect(try await app.status().reason == nil)
      let standings = try await app.standings()
      #expect(Set(standings.keys) == Set(Self.broken))
      for name in Self.broken { #expect(try await app.reason(name) == .unreadable) }
      #expect(try await app.totals().backedUp == 3)
      let attempts = try await app.attempts()
      #expect(attempts.count == 8 && attempts.allSatisfy { $0.error == .unreadable && $0.nextAt > $0.failedAt })
    }
  }

  @Test func oneThatCanBeReadLaterIsUploaded() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.scan()
      try empty(app, ["a.HEIC"])
      try await app.run()
      let first = try #require(try await app.attempts().first)
      let requests = cloud.server.sent("/api/assets").count
      try await app.run()
      #expect(cloud.server.sent("/api/assets").count == requests, "not before its time")
      try fill(app, "a.HEIC", "bytes of a.HEIC")
      app.later(first.nextAt - app.install.wall.value)
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  /// Its checksum is that of no bytes, from a build that hashed it so. What can be read now is hashed again and goes.
  @Test func oneHashedAsEmptyIsHashedAgainAndUploaded() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try fill(app, "a.HEIC", "")
      try await app.scan()
      try fill(app, "a.HEIC", "the bytes")
      try await app.run()
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(cloud.of("anna").map(\.size) == [9])
    }
  }

  @Test func oneInICloudThatGivesNothingWaitsForICloud() async throws {
    try await app([]) { app, cloud async throws in
      app.phone.offload(app.phone.add("a.HEIC", content: ""))
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads.isEmpty && cloud.server.sent("/api/assets").isEmpty)
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == .cloud)
    }
  }

  /// As a missing video: the user is asked, and may let the photo go without it.
  @Test(arguments: [false, true])
  func anEmptyVideoOfALivePhotoNeverLosesThePhoto(_ isInCloud: Bool) async throws {
    try await app([]) { app, cloud async throws in
      let added = app.phone.add("live.HEIC", content: "still", video: isInCloud ? "" : "moves")
      if isInCloud { app.phone.offload(added) }
      try await app.scan()
      try empty(app, ["live.HEIC"], video: true)
      let result = try await app.run()
      #expect(result.stop == .done)
      #expect(cloud.uploads.isEmpty && cloud.server.sent("/api/assets").isEmpty, "nothing goes before the user chose")
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
      try await app.engine.withoutMotion([DeviceKey(added)])
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"])
      #expect(cloud.named("live.HEIC")?.video == nil)
    }
  }

  @Test func anEmptyPhotoIsNeverOfferedForDeletion() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.phone.add("empty.HEIC", content: "")
      try await app.scan()
      try await app.run()
      #expect(await app.sync.sync())
      let found = try #require(try await DatabaseFreeUp(app.db, app.sessions.state).scan(FreeUpRules(before: .max)))
      #expect(found.photos.map(\.name) == ["a.HEIC"] && found.notOnServer == 1)
    }
  }

  @Test func aServerThatRefusesEverythingIsStillLeftAlone() async throws {
    try await app((0..<20).map { "\($0).HEIC" }) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"no"}"#, 400) : nil }
      let result = try await app.run()
      #expect(result.stop == .blocked(.serverTrouble))
      #expect(cloud.server.sent("/api/assets").count < 12)
    }
  }
}
