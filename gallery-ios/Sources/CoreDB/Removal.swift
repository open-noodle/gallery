import CoreModel
import Foundation

// What goes with a deleted row. The schema has no foreign keys among remote tables, because streams arrive in any order (Android
// 4.4, rule 2), so each delete names its dependents: the ones the Flutter app's foreign keys take along. A row that is not there
// is fine.

private let aboutAnAsset = [
  "remote_exif", "asset_edit", "asset_ocr", "asset_face", "remote_asset_cloud_id", "remote_album_asset", "memory_asset",
].map { "DELETE FROM \($0) WHERE asset_id = ?1" }

extension Transaction {
  /// Also its place in albums and memories. Its links to spaces and their albums are the server's to delete. `gone`: the server
  /// deleted them for good, which is remembered of those whose bytes a photo of this device has (`remote_asset_gone`). Not of
  /// an external library's: those were never this device's.
  public func deleteAssets(_ ids: [RemoteId], gone: Bool = false) throws {
    if ids.isEmpty { return }
    for id in ids {
      if gone { try execute("\(rememberGone) WHERE r.id = ?1 AND \(goneOfThisDevice)", id) }
      try forgetPatches(id)
      try deleteAbout(id)
      try execute("DELETE FROM remote_asset WHERE id = ?1", id)
    }
    let gone = Set(ids)
    let covers = try query("SELECT id, thumbnail_asset_id FROM remote_album WHERE thumbnail_asset_id IS NOT NULL") {
      ($0.id(0), $0.id(1))
    }
    for (album, cover) in covers where gone.contains(cover) {
      try execute("UPDATE remote_album SET thumbnail_asset_id = NULL WHERE id = ?1", album)
    }
  }

  /// Also for a row that is about to become another asset: same owner, same bytes, another id.
  func deleteAbout(_ asset: RemoteId) throws {
    for statement in aboutAnAsset { try execute(statement, asset) }
  }

  public func deleteUser(_ id: RemoteId) throws {
    try deleteAssets(query("SELECT id FROM remote_asset WHERE owner_id = ?1", id) { $0.id(0) })
    for memory in try query("SELECT id FROM memory WHERE owner_id = ?1", id, row: { $0.id(0) }) { try deleteMemory(memory) }
    for space in try query("SELECT id FROM shared_space WHERE created_by_id = ?1", id, row: { $0.id(0) }) {
      try deleteSpace(space)
    }
    for place in [
      "person WHERE owner_id", "stack WHERE owner_id", "library WHERE owner_id", "user_metadata WHERE user_id",
      "shared_space_member WHERE user_id", "remote_album_user WHERE user_id", "partner WHERE shared_by_id",
      "partner WHERE shared_with_id", "user WHERE id",
    ] { try execute("DELETE FROM \(place) = ?1", id) }
  }

  /// Its photos stay until nothing else reaches them, see `prune`.
  public func deleteSpace(_ id: RemoteId) throws {
    for table in [
      "shared_space_member", "shared_space_asset", "shared_space_library", "shared_space_album_link", "shared_space_album_hidden",
      "shared_space_album_folder",
    ] { try execute("DELETE FROM \(table) WHERE space_id = ?1", id) }
    // Its people go with it; their faces stay, as AssetFacesV3 or another space may hold them.
    try execute("DELETE FROM shared_space_person_alias WHERE person_id IN (SELECT id FROM shared_space_person WHERE space_id = ?1)", id)
    try execute("DELETE FROM shared_space_person_face WHERE space_id = ?1", id)
    try execute("DELETE FROM shared_space_person WHERE space_id = ?1", id)
    try delete(.sharedSpace, id)
  }

  /// `SharedSpacePersonDeleteV1`: no deletes of their links or of the viewer's nickname for them come with it. Their faces stay.
  public func deleteSpacePerson(_ id: RemoteId) throws {
    try execute("DELETE FROM shared_space_person_face WHERE person_id = ?1", id)
    try execute("DELETE FROM shared_space_person_alias WHERE person_id = ?1", id)
    try delete(.sharedSpacePerson, id)
  }

  public func deleteAlbum(_ id: RemoteId) throws {
    try execute("DELETE FROM remote_album_asset WHERE album_id = ?1", id)
    try execute("DELETE FROM remote_album_user WHERE album_id = ?1", id)
    try delete(.remoteAlbum, id)
  }

  /// Its links to spaces have their own deletes.
  public func deleteSpaceAlbum(_ id: RemoteId) throws {
    try execute("DELETE FROM shared_space_album_asset WHERE album_id = ?1", id)
    try delete(.sharedSpaceAlbum, id)
  }

  public func deleteMemory(_ id: RemoteId) throws {
    try execute("DELETE FROM memory_asset WHERE memory_id = ?1", id)
    try delete(.memory, id)
  }

  /// With what came only through it: not `viewer`'s own, not a partner's, in no album and no space.
  public func deleteLibrary(_ id: RemoteId, viewer: RemoteId) throws {
    try delete(.library, id)
    try deleteAssets(query("SELECT id FROM remote_asset a WHERE library_id = ?2 AND \(unreached)", viewer, id) { $0.id(0) })
  }

  /// Removes up to `limit` assets that none of the six paths of rule 5 reaches (owner, partner, album, space, space album, space
  /// library) and returns how many. Only after `SyncCompleteV1`: until then a path may just not have arrived.
  public func prune(viewer: RemoteId, limit: Int) throws -> Int {
    let ids = try query(
      "SELECT id FROM remote_asset a WHERE \(unreached) "
        + "AND (library_id IS NULL OR library_id NOT IN (SELECT library_id FROM shared_space_library)) LIMIT ?2",
      viewer, limit
    ) { $0.id(0) }
    try deleteAssets(ids)
    return ids.count
  }

  /// Removes up to `limit` rows that a resync did not bring, except of `keep`, and returns how many; 0 when none is left. In
  /// steps, so that the writer is not held for the seconds a whole library takes: `completeSync` comes after the last one.
  public func sweep(limit: Int, keep: Set<RemoteTable> = []) throws -> Int {
    if try long("SELECT resetting FROM sync_state") == 0 { return 0 }
    var left = limit
    for table in RemoteTable.allCases where !keep.contains(table) && left > 0 {
      let before = sql.totalChanges
      let key = table.key.joined(separator: ", ")
      let stale = "SELECT \(key) FROM \(table.table) WHERE mark < \(mark) LIMIT ?1"
      try execute("DELETE FROM \(table.table) WHERE (\(key)) IN (\(stale))", left)
      left -= Int(sql.totalChanges - before)
    }
    return limit - left
  }

  /// A resync brings every asset the server still has of the user's, in the trash, the archive and the locked folder too: one
  /// of theirs it did not bring was deleted for good while no stream told this device (owner, 2026-12-11). Remembered as
  /// `deleteAssets(gone:)` does, before the reset removes it, so that the photo is not uploaded again. A reset that changed
  /// accounts wipes instead: another account's assets never get here. Once before `sweep`, as it reads all the user's assets.
  public func rememberStaleAssets() throws {
    if try long("SELECT resetting FROM sync_state") == 0 { return }
    try execute(
      "\(rememberGone) WHERE r.mark < \(mark) AND \(goneOfThisDevice) "
        + "AND r.owner_id = (SELECT a.user_id FROM account a JOIN sync_state s ON s.account = a.id)"
    )
  }

  /// Values in the order of the columns. An asset that came without a size takes the picture's, as it is seen.
  public func upsertExif(_ values: [(any Bindable)?]) throws {
    try upsert(.remoteExif, values)
    guard let asset = values.first ?? nil else { return }
    let at = { (name: String) in RemoteTable.remoteExif.columns.firstIndex { $0.name == name }.flatMap { values[$0] } }
    let (width, height) = (at("width"), at("height"))
    if width == nil, height == nil { return }
    let orientation = (at("orientation") as? String).flatMap { Int($0.trimmingCharacters(in: .whitespacesAndNewlines)) }
    let turned = orientation.map { [5, 6, 7, 8, 90, -90].contains($0) } ?? false
    // Not part of what a timeline draws.
    try run(
      "UPDATE remote_asset SET width = ?2, height = ?3 WHERE id = ?1 AND width IS NULL AND height IS NULL",
      asset, turned ? height : width, turned ? width : height
    )
  }

  /// What was read in the picture of `asset`.
  public func deleteOcr(_ asset: RemoteId) throws { try execute("DELETE FROM asset_ocr WHERE asset_id = ?1", asset) }

  /// The server sends all of it again.
  public func clearOcr() throws { try execute("DELETE FROM asset_ocr") }

  /// `edits` in the order of the columns.
  public func replaceEdits(_ asset: RemoteId, _ edits: [[(any Bindable)?]]) throws {
    try execute("DELETE FROM asset_edit WHERE asset_id = ?1", asset)
    for edit in edits { try upsert(.assetEdit, edit) }
  }
}

private let unreached = """
  owner_id <> ?1
  AND NOT EXISTS (SELECT 1 FROM partner p WHERE p.shared_by_id = a.owner_id AND p.shared_with_id = ?1)
  AND NOT EXISTS (SELECT 1 FROM remote_album_asset l WHERE l.asset_id = a.id)
  AND NOT EXISTS (SELECT 1 FROM shared_space_asset l WHERE l.asset_id = a.id)
  AND NOT EXISTS (SELECT 1 FROM shared_space_album_asset l WHERE l.asset_id = a.id)
  """

private let rememberGone = """
  INSERT OR REPLACE INTO remote_asset_gone (owner_id, checksum, asset_id) SELECT r.owner_id, r.checksum, r.id FROM remote_asset r
  """

private let goneOfThisDevice =
  "r.library_id IS NULL AND EXISTS (SELECT 1 FROM device_asset d WHERE d.checksum = r.checksum)"
