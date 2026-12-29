import CoreAPI
import CoreModel
import Foundation

/// A photo as it is listed: cheap, for all of them at once.
public struct LibraryEntry: Hashable, Sendable {
  public let key: DeviceKey
  public let look: PhotoLook

  public init(key: DeviceKey, look: PhotoLook) {
    self.key = key
    self.look = look
  }
}

public struct LibraryAlbum: Hashable, Sendable {
  public let id: String
  public let name: String
  public let kind: DeviceAlbumKind
  public let updatedAt: Int64?

  public init(id: String, name: String, kind: DeviceAlbumKind, updatedAt: Int64? = nil) {
    self.id = id
    self.name = name
    self.kind = kind
    self.updatedAt = updatedAt
  }
}

/// What the library says changed. iCloud shared albums and smart albums are not in it.
public struct LibraryChanges: Hashable, Sendable {
  /// Added, changed in any way, or deleted. Which of them, and whether a deleted one was put back, the library says when it is
  /// asked for the photo.
  public var touched: Set<DeviceKey> = []
  /// User albums added or changed, also by photos added or removed.
  public var albums: Set<String> = []

  public init() {}
}

public enum CloudId: Hashable, Sendable {
  case known(String)
  /// The library answers with half of one until it has talked to iCloud.
  case incomplete
  /// Not in iCloud, or iCloud Photos is off.
  case none
}

/// The library could not be read, or not to its end. Never an answer.
public struct LibraryUnavailable: Error, CustomStringConvertible {
  public let description: String
  public init(_ description: String) { self.description = description }
}

/// The photo library: photos and videos without hidden ones and without the recovered album. Every frame of a burst is a photo
/// here, also those Photos shows only inside of it; they are in the albums their cover is in. Everything but `access` may throw.
/// Nothing here changes the library.
public protocol PhotoLibrary: Sendable {
  func access() -> PhotoAccess

  func requestAccess() async -> PhotoAccess

  /// The system's picker for more photos.
  func pickMore() async

  /// Emits when the library, or what of it can be seen, changed. Watches from the call until nobody iterates any more.
  func changes() -> AsyncStream<Void>

  /// Where the library is now.
  func token() async throws -> Data

  /// What changed after `token`, up to now or a little later. Nil when that is not known any more.
  func changes(since token: Data) async throws -> LibraryChanges?

  /// Everything but iCloud shared albums, the newest first.
  func list() async throws -> [LibraryEntry]

  /// In full. Those that are gone, hidden or not allowed are left out.
  func photos(_ keys: [DeviceKey]) async throws -> [DevicePhoto]

  func albums() async throws -> [LibraryAlbum]

  /// Empty for an album that is gone.
  func entries(of album: String) async throws -> [LibraryEntry]

  func members(of album: String) async throws -> [DeviceKey]

  /// Those of `keys` that are in `album`.
  func members(of album: String, among keys: [DeviceKey]) async throws -> [DeviceKey]

  func cloudIds(_ keys: [DeviceKey]) async throws -> [DeviceKey: CloudId]

  /// Every frame of the burst, the cover too.
  func frames(ofBurst id: String) async throws -> [DeviceKey]
}

public enum PhotoPart: String, CaseIterable, Sendable {
  /// What the photo is now: the edit of an edited one.
  case current
  /// The video of a Live Photo, the edited one of an edited photo.
  case pairedVideo
}

public enum PhotoReadError: Error, Hashable, Sendable {
  /// The bytes are in iCloud and the network may not be used.
  case inCloud
  /// They could not be fetched, which is not the photo's fault.
  case noNetwork
  case noSpace
  /// No such photo, or it has no such part.
  case gone
  /// The photo library may not be read at all.
  case noAccess
  case unreadable(String)
}

/// The one way to read a photo that is hashed or uploaded: the two must see the same bytes.
public protocol PhotoReader: Sendable {
  /// Hands every byte to `take`, in order and from one thread at a time, and returns after the last. What `take` throws ends
  /// the reading and is thrown. `progress` is from 0 to 1 and only comes while bytes are fetched from iCloud. A cancelled
  /// reading may go on for a while, but calls neither any more.
  func read(
    _ key: DeviceKey, _ part: PhotoPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws
}

/// What photos may cost now. The backup rules and the state of the app and the device decide.
public struct HashConditions: Hashable, Sendable {
  /// Types of photos that may be fetched from iCloud.
  public var downloads: Set<DeviceAssetType>
  public var isCharging: Bool
  public var isInFront: Bool

  public init(downloads: Set<DeviceAssetType> = [], isCharging: Bool = false, isInFront: Bool = true) {
    self.downloads = downloads
    self.isCharging = isCharging
    self.isInFront = isInFront
  }

  /// As many as the Flutter app reads at once.
  var parallel: Int { isInFront ? 32 : 4 }
}

/// The conditions now, and who changes them.
public final class HashRules: Sendable {
  public let conditions = LiveValue(HashConditions())
  public init() {}
  public func set(_ conditions: HashConditions) { self.conditions.set(conditions) }
}

/// Bytes that are free on the device.
public typealias FreeSpace = @Sendable () -> Int64
