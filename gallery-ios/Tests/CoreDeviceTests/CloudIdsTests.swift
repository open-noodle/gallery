import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDevice

/// 7.4, which photos are asked about. The Flutter app's are in migrate_cloud_ids_test.dart.
struct CloudIdsTests {
  private func stored(_ r: Rig) async throws -> [String?] {
    try await r.db.read { try $0.query("SELECT cloud_id FROM device_asset ORDER BY created_at") { $0.textOrNil(0) } }
  }

  @Test func allOfThemInPiecesAndThoseThatAreKnownNotAgain() async throws {
    try await rig { r in
      for i in 1...7 { r.phone.cloudId(r.phone.add("\(i).jpg"), .known("a:\(i):c")) }
      try await r.scanned()
      _ = r.phone.asked()
      let ids = CloudIds(r.phone, r.store, page: 3)
      try await ids.resolve([])
      #expect(try await stored(r) == (1...7).map { "a:\($0):c" })
      #expect(r.phone.asked() == ["cloud ids 3", "cloud ids 3", "cloud ids 1"])
      try await ids.resolve([])
      try await CloudIds(r.phone, r.store, page: 3).resolve([])
      #expect(r.phone.asked() == [])
    }
  }

  @Test func whatTheServerKnowsOfThemIsTakenOverAtOnce() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      r.phone.cloudId(id, .known("a:1:c"))
      try await r.scanned()
      let created = try #require(try await r.row(id)).version.createdAt
      try await r.server(has: sha1("there"), "a:1:c", created)
      try await CloudIds(r.phone, r.store).resolve([])
      #expect(try await r.row(id)?.checksum == sha1("there"))
      #expect(try await r.row(id)?.isInherited == true)
    }
  }

  @Test func noneOfThemOnceItIsCancelled() async throws {
    try await rig { r in
      r.phone.cloudId(r.phone.add("1.jpg"), .known("a:1:c"))
      try await r.scanned()
      _ = r.phone.asked()
      let task = Task {
        withUnsafeCurrentTask { $0?.cancel() }
        try await CloudIds(r.phone, r.store).resolve([])
      }
      await #expect(throws: CancellationError.self) { try await task.value }
      #expect(r.phone.asked() == [])
    }
  }

  @Test func oneThatCannotBeAskedAboutIsAskedAboutLater() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      r.phone.cloudId(id, .known("a:1:c"))
      try await r.scanned()
      r.phone.onRead { _ in throw LibraryUnavailable("starting") }
      let ids = CloudIds(r.phone, r.store)
      await #expect(throws: LibraryUnavailable.self) { try await ids.resolve([]) }
      r.phone.onRead(nil)
      try await ids.resolve([])
      #expect(try await stored(r) == ["a:1:c"])
    }
  }

  /// A photo that could not be seen had no id to ask for.
  @Test func onlyPhotosThatCanBeSeenAreAskedAbout() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      r.phone.pick(id, false)
      r.phone.access(.limited)
      try await r.scanned()
      _ = r.phone.asked()
      try await CloudIds(r.phone, r.store).resolve([])
      #expect(r.phone.asked() == [])
    }
  }
}
