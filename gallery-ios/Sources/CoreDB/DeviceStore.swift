import CoreAPI
import CoreModel
import Foundation

/// The device tables, as CoreDevice uses them.
public struct DeviceStore: DeviceIndexStore {
  private let db: CoreDatabase
  private let zone: @Sendable () -> TimeZone

  public init(_ db: CoreDatabase, zone: @escaping @Sendable () -> TimeZone = { .autoupdatingCurrent }) {
    self.db = db
    self.zone = zone
  }

  // Scans

  public func changeToken() async throws -> Data? { try await db.read { try $0.changeToken() } }

  public func known(_ keys: Set<DeviceKey>?) async throws -> [DeviceKey: KnownPhoto] {
    try await db.read { sql in
      guard let keys else { return try known(sql, "", []) }
      return try keys.reduce(into: [:]) { out, key in
        out.merge(try known(sql, "WHERE id = ?1", [key.localIdentifier])) { $1 }
      }
    }
  }

  public func knownShared() async throws -> [DeviceKey: KnownPhoto] { try await db.read { try known($0, "WHERE is_shared = 1", []) } }

  private func known(_ sql: Sql, _ which: String, _ args: [(any Bindable)?]) throws -> [DeviceKey: KnownPhoto] {
    var out: [DeviceKey: KnownPhoto] = [:]
    try sql.each("""
      SELECT id, modified_at, created_at, width, height, is_favorite, is_shared, available, burst_id, burst_role
      FROM device_asset \(which)
      """, args) { row in
      let look = PhotoLook(
        modifiedAt: row.longOrNil(1), createdAt: row.long(2), width: row.longOrNil(3).map(Int.init),
        height: row.longOrNil(4).map(Int.init), isFavorite: row.bool(5), burst: burstPlace(row, 8)
      )
      out[DeviceKey(row.text(0))] = KnownPhoto(look: look, isShared: row.bool(6), isAvailable: row.bool(7))
    }
    return out
  }

  public func put(_ photos: [DevicePhoto]) async throws {
    let zone = zone()
    try await db.write { transaction in
      for photo in photos { try transaction.putDeviceAsset(photo, zone: zone) }
    }
  }

  public func putAlbums(_ albums: [AlbumUpdate]) async throws {
    try await db.write { transaction in
      let rows = try transaction.deviceRows(albums.reduce(0) { $0 + ($1.members?.count ?? 0) })
      for album in albums {
        let key = try transaction.putDeviceAlbum(id: album.id, name: album.name, kind: album.kind, updatedAt: album.updatedAt)
        guard let members = album.members else { continue }
        var photos = Set<Int64>()
        for member in members { if let row = try rows(member) { photos.insert(row) } }
        if album.isPartial {
          for row in photos { try transaction.execute("INSERT OR IGNORE INTO device_album_asset VALUES (?1, ?2)", key, row) }
        } else {
          try transaction.setPhotos(ofAlbum: key, to: photos)
        }
      }
    }
  }

  public func setAlbums(_ albums: [DeviceKey: Set<String>]) async throws {
    try await db.write { transaction in
      let keys = try transaction.query("SELECT id, album_key FROM device_album WHERE kind IN ('user', 'smart')") { ($0.text(0), $0.long(1)) }
      let known = Dictionary(uniqueKeysWithValues: keys)
      for (photo, ids) in albums {
        guard let row = try transaction.deviceRow(photo) else { continue }
        let stays = try transaction.query("""
          SELECT m.album_key FROM device_album_asset m JOIN device_album a ON a.album_key = m.album_key
          WHERE m.row_key = ?1 AND a.kind NOT IN ('user', 'smart')
          """, row) { $0.long(0) }
        try transaction.setAlbums(of: row, to: Set(stays).union(ids.compactMap { known[$0] }))
      }
    }
  }

  public func finish(_ end: ScanEnd) async throws {
    try await db.write { transaction in
      for key in end.removed { if let row = try transaction.deviceRow(key) { try transaction.deleteDeviceAsset(row) } }
      for key in end.unavailable { if let row = try transaction.deviceRow(key) { try transaction.markUnavailable(row) } }
      if let albums = end.albums {
        let known = try transaction.query("""
          SELECT a.id, a.album_key, EXISTS (SELECT 1 FROM device_album_choice c WHERE c.album_id = a.id AND c.selection <> 'none')
          FROM device_album a
          """) { (id: $0.text(0), key: $0.long(1), isChosen: $0.bool(2)) }
        for album in known where !albums.contains(album.id) {
          // Somebody chose it: it stays listed, empty, for them to take it off.
          if album.isChosen {
            try transaction.markDeviceAlbumGone(album.key, id: album.id)
          } else {
            try transaction.deleteDeviceAlbum(id: album.id)
          }
        }
      }
      try transaction.setChangeToken(end.token)
    }
  }

  public func refreshDays() async throws {
    let zone = zone()
    try await db.write { try $0.refreshDays(zone: zone) }
  }

  // iCloud ids

  public func withoutCloudId(after key: DeviceKey?, limit: Int) async throws -> [DeviceKey] {
    try await db.read {
      try $0.query(
        "SELECT id FROM device_asset WHERE cloud_id IS NULL AND available = 1 AND id > ?1 ORDER BY id LIMIT ?2",
        key?.localIdentifier ?? "", limit
      ) { DeviceKey($0.text(0)) }
    }
  }

  public func setCloudIds(_ ids: [DeviceKey: String]) async throws {
    if ids.isEmpty { return }
    try await db.write { transaction in
      for (key, id) in ids { if let row = try transaction.deviceRow(key) { try transaction.setCloudId(row, id) } }
    }
  }

  public func inheritChecksums() async throws -> Int { try await db.write { try $0.inheritChecksums() } }

  public func cloudIdChanges() -> AsyncThrowingStream<Void, any Error> {
    db.observe(["SELECT 1 FROM remote_asset_cloud_id"]) { _ in }
  }

  // Albums

  public func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> {
    db.observe([recentsStatement, albumsStatement]) { sql in
      let id = try account.flatMap { try sql.accountId($0) }
      func album(_ row: Row) -> DeviceAlbum {
        DeviceAlbum(
          id: row.text(0), name: row.text(1), kind: DeviceAlbumKind(rawValue: row.text(2)) ?? .user, count: row.int(4),
          newest: row.textOrNil(6).map { DeviceKey($0) }, newestAt: row.longOrNil(5),
          selection: AlbumSelection(rawValue: row.text(3)) ?? .none
        )
      }
      let recents = try sql.query(recentsStatement, nil, id, row: album)
      let others = try sql.query(albumsStatement, nil, id, row: album)
      return recents + others.sorted {
        $0.count != $1.count ? $0.count > $1.count : $0.name != $1.name ? $0.name < $1.name : $0.id < $1.id
      }
    }
  }

  public func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws {
    try await db.write { transaction in
      for (album, selection) in choices { try transaction.chooseAlbum(account, album, selection) }
    }
  }

  public func kinds(_ albums: Set<String>) async throws -> [String: DeviceAlbumKind] {
    try await db.read { sql in
      let known = try sql.query("SELECT id, kind FROM device_album") { ($0.text(0), DeviceAlbumKind(rawValue: $0.text(1)) ?? .user) }
      return Dictionary(uniqueKeysWithValues: known).filter { albums.contains($0.key) }
    }
  }

  // Hashing

  public func hashQueue(
    _ account: AccountKey, _ queue: HashQueue, now: Int64, limit: Int, except: Set<Int64>
  ) async throws -> [HashJob] {
    try await db.read { sql in
      let account = try sql.accountId(account)
      var jobs: [HashJob] = []
      // Each is one walk along an index, the newest first without sorting.
      for statement in queueStatements(queue) where jobs.count < limit {
        for job in try sql.query(statement, limit + except.count, account, now, row: hashJob) where jobs.count < limit {
          if !except.contains(job.row) { jobs.append(job) }
        }
      }
      return jobs
    }
  }

  public func nextRetry(_ account: AccountKey, after now: Int64) async throws -> Int64? {
    try await db.read { sql in
      try sql.single(nextRetryStatement, nil, try sql.accountId(account), now) { $0.longOrNil(0) } ?? nil
    }
  }

  public func hashChanges() -> AsyncThrowingStream<Void, any Error> { db.observe([hashCountsStatement]) { _ in } }

  public func hashCounts(_ account: AccountKey) -> AsyncThrowingStream<HashCounts, any Error> {
    db.observe([hashCountsStatement]) { sql in
      var counts = HashCounts()
      try sql.each(hashCountsStatement, [nil, try sql.accountId(account)]) { row in
        let count = row.int(4), reason = row.textOrNil(3).flatMap { HashFailure(rawValue: $0) }
        if row.text(0) == "hashed" {
          counts.hashed += count
          if row.bool(2) { counts.inherited += count }
        } else if let reason {
          counts.failed[reason, default: 0] += count
        } else if row.bool(1) {
          counts.inCloud += count
        } else {
          counts.waiting += count
        }
      }
      return counts
    }
  }

  public func storeHashes(_ results: [(HashJob, HashResult)]) async throws {
    try await db.write { transaction in
      for (job, result) in results { try transaction.storeHash(job, result) }
    }
  }

  public func retryFailed() async throws {
    try await db.write { transaction in
      try transaction.run("UPDATE device_asset SET state = 'pending' WHERE state = 'unreadable'")
      try transaction.execute("DELETE FROM device_hash_failure")
    }
  }

  public func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool {
    try await db.write { transaction in
      guard let row = try transaction.deviceRow(key) else { return false }
      return try transaction.setChecksum(row, version, sha1: sha1, paired: paired)
    }
  }

  public func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws {
    try await db.write { transaction in
      if let row = try transaction.deviceRow(key) { try transaction.rememberUploaded(row, sha1: sha1) }
    }
  }
}

extension Transaction {
  fileprivate func deviceRow(_ key: DeviceKey) throws -> Int64? {
    try single("SELECT row_key FROM device_asset WHERE id = ?1", key.localIdentifier) { $0.long(0) }
  }

  /// Looks rows up one by one, or reads all of them once when there are many to look up.
  fileprivate func deviceRows(_ count: Int) throws -> (DeviceKey) throws -> Int64? {
    if count < 500 { return { [self] in try deviceRow($0) } }
    let all = try query("SELECT id, row_key FROM device_asset") { (DeviceKey($0.text(0)), $0.long(1)) }
    let rows = Dictionary(uniqueKeysWithValues: all)
    return { rows[$0] }
  }

  fileprivate func storeHash(_ job: HashJob, _ result: HashResult) throws {
    switch result {
    case let .hashed(sha1, paired, isLocal):
      guard try setChecksum(job.row, job.version, sha1: sha1, paired: paired) else { return }
      if isLocal, let row = try deviceRow(job.key) { try setInCloud(row, false) }
    case let .inCloud(retryAt):
      guard try isCurrent(job) else { return }
      try setInCloud(job.row, true)
      try fail(job, inCloudReason, job.attempts, retryAt)
    case let .failed(reason, retryAt, giveUp):
      guard try isCurrent(job) else { return }
      // One that has a checksum, which somebody else's bytes gave it, keeps it.
      if giveUp { try run("UPDATE device_asset SET state = 'unreadable' WHERE row_key = ?1 AND state = 'pending'", job.row) }
      try fail(job, reason.rawValue, job.attempts + 1, retryAt)
    }
  }

  private func isCurrent(_ job: HashJob) throws -> Bool {
    let v = job.version
    return try single(
      "SELECT 1 FROM device_asset WHERE \(sameVersion)", job.row, v.adjustedAt, v.createdAt, v.width, v.height, v.resourceName,
      row: { _ in true }
    ) ?? false
  }

  private func fail(_ job: HashJob, _ reason: String, _ attempts: Int, _ retryAt: Int64) throws {
    try execute("""
      INSERT INTO device_hash_failure VALUES (?1, ?2, ?3, ?4)
      ON CONFLICT (row_key) DO UPDATE SET reason = excluded.reason, attempts = excluded.attempts, retry_at = excluded.retry_at
      """, job.row, reason, attempts, retryAt)
  }
}

/// Not a failure of the photo's. Kept beside them, because it too waits for its time.
private let inCloudReason = "inCloud"

/// The longest a failed photo is left alone.
private let longestWait: Int64 = 86_400_000

private let recentsStatement = """
  SELECT a.id, a.name, a.kind, c.selection, (
    SELECT count(*) FROM device_asset d WHERE d.is_shared = 0 AND d.available = 1 AND \(isShownByPhotos("d"))
  ),
    n.created_at, n.id
  FROM device_album a LEFT JOIN device_album_choice c ON c.account = ?2 AND c.album_id = a.id
  LEFT JOIN (
    SELECT id, created_at FROM device_asset d WHERE is_shared = 0 AND available = 1 AND \(isShownByPhotos("d")) ORDER BY created_at DESC, row_key DESC LIMIT 1
  ) n
  WHERE a.kind = 'library'
  """

private let albumsStatement = """
  SELECT a.id, a.name, a.kind, c.selection, count(d.row_key), max(d.created_at), d.id
  FROM device_album a LEFT JOIN device_album_choice c ON c.account = ?2 AND c.album_id = a.id
  LEFT JOIN device_album_asset m ON m.album_key = a.album_key
  LEFT JOIN device_asset d ON d.row_key = m.row_key AND d.available = 1 AND \(isShownByPhotos("d"))
  WHERE a.kind <> 'library' GROUP BY a.album_key
  """

private let jobColumns = """
  SELECT d.row_key, d.id, d.name, d.type, d.playback_style = 'livePhoto', d.adjusted_at, d.created_at, d.width, d.height,
    d.resource_name, coalesce(f.attempts, 0)
  """

private func hashJob(_ row: Row) -> HashJob {
  HashJob(
    row: row.long(0), key: DeviceKey(row.text(1)), name: row.text(2), type: DeviceAssetType(rawValue: row.text(3)) ?? .image,
    isLivePhoto: row.bool(4),
    version: DeviceVersion(
      adjustedAt: row.longOrNil(5), createdAt: row.long(6), width: row.longOrNil(7).map(Int.init),
      height: row.longOrNil(8).map(Int.init), resourceName: row.text(9)
    ),
    attempts: row.int(10)
  )
}

// A time the clock has not come near is no reason to wait: it was set back.
private let isDue = "(f.retry_at IS NULL OR f.retry_at <= ?3 OR f.retry_at > ?3 + \(longestWait))"

/// What is hashed for the account (?2): more than shows, so that a server photo is known to be on the device whatever is selected
/// for backup. The library, but for what is in an excluded album, and iCloud shared albums only when selected.
private let isHashed = """
  (NOT \(isIn("d", "excluded")) AND (d.is_shared = 0 OR \(isIn("d", "selected"))))
  """

private func queueStatements(_ queue: HashQueue) -> [String] {
  func statement(_ condition: String) -> String {
    """
    \(jobColumns)
    FROM device_asset d LEFT JOIN device_hash_failure f ON f.row_key = d.row_key
    WHERE d.available = 1 AND \(condition)
    ORDER BY d.created_at DESC LIMIT ?1
    """
  }
  let states = ["pending", "unreadable"]
  switch queue {
  case .local:
    return states.flatMap { state in
      [selectedForBackup, "NOT \(selectedForBackup) AND \(isHashed)"].map {
        statement("d.state = '\(state)' AND \(isDue) AND \($0)")
      }
    }
  case let .cloud(types):
    let types = types.map { "'\($0.rawValue)'" }.sorted().joined(separator: ", ")
    return states.map {
      statement("""
        d.state = '\($0)' AND d.in_cloud = 1 AND d.type IN (\(types))
        AND (f.reason = '\(inCloudReason)' OR \(isDue)) AND \(selectedForBackup)
        """)
    }
  case .inherited:
    return [statement("d.inherited = 1 AND \(isDue) AND \(isHashed)")]
  }
}

private let nextRetryStatement = """
  SELECT min(f.retry_at) FROM device_hash_failure f JOIN device_asset d ON d.row_key = f.row_key
  WHERE d.available = 1 AND \(isHashed) AND f.retry_at > ?3
  """

/// What is hashed for the account (?2), as `isHashed`, by sets: for all photos at once.
private let hashCountsStatement = """
  SELECT d.state, d.in_cloud, d.inherited, f.reason, count(*)
  FROM device_asset d LEFT JOIN device_hash_failure f ON f.row_key = d.row_key
  WHERE d.available = 1 AND d.row_key NOT IN \(chosen("excluded")) AND (d.is_shared = 0 OR d.row_key IN \(chosen("selected")))
  GROUP BY d.state, d.in_cloud, d.inherited, f.reason
  """

private func chosen(_ selection: String) -> String {
  """
  (
    SELECT m.row_key FROM device_album_choice c CROSS JOIN device_album a ON a.id = c.album_id
    CROSS JOIN device_album_asset m ON m.album_key = a.album_key WHERE c.account = ?2 AND c.selection = '\(selection)'
  )
  """
}
