import CoreAPI
import Foundation

// The sync status page (29.2): what it counts, and the reset that empties everything.

extension Sql {
  public func storedCounts() throws -> StoredCounts {
    let counts = try single(
      """
      SELECT (SELECT count(*) FROM device_asset), (SELECT count(*) FROM remote_asset), (SELECT count(*) FROM device_album),
        (SELECT count(*) FROM remote_album), (SELECT count(*) FROM memory),
        (SELECT count(*) FROM device_asset WHERE checksum IS NOT NULL)
      """
    ) { row in
      var counts = StoredCounts()
      counts.devicePhotos = row.int(0)
      counts.serverPhotos = row.int(1)
      counts.deviceAlbums = row.int(2)
      counts.serverAlbums = row.int(3)
      counts.memories = row.int(4)
      counts.hashed = row.int(5)
      return counts
    }
    return counts ?? StoredCounts()
  }
}

extension CoreDatabase {
  /// Makes a whole, consistent copy of the database at `path` in `folder` and answers where: committed rows only, written by a
  /// connection of its own while the app's keep working. Nil in release builds, as the Flutter app's export (29.2); the app
  /// has no `#if DEBUG` of its own.
  public static func exporter(_ path: String, into folder: URL) -> (@Sendable () async throws -> URL)? {
    #if DEBUG
      return {
        let target = folder.appendingPathComponent("gallery-\(Int(Date().timeIntervalSince1970 * 1000)).sqlite")
        try await Task.detached(priority: .userInitiated) {
          // `query_only` would refuse it, although VACUUM INTO changes nothing of the original.
          let sql = try Sql(path: path)
          try sql.execute("VACUUM INTO ?1", target.path)
        }.value
        return target
      }
    #else
      return nil
    #endif
  }
}

extension Transaction {
  /// Singletons: their one row is put back as it was made, so nothing that reads them finds none.
  static let keptRows: Set<String> = ["row_sequence", "sync_state", "device_state"]

  /// Every row of every table, as after installing: what the server sent, the device's photos, albums, hashes, album choices
  /// and links. After sign-out only (29.2). Row numbers go on counting, so that nothing on a screen meets an old number again;
  /// the change token goes, so the next look at the library reads all of it.
  public func wipeAll() throws {
    try wipeRemote()
    let tables = try query("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name") {
      $0.text(0)
    }
    for table in tables where !Self.keptRows.contains(table) { try execute("DELETE FROM \"\(table)\"") }
    try execute("UPDATE device_state SET zone = NULL, change_token = NULL")
  }
}
