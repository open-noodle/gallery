import CoreModel
import Foundation

// What the user changed about the albums of a space and their folders, written when the server has confirmed it, so that it shows
// before the sync brings it. The sync that every change asks for settles the rest.

extension Transaction {
  /// A link the server made. An album of the viewer's that is in no space yet is not among the space's albums here: it is taken
  /// from the viewer's own, photos and all. Linking again only moves it, as the server does.
  public func patchAlbumLinked(space: RemoteId, album: RemoteId, folder: RemoteId?, by user: RemoteId, at time: Int64) throws {
    let known = try long("SELECT count(*) FROM shared_space_album_link WHERE space_id = ?1 AND album_id = ?2", space, album)
    if known > 0 {
      if let folder { try patchAlbumMoved(space: space, album: album, folder: folder) }
      return
    }
    try upsert(.sharedSpaceAlbumLink, space, album, true, folder, user, time, time)
    if try long("SELECT count(*) FROM shared_space_album WHERE id = ?1", album) == 0 {
      try execute(
        """
        INSERT INTO shared_space_album (id, name, description, thumbnail_asset_id, created_at, updated_at, is_activity_enabled, asset_order, mark)
        SELECT id, name, description, thumbnail_asset_id, created_at, updated_at, is_activity_enabled, asset_order, \(mark)
        FROM remote_album WHERE id = ?1
        """, album
      )
      try execute(
        """
        INSERT OR IGNORE INTO shared_space_album_asset (album_id, asset_id, mark)
        SELECT album_id, asset_id, \(mark) FROM remote_album_asset WHERE album_id = ?1
        """, album
      )
    }
  }

  public func patchAlbumShownInSpace(space: RemoteId, album: RemoteId, _ show: Bool) throws {
    try execute("UPDATE shared_space_album_link SET show_in_timeline = ?3 WHERE space_id = ?1 AND album_id = ?2", space, album, show)
  }

  /// In the timeline of `user` alone.
  public func patchAlbumShownInTimeline(space: RemoteId, album: RemoteId, of user: RemoteId, _ show: Bool) throws {
    if show {
      try execute("DELETE FROM shared_space_album_hidden WHERE space_id = ?1 AND album_id = ?2 AND user_id = ?3", space, album, user)
    } else {
      try upsert(.sharedSpaceAlbumHidden, space, album, user)
    }
  }

  /// Nil is the top.
  public func patchAlbumMoved(space: RemoteId, album: RemoteId, folder: RemoteId?) throws {
    try execute("UPDATE shared_space_album_link SET folder_id = ?3 WHERE space_id = ?1 AND album_id = ?2", space, album, folder)
  }

  public func patchFolderCreated(_ folder: RemoteId, space: RemoteId, parent: RemoteId?, name: String, at time: Int64) throws {
    try upsert(.sharedSpaceAlbumFolder, folder, space, parent, name, time, time)
  }

  public func patchFolderRenamed(_ folder: RemoteId, name: String) throws {
    try execute("UPDATE shared_space_album_folder SET name = ?2 WHERE id = ?1", folder, name)
  }

  /// Nil is the top.
  public func patchFolderMoved(_ folder: RemoteId, parent: RemoteId?) throws {
    try execute("UPDATE shared_space_album_folder SET parent_id = ?2 WHERE id = ?1", folder, parent)
  }

  /// What was directly in it goes up one level, folders and albums; what is deeper keeps its place (`deleteAlbumFolder`).
  public func patchFolderDeleted(_ folder: RemoteId) throws {
    guard let row = try single("SELECT space_id, parent_id FROM shared_space_album_folder WHERE id = ?1", folder, row: {
      ($0.id(0), $0.idOrNil(1))
    }) else { return }
    try execute("UPDATE shared_space_album_folder SET parent_id = ?2 WHERE parent_id = ?1", folder, row.1)
    try execute("UPDATE shared_space_album_link SET folder_id = ?3 WHERE space_id = ?1 AND folder_id = ?2", row.0, folder, row.1)
    try delete(.sharedSpaceAlbumFolder, folder)
  }
}
