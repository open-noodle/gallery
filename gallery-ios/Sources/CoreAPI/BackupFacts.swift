import CoreModel
import Foundation

// Between the uploader and the rest of the core: CoreDB answers what is stored, CoreDevice reads the photos. No screen uses
// these.

/// How the server has some bytes of the signed-in user's, as far as the last complete sync knows.
public enum ServerCopy: String, CaseIterable, Sendable {
  case none, untrashed
  /// In the locked folder: nothing can be asked about it without the PIN.
  case locked
  case trashed
}

/// An asset of the signed-in user's with certain bytes. `id` is nil exactly for `.none`.
public struct SyncedCopy: Hashable, Sendable {
  public let copy: ServerCopy
  public let id: RemoteId?
  /// Of a Live Photo.
  public let video: RemoteId?

  public init(copy: ServerCopy, id: RemoteId?, video: RemoteId?) {
    self.copy = copy
    self.id = id
    self.video = video
  }
}

/// A synced asset, whoever owns it.
public struct SyncedAsset: Hashable, Sendable {
  public let id: RemoteId
  public let owner: RemoteId
  public let sha1: Data
  public let isTrashed: Bool
  public let isLocked: Bool
  public let video: RemoteId?

  public init(id: RemoteId, owner: RemoteId, sha1: Data, isTrashed: Bool, isLocked: Bool, video: RemoteId?) {
    self.id = id
    self.owner = owner
    self.sha1 = sha1
    self.isTrashed = isTrashed
    self.isLocked = isLocked
    self.video = video
  }
}

/// A frame of a burst on this device, and what the server has of it.
public struct BurstFrame: Hashable, Sendable {
  public let device: DeviceKey
  public let isCover: Bool
  /// Nil while it is not hashed.
  public let sha1: Data?
  public let copy: SyncedCopy
  /// The cover of the stack that copy is in.
  public let stackCover: RemoteId?

  public init(device: DeviceKey, isCover: Bool, sha1: Data?, copy: SyncedCopy, stackCover: RemoteId?) {
    self.device = device
    self.isCover = isCover
    self.sha1 = sha1
    self.copy = copy
    self.stackCover = stackCover
  }
}

public enum PhotoHash: String, CaseIterable, Sendable { case hashed, pending, unreadable }

/// A photo selected for backup, whatever the server has.
public struct SelectedPhoto: Sendable {
  public let item: BackupItem
  public let copy: ServerCopy
  /// The server has the photo of a Live Photo, untrashed, and no video for it.
  public let lacksVideo: Bool
  public let isSupported: Bool
  public let hash: PhotoHash

  public init(item: BackupItem, copy: ServerCopy, lacksVideo: Bool, isSupported: Bool, hash: PhotoHash) {
    self.item = item
    self.copy = copy
    self.lacksVideo = lacksVideo
    self.isSupported = isSupported
    self.hash = hash
  }
}

/// Of some of the photos that count as waiting.
public struct WaitingCounts: Hashable, Sendable {
  public var all = 0
  public var inCloud = 0
  public init() {}
}

public enum BackupPart: String, CaseIterable, Sendable {
  /// With a checksum.
  case hashed
  /// Without one, because the bytes are only in iCloud.
  case inCloud
}

/// What the core's tables know that decides about uploads. The uploader joins it with its journal. Everything about the server is
/// as of the last complete sync of the session, and `none` or empty before it.
public protocol BackupFacts: Sendable {
  /// Emits at once, and after changes to what the rest of this answers.
  func changes() -> AsyncThrowingStream<Void, any Error>

  func work(_ session: Session, _ part: BackupPart, after: BackupCursor?, limit: Int) async throws -> BackupWork

  /// Both parts of `work` in one order, and what still has to be hashed on this device: all that the server does not have yet.
  func left(_ session: Session, after: BackupCursor?, limit: Int) async throws -> BackupWork

  /// The counts, with how many of those that wait have one of `sha1s`, and which of `keys` wait, all as of one moment. Nil while
  /// checking.
  func counts(
    _ session: Session, sha1s: [Data], keys: [DeviceKey]
  ) async throws -> (counts: BackupCounts, bySha1: [WaitingCounts], byKey: [Bool])?

  /// Whether `work` would bring this photo now.
  func isWork(_ session: Session, _ key: DeviceKey) async throws -> Bool

  /// Any photo that can be read, in whatever album. `task` is always `.upload`.
  func find(_ key: DeviceKey) async throws -> BackupItem?

  /// In the order of `sha1s`.
  func copies(_ session: Session, _ sha1s: [Data]) async throws -> [SyncedCopy]

  /// In the order of `ids`; nil for one that was not synced.
  func assets(_ session: Session, _ ids: [RemoteId]) async throws -> [SyncedAsset?]

  /// The newest first. Ends with a page shorter than `limit`. Empty while checking.
  func selected(_ session: Session, after: BackupCursor?, limit: Int) async throws -> [SelectedPhoto]

  /// These photos, in the order of `keys`; nil for one that is not selected for backup or not on the device any more. All nil
  /// while checking.
  func selected(_ session: Session, keys: [DeviceKey]) async throws -> [SelectedPhoto?]

  func hasSelection(_ account: AccountKey) async throws -> Bool

  /// The selected albums each photo is in, Recents first.
  func albums(_ account: AccountKey, of keys: [DeviceKey]) async throws -> [[String]]

  /// The server albums each photo goes into: those linked to the selected device albums it is in. Nil while that is not
  /// known: no complete sync of the session yet.
  func linkedAlbums(_ session: Session, of keys: [DeviceKey]) async throws -> [[RemoteId]]?

  /// Every frame of the burst the photo is in, the cover first, then in the order they were taken; empty for a photo in none.
  /// Nil while that is not known: no complete sync of the session yet, or no scan has seen the photo.
  func burst(_ session: Session, of key: DeviceKey) async throws -> [BurstFrame]?

  /// The server album is not there any more, or not the user's: no device album goes into it. The album itself stays.
  func unlinkAlbum(_ session: Session, _ album: RemoteId) async throws

  /// The file extensions the server takes, lower case with the dot, or nil for all.
  func acceptTypes(_ account: AccountKey, _ extensions: Set<String>?) async throws

  /// Photos selected for backup, hashed, whose exact bytes an asset of the user's had and that the server keeps no more: the
  /// asset is in its trash, or a sync deleted it, and no other asset of the user's has them untrashed. The newest first. Nil
  /// while checking.
  func deletedOnServer(_ session: Session) async throws -> [DeletedOnServer]?
}

public enum OriginalPart: String, CaseIterable, Sendable { case photo, pairedVideo }

public enum OriginalError: Error, Hashable, Sendable {
  /// The bytes are in iCloud and the network may not be used.
  case inCloud
  /// iCloud could not be reached, which is not the photo's fault.
  case noNetwork
  case noSpace
  /// No such photo, or it has no such part.
  case gone
  /// The photo library may not be read at all.
  case noAccess
  case unreadable
}

/// A photo as the library has it now, with all that is sent with it.
public struct OriginalPhoto: Sendable {
  public let photo: DevicePhoto
  public let cloudId: String?

  public init(photo: DevicePhoto, cloudId: String? = nil) {
    self.photo = photo
    self.cloudId = cloudId
  }
}

/// The photos of the library, for sending them. The same reader as for hashing.
public protocol Originals: Sendable {
  /// Nil when it is gone or cannot be seen. Throws when the library cannot be read, which says nothing about the photo.
  func photo(_ key: DeviceKey) async throws -> OriginalPhoto?

  /// Hands every byte to `take`, in order and from one thread at a time. While `take` runs no other file of the library is read
  /// by anybody in the app, so it must not wait. Throws `OriginalError`, or what `take` threw. `progress` is from 0 to 1 and
  /// only comes while bytes are fetched from iCloud.
  func read(
    _ key: DeviceKey, _ part: OriginalPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws
}
