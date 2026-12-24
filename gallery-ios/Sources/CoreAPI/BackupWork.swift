import CoreModel
import Foundation

public enum AlbumSelection: String, CaseIterable, Sendable { case selected, none, excluded }

/// What identifies the content of a device photo. Times are epoch milliseconds.
public struct DeviceVersion: Hashable, Codable, Sendable {
  public let adjustedAt: Int64?
  public let createdAt: Int64
  public let width: Int?
  public let height: Int?
  /// The name of the current resource.
  public let resourceName: String

  public init(adjustedAt: Int64?, createdAt: Int64, width: Int?, height: Int?, resourceName: String) {
    self.adjustedAt = adjustedAt
    self.createdAt = createdAt
    self.width = width
    self.height = height
    self.resourceName = resourceName
  }
}

/// Where the last page ended. Opaque to everyone but the core.
public struct BackupCursor: Hashable, Sendable {
  public let createdAt: Int64
  public let row: Int64
  public init(createdAt: Int64, row: Int64) {
    self.createdAt = createdAt
    self.row = row
  }
}

/// What a device photo needs, as far as the last complete sync knows.
public enum BackupTask: Hashable, Sendable {
  /// The server does not have it.
  case upload
  /// The server has the photo of a Live Photo and no video for it. The video is sent and attached to this asset.
  case attachVideo(to: RemoteId)
}

/// `sha1` is nil until `version` is hashed. `pairedSha1` is the video's, of a Live Photo whose files were read.
public struct BackupItem: Sendable {
  public let row: RowKey
  public let device: DeviceKey
  public let task: BackupTask
  public let name: String
  public let sha1: Data?
  public let pairedSha1: Data?
  public let previousSha1: Data?
  public let version: DeviceVersion
  public let isLivePhoto: Bool
  /// The bytes are only in iCloud, as last seen.
  public let inCloud: Bool
  public let type: DeviceAssetType
  /// The checksum came by iCloud id and no byte was read.
  public let isInherited: Bool

  public init(
    row: RowKey, device: DeviceKey, task: BackupTask, name: String, sha1: Data?, pairedSha1: Data?, previousSha1: Data?,
    version: DeviceVersion, isLivePhoto: Bool, inCloud: Bool, type: DeviceAssetType, isInherited: Bool
  ) {
    self.row = row
    self.device = device
    self.task = task
    self.name = name
    self.sha1 = sha1
    self.pairedSha1 = pairedSha1
    self.previousSha1 = previousSha1
    self.version = version
    self.isLivePhoto = isLivePhoto
    self.inCloud = inCloud
    self.type = type
    self.isInherited = isInherited
  }
}

public enum BackupWork: Sendable {
  /// No complete sync in this session yet. Nothing may be planned: every photo would look missing.
  case checking
  /// `next` is nil on the last page.
  case page([BackupItem], next: BackupCursor?)
}

/// Photos selected for backup. `total` = `backedUp` + `inServerTrash` + `needsVideo` + `waiting` + `unreadable`; `unsupported`
/// and `shared` are outside it. What only the upload journal knows (accepted, resolved duplicates) still counts as waiting here.
public struct BackupCounts: Hashable, Sendable {
  public var total = 0
  public var backedUp = 0
  /// Of `backedUp`: by a checksum that came by iCloud id and not from the bytes.
  public var inherited = 0
  public var inServerTrash = 0
  /// Live Photos whose video the server lacks.
  public var needsVideo = 0
  public var waiting = 0
  /// Of `waiting`: only in iCloud.
  public var inCloud = 0
  /// Of `waiting`: on the device, without a checksum yet.
  public var hashing = 0
  public var unreadable = 0
  public var unsupported = 0
  /// Left out because others share them with the user, who chose so (`BackupFacts.skipShared`).
  public var shared = 0

  /// Of `waiting`: can be sent now.
  public var ready: Int { waiting - inCloud - hashing }

  public init() {}
}

public enum BackupSummary: Hashable, Sendable {
  case checking
  case known(BackupCounts)
}
