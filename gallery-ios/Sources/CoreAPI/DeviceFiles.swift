import CoreModel
import Foundation

// Between the parts of the core: GalleryPhotos reads the library, CoreDevice decides, CoreDB keeps. No screen uses these.

public enum DeviceAssetType: String, Sendable { case image, video }

public enum PlaybackStyle: String, CaseIterable, Sendable { case unknown, image, video, imageAnimated, livePhoto, videoLooping }

/// Parts of a photo that are never uploaded.
public struct OtherParts: OptionSet, Hashable, Sendable {
  public let rawValue: Int
  public init(rawValue: Int) { self.rawValue = rawValue }
  /// The unedited original behind an edit.
  public static let original = OtherParts(rawValue: 1)
  /// The RAW beside a JPEG.
  public static let raw = OtherParts(rawValue: 2)
}

/// A photo's place in the burst it was taken in. Deleting the cover from the device takes every frame with it.
public struct BurstPlace: Hashable, Sendable {
  public enum Role: Int, CaseIterable, Sendable {
    /// The one Photos shows for the burst.
    case cover = 0
    /// Picked by the user or the camera: Photos shows it on its own too.
    case picked = 1
    /// Photos shows it only inside of the burst.
    case rest = 2
  }

  public let id: String
  public let role: Role

  public init(id: String, role: Role) {
    self.id = id
    self.role = role
  }
}

/// A photo of the library, as a scan sees it.
public struct DevicePhoto: Hashable, Sendable {
  public var key: DeviceKey
  /// What it uploads with.
  public var name: String
  /// Lower case with the dot; empty for none.
  public var `extension`: String
  public var type: DeviceAssetType
  public var playbackStyle: PlaybackStyle
  public var isShared: Bool
  public var version: DeviceVersion
  public var modifiedAt: Int64?
  public var durationMs: Int64?
  public var isFavorite = false
  public var latitude: Double?
  public var longitude: Double?
  public var otherParts: OtherParts = []
  public var burst: BurstPlace?

  public init(
    key: DeviceKey, name: String, extension: String, type: DeviceAssetType, playbackStyle: PlaybackStyle, isShared: Bool,
    version: DeviceVersion
  ) {
    self.key = key
    self.name = name
    self.extension = `extension`
    self.type = type
    self.playbackStyle = playbackStyle
    self.isShared = isShared
    self.version = version
  }
}

/// What the library tells about a photo for nothing. Another look than the stored one makes the photo worth reading; it says
/// nothing about its bytes.
public struct PhotoLook: Hashable, Sendable {
  public let modifiedAt: Int64?
  public let createdAt: Int64
  public let width: Int?
  public let height: Int?
  public let isFavorite: Bool
  public let burst: BurstPlace?

  public init(modifiedAt: Int64?, createdAt: Int64, width: Int?, height: Int?, isFavorite: Bool, burst: BurstPlace? = nil) {
    self.modifiedAt = modifiedAt
    self.createdAt = createdAt
    self.width = width
    self.height = height
    self.isFavorite = isFavorite
    self.burst = burst
  }
}

/// What the index has of a photo.
public struct KnownPhoto: Hashable, Sendable {
  public let look: PhotoLook
  public let isShared: Bool
  public let isAvailable: Bool

  public init(look: PhotoLook, isShared: Bool, isAvailable: Bool) {
    self.look = look
    self.isShared = isShared
    self.isAvailable = isAvailable
  }
}

/// `members` is nil when they are left as they are, and for Recents, which lists none. They replace what is stored, or are
/// added to it when `isPartial`: an album whose photos cannot all be seen has not lost the others.
public struct AlbumUpdate: Hashable, Sendable {
  public let id: String
  public let name: String
  public let kind: DeviceAlbumKind
  public let updatedAt: Int64?
  public let members: [DeviceKey]?
  public let isPartial: Bool

  public init(id: String, name: String, kind: DeviceAlbumKind, updatedAt: Int64?, members: [DeviceKey]?, isPartial: Bool) {
    self.id = id
    self.name = name
    self.kind = kind
    self.updatedAt = updatedAt
    self.members = members
    self.isPartial = isPartial
  }
}

/// The end of a scan that read what there is. `removed` are gone from the library, `unavailable` cannot be seen now. `albums`
/// are all there are, or nil when that is not known; no other may go. `token` is where the next scan goes on, nil when it has
/// to look at everything.
public struct ScanEnd: Hashable, Sendable {
  public var removed: Set<DeviceKey> = []
  public var unavailable: Set<DeviceKey> = []
  public var albums: Set<String>?
  public var token: Data?
  public init() {}
}

public struct HashJob: Hashable, Sendable {
  public let row: Int64
  public let key: DeviceKey
  public let name: String
  public let type: DeviceAssetType
  public let isLivePhoto: Bool
  public let version: DeviceVersion
  public let attempts: Int

  public init(row: Int64, key: DeviceKey, name: String, type: DeviceAssetType, isLivePhoto: Bool, version: DeviceVersion, attempts: Int) {
    self.row = row
    self.key = key
    self.name = name
    self.type = type
    self.isLivePhoto = isLivePhoto
    self.version = version
    self.attempts = attempts
  }
}

public enum HashQueue: Hashable, Sendable {
  /// Without a checksum, to be read without the network. Those selected for backup first, then the newest.
  case local
  /// Only in iCloud and selected for backup, of these types.
  case cloud(Set<DeviceAssetType>)
  /// With a checksum nobody read the bytes for.
  case inherited
}

public enum HashResult: Hashable, Sendable {
  /// `isLocal`: no network was used, so the bytes are on the device.
  case hashed(sha1: Data, paired: Data?, isLocal: Bool)
  /// The bytes are not on the device. Looked for again at `retryAt`.
  case inCloud(retryAt: Int64)
  /// `retryAt` is when it may be tried again; `giveUp` shows it as unreadable until then.
  case failed(HashFailure, retryAt: Int64, giveUp: Bool)
}

/// The device tables. Each call that writes is one transaction.
public protocol DeviceIndexStore: Sendable {
  /// Everything up to it is indexed. Nil: look at everything.
  func changeToken() async throws -> Data?

  /// Nil for all of them.
  func known(_ keys: Set<DeviceKey>?) async throws -> [DeviceKey: KnownPhoto]

  func knownShared() async throws -> [DeviceKey: KnownPhoto]

  /// Stores or updates. Another version loses its checksum.
  func put(_ photos: [DevicePhoto]) async throws

  func putAlbums(_ albums: [AlbumUpdate]) async throws

  /// Which user and smart albums these photos are in, as a whole. Shared albums stay.
  func setAlbums(_ albums: [DeviceKey: Set<String>]) async throws

  func finish(_ end: ScanEnd) async throws

  /// Moves photos to the day they were taken on in the current time zone.
  func refreshDays() async throws

  /// Available photos without an iCloud id, after `key` in the order of their keys.
  func withoutCloudId(after key: DeviceKey?, limit: Int) async throws -> [DeviceKey]

  func setCloudIds(_ ids: [DeviceKey: String]) async throws

  /// Takes the checksums of the server's rows for the same iCloud photos, and returns how many it took.
  @discardableResult
  func inheritChecksums() async throws -> Int

  /// Emits at once and after every change to the iCloud ids the server sent.
  func cloudIdChanges() -> AsyncThrowingStream<Void, any Error>

  func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error>

  func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws

  func kinds(_ albums: Set<String>) async throws -> [String: DeviceAlbumKind]

  /// Photos to hash for `account` (`HashCounts`), without `except` and what must wait past `now`.
  func hashQueue(_ account: AccountKey, _ queue: HashQueue, now: Int64, limit: Int, except: Set<Int64>) async throws -> [HashJob]

  /// When the next photo that has to wait may be tried.
  func nextRetry(_ account: AccountKey, after now: Int64) async throws -> Int64?

  /// Emits at once and after every change to what there is to hash.
  func hashChanges() -> AsyncThrowingStream<Void, any Error>

  /// The same, counted.
  func hashCounts(_ account: AccountKey) -> AsyncThrowingStream<HashCounts, any Error>

  /// Ignores results for a version that is not the stored one any more.
  func storeHashes(_ results: [(HashJob, HashResult)]) async throws

  func retryFailed() async throws

  func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool

  func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws
}
