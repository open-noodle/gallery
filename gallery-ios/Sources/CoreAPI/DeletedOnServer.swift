import CoreModel
import Foundation

// Photos deleted on the server that are still on this device (owner's request 2026-12-03): the backup screen offers to delete
// them here too, once and all together, because iOS asks before every deletion from the photo library.

/// A photo of this device whose exact bytes the server had in an asset of the user's, and which that asset no longer keeps: it
/// is in the server's trash, or a sync said the server deleted it. Never one the server never had, never one it still has
/// untrashed in any form (timeline, archive, locked folder), never one the user chose to keep.
public struct DeletedOnServer: Hashable, Sendable {
  public let device: DeviceKey
  public let row: RowKey
  public let name: String
  public let createdAt: Int64
  /// The bytes the server had: what the photo must still be to be deleted.
  public let sha1: Data
  /// The version the checksum was read at.
  public let version: DeviceVersion
  /// The checksum came by iCloud id, not from the bytes.
  public let isInherited: Bool
  /// In the server's trash; false: deleted there for good.
  public let isInTrash: Bool

  public init(
    device: DeviceKey, row: RowKey, name: String, createdAt: Int64, sha1: Data, version: DeviceVersion, isInherited: Bool,
    isInTrash: Bool
  ) {
    self.device = device
    self.row = row
    self.name = name
    self.createdAt = createdAt
    self.sha1 = sha1
    self.version = version
    self.isInherited = isInherited
    self.isInTrash = isInTrash
  }
}

/// Deletes photos that the server deleted from this device, and nothing else: no other plan reaches it, and it takes only what
/// was offered as `DeletedOnServer`. Each one is read again first and must still be the bytes the server had; the system then
/// asks the user. `DeviceDeletionSwitch` stays off for everything else.
public protocol DeletedOnServerRemoval: Sendable {
  func remove(_ photos: [DeletedOnServer]) async -> CopyDeletion
}

extension Backup {
  /// Nothing is offered where nothing says what.
  public func deletedOnServer() async throws -> [DeletedOnServer] { [] }

  public func checksums(of assets: [RemoteId]) async throws -> Set<Data> { [] }
}

/// Where the app has none: nothing is deleted.
public struct NoDeletedOnServerRemoval: DeletedOnServerRemoval {
  public init() {}
  public func remove(_ photos: [DeletedOnServer]) async -> CopyDeletion {
    CopyDeletion(kept: Dictionary(photos.map { ($0.device, .unreadable) }) { a, _ in a })
  }
}
