import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

struct MainTimelineTests {
  private func headed(_ w: World) async throws -> [String] {
    let snapshot = try await w.snapshot()
    return zip(try await w.names(snapshot), snapshot.days).map { "\($0) \(Date(timeIntervalSince1970: Double($1) * 86_400).formatted(.iso8601.year().month().day()))" }
  }

  // mobile/test/infrastructure/repositories/merged_asset_drift_test.dart: headers and cells come from one read.

  @Test func assetsStayUnderTheirHeadersAndADeletedOneTakesItsEmptyHeaderAlong() async throws {
    try await world { w in
      try await w.asset("a", at: "2026-04-26T10:00:00Z")
      try await w.asset("b", at: "2026-04-26T12:00:00Z")
      try await w.asset("ghost", at: "2026-04-26T11:00:00Z", local: "2027-03-04T12:00:00Z")
      #expect(try await headed(w) == ["ghost 2027-03-04", "b 2026-04-26", "a 2026-04-26"])
      #expect(try await w.snapshot().sectionStarts == [0, 1])
      try await w.deleteAsset("ghost")
      #expect(try await headed(w) == ["b 2026-04-26", "a 2026-04-26"])
      #expect(try await w.snapshot().sectionStarts == [0])
    }
  }

  /// As Photos does: a burst is its cover and what was picked of it. The server's row of a frame is a photo like any other.
  @Test func theOtherFramesOfABurstDoNotShowOnTheirOwn() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("cover", at: "2026-04-26T10:00:00Z", burst: BurstPlace(id: "b", role: .cover))
      try await w.photo("picked", at: "2026-04-26T11:00:00Z", burst: BurstPlace(id: "b", role: .picked))
      try await w.photo("frame", at: "2026-04-26T12:00:00Z", burst: BurstPlace(id: "b", role: .rest))
      #expect(try await w.timeline() == ["picked", "cover"])
      // The same bytes, imported on their own, show.
      try await w.photo("import", at: "2026-04-26T13:00:00Z", checksum: "bytes of frame")
      #expect(try await w.timeline() == ["import", "picked", "cover"])
      try await w.asset("uploaded", at: "2026-04-26T12:00:00Z", checksum: "bytes of frame")
      #expect(try await w.timeline() == ["uploaded", "picked", "cover"])
      try await w.photo("frame", at: "2026-04-26T12:00:00Z", burst: BurstPlace(id: "b", role: .picked))
      try await w.photo("cover", at: "2026-04-26T10:00:00Z", burst: BurstPlace(id: "b", role: .rest))
      #expect(try await w.timeline() == ["uploaded", "picked"], "another cover")
    }
  }

  /// The nearest level shows each photo at its own shape: height over width comes with the timeline, from the index alone.
  @Test func eachPhotoComesWithItsShape() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("wide", at: "2026-04-26T12:00:00Z")
      try await w.asset("tall", at: "2026-04-26T11:00:00Z")
      try await w.asset("broken", at: "2026-04-26T09:00:00Z")
      try await w.photo("unknown", at: "2026-04-26T10:00:00Z")
      try await w.db.write { t in
        try t.execute("UPDATE remote_asset SET width = 4000, height = 3000 WHERE name = 'wide.jpg'")
        try t.execute("UPDATE remote_asset SET width = 2000, height = 3000 WHERE name = 'tall.jpg'")
        try t.execute("UPDATE remote_asset SET width = 0, height = 3000 WHERE name = 'broken.jpg'")
        try t.execute("UPDATE device_asset SET width = NULL WHERE id = 'unknown'")
      }
      let snapshot = try await w.snapshot()
      #expect(try await w.names(snapshot) == ["wide", "tall", "unknown", "broken"])
      #expect((0..<4).map { snapshot.shape($0) } == [0.75, 1.5, nil, nil])
      try await w.db.write { t in
        try t.execute("UPDATE remote_asset SET width = NULL, height = NULL")
        try t.execute("UPDATE device_asset SET width = NULL, height = NULL")
      }
      #expect(try await w.snapshot().shapes == nil, "none known: no list of them at all")
    }
  }

  @Test func assetsOfOneDayAreOrderedByInstantAsOnTheWeb() async throws {
    try await world { w in
      try await w.asset("shot late, taken early", at: "2026-07-24T01:00:00Z", local: "2026-07-24T22:00:00Z")
      try await w.asset("shot early, taken late", at: "2026-07-24T15:00:00Z", local: "2026-07-24T08:00:00Z")
      #expect(try await w.timeline() == ["shot early, taken late", "shot late, taken early"])
    }
  }

  @Test func devicePhotosAreAmongTheServersByTheDayTheyShowUnder() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("remote", at: "2024-04-26T03:00:00Z", local: "2024-04-26T10:00:00Z")
      try await w.asset("older", at: "2024-04-25T03:00:00Z", local: "2024-04-25T10:00:00Z")
      try await w.photo("device", at: "2024-04-26T12:00:00Z")
      try await w.photo("oldest", at: "2024-04-24T12:00:00Z")
      #expect(try await headed(w) == ["device 2024-04-26", "remote 2024-04-26", "older 2024-04-25", "oldest 2024-04-24"])
      #expect(try await w.snapshot().sectionStarts == [0, 2, 3])
    }
  }

  @Test func theDayWinsOverTheInstantSoEveryAssetIsUnderItsOwnMonth() async throws {
    try await world { w in
      try await w.asset("may", at: "2024-04-30T23:00:00Z", local: "2024-05-01T08:00:00Z")
      try await w.asset("april", at: "2024-05-01T01:00:00Z", local: "2024-04-30T20:00:00Z")
      #expect(try await headed(w) == ["may 2024-05-01", "april 2024-04-30"])
    }
  }

  @Test func ofTheSameInstantTheLastStoredComesFirstOnTheServerAndOnTheDeviceAlike() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("first")
      try await w.photo("second")
      try await w.asset("third")
      try await w.photo("fourth")
      #expect(try await w.timeline() == ["fourth", "third", "second", "first"])
    }
  }

  // Merging: timeline_temporal_scope_repository_test.dart, timeline_repository_test.dart

  @Test func aDevicePhotoNeverShowsBesideTheServersCopy() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.partner("partner")
      try await w.asset("mine", at: "2025-05-01T12:00:00Z")
      try await w.asset("partner's", owner: "partner", at: "2025-06-01T12:00:00Z")
      try await w.asset("duplicate", at: "2025-07-01T12:00:00Z", checksum: "same")
      try await w.photo("shown", at: "2025-04-01T12:00:00Z")
      try await w.photo("duplicate 1", checksum: "same")
      try await w.photo("duplicate 2", checksum: "same")
      #expect(try await w.timeline() == ["duplicate", "partner's", "mine", "shown"])
    }
  }

  @Test func aPartnersCopyStandsForTheDevicePhotoAnyoneElsesDoesNot() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.partner("partner")
      try await w.partner("shy partner", inTimeline: false)
      try await w.asset("partner's", owner: "partner", checksum: "p")
      try await w.asset("shy", owner: "shy partner", checksum: "s")
      try await w.asset("stranger's", owner: "stranger", checksum: "x")
      try await w.photo("same as partner's", checksum: "p")
      try await w.photo("same as shy", checksum: "s")
      try await w.photo("same as stranger's", checksum: "x")
      #expect(try await w.timeline().sorted() == ["partner's", "same as shy", "same as stranger's"])
    }
  }

  /// #1455: the same photo from the phone and from a space.
  @Test func aCopyInASpaceStandsForTheDevicePhotoWhereTheSpaceShowsIt() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.member("family")
      try await w.member("off", shown: false)
      for (name, visibility, deleted) in [("shown", "timeline", false), ("archived", "archive", false), ("trashed", "timeline", true)] {
        try await w.asset(name, owner: "stranger", checksum: name, visibility: visibility, deleted: deleted)
        try await w.inSpace("family", name)
        try await w.photo("photo \(name)", checksum: name)
      }
      try await w.asset("off", owner: "stranger", checksum: "off")
      try await w.inSpace("off", "off")
      try await w.photo("photo off", checksum: "off")
      #expect(try await w.timeline().sorted() == ["photo archived", "photo off", "photo trashed", "shown"])
      #expect(try await w.timeline(.personal).sorted() == ["photo archived", "photo off", "photo shown", "photo trashed"])
      #expect(try await w.timeline(.spaces) == ["shown"])
      try await w.member("family", shown: false)
      #expect(try await w.timeline().sorted() == ["photo archived", "photo off", "photo shown", "photo trashed"], "hiding the space brings it back")
    }
  }

  @Test func aCopyInASpacesAlbumStandsForTheDevicePhotoUntilThatAlbumIsHidden() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.member("family")
      try await w.linkAlbum("family", "trip")
      try await w.asset("shown", owner: "stranger", checksum: "shown")
      try await w.inAlbum("trip", "shown")
      try await w.photo("photo shown", checksum: "shown")
      #expect(try await w.timeline() == ["shown"])
      try await w.hide("family", "trip")
      #expect(try await w.timeline() == ["photo shown"])
    }
  }

  @Test func aCopyInAStackStandsForTheDevicePhotoOnlyAsItsCover() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.member("family")
      for name in ["cover", "under"] {
        try await w.asset(name, owner: "stranger", checksum: name, stack: "stack")
        try await w.inSpace("family", name)
        try await w.photo("photo \(name)", checksum: name)
      }
      try await w.stack("stack", cover: "cover", owner: "stranger")
      #expect(try await w.timeline().sorted() == ["cover", "photo under"])
    }
  }

  @Test func aPartnerOutsideTheTimelineDoesNotShow() async throws {
    try await world { w in
      try await w.partner("partner", inTimeline: false)
      try await w.asset("partner's", owner: "partner")
      try await w.asset("mine")
      #expect(try await w.timeline() == ["mine"])
      try await w.partner("partner")
      #expect(try await w.timeline().sorted() == ["mine", "partner's"])
    }
  }

  // Privacy rule: locked and the like are never shown, and still match.

  @Test func nothingButTheTimelineIsDisplayedAndEverythingMatches() async throws {
    try await world { w in
      try await w.selectRecents()
      for visibility in ["archive", "hidden", "locked"] {
        try await w.asset(visibility, visibility: visibility)
        try await w.photo("\(visibility) on device", checksum: "bytes of \(visibility)")
      }
      try await w.asset("trashed", deleted: true)
      try await w.photo("trashed on device", checksum: "bytes of trashed")
      try await w.asset("control")
      #expect(try await w.timeline() == ["control"])
      #expect(try await w.timeline(.personal) == ["control"])
    }
  }

  @Test func aLockedAssetShowsOnNoPathAndInNoView() async throws {
    try await world { w in
      try await w.partner("partner")
      try await w.member("space")
      try await w.linkAlbum("space", "album")
      try await w.linkLibrary("space", "library")
      for owner in ["viewer", "partner", "peer"] {
        for library in [nil, "library"] {
          let name = "\(owner) in \(library ?? "none")"
          try await w.asset(name, owner: owner, visibility: "locked", library: library)
          try await w.inSpace("space", name)
          try await w.inAlbum("album", name)
          try await w.asset("shown \(name)", owner: owner, library: library)
          try await w.inSpace("space", "shown \(name)")
        }
      }
      for view in LibraryView.allCases { #expect(try await w.timeline(view).allSatisfy { $0.hasPrefix("shown") }, "\(view)") }
      #expect(try await w.timeline().count == 6)
    }
  }

  // As in the Flutter app: a photo that is only on the device shows when it is selected for backup, in an album that is selected
  // and in none that is excluded. Recents holds every photo that is not shared.

  @Test func nothingOfTheDeviceShowsUntilAnAlbumIsSelected() async throws {
    try await world { w in
      try await w.album("Recents", kind: .library)
      try await w.album("Screenshots")
      try await w.asset("on the server")
      try await w.photo("photo")
      try await w.photo("screenshot", in: "Screenshots")
      for choice in [nil, AlbumSelection.none, .excluded] {
        try await w.album("Recents", choice, kind: .library)
        for view in [LibraryView.both, .personal] { #expect(try await w.timeline(view) == ["on the server"], "\(view), \(String(describing: choice))") }
      }
      #expect(try await w.timeline(of: nil) == [])
    }
  }

  @Test func onlyThePhotosOfSelectedAlbumsShow() async throws {
    try await world { w in
      try await w.album("Recents", kind: .library)
      try await w.album("Trip", .selected)
      try await w.album("Screenshots", AlbumSelection.none)
      try await w.photo("in no album")
      try await w.photo("trip", in: "Trip")
      try await w.photo("screenshot", in: "Screenshots")
      try await w.photo("screenshot of the trip", in: "Trip", "Screenshots")
      for view in [LibraryView.both, .personal] {
        #expect(try await w.timeline(view).sorted() == ["screenshot of the trip", "trip"], "\(view)")
      }
      try await w.album("Recents", .selected, kind: .library)
      #expect(try await w.timeline().count == 4)
    }
  }

  @Test func aPhotoInAnExcludedAlbumDoesNotShowWhateverElseItIsIn() async throws {
    try await world { w in
      try await w.album("Recents", .selected, kind: .library)
      try await w.album("Kept", .selected)
      try await w.album("Out", .excluded)
      try await w.album("Out too", .excluded)
      try await w.photo("in none")
      try await w.photo("in kept", in: "Kept")
      try await w.photo("in out", in: "Out")
      try await w.photo("in both", in: "Kept", "Out")
      try await w.photo("in three", in: "Out too", "Kept", "Out")
      #expect(try await w.timeline().sorted() == ["in kept", "in none"])
      try await w.album("Out", AlbumSelection.none)
      #expect(try await w.timeline().sorted() == ["in both", "in kept", "in none", "in out"])
    }
  }

  @Test func recentsCannotBeExcluded() async throws {
    try await world { w in
      try await w.album("Recents", .excluded, kind: .library)
      try await w.album("Kept", .selected)
      try await w.photo("photo", in: "Kept")
      #expect(try await w.timeline() == ["photo"])
    }
  }

  @Test func anICloudSharedAlbumShowsOnlyWhenSelected() async throws {
    try await world { w in
      try await w.album("Family", kind: .shared)
      try await w.album("Friends", kind: .shared)
      try await w.photo("family", in: "Family", shared: true)
      try await w.photo("friends", in: "Friends", shared: true)
      try await w.photo("in both", in: "Family", "Friends", shared: true)
      #expect(try await w.timeline() == [])
      #expect(try await w.timeline(of: nil) == [])
      try await w.album("Family", .selected, kind: .shared)
      #expect(try await w.timeline().sorted() == ["family", "in both"])
      try await w.album("Friends", .excluded, kind: .shared)
      #expect(try await w.timeline() == ["family"])
    }
  }

  @Test func choicesBelongToTheirAccountAndOutliveTheirAlbum() async throws {
    try await world { w in
      try await w.album("Trip", .selected)
      try await w.photo("photo", in: "Trip")
      #expect(try await w.timeline() == ["photo"])
      #expect(try await w.timeline(of: AccountKey(userId: w.session.account.userId, local: "another sign-in")) == [])
      try await w.db.write { try $0.deleteDeviceAlbum(id: "Trip") }
      #expect(try await w.timeline() == [])
      try await w.album("Trip")
      try await w.photo("photo", in: "Trip")
      #expect(try await w.timeline() == ["photo"])
    }
  }

  @Test func twoDevicePhotosWithTheSameBytesAreOneWhileOneOfThemShows() async throws {
    try await world { w in
      try await w.album("Out", .excluded)
      try await w.album("Family", kind: .shared)
      try await w.album("Recents", .selected, kind: .library)
      try await w.photo("not shown", in: "Out", checksum: "same")
      try await w.photo("not shown either", in: "Family", checksum: "same", shared: true)
      try await w.photo("original", checksum: "same")
      try await w.photo("copy", checksum: "same")
      try await w.photo("not hashed", checksum: .some(nil))
      try await w.photo("not hashed either", checksum: .some(nil))
      #expect(try await w.timeline().sorted() == ["not hashed", "not hashed either", "original"])
    }
  }

  /// The stored-first copy stands for the others only if it shows itself.
  @Test func aCopyInNoSelectedAlbumDoesNotHideTheOneThatIs() async throws {
    try await world { w in
      try await w.album("Trip", .selected)
      try await w.photo("not selected", checksum: "same")
      try await w.photo("selected", in: "Trip", checksum: "same")
      #expect(try await w.timeline() == ["selected"])
    }
  }

  @Test func anUnhashedPhotoTheServerHasShowsUntilItIsHashed() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("remote", checksum: "same")
      try await w.photo("device", checksum: .some(nil))
      #expect(try await w.timeline() == ["device", "remote"])
      try await w.setChecksum("device", "same")
      #expect(try await w.timeline() == ["remote"])
    }
  }

  @Test func aPhotoThatCannotBeReachedKeepsItsPlace() async throws {
    try await world { w in
      try await w.selectRecents()
      let row = try await w.photo("photo")
      try await w.db.write { try $0.markUnavailable(row) }
      #expect(try await w.timeline() == ["photo"])
    }
  }

  @Test func spacesOnlyHasNoDevicePhotos() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("device")
      try await w.member("space")
      try await w.asset("theirs", owner: "peer")
      try await w.inSpace("space", "theirs")
      #expect(try await w.timeline(.spaces) == ["theirs"])
    }
  }

  // Stacks

  @Test func aStackShowsThroughItsCoverAndFlatWhileTheStackOrTheCoverIsMissing() async throws {
    try await world { w in
      try await w.asset("cover", at: "2024-01-01T10:00:00Z", stack: "s")
      try await w.asset("second", at: "2024-01-01T09:00:00Z", stack: "s")
      #expect(try await w.timeline() == ["cover", "second"])
      try await w.stack("s", cover: "cover")
      #expect(try await w.timeline() == ["cover"])
      try await w.stack("s", cover: "never synced")
      #expect(try await w.timeline() == ["cover", "second"])
    }
  }

  // What tiles draw

  @Test func flagsSayWhatATileDraws() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("photo")
      try await w.asset("video", type: "video", duration: 1000)
      try await w.asset("motion", livePhoto: "movie", duration: 1000)
      try await w.asset("gif", duration: 1000)
      try await w.asset("not a gif", duration: 0)
      try await w.asset("favorite", favorite: true)
      try await w.put(w.row("edited", edited: true))
      var starred = w.row("starred")
      starred.isAiStarred = true
      try await w.put(starred)
      try await w.asset("stacked", stack: "s")
      try await w.asset("merged", checksum: "m")
      try await w.photo("copy", checksum: "m")
      try await w.photo("device")
      try await w.photo("device video", type: .video, style: .video)
      try await w.photo("device motion", style: .livePhoto)
      try await w.photo("device gif", style: .imageAnimated)
      let favorite = w.photoRow("device favorite", favorite: true)
      _ = try await w.db.write { try $0.putDeviceAsset(favorite, zone: w.zone) }
      let snapshot = try await w.snapshot()
      let found = Dictionary(uniqueKeysWithValues: zip(try await w.names(snapshot), snapshot.flags.map(TileFlags.init)))
      #expect(found == [
        "photo": .onServer, "video": [.onServer, .video], "motion": [.onServer, .motion], "gif": [.onServer, .gif], "not a gif": .onServer,
        "favorite": [.onServer, .favorite], "edited": [.onServer, .edited], "starred": [.onServer, .aiStar], "stacked": [.onServer, .stack],
        "merged": [.onServer, .onDevice], "device": .onDevice, "device video": [.onDevice, .video],
        "device motion": [.onDevice, .motion], "device gif": [.onDevice, .gif], "device favorite": [.onDevice, .favorite],
      ])
    }
  }

  @Test func aPhotoInAnExcludedAlbumStillMakesItsServerRowOneThatIsOnTheDevice() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("merged", checksum: "m")
      try await w.album("Out", .excluded)
      try await w.photo("copy", in: "Out", checksum: "m")
      #expect(try await w.snapshot().flags.map(TileFlags.init) == [[.onServer, .onDevice]])
    }
  }

  @Test func theColorIsTheThumbhashsAverageAnd0WithoutOne() async throws {
    try await world { w in
      let hash = Data(base64Encoded: "1QcSHQRnh493V4dIh4eXh1h4kJUI")!
      try await w.asset("colored", at: "2024-01-02T12:00:00Z", thumbHash: hash)
      try await w.asset("plain")
      #expect(try await w.snapshot().colors == [0xFF56_5258, 0])
    }
  }

  @Test func daysOfAllYearsFitATile() async throws {
    try await world { w in
      try await w.asset("first", at: "2024-01-01T00:00:00Z", local: "0001-01-01T00:00:00Z")
      try await w.asset("old", at: "2024-01-01T00:00:00Z", local: "1969-12-31T23:59:59Z")
      try await w.asset("last", at: "2024-01-01T00:00:00Z", local: "9999-12-31T00:00:00Z")
      #expect(try await w.snapshot().days == [2_932_896, -1, -719_162])
      #expect(try await w.snapshot().flags.allSatisfy { $0 == TileFlags.onServer.rawValue })
    }
  }

  // Incremental

  @Test func aFavoritePatchesACopyAndSharesTheRest() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("a")
      try await w.asset("b")
      try await w.space("space", color: "red")
      try await w.member("space")
      try await w.inSpace("space", "a")
      try await w.photo("copy of a", checksum: "bytes of a")
      let before = try await w.snapshot()
      let version = w.db.version
      try await w.db.write { try $0.setFavorite(w.id("a"), true) }
      let changes = w.db.changes(since: version)
      #expect(changes.tables == ["remote_asset"])
      let rows = try #require(changes.retiled)
      #expect(rows == [before.keysLow[1]])
      let timeline = MainTimeline(account: w.session.account)
      let patched = try await w.db.read { try timeline.retiled($0, before, rows: rows, version: 2) }
      let after = try #require(patched)
      // What is known about the device and the spaces is kept.
      let badge = TileFlags(spaces: 1, color: .red)
      #expect(after.tile(1) == badge.union([.onServer, .onDevice, .favorite]))
      #expect(before.tile(1) == badge.union([.onServer, .onDevice]))
      #expect(after.version == 2)
      let built = try await w.snapshot()
      #expect(after.flags == built.flags && after.colors == built.colors && after.keysLow == built.keysLow)
      try await w.deleteAsset("a")
      #expect(try await w.db.read { try timeline.retiled($0, before, rows: rows, version: 3) } == nil)
    }
  }

  @Test func onlyAChangeOfTilesIsAPatch() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      func retiled(_ write: () async throws -> Void) async throws -> Set<Int64>? {
        let version = w.db.version
        try await write()
        #expect(w.db.version > version)
        return w.db.changes(since: version).retiled
      }
      let a = try await w.rowKey("a")
      #expect(try await retiled { try await w.asset("a", favorite: true) } == [a])
      #expect(try await retiled { try await w.asset("a", thumbHash: Data(repeating: 7, count: 25)) } == [a])
      #expect(try await retiled { try await w.asset("a", duration: 5) } == [a])
      #expect(try await retiled { try await w.asset("c") } == nil)
      #expect(try await retiled { try await w.asset("a", visibility: "archive") } == nil)
      #expect(try await retiled { try await w.asset("a", at: "2024-01-02T12:00:00Z") } == nil)
      #expect(try await retiled { try await w.asset("a", local: "2024-01-02T12:00:00Z") } == nil)
      #expect(try await retiled { try await w.asset("a", deleted: true) } == nil)
      #expect(try await retiled { try await w.asset("a", stack: "s") } == nil)
      #expect(try await retiled { try await w.asset("a", checksum: "other") } == nil)
      #expect(try await retiled { try await w.asset("a", library: "library") } == nil)
      #expect(try await retiled { try await w.deleteAsset("b") } == nil)
      #expect(try await retiled { try await w.db.write { try $0.execute("UPDATE remote_asset SET visibility = 'timeline'") } } == nil)
      // Another table's change is nobody's retile, and says so by not being about assets.
      let version = w.db.version
      try await w.member("space")
      #expect(w.db.changes(since: version).tables == ["shared_space_member"])
      #expect(try await retiled { try await w.asset("c", favorite: true) } != nil)
      // Too many to look up one by one.
      for i in 0..<600 { try await w.asset("many \(i)") }
      let many = (0..<600).map { w.row("many \($0)", favorite: true) }
      #expect(try await retiled { try await w.db.write { try $0.upsertAssets(many, viewer: w.id("viewer"), now: 0, zone: w.zone) } } == nil)
    }
  }

  @Test func daysAreTakenAgainWhenTheZoneChangesForPhotosThatHaveOnlyAnInstant() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.db.write { try $0.refreshDays(zone: w.zone) }
      try await w.asset("instant", at: "2024-01-01T23:30:00Z", local: .some(nil))
      try await w.asset("wall clock", at: "2024-01-01T23:30:00Z", local: "2024-01-03T01:30:00Z")
      try await w.photo("device", at: "2024-01-01T23:30:00Z")
      #expect(try await headed(w).sorted() == ["device 2024-01-02", "instant 2024-01-02", "wall clock 2024-01-03"])
      let newYork = TimeZone(identifier: "America/New_York")!
      try await w.db.write { try $0.refreshDays(zone: newYork) }
      #expect(try await headed(w).sorted() == ["device 2024-01-01", "instant 2024-01-01", "wall clock 2024-01-03"])
      #expect(try await w.texts("SELECT zone FROM device_state") == ["America/New_York"])
      let version = w.db.version
      try await w.db.write { try $0.refreshDays(zone: newYork) }
      #expect(w.db.version == version)
    }
  }

  @Test func aSnapshotFindsItsPhotos() async throws {
    try await world { w in
      #expect(try await w.snapshot().count == 0)
      #expect(try await w.snapshot().sectionStarts == [])
      for i in 1...5 { try await w.asset("\(i)") }
      let snapshot = try await w.snapshot()
      for i in 0..<5 { #expect(snapshot.position(of: snapshot.key(i)) == i) }
      #expect(snapshot.position(of: RowKey(low: 999)) == nil)
      #expect(snapshot.position(of: RowKey(high: 1, low: snapshot.keysLow[0])) == nil)
    }
  }
}
