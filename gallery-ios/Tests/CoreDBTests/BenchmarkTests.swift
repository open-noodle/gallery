import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// The numbers of specs/research/2026-12-01-native-ios-database-spike.md, the same on the Mac and on a simulator. On the Mac:
/// `GALLERY_BENCHMARK=1 swift test -c release -Xswiftc -enable-testing --filter theNumbersOfTheSpike`.
@Suite(.serialized) struct BenchmarkTests {
  private static let isOn = ProcessInfo.processInfo.environment["GALLERY_BENCHMARK"] != nil

  /// The seed is what the plans and the numbers rest on: it has to contain what it says.
  @Test func theSeedHasWhatALargeLibraryHas() async throws {
    try await world { w in
      let folder = URL(fileURLWithPath: w.path).deletingLastPathComponent()
      let db = try await CoreDatabase.open(path: folder.appendingPathComponent("seed.sqlite").path, durability: .none)
      let seed = Seed(assets: 2_000, device: 500, albums: 40, spaces: 10)
      try await seed.fill(db)
      let counts = try await db.read { sql in
        try [
          "remote_asset", "device_asset", "shared_space_asset", "shared_space_album_asset", "shared_space_album_link",
          "shared_space_album_hidden", "shared_space_library", "remote_album_asset", "stack", "partner", "device_album_asset",
        ].map { try sql.long("SELECT count(*) FROM \($0)") }
      }
      #expect(counts.prefix(2) == [2_000, 500] && !counts.contains(0), "\(counts)")
      let snapshot = try await db.read { try MainTimeline(account: seed.account).snapshot($0, version: 1) }
      #expect((1_500...2_500).contains(snapshot.count), "\(snapshot.count)")
      #expect(snapshot.flags.contains { TileFlags(rawValue: $0).spaces == 1 })
      #expect(try await db.read { try $0.long("SELECT count(*) FROM shared_space_member WHERE user_id = ?1 AND show_in_timeline = 0", seed.viewer) } == 1)
      guard case .known(let backup) = try await db.read({ try $0.backupSummary(seed.session) }) else { throw Silence() }
      #expect(backup.backedUp > 200 && backup.needsVideo > 0 && backup.waiting > 20, "\(backup)")
      await db.close()
    }
  }

  @Test(.enabled(if: isOn), .timeLimit(.minutes(10)))
  func theNumbersOfTheSpike() async throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("bench-\(UUID().uuidString)")
    try CoreDatabase.prepareFolder(folder)
    defer { try? FileManager.default.removeItem(at: folder) }
    try await Benchmark(path: folder.appendingPathComponent("bench.sqlite").path).run()
  }
}

private struct Benchmark {
  let path: String
  private let seed = Seed()
  private let clock = ContinuousClock()

  private func report(_ line: String) {
    print("BENCH \(line)")
    fflush(stdout)
  }

  private func measure<T>(_ name: String, _ times: Int, _ body: () async throws -> T) async throws {
    var runs: [Double] = []
    var cpu: [Double] = []
    for _ in 0..<times {
      let start = clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID)
      runs.append(try await clock.measure { _ = try await body() } / .milliseconds(1))
      cpu.append(Double(clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID) - start) / 1e6)
    }
    let sorted = runs.sorted()
    func text(_ value: Double) -> String { String(format: "%.2f", value) }
    // Time of the processor is what a machine busy with other work tells best.
    report("\(name): best \(text(sorted[0])), median \(text(sorted[times / 2])), worst \(text(sorted[times - 1])), cpu \(text(cpu.sorted()[times / 2])) ms (\(times) runs)")
  }

  func run() async throws {
    #if DEBUG
    report("DEBUG BUILD: the numbers mean nothing")
    #endif
    report(ProcessInfo.processInfo.operatingSystemVersionString)
    var db = try await CoreDatabase.open(path: path, durability: .none)
    try await measure("fill, without flushing", 1) { try await seed.fill(db) }
    await db.close()
    let size = try FileManager.default.attributesOfItem(atPath: path)[.size] as? Int ?? 0
    report("size \(size / 1_000_000) MB")
    try await measure("open", 3) { await (try await CoreDatabase.open(path: path)).close() }
    db = try await CoreDatabase.open(path: path)
    try await measure("first snapshot after opening", 1) { try await snapshot(db, .both) }
    try await deviceHalf(db)
    try await timelines(db)
    try await backup(db)
    try await changes(db)
    try await commits(db)
    try await writes(db)
    try await reset(db)
    await db.close()
  }

  private func snapshot(_ db: CoreDatabase, _ view: LibraryView) async throws -> IndexSnapshot {
    try await db.read { try MainTimeline(account: seed.account, view: view).snapshot($0, version: 1) }
  }

  /// Which photos of the library show, in the ways one could ask.
  private func deviceHalf(_ db: CoreDatabase) async throws {
    let rows = try await db.read { try $0.long("SELECT count(*) FROM device_album_asset") }
    report("device_album_asset: \(rows) rows")
    // The shape of Flutter's query and tables: Recents listed photo by photo, and asked per photo.
    try await db.write { t in
      try t.execute("CREATE TABLE bench_member (album_key INTEGER NOT NULL, row_key INTEGER NOT NULL, PRIMARY KEY (album_key, row_key)) WITHOUT ROWID")
      try t.execute("CREATE INDEX bench_member_row ON bench_member (row_key)")
    }
    try await measure("store memberships with Recents among them", 1) {
      try await db.write { t in
        try t.execute("""
          INSERT INTO bench_member SELECT * FROM device_album_asset UNION ALL
          SELECT a.album_key, d.row_key FROM device_album a, device_asset d WHERE a.kind = 'library' AND d.is_shared = 0
          """)
      }
    }
    try await measure("store memberships without", 1) {
      try await db.write { t in
        try t.execute("CREATE TABLE bench_copy (album_key INTEGER NOT NULL, row_key INTEGER NOT NULL, PRIMARY KEY (album_key, row_key)) WITHOUT ROWID")
        try t.execute("CREATE INDEX bench_copy_row ON bench_copy (row_key)")
        try t.execute("INSERT INTO bench_copy SELECT * FROM device_album_asset")
      }
    }
    report("memberships with Recents: \(try await db.read { try $0.long("SELECT count(*) FROM bench_member") }) rows")
    func chosen(_ table: String, _ selection: String) -> String {
      """
      EXISTS (SELECT 1 FROM \(table) m INNER JOIN device_album a ON a.album_key = m.album_key
        INNER JOIN device_album_choice c ON c.album_id = a.id AND c.account = 1 WHERE m.row_key = d.row_key AND c.selection = '\(selection)')
      """
    }
    let order = "ORDER BY d.group_day DESC, d.created_at DESC, d.row_key DESC"
    let matched = "NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND (r.owner_id = ?1 OR r.owner_id IN \(MainTimeline.owners)))"
    let columns = "SELECT d.row_key, d.tile, d.created_at FROM device_asset d"
    let shapes = [
      ("Flutter's, matches included", "\(columns) WHERE \(matched) AND \(chosen("bench_member", "selected")) AND NOT \(chosen("bench_member", "excluded")) \(order)"),
      ("Flutter's, albums only", "\(columns) WHERE \(chosen("bench_member", "selected")) AND NOT \(chosen("bench_member", "excluded")) AND ?1 \(order)"),
      ("asked per photo, Recents derived", "\(columns) WHERE \(shownOnDevice("d").replacingOccurrences(of: "?2", with: "1")) AND ?1 \(order)"),
      ("nothing asked", "\(columns) WHERE ?1 \(order)"),
    ]
    for (name, sql) in shapes {
      try await measure("device half, \(name)", 7) {
        try await db.read { s in
          let argument: any Bindable = sql.contains("owner_id = ?1") ? seed.viewer : 1
          var sum: Int64 = 0
          try s.each(sql, [argument]) { sum &+= $0.long(0) &+ $0.long(1) &+ $0.long(2) }
          return sum
        }
      }
    }
    for (name, sql) in [("excluded", MainTimeline.excludedRows), ("shared", MainTimeline.sharedRows)] {
      try await measure("device half, \(name) photos as a set", 7) {
        try await db.read { s in
          var set = RowSet()
          try s.each(sql, [1]) { set.insert($0.long(0)) }
          return set.contains(1)
        }
      }
    }
    try await measure("device half, matches as a set", 7) {
      try await db.read { s in
        var set = RowSet()
        try s.each(MainTimeline.copies, [seed.viewer, 1]) { if $0.bool(2) { set.insert($0.long(0)) } }
        return set.contains(1)
      }
    }
    // Backup's scope, per photo and as a set that SQLite builds.
    for (name, scope) in [
      ("asked per photo", "(\(selectedForBackup))"),
      ("as sets", "(\(selectedForBackupAsSets))"),
    ] {
      try await measure("backup scope of all, \(name)", 7) {
        try await db.read { try $0.long("SELECT count(*) FROM device_asset d WHERE ?1 AND \(scope)", 1, 1) }
      }
      try await measure("backup scope of the newest 500, \(name)", 7) {
        try await db.read { s in
          try s.query("SELECT d.row_key FROM device_asset d WHERE ?1 AND \(scope) ORDER BY d.created_at DESC, d.row_key DESC LIMIT 500", 1, 1) { $0.long(0) }.count
        }
      }
    }
    try await db.write { t in
      try t.execute("DROP TABLE bench_member")
      try t.execute("DROP TABLE bench_copy")
    }
  }

  private func timelines(_ db: CoreDatabase) async throws {
    for view in LibraryView.allCases { try await measure("snapshot \(view)", 15) { try await snapshot(db, view) } }
    let whole = try await snapshot(db, .both)
    report("snapshot of \(whole.count), \(whole.sectionStarts.count) days")
    // What SQLite alone takes: the rows are stepped over and two columns read.
    for sql in MainTimeline(account: seed.account).statements {
      let args: [(any Bindable)?] = sql.contains("?2") ? [seed.viewer, 1] : sql.contains("c.account = ?1") ? [1] : sql.contains("?1") ? [seed.viewer] : []
      let name = sql.split(separator: "\n").prefix(2).map { $0.trimmingCharacters(in: .whitespaces) }.joined(separator: " ").prefix(70)
      try await measure("only \(name)", 7) {
        try await db.read { s in
          var sum: Int64 = 0
          try s.each(sql, args) { sum &+= $0.long(0) &+ $0.long(1) }
          return sum
        }
      }
    }
    for count in [1, 100, 500] {
      let rows = Set((0..<count).map { whole.keysLow[$0 * (whole.count / count)] })
      try await measure("patch \(count) tiles", 30) {
        try await db.read { try MainTimeline(account: seed.account).retiled($0, whole, rows: rows, version: 2) }
      }
    }
    try await measure("position of a key, at the end", 30) { whole.position(of: whole.key(whole.count - 1)) }
    let (album, space) = try await db.read { sql in
      (
        try sql.single("SELECT album_id FROM remote_album_asset GROUP BY 1 ORDER BY count(*) DESC LIMIT 1") { $0.id(0) } ?? seed.viewer,
        try sql.single("SELECT space_id FROM shared_space_asset GROUP BY 1 ORDER BY count(*) DESC LIMIT 1") { $0.id(0) } ?? seed.viewer
      )
    }
    let others: [(String, any DatabaseTimeline)] = [
      ("album", AlbumTimeline(viewer: seed.viewer, album: album)), ("space", SpaceTimeline(space: space)),
      ("device album", DeviceAlbumTimeline(viewer: seed.viewer, album: "Live Photos")), ("Recents", DeviceAlbumTimeline(viewer: seed.viewer, album: "Recents")),
    ]
    for (name, timeline) in others {
      let count = try await db.read { try timeline.snapshot($0, version: 1) }.count
      try await measure("\(name) of \(count)", 15) { try await db.read { try timeline.snapshot($0, version: 1) } }
    }
    // An album with everything in it.
    let all = RemoteId(high: 1, low: 1)
    try await db.write { t in
      try t.upsert(.remoteAlbum, all, "All", "", 0, 0, nil, true, "desc")
      try t.execute("INSERT INTO remote_album_asset SELECT ?1, id, 1 FROM remote_asset", all)
      try t.execute("INSERT INTO shared_space_asset SELECT ?1, id, 1 FROM remote_asset", all)
    }
    for (name, timeline) in [("album", AlbumTimeline(viewer: seed.viewer, album: all)), ("space", SpaceTimeline(space: all))] as [(String, any DatabaseTimeline)] {
      let count = try await db.read { try timeline.snapshot($0, version: 1) }.count
      try await measure("\(name) of \(count)", 5) { try await db.read { try timeline.snapshot($0, version: 1) } }
    }
    try await db.write { t in
      try t.deleteAlbum(all)
      try t.deleteSpace(all)
    }
  }

  private func backup(_ db: CoreDatabase) async throws {
    report("\(try await db.read { try $0.backupSummary(seed.session) })")
    try await measure("backup counts", 15) { try await db.read { try $0.backupSummary(seed.session) } }
    try await measure("backup first page of 500", 15) { try await db.read { try $0.backupWork(seed.session, limit: 500) } }
    try await measure("backup all pages of 500", 7) {
      var cursor: BackupCursor?
      repeat {
        guard case .page(_, let next) = try await db.read({ [cursor] in
          try $0.backupWork(seed.session, after: cursor, limit: 500, hashedOnly: false)
        }) else { return }
        cursor = next
      } while cursor != nil
    }
  }

  private func changes(_ db: CoreDatabase) async throws {
    let asset = try await db.read { try $0.single("SELECT id FROM remote_asset LIMIT 1") { $0.id(0) } } ?? seed.viewer
    let flag = Mutex(false)
    func toggle() async throws {
      let next = flag.withLock { $0.toggle(); return $0 }
      try await db.write { try $0.setFavorite(asset, next) }
    }
    try await measure("write one favorite, nobody watching", 50) { try await toggle() }
    // The flow runs no query of its own here: this is what noticing costs.
    let heard = Mutex(0)
    let updates = db.observe(MainTimeline(account: seed.account).statements) { _ in }
    let task = Task { for try await _ in updates { heard.withLock { $0 += 1 } } }
    while heard.withLock({ $0 }) == 0 { await Task.yield() }
    try await measure("write one favorite until a watcher has read", 50) {
      let before = heard.withLock { $0 }
      try await toggle()
      while heard.withLock({ $0 }) == before { await Task.yield() }
    }
    task.cancel()
  }

  private func commits(_ db: CoreDatabase) async throws {
    let insert = { (db: CoreDatabase, i: Int) in try await db.write { try $0.upsert(.remoteAlbumAsset, RemoteId(high: 5, low: UInt64(i)), seed.viewer) } }
    let i = Mutex(0)
    func next() -> Int { i.withLock { $0 += 1; return $0 } }
    try await measure("commit of one row, on the disk", 100) { try await insert(db, next()) }
    for (name, pragma) in [("handed to the drive (fullfsync off)", "fullfsync = 0"), ("handed to the system (NORMAL)", "synchronous = NORMAL")] {
      try await db.write { _ in }
      let other = try await CoreDatabase.open(path: path, readers: 0, durability: .disk)
      try await other.pragma(pragma)
      try await measure("commit of one row, \(name)", 100) { try await insert(other, next()) }
      await other.close()
    }
  }

  private func writes(_ db: CoreDatabase) async throws {
    let rows = try await db.read { sql in
      try sql.query("SELECT id, owner_id, checksum, name, type, visibility, created_at, updated_at, thumb_hash FROM remote_asset LIMIT 5000") {
        var row = RemoteAssetRow(
          id: $0.id(0), ownerId: $0.id(1), checksum: $0.blob(2), name: $0.text(3), type: $0.text(4), visibility: $0.text(5), createdAt: $0.long(6),
          updatedAt: $0.long(7)
        )
        row.uploadedAt = $0.long(6)
        row.localDateTime = $0.long(6)
        row.thumbHash = $0.blobOrNil(8)
        return row
      }
    }
    func upsert(_ rows: [RemoteAssetRow]) async throws { try await db.write { try $0.upsertAssets(rows, viewer: seed.viewer, now: 0, zone: seed.zone) } }
    try await measure("upsert 5000 assets again", 7) { try await upsert(rows) }
    var fresh: UInt64 = 0
    var random = SplitMix64(7)
    var new: [[RemoteAssetRow]] = []
    for _ in 0..<7 {
      new.append(rows.map { row in
        var row = row
        fresh += 1
        row.id = RemoteId(high: 0x2222_2222_2222_4222, low: fresh)
        row.checksum = random.bytes(20)
        return row
      })
    }
    for (i, batch) in new.enumerated() { try await measure("insert 5000 new assets, \(i)", 1) { try await upsert(batch) } }
    try await measure("insert 5000 album links", 7) {
      fresh += 1
      let album = RemoteId(high: 0x3333_3333_3333_4333, low: fresh)
      try await db.write { t in for row in rows { try t.upsert(.remoteAlbumAsset, album, row.id) } }
    }
    let photos = try await db.read { sql in try sql.query("SELECT row_key FROM device_asset LIMIT 5000") { $0.long(0) } }
    try await measure("5000 device photos with another favorite, 1 by 1 in one commit", 3) {
      try await db.write { t in for row in photos { try t.run("UPDATE device_asset SET is_favorite = 1 - is_favorite WHERE row_key = ?1", row) } }
    }
    try await measure("inherit checksums, nothing to inherit", 5) { try await db.write { try $0.inheritChecksums() } }
    // As on a new phone: nothing hashed, every uploaded photo has its iCloud id on the server.
    try await db.write { t in
      try t.execute("UPDATE device_asset SET cloud_id = 'cloud ' || row_key")
      try t.execute("""
        INSERT INTO remote_asset_cloud_id SELECT r.id, d.cloud_id, d.created_at, d.adjusted_at, NULL, NULL, 1
        FROM device_asset d JOIN remote_asset r ON r.checksum = d.checksum WHERE r.owner_id = ?1 GROUP BY r.id
        """, seed.viewer)
      try t.execute("UPDATE device_asset SET checksum = NULL, paired_checksum = NULL, state = 'pending'")
    }
    let inherited = Mutex(0)
    try await measure("inherit checksums of a new phone", 1) {
      let count = try await db.write { try $0.inheritChecksums() }
      inherited.withLock { $0 = count }
    }
    report("inherited \(inherited.withLock { $0 })")
    let writing = Task { for _ in 0..<5 { try await upsert(rows) } }
    try await measure("snapshot while writing", 5) { try await snapshot(db, .both) }
    try await writing.value
  }

  private func reset(_ db: CoreDatabase) async throws {
    try await measure("begin a reset", 1) { try await db.write { try $0.beginReset() } }
    try await db.write { t in for table in RemoteTable.allCases { try t.execute("UPDATE \(table.table) SET mark = \(mark)") } }
    try await measure("sweep when everything came back", 1) { try await db.write { try $0.completeSync(seed.session, now: 1) } }
    try await db.write { try $0.beginReset() }
    try await measure("sweep in steps of 5000 when nothing came back", 1) {
      var steps: [Double] = []
      while true {
        let gone = Mutex(0)
        steps.append(try await clock.measure {
          let count = try await db.write { try $0.sweep(limit: 5000) }
          gone.withLock { $0 = count }
        } / .milliseconds(1))
        if gone.withLock({ $0 }) == 0 { break }
      }
      report("\(steps.count) steps, longest \(Int(steps.max() ?? 0)) ms")
    }
    try await db.write { _ = try $0.completeSync(seed.session, now: 1) }
    try await measure("snapshot of the device alone", 7) { try await snapshot(db, .both) }
  }
}

extension CoreDatabase {
  /// For comparing: on the writer, outside a transaction.
  fileprivate func pragma(_ pragma: String) async throws { try await writer.pragma(pragma) }
}

extension Connection {
  fileprivate func pragma(_ pragma: String) throws { try opened().script("PRAGMA \(pragma)") }
}
