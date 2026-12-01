@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// What is sent, in which order, and what is written down when (4.5, 8.1, 8.7).
@Suite(.timeLimit(.minutes(2)))
struct UploadsTests {
  @Test func newPhotosAreUploadedTheNewestFirst() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(["a.HEIC", "b.HEIC", "c.HEIC"], limits: limits) { app, cloud async throws in
      let result = try await app.run()
      #expect(result.stop == .done && result.uploaded == 3 && result.failed == 0)
      #expect(cloud.uploads == ["c.HEIC", "b.HEIC", "a.HEIC"])
      #expect(try await app.totals().backedUp == 3)
      #expect(try await app.status().sentence == .backedUp(3, onlyPicked: false))
    }
  }

  @Test func aSecondRunHasNothingToDoAndAsksTheServerNothingAboutPhotos() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      cloud.forget()
      cloud.server.forget()
      #expect(try await app.run().uploaded == 0)
      #expect(cloud.events.isEmpty && !cloud.server.paths.contains { $0.hasPrefix("/api/assets") }, "\(cloud.server.paths)")
    }
  }

  @Test func theOrderOnDiskIsSendingTheBytesAcceptedAndThenTheRest() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.onStep.value = { [steps = app.steps, cloud] step in
        if step == "journal accept: before" { steps.add("server has \(cloud.uploads.count)") }
      }
      try await app.run()
      let steps = app.steps.all.filter {
        !$0.contains("device id") && !$0.contains("recover") && !$0.contains("prune") && !$0.contains("choose")
      }
      #expect(steps.prefix(13) == [
          "check: before", "check: after", "journal reading: before", "journal reading: after", "journal sending: before",
          "journal sending: after", "upload photo: before", "upload photo: after",
        "note: before", "journal accept: before", "server has 1", "journal accept: after", "journal follow-up done: before",
      ], "\(steps)")
    }
  }
}
