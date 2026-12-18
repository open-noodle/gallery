import CSQLite
import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The same numbers in every run.
struct SplitMix64: RandomNumberGenerator {
  private var state: UInt64

  init(_ seed: UInt64) { state = seed }

  mutating func next() -> UInt64 {
    state &+= 0x9E37_79B9_7F4A_7C15
    var z = state
    z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
    z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
    return z ^ (z >> 31)
  }

  mutating func below(_ bound: Int) -> Int { Int.random(in: 0..<bound, using: &self) }
  mutating func chance(_ percent: Int) -> Bool { below(100) < percent }
  mutating func one<T>(of list: [T]) -> T { list[below(list.count)] }
  mutating func bytes(_ count: Int) -> Data { Data((0..<count).map { _ in UInt8.random(in: 0...255, using: &self) }) }
}

/// The Flutter app's own queries, taken from its .drift files as they are, over views that give our tables its names. Many small
/// random worlds; the timelines, which ask the same questions in another shape, have to get the same answers. The two deliberate
/// differences are made here: the library shows as if Recents were selected (D14), and the same bytes are one photo.
struct OracleTests {
  private static let mobile = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    .appendingPathComponent("mobile/lib")

  private static func drift(_ file: String, _ name: String) throws -> String {
    let text = try String(contentsOf: mobile.appendingPathComponent("data/db/main/query/\(file).drift"), encoding: .utf8)
      .replacing(/--[^\n]*/, with: "")
    let start = try #require(text.range(of: "\n\(name)"))
    let head = try #require(text.range(of: ":\n", range: start.upperBound..<text.endIndex))
    let end = try #require(text.range(of: ";", range: head.upperBound..<text.endIndex))
    let users = "(SELECT ?1 UNION ALL SELECT shared_by_id FROM partner WHERE shared_with_id = ?1 AND in_timeline = 1)"
    let sql = text[head.upperBound..<end.lowerBound].replacingOccurrences(of: "LIMIT $limit", with: "")
      .replacingOccurrences(of: ":user_ids", with: users).replacingOccurrences(of: ":current_user_id", with: "?1")
      .replacingOccurrences(of: ":library_view", with: "?2")
    #expect(!sql.contains(/[:$]\w/), "a parameter this does not know")
    return sql
  }

  private static func spaceBadges() throws -> String {
    let text = try String(contentsOf: mobile.appendingPathComponent("gallery/space_badge.provider.dart"), encoding: .utf8)
    return String(try #require(text.components(separatedBy: "'''").dropFirst().first))
  }

  private static let views = """
    CREATE TEMP VIEW remote_asset_entity AS SELECT *, date(group_day * 86400, 'unixepoch') AS group_date,
      CASE v WHEN 'timeline' THEN 0 WHEN 'hidden' THEN 1 WHEN 'archive' THEN 2 ELSE 3 END AS visibility
      FROM (SELECT visibility AS v, id, name, type, created_at, updated_at, width, height, duration_ms, is_favorite, thumb_hash, checksum,
        owner_id, live_photo_video_id, stack_id, is_edited, uploaded_at, deleted_at, library_id, local_date_time, group_day FROM remote_asset);
    CREATE TEMP VIEW stack_entity AS SELECT * FROM stack;
    CREATE TEMP VIEW local_asset_entity AS SELECT id, name, type, created_at, modified_at AS updated_at, width, height, duration_ms,
      is_favorite, checksum, 0 AS orientation, cloud_id AS i_cloud_id, latitude, longitude, adjusted_at AS adjustment_time, playback_style,
      date(group_day * 86400, 'unixepoch') AS group_date FROM device_asset;
    CREATE TEMP VIEW local_album_entity AS SELECT a.id, CASE
        WHEN a.kind = 'library' THEN 0 WHEN c.selection = 'selected' THEN 0 WHEN c.selection = 'excluded' THEN 2 ELSE 1 END AS backup_selection
      FROM device_album a LEFT JOIN device_album_choice c ON c.album_id = a.id;
    CREATE TEMP VIEW local_album_asset_entity AS
      SELECT d.id AS asset_id, a.id AS album_id FROM device_album_asset m JOIN device_asset d USING (row_key) JOIN device_album a USING (album_key)
      UNION ALL SELECT d.id, a.id FROM device_asset d, device_album a WHERE a.kind = 'library' AND d.is_shared = 0;
    """ + [
      "shared_space", "shared_space_asset", "shared_space_library", "shared_space_member", "shared_space_album_asset",
      "shared_space_album_link", "shared_space_album_hidden",
    ].map { "\nCREATE TEMP VIEW \($0)_entity AS SELECT * FROM \($0);" }.joined()

  private func flutter(_ w: World) throws -> Sql {
    let sql = try Sql(path: w.path)
    try sql.script(Self.views)
    return sql
  }

  /// Both halves of what Flutter shows. Of device photos with the same bytes the first stored one is left.
  private func shown(_ w: World, _ sql: Sql, _ query: String, _ args: [(any Bindable)?]) throws -> (names: [String], order: [String]) {
    let rows = try sql.query(query, args) { row in
      var columns: [String: Int32] = [:]
      for i in 0..<row.columnCount { columns[row.columnName(i)] = i }
      let (remote, local) = (columns["remote_id"]!, columns["local_id"]!)
      return (
        remote: row.idOrNil(remote).map(w.name), local: row.textOrNil(local), checksum: row.blobOrNil(columns["checksum"]!),
        order: "\(columns["group_date"].map { row.text($0) } ?? "") \(row.long(columns["created_at"]!))"
      )
    }
    let keys = Dictionary(uniqueKeysWithValues: try sql.query("SELECT id, row_key FROM device_asset") { ($0.text(0), $0.long(1)) })
    var first: [Data: String] = [:]
    for row in rows where row.remote == nil {
      guard let local = row.local, let checksum = row.checksum else { continue }
      if let other = first[checksum], keys[other, default: 0] < keys[local, default: 0] { continue }
      first[checksum] = local
    }
    let kept = rows.filter { row in row.remote != nil || row.checksum.map { first[$0] == row.local } ?? true }
    return (kept.map { $0.remote ?? $0.local ?? "?" }, kept.map(\.order))
  }

  private func fill(_ w: World, _ seed: UInt64, spaces: Bool = true) async throws {
    var random = SplitMix64(seed)
    let owners = ["viewer", "viewer", "partner", "shy", "peer"]
    let spaceNames = (0..<4).map { "space \($0)" }
    let albums = (0..<4).map { "album \($0)" }
    let libraries = (0..<2).map { "library \($0)" }
    let stacks = (0..<3).map { "stack \($0)" }
    let assets = (0..<40).map { "asset \($0)" }
    let bytes = (0..<30).map { "bytes \($0)" }
    let times = (1...4).flatMap { day in (0..<3).map { "2024-01-0\(day)T12:00:0\($0)Z" } }
    try await w.partner("partner")
    try await w.partner("shy", inTimeline: false)
    if spaces {
      for space in spaceNames {
        if random.chance(80) { try await w.space(space, color: random.one(of: ["red", "green", nil])) }
        if random.chance(80) { try await w.member(space, shown: random.chance(50)) }
        if random.chance(50) { try await w.member(space, user: "peer", shown: random.chance(50)) }
        if random.chance(40) { try await w.linkLibrary(space, random.one(of: libraries)) }
        for album in albums where random.chance(40) {
          try await w.linkAlbum(space, album, shown: random.chance(50))
          if random.chance(40) { try await w.hide(space, album) }
          if random.chance(20) { try await w.hide(space, album, user: "peer") }
        }
      }
    }
    for album in albums { try await w.remoteAlbum(album, order: random.one(of: ["asc", "desc"])) }
    for asset in assets {
      let at = random.one(of: times)
      try await w.asset(
        asset, owner: random.one(of: owners), at: at, local: .some(random.chance(80) ? random.one(of: times) : at), checksum: random.one(of: bytes),
        visibility: random.chance(85) ? "timeline" : random.one(of: ["archive", "hidden", "locked"]), deleted: random.chance(10),
        stack: random.chance(25) ? random.one(of: stacks) : nil, library: random.chance(25) ? random.one(of: libraries) : nil
      )
      if spaces, random.chance(30) { try await w.inSpace(random.one(of: spaceNames), asset) }
      if spaces, random.chance(30) { try await w.inAlbum(random.one(of: albums), asset) }
      if random.chance(40) { try await w.upsert(.remoteAlbumAsset, w.id(random.one(of: albums)), w.id(asset)) }
    }
    let stored = try await w.db.read { try $0.query("SELECT id FROM remote_asset") { w.name($0.id(0)) } }.sorted()
    for stack in stacks where !spaces || random.chance(70) {
      try await w.stack(stack, cover: spaces && random.chance(20) ? "never synced" : random.one(of: stored), owner: random.one(of: ["viewer", "peer"]))
    }
    try await w.album("Recents", random.one(of: AlbumSelection.allCases), kind: .library)
    for (i, choice) in (AlbumSelection.allCases + [nil]).enumerated() {
      try await w.album("album \(i)", choice, kind: random.one(of: [.user, .smart]))
      try await w.album("shared \(i)", choice, kind: .shared)
    }
    for i in 0..<30 {
      let isShared = random.chance(25)
      var inside: Set<Int64> = []
      let keys = try await w.db.read { [isShared] in
        try $0.query("SELECT album_key FROM device_album WHERE kind \(isShared ? "= 'shared'" : "IN ('user', 'smart')")") { $0.long(0) }
      }
      for _ in 0..<(isShared ? 1 + random.below(2) : random.below(3)) { inside.insert(random.one(of: keys)) }
      let row = try await w.photo(
        "photo \(i)", at: random.one(of: times), checksum: .some(random.chance(80) ? random.one(of: bytes) : nil), shared: isShared
      )
      try await w.db.write { [inside] in try $0.setAlbums(of: row, to: inside) }
    }
  }

  @Test(arguments: 1...120)
  func theTimelineHoldsWhatFluttersQueryReturnsInOrderEachOnce(_ seed: Int) async throws {
    try await world { w in
      try await fill(w, UInt64(seed))
      let query = try Self.drift("shared_space_timeline", "spaceMergedAsset")
      for view in LibraryView.allCases {
        let expected = try shown(w, flutter(w), query, [w.id("viewer"), view == .both ? nil : "\(view)"]).names
        let snapshot = try await w.snapshot(view)
        #expect(try await w.names(snapshot).sorted() == expected.sorted(), "\(view)")
        try await expectOrdered(w, snapshot)
      }
    }
  }

  /// Day, instant, row key, all descending.
  private func expectOrdered(_ w: World, _ snapshot: IndexSnapshot) async throws {
    let keys = try await w.db.read { sql in
      try snapshot.keysLow.enumerated().map { i, key in
        let table = snapshot.tile(i).contains(.onServer) ? "remote_asset" : "device_asset"
        return try sql.single("SELECT group_day, created_at FROM \(table) WHERE row_key = ?1", key) { [$0.long(0), $0.long(1), key] } ?? []
      }
    }
    #expect(keys == keys.sorted { $1.lexicographicallyPrecedes($0) })
    #expect(Set(snapshot.keysLow).count == snapshot.count)
    #expect(keys.map { Int32($0[0]) } == snapshot.days)
    let starts = keys.indices.filter { $0 == 0 || keys[$0][0] != keys[$0 - 1][0] }
    #expect(starts.map(Int32.init) == snapshot.sectionStarts)
  }

  @Test func theWorldsShowSomething() async throws {
    var sizes: [Int] = []
    for seed in 1...20 {
      try await world { w in
        try await fill(w, UInt64(seed))
        for view in LibraryView.allCases { sizes.append(try await w.snapshot(view).count) }
      }
    }
    // Worlds that show nothing would agree about anything.
    #expect(sizes.reduce(0, +) / sizes.count > 10, "\(sizes)")
  }

  /// Upstream's own query, in the order it has: without spaces and with every cover here the two are the same timeline.
  @Test(arguments: 1...40)
  func withoutSpacesItIsUpstreamsTimeline(_ seed: Int) async throws {
    try await world { w in
      try await fill(w, UInt64(seed), spaces: false)
      let expected = try shown(w, flutter(w), Self.drift("merged_asset", "mergedAsset"), [w.id("viewer")])
      let snapshot = try await w.snapshot()
      #expect(try await w.names(snapshot).sorted() == expected.names.sorted())
      let order = try await w.db.read { sql in
        try snapshot.keysLow.enumerated().map { i, key in
          let table = snapshot.tile(i).contains(.onServer) ? "remote_asset" : "device_asset"
          return try sql.single(
            "SELECT date(group_day * 86400, 'unixepoch') || ' ' || created_at FROM \(table) WHERE row_key = ?1", key
          ) { $0.text(0) }
        }
      }
      #expect(order == expected.order)
    }
  }

  @Test(arguments: 1...40)
  func theBadgeIsFluttersAndWhatIsOnTheDeviceToo(_ seed: Int) async throws {
    try await world { w in
      try await fill(w, UInt64(seed))
      let sql = try flutter(w)
      let query = try Self.spaceBadges()
      for view in LibraryView.allCases {
        let snapshot = try await w.snapshot(view)
        for (i, key) in snapshot.keysLow.enumerated() where snapshot.tile(i).contains(.onServer) {
          let id = try sql.single("SELECT id FROM remote_asset WHERE row_key = ?1", key) { $0.id(0) }
          let colors = try sql.query(query, w.id("viewer"), id) { $0.textOrNil(0) }
          let expected = TileFlags(spaces: colors.count, color: colors.count == 1 ? SpaceColor(wire: colors[0]) : nil)
          #expect(snapshot.tile(i).intersection(.spaceBits) == expected)
          let copies = try sql.long("SELECT count(*) FROM device_asset d JOIN remote_asset r ON r.checksum = d.checksum WHERE r.row_key = ?1", key)
          #expect(snapshot.tile(i).contains(.onDevice) == (copies > 0))
        }
      }
    }
  }

  /// `SharedSpaceTimelineRepository.sharedSpace`, `.spaceAlbum` and `.remoteAlbum` are built in Dart. Written out here as they
  /// read.
  @Test(arguments: 1...60)
  func albumsAndSpacesHoldWhatFluttersDo(_ seed: Int) async throws {
    try await world { w in
      try await fill(w, UInt64(seed))
      let sql = try flutter(w)
      let space = """
        SELECT rae.id FROM remote_asset_entity rae LEFT OUTER JOIN stack_entity s ON s.id = rae.stack_id
        WHERE rae.deleted_at IS NULL AND rae.visibility IN (0, 2)
        AND (rae.id IN (SELECT asset_id FROM shared_space_asset_entity WHERE space_id = ?1)
          OR rae.library_id IN (SELECT library_id FROM shared_space_library_entity WHERE space_id = ?1)
          OR rae.id IN (
            SELECT aa.asset_id FROM shared_space_album_asset_entity aa
            INNER JOIN shared_space_album_link_entity l ON l.album_id = aa.album_id AND l.space_id = ?1 AND l.show_in_timeline = 1
          ))
        AND (rae.stack_id IS NULL OR NOT EXISTS (SELECT 1 FROM remote_asset_entity c WHERE c.id = s.primary_asset_id) OR rae.id = s.primary_asset_id)
        """
      func album(_ links: String) -> String {
        // The privacy rule: visibility, which Flutter leaves out for albums.
        """
        SELECT rae.id FROM remote_asset_entity rae
        WHERE rae.deleted_at IS NULL AND rae.visibility IN (0, 2)
        AND rae.id IN (SELECT asset_id FROM \(links) WHERE album_id = ?1)
        AND (rae.stack_id IS NULL OR NOT EXISTS (
          SELECT 1 FROM remote_asset_entity ahead INNER JOIN stack_entity r ON r.id = ahead.stack_id
          WHERE ahead.stack_id = rae.stack_id AND NOT (ahead.id = rae.id) AND ahead.deleted_at IS NULL AND r.owner_id = ?2
          AND ahead.id IN (SELECT asset_id FROM \(links) WHERE album_id = ?1) AND ahead.visibility IN (0, 2)
          AND (ahead.id = r.primary_asset_id OR (NOT (rae.id = r.primary_asset_id)
            AND (ahead.created_at < rae.created_at OR (ahead.created_at = rae.created_at AND ahead.id < rae.id))))
        ))
        """
      }
      var total = 0
      for i in 0..<4 {
        let viewer = w.id("viewer")
        let expected: [(any DatabaseTimeline, [RemoteId])] = [
          (SpaceTimeline(space: w.id("space \(i)")), try sql.query(space, w.id("space \(i)")) { $0.id(0) }),
          (AlbumTimeline(viewer: viewer, album: w.id("album \(i)")), try sql.query(album("remote_album_asset"), w.id("album \(i)"), viewer) { $0.id(0) }),
          (
            SpaceAlbumTimeline(viewer: viewer, album: w.id("album \(i)")),
            try sql.query(album("shared_space_album_asset"), w.id("album \(i)"), viewer) { $0.id(0) }
          ),
        ]
        for (timeline, ids) in expected {
          let names = try await w.db.read { try timeline.snapshot($0, version: 1) }
          #expect(try await w.names(names).sorted() == ids.map(w.name).sorted(), "\(timeline)")
          total += ids.count
        }
      }
      #expect(total > 0)
    }
  }

  // What is selected for backup: backup.repository.dart, getCandidates and getAllCounts, over the same worlds

  @Test(arguments: 1...60)
  func thePlanIsFluttersButForTheOneRowPerPhotoItCountsTwice(_ seed: Int) async throws {
    try await world { w in
      try await fill(w, UInt64(seed))
      try await w.completeSync()
      let sql = try flutter(w)
      // Here Recents is what was chosen.
      try sql.script("""
        DROP VIEW local_album_entity;
        CREATE TEMP VIEW local_album_entity AS SELECT a.id, CASE
          WHEN c.selection = 'selected' THEN 0 WHEN c.selection = 'excluded' AND a.kind <> 'library' THEN 2 ELSE 1 END AS backup_selection
        FROM device_album a LEFT JOIN device_album_choice c ON c.album_id = a.id
        """)
      let scope = """
        FROM local_asset_entity lae
        WHERE EXISTS (SELECT 1 FROM local_album_asset_entity laa INNER JOIN local_album_entity la on laa.album_id = la.id
          WHERE laa.asset_id = lae.id AND la.backup_selection = 0)
        AND NOT EXISTS (SELECT 1 FROM local_album_asset_entity laa INNER JOIN local_album_entity la on laa.album_id = la.id
          WHERE laa.asset_id = lae.id AND la.backup_selection = 2)
        """
      let missing = "NOT EXISTS (SELECT 1 FROM remote_asset_entity rae WHERE rae.checksum = lae.checksum AND rae.owner_id = ?1)"
      let candidates = try sql.query(
        "SELECT lae.id \(scope) AND \(missing) AND lae.checksum IS NOT NULL ORDER BY lae.created_at DESC", w.id("viewer")
      ) { $0.text(0) }
      guard case .page(let items, _) = try await w.db.read({ try $0.backupWork(w.session, limit: 1000) }),
            case .known(let counts) = try await w.db.read({ try $0.backupSummary(w.session) })
      else { throw Silence() }
      #expect(items.map(\.device.localIdentifier).sorted() == candidates.sorted())
      #expect(items.map(\.version.createdAt) == items.map(\.version.createdAt).sorted(by: >))
      #expect(counts.total == Int(try sql.long("SELECT count(*) \(scope)")))
      #expect(counts.hashing == Int(try sql.long("SELECT count(*) \(scope) AND lae.checksum IS NULL")))
      #expect(counts.waiting == Int(try sql.long("SELECT count(*) \(scope) AND \(missing)", w.id("viewer"))))
    }
  }
}

extension Row {
  fileprivate var columnCount: Int32 { sqlite3_column_count(statement) }
  fileprivate func columnName(_ i: Int32) -> String { String(cString: sqlite3_column_name(statement, i)) }
}
