import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// timeline_repository_test.dart and album_stack_collapse: albums, spaces and albums in spaces.
struct CollectionTimelineTests {
  private func album(_ w: World, _ name: String = "album") -> AlbumTimeline { AlbumTimeline(viewer: w.session.account.userId, album: w.id(name)) }

  private func spaceAlbum(_ w: World, _ name: String = "album") -> SpaceAlbumTimeline {
    SpaceAlbumTimeline(viewer: w.session.account.userId, album: w.id(name))
  }

  // Albums

  @Test func anAlbumHasItsOwnPhotosInItsOwnOrder() async throws {
    try await world { w in
      try await w.asset("april", at: "2024-04-01T00:00:00Z")
      try await w.asset("june", owner: "peer", at: "2024-06-01T00:00:00Z")
      try await w.asset("may", at: "2024-05-01T00:00:00Z")
      try await w.asset("elsewhere")
      try await w.remoteAlbum("album", "april", "june", "may", "not synced")
      try await w.remoteAlbum("other", "elsewhere")
      #expect(try await w.photos(album(w)) == ["june", "may", "april"])
      try await w.remoteAlbum("album", order: "asc")
      #expect(try await w.photos(album(w)) == ["april", "may", "june"])
      #expect(try await w.snapshot(album(w)).sectionStarts == [0, 1, 2])
      #expect(try await w.photos(album(w, "gone")) == [])
    }
  }

  @Test func ofTheSameInstantTheOrderIsTheMainTimelinesOrItsReverse() async throws {
    try await world { w in
      for name in ["1", "2", "3"] { try await w.asset(name) }
      try await w.remoteAlbum("album", "1", "2", "3")
      let main = try await w.timeline()
      #expect(try await w.photos(album(w)) == main)
      try await w.remoteAlbum("album", order: "asc")
      #expect(try await w.photos(album(w)) == main.reversed())
    }
  }

  @Test func anAlbumShowsArchivedPhotosAndNeverTrashedLockedOrHiddenOnes() async throws {
    try await world { w in
      for visibility in ["timeline", "archive", "locked", "hidden"] { try await w.asset(visibility, visibility: visibility) }
      try await w.asset("trashed", deleted: true)
      try await w.remoteAlbum("album", "timeline", "archive", "locked", "hidden", "trashed")
      #expect(try await w.photos(album(w)).sorted() == ["archive", "timeline"])
      try await w.inAlbum("album", "timeline", "archive", "locked", "hidden", "trashed")
      #expect(try await w.photos(spaceAlbum(w)).sorted() == ["archive", "timeline"])
      try await w.inSpace("space", "timeline", "archive", "locked", "hidden", "trashed")
      #expect(try await w.photos(SpaceTimeline(space: w.id("space"))).sorted() == ["archive", "timeline"])
    }
  }

  @Test func aPhotoThatIsOnTheDeviceSaysSoOnceHoweverOftenItIsThere() async throws {
    try await world { w in
      try await w.asset("a", owner: "peer", checksum: "same")
      try await w.photo("copy 1", checksum: "same")
      try await w.photo("copy 2", checksum: "same")
      try await w.remoteAlbum("album", "a")
      try await w.inAlbum("album", "a")
      try await w.inSpace("space", "a")
      for snapshot in [
        try await w.snapshot(album(w)), try await w.snapshot(spaceAlbum(w)), try await w.snapshot(SpaceTimeline(space: w.id("space"))),
      ] { #expect(snapshot.flags.map(TileFlags.init) == [[.onServer, .onDevice]]) }
    }
  }

  // Stacks in albums: one photo per own stack, others' stay flat

  private func stacked(_ w: World, owner: String = "viewer", cover: String = "cover") async throws {
    try await w.asset("cover", owner: owner, at: "2024-01-01T03:00:00Z", stack: "s")
    try await w.asset("first", owner: owner, at: "2024-01-01T01:00:00Z", stack: "s")
    try await w.asset("second", owner: owner, at: "2024-01-01T02:00:00Z", stack: "s")
    try await w.stack("s", cover: cover, owner: owner)
  }

  @Test func anOwnStackShowsItsCoverOrWhileThatIsNotInTheAlbumItsOldest() async throws {
    try await world { w in
      try await stacked(w)
      try await w.remoteAlbum("all", "cover", "first", "second")
      try await w.remoteAlbum("without", "second", "first")
      try await w.remoteAlbum("one", "second")
      for (name, expected) in [("all", "cover"), ("without", "first"), ("one", "second")] {
        #expect(try await w.photos(album(w, name)) == [expected], "\(name)")
      }
      try await w.inAlbum("all", "cover", "first", "second")
      try await w.inAlbum("without", "second", "first")
      #expect(try await w.photos(spaceAlbum(w, "all")) == ["cover"])
      #expect(try await w.photos(spaceAlbum(w, "without")) == ["first"])
    }
  }

  @Test func whatDoesNotShowDoesNotStandForItsStack() async throws {
    try await world { w in
      try await stacked(w)
      try await w.remoteAlbum("album", "cover", "first", "second")
      try await w.asset("cover", at: "2024-01-01T03:00:00Z", deleted: true, stack: "s")
      #expect(try await w.photos(album(w)) == ["first"])
      try await w.asset("first", at: "2024-01-01T01:00:00Z", visibility: "locked", stack: "s")
      #expect(try await w.photos(album(w)) == ["second"])
    }
  }

  @Test func ofTheSameInstantTheSmallerIdStandsForTheStack() async throws {
    try await world { w in
      for name in ["a", "b", "c", "d"] { try await w.asset(name, stack: "s") }
      try await w.stack("s", cover: "never synced")
      try await w.remoteAlbum("album", "a", "b", "c", "d")
      let smallest = try #require(["a", "b", "c", "d"].min { w.id($0).description < w.id($1).description })
      #expect(try await w.photos(album(w)) == [smallest])
    }
  }

  @Test func anotherUsersStackStaysFlatAndSoDoesOneWhoseRowHasNotArrived() async throws {
    try await world { w in
      try await stacked(w, owner: "peer")
      try await w.remoteAlbum("album", "cover", "first", "second")
      try await w.inAlbum("album", "cover", "first", "second")
      #expect(try await w.photos(album(w)) == ["cover", "second", "first"])
      #expect(try await w.photos(spaceAlbum(w)) == ["cover", "second", "first"])
      try await w.db.write { try $0.delete(.stack, w.id("s")) }
      #expect(try await w.photos(album(w)) == ["cover", "second", "first"])
    }
  }

  // Spaces

  @Test func aSpaceHasWhatWasAddedToItItsLibrariesAndTheAlbumsItShowsEachPhotoOnce() async throws {
    try await world { w in
      try await w.asset("direct", owner: "peer", at: "2024-01-05T00:00:00Z")
      try await w.asset("scanned", owner: "peer", at: "2024-01-04T00:00:00Z", library: "library")
      try await w.asset("in album", owner: "peer", at: "2024-01-03T00:00:00Z")
      try await w.asset("in hidden album", owner: "peer", at: "2024-01-02T00:00:00Z")
      try await w.asset("on every path", at: "2024-01-01T00:00:00Z", library: "library")
      try await w.asset("elsewhere")
      try await w.inSpace("space", "direct", "on every path")
      try await w.inSpace("other", "elsewhere")
      try await w.linkLibrary("space", "library")
      try await w.linkAlbum("space", "shown")
      try await w.linkAlbum("space", "not shown", shown: false)
      try await w.linkAlbum("other", "others")
      try await w.inAlbum("shown", "in album", "on every path")
      try await w.inAlbum("not shown", "in hidden album")
      try await w.inAlbum("others", "elsewhere")
      let timeline = SpaceTimeline(space: w.id("space"))
      #expect(try await w.photos(timeline) == ["direct", "scanned", "in album", "on every path"])
      // Not a viewer's own hides, nor being a member: that is the server's business.
      try await w.member("space", shown: false)
      try await w.hide("space", "shown")
      #expect(try await w.photos(timeline).count == 4)
      // The album's own page has all of it.
      #expect(try await w.photos(spaceAlbum(w, "not shown")) == ["in hidden album"])
      try await w.db.write { try $0.delete(.sharedSpaceLibrary, w.id("space"), w.id("library")) }
      #expect(try await w.photos(timeline) == ["direct", "in album", "on every path"])
    }
  }

  @Test func aSpacesStackShowsThroughItsCoverAndFlatWhileThatIsMissing() async throws {
    try await world { w in
      try await stacked(w, owner: "peer")
      try await w.inSpace("space", "cover", "first", "second")
      #expect(try await w.photos(SpaceTimeline(space: w.id("space"))) == ["cover"])
      try await w.stack("s", cover: "never synced", owner: "peer")
      #expect(try await w.photos(SpaceTimeline(space: w.id("space"))) == ["cover", "second", "first"])
    }
  }

  // Albums of the device

  @Test func aDeviceAlbumShowsWhatIsInItWhateverWasChosen() async throws {
    try await world { w in
      try await w.album("Recents", kind: .library)
      try await w.album("Trip", .excluded)
      try await w.album("Family", kind: .shared)
      try await w.photo("newer", in: "Trip", at: "2024-01-02T00:00:00Z")
      try await w.photo("older", in: "Trip", at: "2024-01-01T00:00:00Z")
      try await w.photo("in none", at: "2024-01-03T00:00:00Z")
      try await w.photo("shared", in: "Family", shared: true)
      func photos(_ id: String) async throws -> [String] { try await w.photos(DeviceAlbumTimeline(viewer: w.id("viewer"), album: id)) }
      #expect(try await photos("Trip") == ["newer", "older"])
      #expect(try await photos("Recents") == ["in none", "newer", "older"])
      #expect(try await photos("Family") == ["shared"])
      #expect(try await photos("nothing") == [])
      #expect(try await w.photos(DeviceAlbumTimeline(viewer: nil, album: "Trip")) == ["newer", "older"])
    }
  }

  @Test func aDeviceAlbumShowsAndCountsABurstAsPhotosDoes() async throws {
    try await world { w in
      try await w.album("Recents", kind: .library)
      try await w.album("Trip")
      try await w.photo("cover", in: "Trip", at: "2024-01-01T00:00:00Z", burst: BurstPlace(id: "b", role: .cover))
      try await w.photo("frame", in: "Trip", at: "2024-01-02T00:00:00Z", burst: BurstPlace(id: "b", role: .rest))
      for id in ["Trip", "Recents"] {
        #expect(try await w.photos(DeviceAlbumTimeline(viewer: w.id("viewer"), album: id)) == ["cover"])
      }
      for try await albums in DeviceStore(w.db).albums(nil) {
        #expect(albums.map(\.count) == [1, 1] && albums.map(\.newest) == [DeviceKey("cover"), DeviceKey("cover")])
        break
      }
    }
  }

  @Test func inADeviceAlbumAPhotoTheServerHasIsThatRowAndTheSameBytesAreOnePhoto() async throws {
    try await world { w in
      try await w.album("Trip")
      try await w.asset("remote", checksum: "same")
      try await w.asset("trashed", checksum: "t", deleted: true)
      try await w.asset("peer's", owner: "peer", checksum: "p")
      try await w.asset("locked", checksum: "l", visibility: "locked")
      try await w.photo("copy 1", in: "Trip", checksum: "same")
      try await w.photo("copy 2", in: "Trip", checksum: "same")
      try await w.photo("in trash", in: "Trip", checksum: "t")
      try await w.photo("like a peer's", in: "Trip", checksum: "p")
      try await w.photo("locked on device", in: "Trip", checksum: "l")
      try await w.photo("elsewhere", checksum: "twice")
      try await w.photo("twice", in: "Trip", checksum: "twice")
      try await w.photo("twice again", in: "Trip", checksum: "twice")
      let snapshot = try await w.snapshot(DeviceAlbumTimeline(viewer: w.id("viewer"), album: "Trip"))
      let found = Dictionary(uniqueKeysWithValues: zip(try await w.names(snapshot), snapshot.flags.map(TileFlags.init)))
      #expect(found == ["remote": [.onServer, .onDevice], "in trash": .onDevice, "like a peer's": .onDevice, "twice again": .onDevice])
    }
  }

  // Watching and plans

  @Test func eachTimelineIsToldOfTheTablesItIsMadeOf() async throws {
    try await world { w in
      let spaces: Set<String> = [
        "shared_space", "shared_space_member", "shared_space_asset", "shared_space_album_asset", "shared_space_album_link",
        "shared_space_library",
      ]
      let expected: [(any DatabaseTimeline, Set<String>)] = [
        (album(w), spaces.union(["remote_album", "remote_album_asset", "remote_asset", "stack", "device_asset"])),
        (spaceAlbum(w), ["shared_space_album_asset", "remote_asset", "stack", "device_asset"]),
        (SpaceTimeline(space: w.id("s")), [
          "shared_space_asset", "shared_space_album_asset", "shared_space_album_link", "shared_space_library", "remote_asset", "stack",
          "device_asset",
        ]),
        (DeviceAlbumTimeline(viewer: nil, album: "a"), ["device_album", "device_album_asset", "device_asset", "remote_asset"]),
      ]
      for (timeline, tables) in expected {
        let reads = try await w.db.read { sql in try timeline.statements.reduce(into: Set()) { $0.formUnion(try sql.tables($1).reads) } }
        #expect(reads == tables, "\(timeline)")
      }
    }
  }

  @Test func eachLooksItsPhotosUp() async throws {
    try await world { w in
      for (sql, args) in [
        (AlbumTimeline.photos(descending: true), 2), (SpaceAlbumTimeline.photos, 2), (SpaceTimeline.photos, 1), (DeviceAlbumTimeline.photos, 2),
        (AlbumTimeline.badges[0], 2), (AlbumTimeline.badges[1], 2), (AlbumTimeline.badges[2], 2),
      ] {
        let plan = try await w.db.read {
          try $0.query("EXPLAIN QUERY PLAN " + sql, [(any Bindable)?](repeating: nil, count: args)) { $0.text(3) }
        }
        #expect(plan.filter { $0.hasPrefix("SCAN") && $0 != "SCAN reached" }.isEmpty, "\(plan)")
      }
    }
  }
}
