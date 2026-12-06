import CoreAPI
import CoreModel
@testable import CoreDB
import Foundation
import Testing

/// Search results that are here: their own rows with the timeline's tiles (search spec 6.3).
struct ResultRowsTests {
  func timelines(_ w: World) -> DatabaseTimelines { DatabaseTimelines(w.db, session: LiveValue(.active(w.session)), pace: Pace()) }

  /// Given synced photos, then each named result that may be shown is found with its row, tile, device copy and spaces; a
  /// locked, deleted, hidden or unknown one is not.
  @Test func resultsThatAreHereAreTheirRows() async throws {
    try await world { w in
      try await w.asset("plain", favorite: true)
      try await w.asset("copied", checksum: "same")
      try await w.photo("on the phone", checksum: "same")
      try await w.asset("in a space", owner: "partner")
      try await w.space("family", color: "pink")
      try await w.member("family")
      try await w.inSpace("family", "in a space")
      try await w.asset("in two", owner: "partner")
      try await w.space("friends", color: "blue")
      try await w.member("friends")
      try await w.inSpace("family", "in two")
      try await w.inSpace("friends", "in two")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("deleted", deleted: true)
      try await w.asset("motion part", visibility: "hidden")
      let names = ["plain", "copied", "in a space", "in two", "locked", "deleted", "motion part", "never synced"]
      let found = try await timelines(w).tiles(of: names.map { w.id($0) })
      #expect(Set(found.keys) == Set(["plain", "copied", "in a space", "in two"].map { w.id($0) }))
      let plain = try #require(found[w.id("plain")])
      #expect(plain.key == RowKey(low: try await w.rowKey("plain")))
      #expect(plain.flags.contains(.onServer) && plain.flags.contains(.favorite) && !plain.flags.contains(.onDevice))
      #expect(plain.flags.spaces == 0 && plain.shape == IndexSnapshot.Shape.encode(width: 4000, height: 3000))
      #expect(found[w.id("copied")]?.flags.contains(.onDevice) == true)
      #expect(found[w.id("in a space")]?.flags.spaces == 1 && found[w.id("in a space")]?.flags.spaceColor == .pink)
      #expect(found[w.id("in two")]?.flags.spaces == 2 && found[w.id("in two")]?.flags.spaceColor == nil)
    }
  }

  /// Given the same photos read in the timeline, then a result's tile is the one the timeline shows.
  @Test func theTileIsTheTimelines() async throws {
    try await world { w in
      try await w.asset("one", at: "2024-03-01T10:00:00Z", favorite: true, thumbHash: Data([1, 2, 3, 4, 5, 6]))
      let timeline = try await w.snapshot()
      let tile = try #require(try await timelines(w).tiles(of: [w.id("one")])[w.id("one")])
      #expect(timeline.key(0) == tile.key && timeline.flags[0] == tile.flags.rawValue && timeline.colors[0] == tile.color)
    }
  }
}
