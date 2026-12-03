import CoreModel
import Foundation

// Device albums to server albums (32): Flutter's "Sync albums" (`sync_linked_album.service.dart`). Nothing here deletes a server
// album, takes a photo out of one, or changes the photo library.

/// What one pass did.
public struct AlbumSyncResult: Hashable, Sendable {
  /// Server albums made for device albums that had none.
  public var created = 0
  /// Device albums that found the user's own album of their name.
  public var linked = 0
  /// Photos put into albums.
  public var added = 0
  /// Albums that could not be made or filled; asked again next time.
  public var failed = 0

  public init(created: Int = 0, linked: Int = 0, added: Int = 0, failed: Int = 0) {
    self.created = created
    self.linked = linked
    self.added = added
    self.failed = failed
  }
}

public enum AlbumSyncOutcome: Sendable {
  case done(AlbumSyncResult)
  /// Nothing was asked: signed out, offline, or no complete sync yet (`checking`), whose albums would look missing.
  case notPossible(BackupReason)
  /// The server failed before anything could be done.
  case failed(AppError)
}

public protocol DeviceAlbumSync: Sendable {
  /// Every selected device album gets its server album: the one it is linked to, else the user's own of the same name (the newest),
  /// else a new one. As Flutter does when the switch is turned on and when the album choice is left.
  func link() async -> AlbumSyncOutcome

  /// "Organize now": `link`, then every photo of those albums that is on the server, the user's own and neither in the trash nor
  /// locked, is put into its album where it is missing.
  func organize() async -> AlbumSyncOutcome
}
