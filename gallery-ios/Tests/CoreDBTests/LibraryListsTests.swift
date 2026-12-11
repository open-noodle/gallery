import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The Library's lists (20.3), as `timeline.repository.dart` and Android's `ScopeTimelines.kt` have them. None shows a locked
/// photo; only favorites and videos show someone else's.
struct LibraryListsTests {
  private func list(_ w: World, _ list: LibraryList) async throws -> [String] {
    try await w.photos(LibraryListTimeline(list, viewer: w.id("viewer"), zone: w.zone))
  }

  private func seed(_ w: World) async throws {
    try await w.partner("pat")
    try await w.partner("quiet", inTimeline: false)
    try await w.space("trip")
    try await w.member("trip", shown: false)
    try await w.space("home")
    try await w.member("home")
    try await w.asset("mine", at: "2024-03-01T12:00:00Z", favorite: true)
    try await w.asset("mine-old", at: "2023-03-01T12:00:00Z")
    try await w.asset("archived", at: "2024-02-01T12:00:00Z", visibility: "archive", favorite: true)
    try await w.asset("locked", at: "2024-04-01T12:00:00Z", visibility: "locked", type: "video", favorite: true)
    try await w.asset("trashed", at: "2024-05-01T12:00:00Z", deleted: true, favorite: true)
    try await w.asset("trashed-archive", at: "2024-01-01T12:00:00Z", visibility: "archive", deleted: true)
    try await w.asset("trashed-locked", at: "2024-06-01T12:00:00Z", visibility: "locked", deleted: true)
    try await w.asset("clip", at: "2024-02-15T12:00:00Z", type: "video")
    try await w.asset("pats", owner: "pat", at: "2024-01-15T12:00:00Z", type: "video", favorite: true)
    try await w.asset("pats-archive", owner: "pat", at: "2024-01-14T12:00:00Z", visibility: "archive", favorite: true)
    try await w.asset("quiets", owner: "quiet", at: "2024-01-13T12:00:00Z", type: "video", favorite: true)
    try await w.asset("trips", owner: "stranger", at: "2024-01-12T12:00:00Z", type: "video", favorite: true)
    try await w.inSpace("trip", "trips")
    try await w.asset("homes", owner: "stranger", at: "2024-01-11T12:00:00Z", type: "video")
    try await w.inSpace("home", "homes")
    try await w.asset("strangers", owner: "stranger", at: "2024-01-10T12:00:00Z", type: "video", favorite: true)
  }

  @Test func favoritesAreTheViewersOwnFlagOnWhatTheyMaySeeArchivedTooNeverLockedOrTrashed() async throws {
    try await world { w in
      try await seed(w)
      // A space hidden from the timeline still leads here; a partner who stays out of it does not, nor an archived photo of one.
      #expect(try await list(w, .favorites) == ["mine", "archived", "pats", "trips"])
    }
  }

  @Test func videosAreWhatTheTimelineCouldShow() async throws {
    try await world { w in
      try await seed(w)
      #expect(try await list(w, .videos) == ["clip", "pats", "homes"])
    }
  }

  @Test func recentlyTakenAndArchiveAreTheViewersOwn() async throws {
    try await world { w in
      try await seed(w)
      #expect(try await list(w, .recentlyTaken) == ["mine", "clip", "mine-old"])
      #expect(try await list(w, .archive) == ["archived"])
    }
  }

  @Test func recentlyAddedGoesByTheUploadAndItsDay() async throws {
    try await world { w in
      try await w.asset("taken-late", at: "2024-06-01T12:00:00Z")
      try await w.put({
        var row = w.row("uploaded-late", at: "2020-01-01T12:00:00Z")
        row.uploadedAt = millis("2024-07-01T23:30:00Z")
        return row
      }())
      try await w.asset("archived", at: "2024-05-01T12:00:00Z", visibility: "archive")
      try await w.asset("theirs", owner: "stranger", at: "2024-08-01T12:00:00Z")
      try await w.asset("gone", at: "2024-09-01T12:00:00Z", deleted: true)
      let snapshot = try await w.snapshot(LibraryListTimeline(.recentlyAdded, viewer: w.id("viewer"), zone: w.zone))
      #expect(try await w.names(snapshot) == ["uploaded-late", "taken-late", "archived"])
      // 23:30 UTC is past midnight in Berlin: the day of the upload on this device's clock, not the day it was taken.
      #expect(snapshot.days[0] == day("2024-07-02"))
      #expect(snapshot.sectionStarts == [0, 1, 2])
    }
  }

  @Test func theTrashIsTheViewersLastTrashedFirstNeverLocked() async throws {
    try await world { w in
      try await seed(w)
      let snapshot = try await w.snapshot(LibraryListTimeline(.trash, viewer: w.id("viewer"), zone: w.zone))
      #expect(try await w.names(snapshot) == ["trashed", "trashed-archive"])
      #expect(snapshot.days == [day("2024-05-01"), day("2024-01-01")])
    }
  }

  @Test func aDayIsCountedOnTheZonesClock() {
    let berlin = TimeZone(identifier: "Europe/Berlin")!, utc = TimeZone(identifier: "UTC")!
    #expect(LibraryListTimeline.day(of: millis("2024-07-01T22:30:00Z"), berlin) == day("2024-07-02"))
    #expect(LibraryListTimeline.day(of: millis("2024-07-01T22:30:00Z"), utc) == day("2024-07-01"))
    #expect(LibraryListTimeline.day(of: millis("1969-12-31T23:00:00Z"), utc) == -1)
  }
}
