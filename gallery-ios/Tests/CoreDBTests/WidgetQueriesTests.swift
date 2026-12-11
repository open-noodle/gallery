import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the home-screen widgets are made of (35): the viewer's own still photos in their timeline, favorites, an album's photos.
struct WidgetQueriesTests {
  private func names(_ w: World, _ rows: [WidgetPhotoRow]) -> [String] { rows.compactMap { $0.facts.ref.remote.map(w.name) }.sorted() }

  @Test func onlyTheViewersOwnStillPhotosInTheirTimeline() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.asset("loved", favorite: true)
      for visibility in ["locked", "hidden", "archive"] { try await w.asset(visibility, visibility: visibility) }
      try await w.asset("trashed", deleted: true)
      try await w.asset("video", type: "video")
      try await w.partner("peer")
      try await w.asset("partners", owner: "peer")
      try await w.space("s")
      try await w.member("s")
      try await w.asset("spaces", owner: "other")
      try await w.inSpace("s", "spaces")
      let widgets = DatabaseWidgetPhotos(w.db)
      #expect(names(w, try await widgets.random(.all, owner: w.id("viewer"), count: 50)) == ["loved", "mine"])
      #expect(names(w, try await widgets.random(.favorites, owner: w.id("viewer"), count: 50)) == ["loved"])
      #expect(try await widgets.random(.all, owner: w.id("viewer"), count: 1).count == 1)
    }
  }

  @Test func anAlbumShowsArchivedAndSharedPhotosButNeverLockedOrHidden() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.asset("archived", visibility: "archive")
      try await w.asset("theirs", owner: "other")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("hidden", visibility: "hidden")
      try await w.asset("trashed", deleted: true)
      try await w.asset("video", type: "video")
      try await w.asset("elsewhere")
      try await w.remoteAlbum("Trip", "mine", "archived", "theirs", "locked", "hidden", "trashed", "video")
      let widgets = DatabaseWidgetPhotos(w.db)
      #expect(names(w, try await widgets.random(.album(w.id("Trip")), owner: w.id("viewer"), count: 50)) == ["archived", "mine", "theirs"])
      #expect(try await widgets.albums().map(\.name) == ["Trip"])
    }
  }

  /// A recheck sees them as they are now; a locked photo is not even there.
  @Test func aRecheckSaysWhatEachIsNow() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b", visibility: "hidden")
      try await w.asset("c", deleted: true)
      try await w.asset("d", visibility: "locked")
      try await w.remoteAlbum("Trip", "a")
      let widgets = DatabaseWidgetPhotos(w.db)
      let rows = try await widgets.rows(["a", "b", "c", "d", "gone"].map(w.id))
      #expect(names(w, rows) == ["a", "b", "c"])
      #expect(rows.map(\.visibility) == ["timeline", "hidden", "timeline"] && rows.map(\.isTrashed) == [false, false, true])
      #expect(names(w, try await widgets.rows(["a", "b"].map(w.id), album: w.id("Trip"))) == ["a"])
    }
  }
}
