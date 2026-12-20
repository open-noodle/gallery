import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// mobile/test/gallery/shared_space_timeline_drift_test.dart, case by case.
struct SpaceTimelineTests {
  @Test func aSpaceAssetShowsToAMemberWhoOwnsNothing() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.member("space")
      try await w.inSpace("space", "theirs")
      #expect(try await w.timeline() == ["theirs"])
    }
  }

  @Test func aMembersStackShowsThroughItsCoverAndFlatWhileTheCoverIsNotHere() async throws {
    try await world { w in
      try await w.asset("edit", owner: "owner", at: "2024-01-01T12:00:01Z", stack: "stack")
      try await w.asset("original", owner: "owner", stack: "stack")
      try await w.member("space")
      try await w.inSpace("space", "edit", "original")
      // No stack row yet.
      #expect(try await w.timeline() == ["edit", "original"])
      try await w.stack("stack", cover: "edit", owner: "owner")
      #expect(try await w.timeline() == ["edit"])
      try await w.deleteAsset("edit")
      #expect(try await w.timeline() == ["original"])
    }
  }

  @Test func anAssetOfALibraryLinkedToASpaceShows() async throws {
    try await world { w in
      try await w.asset("scanned", owner: "owner", library: "library")
      try await w.member("space")
      try await w.linkLibrary("space", "library")
      #expect(try await w.timeline() == ["scanned"])
    }
  }

  @Test func aSpaceHiddenByItsMemberDoesNotShow() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.asset("control", owner: "owner")
      try await w.member("hidden", shown: false)
      try await w.member("shown")
      try await w.inSpace("hidden", "theirs")
      try await w.inSpace("shown", "control")
      #expect(try await w.timeline() == ["control"])
    }
  }

  @Test func aSpaceTheViewerIsNoMemberOfDoesNotShow() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.asset("mine")
      try await w.member("space", user: "owner")
      try await w.inSpace("space", "theirs")
      #expect(try await w.timeline() == ["mine"])
    }
  }

  @Test func aPartnersSpacesAreNotTheViewers() async throws {
    try await world { w in
      try await w.partner("partner")
      try await w.asset("partner's", owner: "partner")
      try await w.asset("in partner's space", owner: "owner")
      try await w.member("space", user: "partner")
      try await w.inSpace("space", "in partner's space")
      #expect(try await w.timeline() == ["partner's"])
    }
  }

  @Test func anAssetThatIsOwnedAndSharedShowsOnce() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.member("space")
      try await w.inSpace("space", "mine")
      #expect(try await w.timeline() == ["mine"])
    }
  }

  @Test func theSpacePredicatesLookAssetsUpAndNeverScanALinkTable() async throws {
    try await world { w in
      func plan(_ sql: String) async throws -> [String] {
        let args = [(any Bindable)?](repeating: nil, count: sql.contains("?2") ? 2 : sql.contains("?1") ? 1 : 0)
        return try await w.db.read { try $0.query("EXPLAIN QUERY PLAN " + sql, args) { $0.text(3) } }
      }
      for (sql, first) in [
        (MainTimeline.remote, "SCAN r USING INDEX remote_asset_timeline"),
        (MainTimeline.directPaths, "SCAN sa USING COVERING INDEX shared_space_asset_asset"),
        (MainTimeline.albumPaths, "SCAN aa USING COVERING INDEX shared_space_album_asset_asset"),
        (MainTimeline.libraryPaths, "SCAN sl USING COVERING INDEX shared_space_library_library"),
      ] {
        let steps = try await plan(sql)
        #expect(steps.first == first)
        // Everything after the index the rows come from is a lookup, and nothing is sorted.
        #expect(steps.dropFirst().filter { $0.hasPrefix("SCAN") || $0.contains("TEMP B-TREE") }.isEmpty, "\(steps)")
      }
      for sql in [MainTimeline.directPaths, MainTimeline.albumPaths] {
        let last = try await plan(sql).last { $0.hasPrefix("SEARCH r") }
        #expect(last?.contains("COVERING INDEX sqlite_autoindex_remote_asset_1 (id=?)") == true)
      }
      #expect(try await plan(MainTimeline.libraryPaths).contains("SEARCH r USING COVERING INDEX remote_asset_library (library_id=?)"))
      #expect(try await plan(MainTimeline.device) == ["SCAN d USING INDEX device_asset_timeline"])
      // Covering all the same, though the plan does not say so of an index on a generated column: no column of the table is read.
      for (sql, table) in [(MainTimeline.remote, "remote_asset"), (MainTimeline.device, "device_asset")] {
        let args = [(any Bindable)?](repeating: nil, count: sql.contains("?1") ? 1 : 0)
        let program = try await w.db.read { try $0.query("EXPLAIN " + sql, args) { (code: $0.text(1), p1: $0.int(2), p2: $0.int(3), p3: $0.int(4)) } }
        let root = try await w.long("SELECT rootpage FROM sqlite_schema WHERE name = ?1", table)
        let cursors = program.filter { $0.code == "OpenRead" && $0.p2 == Int(root) }.map(\.p1)
        #expect(!cursors.isEmpty)
        // The stack's cover is looked up in another index, by another cursor.
        #expect(!program.contains { $0.code == "Column" && $0.p1 == cursors[0] }, "\(table)")
      }
      #expect(try await plan(MainTimeline.copies).first?.hasPrefix("SEARCH d USING COVERING INDEX device_asset_checksum") == true)
      // Only the albums that were chosen are walked.
      for sql in [MainTimeline.excludedRows, MainTimeline.selectedRows] {
        let steps = try await plan(sql)
        #expect(steps.allSatisfy { $0.hasPrefix("SEARCH") } && steps.last?.contains("PRIMARY KEY (album_key=?)") == true, "\(steps)")
      }
    }
  }

  @Test func togglingTheSpaceForTheViewerIsAnnouncedToWhoeverWatches() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.member("space")
      try await w.inSpace("space", "theirs")
      let watcher = Watcher(w)
      #expect(try await watcher.next() == ["theirs"])
      try await w.member("space", shown: false)
      #expect(try await watcher.next() == [])
    }
  }

  @Test func theRowOfASpaceAssetIsTheAssetsOwn() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.member("space")
      try await w.inSpace("space", "theirs")
      #expect(try await w.snapshot().key(0) == RowKey(low: w.rowKey("theirs")))
    }
  }

  @Test func withoutALocalTimeTheDayIsThatOfTheInstantInTheViewersZone() async throws {
    try await world { w in
      try await w.asset("late", at: "2024-01-01T23:30:00Z", local: .some(nil))
      try await w.asset("early", at: "2024-01-01T12:00:00Z", local: .some(nil))
      #expect(try await w.timeline() == ["late", "early"])
      #expect(try await w.snapshot().days == [day("2024-01-02"), day("2024-01-01")])
    }
  }

  // Albums linked into a space (M4)

  private func linkedAlbum(_ w: World, memberShown: Bool = true, linkShown: Bool = true) async throws {
    try await w.asset("theirs", owner: "owner")
    try await w.member("space", shown: memberShown)
    try await w.linkAlbum("space", "album", shown: linkShown)
    try await w.inAlbum("album", "theirs")
  }

  @Test func anAssetOfALinkedAlbumShowsWhateverTheLinksOwnFlagSays() async throws {
    for shown in [true, false] {
      try await world { w in
        try await linkedAlbum(w, linkShown: shown)
        #expect(try await w.timeline() == ["theirs"])
      }
    }
  }

  @Test func anAssetOfALinkedAlbumDoesNotShowWhenTheMemberHidTheSpace() async throws {
    try await world { w in
      try await linkedAlbum(w, memberShown: false)
      try await w.asset("mine")
      #expect(try await w.timeline() == ["mine"])
    }
  }

  @Test func anAssetOfAnAlbumLinkedToASpaceTheViewerIsNotInDoesNotShow() async throws {
    try await world { w in
      try await w.asset("theirs", owner: "owner")
      try await w.asset("mine")
      try await w.member("space", user: "owner")
      try await w.linkAlbum("space", "album")
      try await w.inAlbum("album", "theirs")
      #expect(try await w.timeline() == ["mine"])
    }
  }

  @Test func togglingTheLinksFlagIsAnnouncedAndChangesNothing() async throws {
    try await world { w in
      try await linkedAlbum(w)
      let watcher = Watcher(w)
      #expect(try await watcher.next() == ["theirs"])
      try await w.linkAlbum("space", "album", shown: false)
      #expect(try await watcher.next() == ["theirs"])
    }
  }

  @Test func hidingTheAlbumForOneselfIsAnnouncedAndHidesIt() async throws {
    try await world { w in
      try await linkedAlbum(w)
      let watcher = Watcher(w)
      #expect(try await watcher.next() == ["theirs"])
      try await w.hide("space", "album")
      #expect(try await watcher.next() == [])
    }
  }

  // #1041: an asset of the viewer disappears only when every path it has into a space is one the viewer hid.

  private func hiddenAlbum(_ w: World) async throws {
    try await w.asset("mine")
    try await w.member("s")
    try await w.linkAlbum("s", "x")
    try await w.inAlbum("x", "mine")
    try await w.hide("s", "x")
  }

  private func hiddenSpace(_ w: World) async throws {
    try await w.asset("mine")
    try await w.member("s", shown: false)
    try await w.inSpace("s", "mine")
  }

  private func shows(_ w: World, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    #expect(try await w.timeline() == ["mine"], sourceLocation: sourceLocation)
  }

  /// With a control, or an empty result would prove nothing.
  private func absent(_ w: World, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    try await w.asset("control")
    #expect(try await w.timeline() == ["control"], sourceLocation: sourceLocation)
  }

  @Test func s1InNoSpace() async throws {
    try await world { w in
      try await w.asset("mine")
      try await shows(w)
    }
  }

  @Test func s2OnlyInAnAlbumIHid() async throws {
    try await world { w in
      try await hiddenAlbum(w)
      try await absent(w)
    }
  }

  @Test func s3AlsoInAVisibleAlbum() async throws {
    try await world { w in
      try await hiddenAlbum(w)
      try await w.linkAlbum("s", "y")
      try await w.inAlbum("y", "mine")
      try await shows(w)
    }
  }

  @Test func s4AlsoInTheSpaceDirectly() async throws {
    try await world { w in
      try await hiddenAlbum(w)
      try await w.inSpace("s", "mine")
      try await shows(w)
    }
  }

  @Test func s5OnlyInASpaceIHid() async throws {
    try await world { w in
      try await hiddenSpace(w)
      try await absent(w)
    }
  }

  @Test func s6AlsoInASecondShownSpace() async throws {
    try await world { w in
      try await hiddenSpace(w)
      try await w.member("t")
      try await w.inSpace("t", "mine")
      try await shows(w)
    }
  }

  @Test func s7AlbumInAHiddenAndInAShownSpace() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.member("s", shown: false)
      try await w.linkAlbum("s", "x")
      try await w.member("t")
      try await w.linkAlbum("t", "x")
      try await w.inAlbum("x", "mine")
      try await shows(w)
    }
  }

  @Test func s8InALibraryLinkedToAHiddenSpace() async throws {
    try await world { w in
      try await w.asset("mine", library: "library")
      try await w.member("s", shown: false)
      try await w.linkLibrary("s", "library")
      try await absent(w)
    }
  }

  @Test func s15AlbumHiddenInOneSpaceAndLinkedToAnother() async throws {
    try await world { w in
      try await hiddenAlbum(w)
      try await w.member("t")
      try await w.linkAlbum("t", "x")
      try await shows(w)
    }
  }

  @Test func e5ViewerBelongsToNoSpace() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.inSpace("s", "mine")
      try await shows(w)
    }
  }

  @Test func e6ViewerHidNothing() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.member("s")
      try await w.linkAlbum("s", "x")
      try await w.inAlbum("x", "mine")
      try await shows(w)
    }
  }

  @Test func e9AlbumLinkedToTwoSpacesHiddenInBoth() async throws {
    try await world { w in
      try await hiddenAlbum(w)
      try await w.member("t")
      try await w.linkAlbum("t", "x")
      try await w.hide("t", "x")
      try await absent(w)
    }
  }

  @Test func e13NoLibraryWhileAHiddenSpaceHasOne() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.member("s", shown: false)
      try await w.linkLibrary("s", "some other library")
      try await shows(w)
    }
  }

  @Test func anotherMembersHidesAreNotMine() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.member("s")
      try await w.member("s", user: "peer", shown: false)
      try await w.linkAlbum("s", "x")
      try await w.inAlbum("x", "mine")
      try await w.hide("s", "x", user: "peer")
      try await shows(w)
    }
  }

  // The partner trap: the viewer's hides never take a partner's photo away (E10 to E10d).

  @Test func aPartnersPhotoIsNeverTakenAwayByMyHides() async throws {
    try await world { w in
      try await w.partner("partner")
      try await w.member("s")
      try await w.member("h", shown: false)
      try await w.asset("in a hidden album", owner: "partner")
      try await w.linkAlbum("s", "x")
      try await w.inAlbum("x", "in a hidden album")
      try await w.hide("s", "x")
      try await w.asset("in a hidden space", owner: "partner")
      try await w.asset("mine on the same path")
      try await w.inSpace("h", "in a hidden space", "mine on the same path")
      try await w.asset("in a hidden library", owner: "partner", library: "library")
      try await w.linkLibrary("h", "library")
      #expect(try await w.timeline().sorted() == ["in a hidden album", "in a hidden library", "in a hidden space"])
    }
  }

  // timeline_temporal_scope_repository_test.dart, the cases about main()

  @Test func theLibraryViewAppliesOnEveryPath() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.partner("partner")
      try await w.member("shown")
      try await w.member("hidden", shown: false)
      try await w.asset("mine")
      try await w.asset("mineInSpace", checksum: "mine-in-space")
      try await w.inSpace("shown", "mineInSpace")
      try await w.asset("mineInHiddenSpace")
      try await w.inSpace("hidden", "mineInHiddenSpace")
      try await w.linkAlbum("shown", "album")
      try await w.asset("mineInAlbum")
      try await w.inAlbum("album", "mineInAlbum")
      try await w.linkAlbum("shown", "hidden-album")
      try await w.asset("mineInHiddenAlbum")
      try await w.inAlbum("hidden-album", "mineInHiddenAlbum")
      try await w.hide("shown", "hidden-album")
      try await w.asset("mineInLibrary", library: "library")
      try await w.linkLibrary("shown", "library")
      try await w.asset("partner's", owner: "partner")
      try await w.asset("partnerInSpace", owner: "partner")
      try await w.inSpace("shown", "partnerInSpace")
      try await w.asset("peerInSpace", owner: "peer")
      try await w.inSpace("shown", "peerInSpace")
      try await w.asset("peerInHiddenSpace", owner: "peer")
      try await w.inSpace("hidden", "peerInHiddenSpace")
      try await w.asset("mineTrashed", deleted: true)
      try await w.asset("mineArchived", visibility: "archive")
      try await w.asset("mineLocked", visibility: "locked")
      try await w.photo("deviceOnly")
      try await w.photo("mineInSpaceOnDevice", checksum: "mine-in-space")
      let expected: [LibraryView: [String]] = [
        .both: ["deviceOnly", "mine", "mineInAlbum", "mineInLibrary", "mineInSpace", "partner's", "partnerInSpace", "peerInSpace"],
        .personal: ["deviceOnly", "mine"],
        .spaces: ["mineInAlbum", "mineInLibrary", "mineInSpace", "partnerInSpace", "peerInSpace"],
      ]
      for (view, names) in expected { #expect(try await w.timeline(view).sorted() == names, "\(view)") }
    }
  }

  // The badge (space_badge.provider.dart)

  @Test func aBadgeCountsTheViewersSpacesOnAllThreePathsAndHasAColorForExactlyOne() async throws {
    try await world { w in
      for (space, color) in [("one", "green"), ("two", "pink"), ("hidden", "amber"), ("unknown", "turquoise"), ("plain", nil)] {
        try await w.space(space, color: color)
        try await w.member(space, shown: space != "hidden")
      }
      // Not the viewer's, and one whose row has not arrived.
      try await w.space("theirs", color: "red")
      try await w.member("unsynced")
      try await w.linkAlbum("one", "album")
      try await w.linkAlbum("two", "album")
      try await w.linkLibrary("one", "library")
      var expected: [String: TileFlags] = [:]
      func place(_ name: String, _ flags: TileFlags, library: String? = nil, _ spaces: String...) async throws {
        try await w.partner("partner")
        try await w.asset(name, owner: "partner", library: library)
        for space in spaces { try await w.inSpace(space, name) }
        expected[name] = flags.union(.onServer)
      }
      try await place("none", [])
      try await place("direct", TileFlags(spaces: 1, color: .green), "one")
      try await place("hidden", TileFlags(spaces: 1, color: .amber), "hidden")
      try await place("without a color", TileFlags(spaces: 1, color: nil), "plain")
      try await place("a color of a later server", TileFlags(spaces: 1, color: nil), "unknown")
      try await place("in two", TileFlags(spaces: 2, color: nil), "one", "two")
      try await place("in a space that is not mine", [], "theirs", "unsynced")
      try await place("library", TileFlags(spaces: 1, color: .green), library: "library")
      try await place("library and the space itself", TileFlags(spaces: 1, color: .green), library: "library", "one")
      try await place("album in two", TileFlags(spaces: 2, color: nil))
      try await w.inAlbum("album", "album in two")
      try await place("album in two and the space itself", TileFlags(spaces: 2, color: nil), "two", "one")
      try await w.inAlbum("album", "album in two and the space itself")
      try await place("album, library and one more", TileFlags(spaces: 3, color: nil), library: "library", "hidden")
      try await w.inAlbum("album", "album, library and one more")
      let snapshot = try await w.snapshot()
      let found = Dictionary(uniqueKeysWithValues: zip(try await w.names(snapshot), snapshot.flags.map(TileFlags.init)))
      #expect(found == expected)
      // The same in an album, and none in the space's own timeline.
      try await w.remoteAlbum("holiday")
      for name in expected.keys { try await w.upsert(.remoteAlbumAsset, w.id("holiday"), w.id(name)) }
      let album = try await w.snapshot(AlbumTimeline(viewer: w.session.account.userId, album: w.id("holiday")))
      #expect(Dictionary(uniqueKeysWithValues: zip(try await w.names(album), album.flags.map(TileFlags.init))) == expected)
      let space = try await w.snapshot(SpaceTimeline(space: w.id("one")))
      #expect(space.count == 7 && space.flags.allSatisfy { TileFlags(rawValue: $0) == .onServer })
    }
  }

  @Test func flagsHoldTheBadge() {
    #expect(TileFlags(spaces: 99, color: .blue).spaces == 15)
    #expect(TileFlags(spaces: 2, color: .blue).spaceColor == nil)
    for color in SpaceColor.allCases {
      #expect(TileFlags(spaces: 1, color: color).spaceColor == color)
      #expect(SpaceColor(wire: "\(color)") == color)
      #expect(TileFlags.spaceBits.isSuperset(of: TileFlags(spaces: 1, color: color)))
    }
    #expect(TileFlags.spaceBits.isDisjoint(with: TileFlags(rawValue: 0x7FFF)))
  }
}
