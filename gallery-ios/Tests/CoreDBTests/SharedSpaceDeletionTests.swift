import CoreModel
import Testing
@testable import CoreDB

struct SharedSpaceDeletionTests {
  @Test func deletingMergedTimelinePhotosTargetsEveryOwnedAssetAndNoOtherSpaceMember() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.space("family")
      try await w.member("family")
      try await w.photo("first copy", checksum: "first", inCloud: true)
      try await w.asset("first", checksum: "first")
      try await w.asset("second", checksum: "second")
      try await w.photo("second copy", checksum: "second")
      try await w.asset("theirs", owner: "peer", checksum: "third")
      try await w.photo("third copy", checksum: "third")
      try await w.inSpace("family", "first", "second", "theirs")

      let snapshot = try await w.snapshot()
      #expect(snapshot.count == 3)
      let rows = try await DatabaseViewerLibrary(w.db).rows(of: (0..<snapshot.count).map { snapshot.key($0) })
      #expect(rows.allSatisfy { $0.ref.isMerged })
      let photos = rows.map { ActionPhoto($0, viewer: w.id(w.viewer)) }
      let plan = try #require(DeletePlan(photos, trashEnabled: true))
      #expect(plan.kind == .trash)
      #expect(plan.remote.count == 2 && Set(plan.remote) == [w.id("first"), w.id("second")])
      #expect(plan.device.count == 3 && Set(plan.device) == [DeviceKey("first copy"), DeviceKey("second copy"), DeviceKey("third copy")])
    }
  }
}
