import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The schema has no foreign keys among remote tables, so what goes with a deleted row is said here.
struct RemovalTests {
  private func left(_ w: World, _ tables: [RemoteTable]) async throws -> [RemoteTable] {
    var out: [RemoteTable] = []
    for table in tables where try await w.count(table) > 0 { out.append(table) }
    return out
  }

  private func ids(_ w: World, _ table: RemoteTable, _ column: String = "id") async throws -> [String] {
    try await w.db.read { try $0.query("SELECT \(column) FROM \(table.table)") { w.name($0.id(0)) } }.sorted()
  }

  /// One row in everything that can hang on `asset`.
  private func dress(_ w: World, _ asset: String) async throws {
    try await w.db.write { t in
      try t.upsert(.remoteExif, [w.id(asset)] + [(any Bindable)?](repeating: nil, count: 21))
      try t.upsert(.assetEdit, w.id("edit of \(asset)"), w.id(asset), "crop", "{}", 0)
      try t.upsert(.assetOcr, [w.id("ocr of \(asset)"), w.id(asset)] + [(any Bindable)?](repeating: 0.5, count: 10) + ["text", true])
      try t.upsert(.assetFace, w.id("face of \(asset)"), w.id(asset), nil, 1, 1, 0, 0, 1, 1, "machine-learning", true, nil)
      try t.upsert(.remoteAssetCloudId, w.id(asset), "cloud", nil, nil, nil, nil)
      try t.upsert(.remoteAlbumAsset, w.id("album"), w.id(asset))
      try t.upsert(.memoryAsset, w.id("memory"), w.id(asset))
    }
  }

  private let hanging: [RemoteTable] = [
    .remoteExif, .assetEdit, .assetOcr, .assetFace, .remoteAssetCloudId, .remoteAlbumAsset, .memoryAsset,
  ]

  @Test func anAssetTakesEverythingAboutItAlongAndNothingOfItsNeighbour() async throws {
    try await world { w in
      for name in ["gone", "kept"] {
        try await w.asset(name)
        try await dress(w, name)
      }
      try await w.db.write { try $0.deleteAssets([w.id("gone"), w.id("never was")]) }
      #expect(try await ids(w, .remoteAsset) == ["kept"])
      for table in hanging { #expect(try await w.count(table) == 1, "\(table)") }
    }
  }

  @Test func theSpaceLinksOfADeletedAssetStayTheServerDeletesThoseItself() async throws {
    try await world { w in
      try await w.asset("gone")
      try await w.inSpace("space", "gone")
      try await w.inAlbum("album", "gone")
      try await w.db.write { try $0.deleteAssets([w.id("gone")]) }
      #expect(try await w.count(.sharedSpaceAsset) == 1)
      #expect(try await w.count(.sharedSpaceAlbumAsset) == 1)
    }
  }

  @Test func anAlbumWhoseCoverIsDeletedHasNoneOneWhoseCoverNeverArrivedKeepsIt() async throws {
    try await world { w in
      try await w.asset("cover")
      try await w.upsert(.remoteAlbum, w.id("a"), "a", "", 0, 0, w.id("cover"), true, false, "desc")
      try await w.upsert(.remoteAlbum, w.id("b"), "b", "", 0, 0, w.id("not here yet"), true, false, "desc")
      try await w.db.write { try $0.deleteAssets([w.id("cover")]) }
      let covers = try await w.db.read { try $0.query("SELECT name, thumbnail_asset_id FROM remote_album ORDER BY name") { $0.idOrNil(1).map(w.name) } }
      #expect(covers == [nil, "not here yet"])
    }
  }

  @Test func aReuploadUnderANewIdLeavesNothingOfTheOldOne() async throws {
    try await world { w in
      try await w.asset("old", checksum: "same bytes")
      try await dress(w, "old")
      try await w.asset("new", checksum: "same bytes")
      #expect(try await ids(w, .remoteAsset) == ["new"])
      #expect(try await left(w, hanging) == [])
    }
  }

  @Test func anAssetThatGetsAnotherOnesBytesReplacesIt() async throws {
    try await world { w in
      try await w.asset("a", checksum: "one")
      try await w.asset("b", checksum: "two")
      try await dress(w, "b")
      try await w.asset("a", checksum: "two")
      #expect(try await ids(w, .remoteAsset) == ["a"])
      #expect(try await left(w, hanging) == [])
    }
  }

  @Test func theSameBytesInALibraryAreAnotherAsset() async throws {
    try await world { w in
      try await w.asset("uploaded", checksum: "same")
      try await w.asset("library", checksum: "same", library: "lib")
      try await w.asset("library again", checksum: "same", library: "lib")
      #expect(try await ids(w, .remoteAsset) == ["library again", "uploaded"])
    }
  }

  @Test func theSameAssetAgainKeepsWhatHangsOnIt() async throws {
    try await world { w in
      try await w.asset("a")
      try await dress(w, "a")
      try await w.asset("a", favorite: true)
      #expect(try await left(w, hanging) == hanging)
    }
  }

  @Test func inOneBatchTheLaterOfTwoAssetsWithTheSameBytesStays() async throws {
    try await world { w in
      try await w.put(w.row("first", checksum: "same"), w.row("second", checksum: "same"))
      #expect(try await ids(w, .remoteAsset) == ["second"])
    }
  }

  @Test func aUserTakesAlongWhatIsTheirs() async throws {
    try await world { w in
      for owner in ["peer", "viewer"] {
        try await w.asset("photo of \(owner)", owner: owner)
        try await dress(w, "photo of \(owner)")
        try await w.db.write { t in
          try t.upsert(.user, w.id(owner), owner, "", false, 0, "primary")
          try t.upsert(.memory, w.id("memory of \(owner)"), 0, nil, w.id(owner), "onThisDay", "{}", false, 0, nil, nil, nil)
          try t.upsert(.memoryAsset, w.id("memory of \(owner)"), w.id("photo of x"))
          try t.upsert(.person, w.id("person of \(owner)"), 0, 0, w.id(owner), "", nil, false, false, nil, nil)
          try t.upsert(.stack, w.id("stack of \(owner)"), 0, 0, w.id(owner), w.id("photo of \(owner)"))
          try t.upsert(.userMetadata, w.id(owner), "preferences", "{}")
          try t.upsert(.sharedSpaceMember, w.id("shared"), w.id(owner), "viewer", 0, true)
          try t.upsert(.remoteAlbumUser, w.id("album"), w.id(owner), "viewer")
          try t.upsert(.library, w.id("library of \(owner)"), "", w.id(owner), 0, 0)
          try t.upsert(.sharedSpace, w.id("space of \(owner)"), "", nil, nil, w.id(owner), nil, nil, true, true, nil, 0, 0)
          try t.upsert(.sharedSpaceMember, w.id("space of \(owner)"), w.id("someone"), "viewer", 0, true)
          try t.upsert(.remoteAlbum, w.id("album of \(owner)"), "", "", 0, 0, nil, true, false, "desc")
        }
      }
      try await w.partner("peer")
      try await w.upsert(.partner, w.id("viewer"), w.id("peer"), true)
      try await w.db.write { try $0.deleteUser(w.id("peer")) }
      var now: [RemoteTable: Int64] = [:]
      for table in RemoteTable.allCases {
        let count = try await w.count(table)
        if count > 0 { now[table] = count }
      }
      #expect(now == [
        .user: 1, .userMetadata: 1, .remoteAsset: 1, .remoteExif: 1, .remoteAssetCloudId: 1, .assetEdit: 1, .assetOcr: 1, .assetFace: 1,
        .person: 1, .stack: 1, .memory: 1,
        // Of the viewer's memory and of the memory nobody has.
        .memoryAsset: 2,
        // Albums belong to nobody here; the server says when one is gone.
        .remoteAlbum: 2, .remoteAlbumAsset: 1, .remoteAlbumUser: 1, .library: 1, .sharedSpace: 1, .sharedSpaceMember: 2,
      ])
    }
  }

  @Test func aSpaceTakesItsMembersLinksAndFoldersAlongItsPhotosStay() async throws {
    try await world { w in
      for space in ["gone", "kept"] {
        try await w.space(space)
        try await w.member(space)
        try await w.asset("photo of \(space)", owner: "peer")
        try await w.inSpace(space, "photo of \(space)")
        try await w.linkLibrary(space, "library")
        try await w.linkAlbum(space, "album")
        try await w.hide(space, "album")
        try await w.upsert(.sharedSpaceAlbumFolder, w.id("folder of \(space)"), w.id(space), nil, "", 0, 0)
      }
      try await w.db.write { try $0.deleteSpace(w.id("gone")) }
      for table: RemoteTable in [
        .sharedSpace, .sharedSpaceMember, .sharedSpaceAsset, .sharedSpaceLibrary, .sharedSpaceAlbumLink, .sharedSpaceAlbumHidden,
        .sharedSpaceAlbumFolder,
      ] { #expect(try await w.count(table) == 1, "\(table)") }
      #expect(try await w.count(.remoteAsset) == 2)
    }
  }

  @Test func anAlbumASpaceAlbumAndAMemoryTakeTheirLinksAlong() async throws {
    try await world { w in
      for name in ["gone", "kept"] {
        try await w.remoteAlbum(name, "x")
        try await w.upsert(.remoteAlbumUser, w.id(name), w.id("u"), "viewer")
        try await w.upsert(.sharedSpaceAlbum, w.id(name), "", nil, nil, 0, 0, true, "desc")
        try await w.inAlbum(name, "x")
        try await w.upsert(.memory, w.id(name), 0, nil, w.id("viewer"), "rule", "{}", false, 0, nil, nil, nil)
        try await w.upsert(.memoryAsset, w.id(name), w.id("x"))
      }
      try await w.db.write {
        try $0.deleteAlbum(w.id("gone"))
        try $0.deleteSpaceAlbum(w.id("gone"))
        try $0.deleteMemory(w.id("gone"))
      }
      for table: RemoteTable in [
        .remoteAlbum, .remoteAlbumAsset, .remoteAlbumUser, .sharedSpaceAlbum, .sharedSpaceAlbumAsset, .memory, .memoryAsset,
      ] { #expect(try await w.count(table) == 1, "\(table)") }
    }
  }

  @Test func aLibraryTakesAlongOnlyWhatNothingElseReaches() async throws {
    try await world { w in
      for name in ["gone", "kept"] { try await w.upsert(.library, w.id(name), name, w.id("peer"), 0, 0) }
      try await w.linkLibrary("space", "gone")
      try await w.asset("mine", library: "gone")
      try await w.partner("partner")
      try await w.asset("partner's", owner: "partner", library: "gone")
      try await w.asset("orphan", owner: "peer", library: "gone")
      try await w.asset("hidden orphan", owner: "peer", visibility: "hidden", library: "gone")
      try await w.asset("in a space", owner: "peer", library: "gone")
      try await w.inSpace("space", "in a space")
      try await w.asset("in a space album", owner: "peer", library: "gone")
      try await w.inAlbum("album", "in a space album")
      try await w.asset("in an album", owner: "peer", library: "gone")
      try await w.upsert(.remoteAlbumAsset, w.id("album"), w.id("in an album"))
      try await w.asset("elsewhere", owner: "peer", library: "kept")
      try await w.db.write {
        try $0.deleteLibrary(w.id("gone"), viewer: w.id("viewer"))
        try $0.deleteLibrary(w.id("never was"), viewer: w.id("viewer"))
      }
      #expect(try await ids(w, .library) == ["kept"])
      #expect(try await ids(w, .remoteAsset) == ["elsewhere", "in a space", "in a space album", "in an album", "mine", "partner's"])
    }
  }

  /// The six paths of rule 5: owner, partner, album, space, space album, space library.
  @Test func anAssetStaysAsLongAsOnePathReachesItAndGoesWithItsDetailsWhenNoneDoes() async throws {
    try await world { w in
      try await w.asset("owner")
      try await w.partner("partner")
      try await w.asset("partner", owner: "partner")
      try await w.asset("album", owner: "peer")
      try await w.upsert(.remoteAlbumAsset, w.id("al"), w.id("album"))
      try await w.asset("space", owner: "peer")
      try await w.inSpace("space", "space")
      try await w.asset("space album", owner: "peer")
      try await w.inAlbum("space al", "space album")
      try await w.asset("space library", owner: "peer", library: "lib")
      try await w.linkLibrary("space", "lib")
      try await w.asset("orphan", owner: "peer")
      try await dress(w, "orphan")
      try await w.db.write { try $0.delete(.remoteAlbumAsset, w.id("album"), w.id("orphan")) }
      try await w.asset("library orphan", owner: "peer", library: "unlinked")
      #expect(try await w.db.write { try $0.prune(viewer: w.id("viewer"), limit: 100) } == 2)
      #expect(try await ids(w, .remoteAsset) == ["album", "owner", "partner", "space", "space album", "space library"])
      #expect(try await left(w, [.remoteExif, .assetFace, .memoryAsset]) == [])
      // An album somebody else's partner shares with them is no path of mine.
      try await w.db.write {
        try $0.delete(.partner, w.id("partner"), w.id("viewer"))
        try $0.upsert(.partner, w.id("partner"), w.id("somebody else"), true)
        try $0.delete(.remoteAlbumAsset, w.id("al"), w.id("album"))
        try $0.delete(.sharedSpaceAsset, w.id("space"), w.id("space"))
        try $0.delete(.sharedSpaceAlbumAsset, w.id("space al"), w.id("space album"))
        try $0.delete(.sharedSpaceLibrary, w.id("space"), w.id("lib"))
      }
      #expect(try await w.db.write { try $0.prune(viewer: w.id("viewer"), limit: 100) } == 5)
      #expect(try await ids(w, .remoteAsset) == ["owner"])
    }
  }

  @Test func pruningGoesInStepsAndSaysWhenItIsDone() async throws {
    try await world { w in
      for i in 0..<5 { try await w.asset("orphan \(i)", owner: "peer") }
      var steps: [Int] = []
      for _ in 0..<4 { steps.append(try await w.db.write { try $0.prune(viewer: w.id("viewer"), limit: 2) }) }
      #expect(steps == [2, 2, 1, 0])
    }
  }

  @Test func aSweepGoesInStepsParentsAndLinksAlikeAndLeavesWhatCameBack() async throws {
    try await world { w in
      #expect(try await w.db.write { try $0.sweep(limit: 100) } == 0)
      for i in 0..<5 { try await w.asset("stale \(i)") }
      try await w.asset("fresh")
      try await w.inAlbum("album", "a", "b", "c")
      try await w.db.write { try $0.beginReset() }
      try await w.asset("fresh")
      try await w.inAlbum("album", "a")
      var steps: [Int] = []
      while true {
        let gone = try await w.db.write { try $0.sweep(limit: 2) }
        if gone == 0 { break }
        steps.append(gone)
      }
      #expect(steps == [2, 2, 2, 1])
      #expect(try await ids(w, .remoteAsset) == ["fresh"])
      #expect(try await ids(w, .sharedSpaceAlbumAsset, "asset_id") == ["a"])
      #expect(try await w.completeSync() == 0)
    }
  }

  // Live Photos

  @Test func theVideoOfALivePhotoIsHiddenWhicheverOfTheTwoComesFirst() async throws {
    try await world { w in
      try await w.asset("video first", type: "video")
      try await w.asset("still", livePhoto: "video first")
      try await w.asset("still first", livePhoto: "video")
      try await w.asset("video", type: "video")
      try await w.asset("plain video", type: "video")
      func visible() async throws -> [String] {
        try await w.db.read { try $0.query("SELECT id FROM remote_asset WHERE visibility = 'timeline'") { w.name($0.id(0)) } }.sorted()
      }
      #expect(try await visible() == ["plain video", "still", "still first"])
      // Sent again as the server has it, it stays hidden and no timeline is read again.
      let before = w.db.version
      try await w.asset("video", type: "video")
      #expect(try await visible() == ["plain video", "still", "still first"])
      #expect(w.db.changes(since: before).retiled != nil)
    }
  }

  // Exif

  @Test func exifGivesAnAssetWithoutASizeItsSizeTurnedWhenThePictureIs() async throws {
    try await world { w in
      func exif(_ name: String, _ width: Int?, _ height: Int?, _ orientation: String?) async throws {
        try await w.db.write { t in
          try t.upsertExif(RemoteTable.remoteExif.columns.map { column in
            switch column.name {
            case "asset_id": w.id(name)
            case "width": width
            case "height": height
            case "orientation": orientation
            default: nil
            }
          })
        }
      }
      func size(_ name: String) async throws -> [Int64?]? {
        try await w.db.read { try $0.single("SELECT width, height FROM remote_asset WHERE id = ?1", w.id(name)) { [$0.longOrNil(0), $0.longOrNil(1)] } }
      }
      for name in ["upright", "turned", "half", "none"] { try await w.put(w.row(name, sized: false)) }
      try await w.asset("sized")
      let version = w.db.version
      try await exif("upright", 400, 300, "1")
      // Rebuilds no timeline.
      #expect(w.db.changes(since: version).retiled == [])
      try await exif("turned", 400, 300, "6")
      try await exif("half", nil, nil, "6")
      try await exif("none", 400, 300, nil)
      try await exif("sized", 1, 2, "6")
      try await exif("not here yet", 1, 2, "6")
      #expect(try await size("upright") == [400, 300])
      #expect(try await size("turned") == [300, 400])
      #expect(try await size("half") == [nil, nil])
      #expect(try await size("none") == [400, 300])
      #expect(try await size("sized") == [4000, 3000])
      #expect(try await w.count(.remoteExif) == 6)
    }
  }

  @Test func editsAreReplacedAndOcrIsCleared() async throws {
    try await world { w in
      try await dress(w, "a")
      try await dress(w, "b")
      try await w.db.write {
        try $0.replaceEdits(w.id("a"), [[w.id("new"), w.id("a"), "rotate", "{}", 1]])
        try $0.deleteOcr(w.id("a"))
      }
      #expect(try await ids(w, .assetEdit) == ["edit of b", "new"])
      #expect(try await ids(w, .assetOcr) == ["ocr of b"])
      try await w.db.write { try $0.clearOcr() }
      #expect(try await w.count(.assetOcr) == 0)
    }
  }
}
