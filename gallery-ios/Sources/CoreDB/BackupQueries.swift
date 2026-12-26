import CoreAPI
import CoreModel
import Foundation

extension Sql {
  /// The plan, derived: selected photos that can be read and that the server has in no form, and Live Photos whose video it
  /// lacks, newest first. A trashed, archived or locked copy is a copy, and so is what others share with the user where they chose
  /// so (`skipShared`). `hashedOnly` leaves out what still has to be hashed.
  public func backupWork(
    _ session: Session, after: BackupCursor? = nil, limit: Int, hashedOnly: Bool = true
  ) throws -> BackupWork {
    guard try isComplete(session) else { return .checking }
    let items = try query(
      workStatement, session.account.userId, accountId(session.account), after?.createdAt ?? .max, after?.row ?? .max, limit,
      hashedOnly, row: backupItem
    )
    let last = items.count == limit ? items.last : nil
    return .page(items, next: last.map { BackupCursor(createdAt: $0.version.createdAt, row: $0.row.low) })
  }

  public func backupSummary(_ session: Session) throws -> BackupSummary {
    guard try isComplete(session) else { return .checking }
    let counts = try single(countsStatement, session.account.userId, accountId(session.account)) { row in
      var counts = BackupCounts()
      counts.unsupported = row.int(8)
      counts.shared = row.int(10)
      counts.total = row.int(0) - counts.unsupported - counts.shared
      counts.backedUp = row.int(1)
      counts.inherited = row.int(2)
      counts.inServerTrash = row.int(3)
      counts.needsVideo = row.int(4)
      counts.waiting = row.int(5)
      counts.inCloud = row.int(6)
      counts.hashing = row.int(7)
      counts.unreadable = row.int(9)
      return counts
    }
    return .known(counts ?? BackupCounts())
  }
}

extension Sql {
  /// See `BackupFacts.deletedOnServer`. Nil while checking.
  public func deletedOnServer(_ session: Session) throws -> [DeletedOnServer]? {
    guard try isComplete(session) else { return nil }
    return try query(deletedOnServerStatement, session.account.userId, accountId(session.account)) { row in
      DeletedOnServer(
        device: DeviceKey(row.text(0)), row: RowKey(low: row.long(1)), name: row.text(2), createdAt: row.long(5), sha1: row.blob(3),
        version: DeviceVersion(
          adjustedAt: row.longOrNil(4), createdAt: row.long(5), width: row.longOrNil(6).map(Int.init),
          height: row.longOrNil(7).map(Int.init), resourceName: row.text(8)
        ),
        isInherited: row.bool(9), isInTrash: row.bool(10)
      )
    }
  }
}

/// The bytes the user's server had and keeps no more, from both ends: an uploaded asset of theirs in the trash as of this sync,
/// or one a sync deleted. A photo with them counts only while no asset of the user's has them untrashed, stale ones too: in
/// the timeline, the archive or the locked folder the server still has them.
let deletedOnServerStatement = """
  WITH deleted (checksum) AS (
    SELECT r.checksum FROM remote_asset r
    WHERE r.owner_id = ?1 AND r.deleted_at IS NOT NULL AND r.library_id IS NULL AND r.mark = \(mark)
    UNION SELECT g.checksum FROM remote_asset_gone g WHERE g.owner_id = ?1
  )
  SELECT d.id, d.row_key, d.name, d.checksum, d.adjusted_at, d.created_at, d.width, d.height, d.resource_name, d.inherited,
    EXISTS (
      SELECT 1 FROM remote_asset r
      WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NOT NULL AND r.library_id IS NULL AND r.mark = \(mark)
    )
  FROM deleted x CROSS JOIN device_asset d ON d.checksum = x.checksum
  WHERE d.available = 1
  AND NOT EXISTS (SELECT 1 FROM remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.deleted_at IS NULL)
  AND \(selectedForBackup)
  ORDER BY d.created_at DESC, d.row_key DESC
  """

/// Of `device_asset d`. `task` is the server row to attach a video to, or NULL.
func backupItemOf(_ task: String) -> String {
  """
  d.row_key, d.id, \(task), d.name, d.checksum, d.paired_checksum, d.previous_checksum,
    d.adjusted_at, d.created_at, d.width, d.height, d.resource_name, d.playback_style = 'livePhoto', d.in_cloud, d.type, d.inherited
  """
}

let backupItemColumns: Int32 = 16

func backupItem(_ row: Row) -> BackupItem {
  BackupItem(
    row: RowKey(low: row.long(0)), device: DeviceKey(row.text(1)),
    task: row.idOrNil(2).map { .attachVideo(to: $0) } ?? .upload, name: row.text(3), sha1: row.blobOrNil(4),
    pairedSha1: row.blobOrNil(5), previousSha1: row.blobOrNil(6),
    version: DeviceVersion(
      adjustedAt: row.longOrNil(7), createdAt: row.long(8), width: row.longOrNil(9).map(Int.init),
      height: row.longOrNil(10).map(Int.init), resourceName: row.text(11)
    ),
    isLivePhoto: row.bool(12), inCloud: row.bool(13), type: DeviceAssetType(rawValue: row.text(14)) ?? .image, isInherited: row.bool(15)
  )
}

/// In an album the account (?2) selected, and in none it excluded. Recents holds every photo that is not shared. Asked per photo,
/// for a page; `selectedForBackupAsSets` is the same for all of them, where building two sets first is a third of the work.
let selectedForBackup = isSelectedForBackup("d")

func isSelectedForBackup(_ row: String) -> String { scope(row) { isIn(row, $0) } }

let selectedForBackupAsSets = scope("d") { selection in
  """
  d.row_key IN (
    SELECT m.row_key FROM device_album_choice c CROSS JOIN device_album a ON a.id = c.album_id
    CROSS JOIN device_album_asset m ON m.album_key = a.album_key WHERE c.account = ?2 AND c.selection = '\(selection)'
  )
  """
}

private func scope(_ row: String, _ isIn: (String) -> String) -> String {
  """
  (
    \(row).is_shared = 0 AND (
      SELECT count(*) FROM device_album_choice c JOIN device_album a ON a.id = c.album_id
      WHERE c.account = ?2 AND c.selection = 'selected' AND a.kind = 'library'
    ) > 0
    OR \(isIn("selected"))
  ) AND NOT (\(isIn("excluded")))
  """
}

/// The server sent a list and this is not on it. No list means everything is accepted.
let unsupported = """
  (
    EXISTS (SELECT 1 FROM server_media_type WHERE account = ?2)
    AND NOT EXISTS (SELECT 1 FROM server_media_type t WHERE t.account = ?2 AND t.extension = d.extension)
  )
  """

/// The viewer's rows with the photo's bytes. A stale one is none.
let onServer = "remote_asset r WHERE r.checksum = d.checksum AND r.owner_id = ?1 AND r.mark = \(mark)"

/// The untrashed server row of a Live Photo that has no video, when no other row of it has one.
let withoutVideo = """
  CASE WHEN d.playback_style = 'livePhoto'
    AND NOT EXISTS (SELECT 1 FROM \(onServer) AND r.deleted_at IS NULL AND r.live_photo_video_id IS NOT NULL)
  THEN (SELECT min(r.id) FROM \(onServer) AND r.deleted_at IS NULL) END
  """

/// The account chose to leave out what others share with it, and somebody else's asset with these bytes shows in its timeline.
/// Nobody backs that up but its owner: it is no copy of the user's, and once it shows no more the photo is work like any other. Of
/// a Live Photo the other asset has a video too, or the video would be nowhere. Only asked of photos without a copy of the user's own.
let shared = """
  (
    (SELECT skip_shared FROM account WHERE id = ?2) = 1 AND EXISTS (
      SELECT 1 FROM remote_asset r LEFT JOIN stack s ON s.id = r.stack_id
      WHERE r.checksum = d.checksum AND r.mark = \(mark)
      AND (d.playback_style <> 'livePhoto' OR r.live_photo_video_id IS NOT NULL)
      AND \(MainTimeline.showsOfOthers)
    )
  )
  """

/// Whether a photo is work at all.
let isWorkCondition = """
  d.available = 1 AND d.state <> 'unreadable'
  AND (NOT EXISTS (SELECT 1 FROM \(onServer)) AND NOT \(shared) OR \(withoutVideo) IS NOT NULL)
  AND \(selectedForBackup)
  AND NOT \(unsupported)
  """

// Photos on the server come only as Live Photos without a video, so the rest is decided from the index.
let workStatement = """
  SELECT \(backupItemOf(withoutVideo))
  FROM device_asset d
  WHERE (d.created_at, d.row_key) < (?3, ?4)
  AND (d.checksum IS NOT NULL OR NOT ?6)
  AND \(isWorkCondition)
  ORDER BY d.created_at DESC, d.row_key DESC
  LIMIT ?5
  """

// server: 2 an untrashed copy, 1 only trashed ones, NULL none.
let countsStatement = """
  WITH photos AS MATERIALIZED (
    SELECT d.state AS state, d.in_cloud AS in_cloud, d.inherited AS inherited, \(unsupported) AS unsupported, (
      SELECT max(CASE WHEN r.deleted_at IS NULL THEN 2 ELSE 1 END) FROM \(onServer)
    ) AS server, \(withoutVideo) IS NOT NULL AS lacks_video, \(shared) AS shared
    FROM device_asset d INDEXED BY device_asset_backup
    WHERE d.available = 1 AND \(selectedForBackupAsSets)
  )
  SELECT count(*),
    count(*) FILTER (WHERE server = 2 AND NOT lacks_video),
    count(*) FILTER (WHERE server = 2 AND NOT lacks_video AND inherited = 1),
    count(*) FILTER (WHERE server = 1),
    count(*) FILTER (WHERE server = 2 AND lacks_video),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state <> 'unreadable' AND NOT shared),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state <> 'unreadable' AND NOT shared AND in_cloud = 1),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'pending' AND in_cloud = 0),
    count(*) FILTER (WHERE server IS NULL AND unsupported),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND state = 'unreadable'),
    count(*) FILTER (WHERE server IS NULL AND NOT unsupported AND shared)
  FROM photos
  """
