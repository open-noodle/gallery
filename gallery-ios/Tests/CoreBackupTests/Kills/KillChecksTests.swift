@testable import BackupKillHarness
import CoreModel
import Foundation
import Synchronization
import Testing

/// Each check of the kill tests fails on the state it is about, without a process: a whole, good end, broken one way at a time.
/// Runs with every `swift test` (no harness process, the fake server in this one).
@Suite(.serialized)
struct KillChecksTests {
  /// A run whose phone is all on the fake server, as it should be in the end, and the report of a life that agrees.
  private static func whole() async throws -> (KillRun, FakeKillBackend, Life.Report) {
    let backend = try await FakeKillBackend()
    let run = try await KillRun(backend, KillPlan(kills: [], seed: 7), root: URL.temporaryDirectory.appendingPathComponent("kill-checks"))
    let phone = try KillPhone.load(run.phone)
    let there = run.there.withLock { $0 }
    var ids: [String: RemoteId] = [:]
    for photo in phone.photos {
      for video in photo.hasVideo ? [true, false] : [false] {
        let content = try Data(contentsOf: KillPhone.bytes(run.phone, photo.number, video: video))
        let sha1 = hex(CoreBackupTests.sha1(content))
        if ids[sha1] != nil || there.contains(sha1) { continue }
        let name = video ? "IMG.MOV" : photo.name
        let asset = backend.cloud.store(run.user.name, "", name: name) { _ in }
        backend.cloud.change { state in
          state.assets[asset.id] = Cloud.Asset(id: asset.id, owner: run.user.name, sha1: CoreBackupTests.sha1(content), name: name, fields: [:])
          state.events.append(.uploaded(sha1, isCreated: true, name: name))
        }
        ids[sha1] = asset.id
      }
    }
    let truth = run.truth.withLock { $0 }
    for sums in truth.values {
      guard let video = sums.video, let still = ids[sums.sha1], let moves = ids[video] else { continue }
      backend.cloud.edit(still) { $0.video = moves }
      backend.cloud.edit(moves) { $0.visibility = "hidden" }
    }
    var report = Life.Report()
    report.photos = phone.photos.map { photo in
      let sums = truth[photo.id]
      return Life.Report.Photo(
        device: photo.id, name: photo.name, sha1: sums?.sha1, paired: sums?.video, copy: "untrashed", lacksVideo: false, standing: "backedUp")
    }
    (report.total, report.backedUp, report.signedIn) = (truth.count, truth.count, true)
    let app = run.home.appendingPathComponent("app")
    try FileManager.default.createDirectory(at: app, withIntermediateDirectories: true)
    for name in ["core.sqlite", "backup.sqlite"] { FileManager.default.createFile(atPath: app.appendingPathComponent(name).path, contents: nil) }
    return (run, backend, report)
  }

  private static func ends(_ change: (KillRun, FakeKillBackend, inout Life.Report) throws -> Void) async throws -> [String] {
    let (run, backend, good) = try await whole()
    defer {
      backend.stop()
      try? FileManager.default.removeItem(at: run.home)
    }
    var report = good
    try change(run, backend, &report)
    return try await run.endProblems(report, server: backend.assets(run.user), deaths: 0)
  }

  @Test func aWholeEndHasNoProblem() async throws {
    #expect(try await Self.ends { _, _, _ in } == [])
  }

  @Test(arguments: [
    "the server has", "no photo of the phone", "was created 2 times", "was sent 2 times", "was there and was sent",
    "is not that of its bytes", "is not that of its video", "is called backed up and the server lacks it", "its video is not attached",
    "the server lacks", "is waiting", "staging keeps", "journal:", "hashing:", "totals:", "core.sqlite",
  ])
  func eachCheckFails(_ problem: String) async throws {
    let found = try await Self.ends { run, backend, report in
      let cloud = backend.cloud, user = run.user.name, truth = run.truth.withLock { $0 }
      let plain = try #require(report.photos.firstIndex { $0.name == "IMG_0001.HEIC" })
      let live = try #require(report.photos.firstIndex { $0.paired != nil })
      let sha1 = try #require(report.photos[plain].sha1)
      let asset = try #require(cloud.of(user).first { hex($0.sha1) == sha1 })
      switch problem {
      case "the server has":
        cloud.change { state in
          state.assets[.number(999_999)] = Cloud.Asset(id: .number(999_999), owner: user, sha1: asset.sha1, name: "x", fields: [:])
          state.order.append(.number(999_999))
        }
      case "no photo of the phone": cloud.store(user, "a stranger")
      case "was created 2 times": cloud.change { $0.events.append(.uploaded(sha1, isCreated: true, name: "again")) }
      case "was sent 2 times": cloud.change { $0.events.append(.uploaded(sha1, isCreated: false, name: "again")) }
      case "was there and was sent":
        let there = try #require(run.there.withLock { $0.first })
        cloud.change { $0.events.append(.uploaded(there, isCreated: false, name: "again")) }
      case "is not that of its bytes": report.photos[plain] = Self.with(report.photos[plain], sha1: String(repeating: "0", count: 40))
      case "is not that of its video": report.photos[live] = Self.with(report.photos[live], paired: String(repeating: "0", count: 40))
      case "is called backed up and the server lacks it", "the server lacks": cloud.delete(asset.id)
      case "its video is not attached":
        let still = try #require(cloud.of(user).first { hex($0.sha1) == truth[report.photos[live].device]?.sha1 })
        cloud.edit(still.id) { $0.video = nil }
      case "is waiting": report.photos[plain] = Self.with(report.photos[plain], standing: "waiting")
      case "staging keeps": report.staged = ["left"]
      case "journal:": report.attempts = 1
      case "hashing:": report.hashFailed = 1
      case "totals:": report.waiting = 1
      case "core.sqlite": try Data("not a database".utf8).write(to: run.home.appendingPathComponent("app/core.sqlite"))
      default: Issue.record("no such check")
      }
    }
    #expect(found.contains { $0.contains(problem) }, "\(found)")
  }

  private static func with(
    _ photo: Life.Report.Photo, sha1: String? = nil, paired: String? = nil, standing: String? = nil
  ) -> Life.Report.Photo {
    Life.Report.Photo(
      device: photo.device, name: photo.name, sha1: sha1 ?? photo.sha1, paired: paired ?? photo.paired, copy: photo.copy,
      lacksVideo: photo.lacksVideo, standing: standing ?? photo.standing)
  }
}
