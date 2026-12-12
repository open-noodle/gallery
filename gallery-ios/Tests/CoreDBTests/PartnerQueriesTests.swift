import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// Partners as they were synced (27.1) and a partner's photos (27.3): `partner_service_test.dart` and the partner page's
/// `remoteAssets` of one owner.
struct PartnerQueriesTests {
  private func user(_ w: World, _ name: String, picture: Bool = false) async throws {
    try await w.upsert(.user, w.id(name), name, "\(name.lowercased())@test", picture, 7, "primary")
  }

  @Test func bothDirectionsByNameWithWhetherTheyAreInTheTimeline() async throws {
    try await world { w in
      for name in ["Ben", "ann", "Eve", "Zed"] { try await user(w, name, picture: name == "Eve") }
      // The viewer shares with Ben and ann; Eve and Zed share with the viewer, Eve into the timeline.
      try await w.upsert(.partner, w.id("viewer"), w.id("Ben"), false)
      try await w.upsert(.partner, w.id("viewer"), w.id("ann"), false)
      try await w.partner("Eve", inTimeline: true)
      try await w.partner("Zed", inTimeline: false)
      // Somebody else's partners are not the viewer's.
      try await w.upsert(.partner, w.id("Ben"), w.id("Eve"), true)
      // A partner whose user has not arrived yet waits for it.
      try await w.partner("unknown")
      let p = try await DatabasePartners(w.db).partners(of: w.id("viewer"))
      #expect(p.sharedWith.map(\.user.name) == ["ann", "Ben"])
      #expect(p.sharedBy.map(\.user.name) == ["Eve", "Zed"])
      #expect(p.sharedBy.map(\.inTimeline) == [true, false])
      #expect(p.sharedBy[0].user.hasPicture && !p.sharedBy[1].user.hasPicture)
      #expect(p.sharedBy[0].user.email == "eve@test" && p.sharedBy[0].user.id == w.id("Eve"))
    }
  }

  @Test func aPartnersPhotosAreTheirTimelineOnePerStackWhetherShownInTheViewersOrNot() async throws {
    try await world { w in
      try await w.partner("peer", inTimeline: false)
      try await w.asset("old", owner: "peer", at: "2024-01-01T00:00:00Z")
      try await w.asset("new", owner: "peer", at: "2024-06-01T00:00:00Z")
      try await w.asset("archived", owner: "peer", visibility: "archive")
      try await w.asset("locked", owner: "peer", visibility: "locked")
      try await w.asset("trashed", owner: "peer", deleted: true)
      try await w.asset("mine")
      try await w.asset("cover", owner: "peer", at: "2024-03-01T00:00:00Z", stack: "s")
      try await w.asset("under", owner: "peer", at: "2024-03-02T00:00:00Z", stack: "s")
      try await w.stack("s", cover: "cover", owner: "peer")
      #expect(try await w.photos(PartnerTimeline(partner: w.id("peer"))) == ["new", "cover", "old"])
      #expect(try await w.photos(PartnerTimeline(partner: w.id("nobody"))) == [])
      // The viewer's own timeline leaves them out while the partner is not shown there, which the switch (27.2) changes.
      #expect(try await w.timeline() == ["mine"])
      try await w.partner("peer", inTimeline: true)
      #expect(try await w.timeline().sorted() == ["cover", "mine", "new", "old"])
    }
  }
}
