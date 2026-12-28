import CoreModel
import Foundation

public enum PhotoAccess: String, CaseIterable, Sendable {
  case notAsked, denied
  /// Screen Time or a profile forbids it: nothing the user can allow.
  case restricted
  /// Only the photos the user picked.
  case limited
  case full

  public var canRead: Bool { self == .limited || self == .full }
}

/// `library` is Recents, which holds every photo that is not shared; `shared` an iCloud shared album.
public enum DeviceAlbumKind: String, CaseIterable, Sendable { case library, user, smart, shared }

/// `count` is what can be seen now. An album somebody chose stays listed when it is empty.
public struct DeviceAlbum: Hashable, Sendable, Identifiable {
  public let id: String
  public let name: String
  public let kind: DeviceAlbumKind
  public let count: Int
  public let newest: DeviceKey?
  public let newestAt: Int64?
  public var selection: AlbumSelection

  public init(
    id: String, name: String, kind: DeviceAlbumKind, count: Int, newest: DeviceKey? = nil, newestAt: Int64? = nil,
    selection: AlbumSelection = .none
  ) {
    self.id = id
    self.name = name
    self.kind = kind
    self.count = count
    self.newest = newest
    self.newestAt = newestAt
    self.selection = selection
  }

  /// Recents holds everything, so leaving it out would leave nothing.
  public var canBeExcluded: Bool { kind != .library }
}

public enum IndexPhase: Hashable, Sendable {
  /// Nothing was looked at yet in this process.
  case unknown
  /// `seen` photos of `total` that are new or may have changed.
  case scanning(seen: Int, total: Int)
  case upToDate
  /// Everything stays as it was when access ended.
  case noAccess
  /// The library could not be read. What is indexed stays.
  case failed(String)
}

/// `completedAt` is when the library was last read to its end. Under limited access that is the photos the user picked.
public struct IndexStatus: Hashable, Sendable {
  public var access: PhotoAccess
  public var phase: IndexPhase
  public var completedAt: Int64?

  public init(access: PhotoAccess, phase: IndexPhase = .unknown, completedAt: Int64? = nil) {
    self.access = access
    self.phase = phase
    self.completedAt = completedAt
  }
}

/// What an album list without albums says. Albums are stored once every new photo was read, so until the library has been
/// read to its end, an empty list does not say that there are none.
public enum NoAlbums: Hashable, Sendable {
  case none
  /// `seen` of `total` photos are read. `total` is 0 while it is not known how many there are.
  case reading(seen: Int, total: Int)
  case unreadable
}

extension IndexStatus {
  public var noAlbums: NoAlbums {
    guard access.canRead else { return .none }
    if case .failed = phase { return .unreadable }
    if completedAt != nil { return .none }
    if case let .scanning(seen, total) = phase { return .reading(seen: seen, total: total) }
    // Also `.noAccess`, right after access was given.
    return .reading(seen: 0, total: 0)
  }
}

/// Why a photo has no checksum although it was tried.
public enum HashFailure: String, CaseIterable, Sendable {
  /// It was edited while it was read.
  case changing
  /// The library listed it and has it no more.
  case gone
  /// No bytes came.
  case stalled
  case unreadable
}

public enum HashPhase: String, CaseIterable, Sendable { case signedOut, noAccess, running, upToDate }

/// Photos that are hashed, whether they show or not: all but those in excluded albums and in iCloud shared albums that are not
/// selected.
public struct HashCounts: Hashable, Sendable {
  public var hashed = 0
  /// Of `hashed`: by a checksum that came by iCloud id and not from the bytes.
  public var inherited = 0
  /// On the device, without a checksum, and not failed.
  public var waiting = 0
  /// Only in iCloud, without a checksum.
  public var inCloud = 0
  public var failed: [HashFailure: Int] = [:]

  public init() {}

  public var failedInAll: Int { failed.values.reduce(0, +) }
}

/// A photo that is being fetched from iCloud. `fraction` is from 0 to 1.
public struct CloudFetch: Hashable, Sendable {
  public let key: DeviceKey
  public let name: String
  public let fraction: Double

  public init(key: DeviceKey, name: String, fraction: Double) {
    self.key = key
    self.name = name
    self.fraction = fraction
  }
}

/// Why photos that are only in iCloud wait.
public enum CloudWait: String, CaseIterable, Sendable { case notAllowed, noSpace, noNetwork }

public struct HashStatus: Hashable, Sendable {
  public var phase: HashPhase
  public var counts: HashCounts
  public var fetching: CloudFetch?
  public var cloudWait: CloudWait?

  public init(phase: HashPhase, counts: HashCounts = HashCounts(), fetching: CloudFetch? = nil, cloudWait: CloudWait? = nil) {
    self.phase = phase
    self.counts = counts
    self.fetching = fetching
    self.cloudWait = cloudWait
  }
}

public enum DeviceCatalogError: Error, Hashable, Sendable { case recentsCannotBeExcluded }

/// Albums, photos and checksums of this device. Works without a server and without an account.
public protocol DeviceCatalog: Sendable {
  var index: LiveValue<IndexStatus> { get }
  var hashing: LiveValue<HashStatus> { get }

  /// Asks the user, once; afterwards only the Settings app changes it. Returns when what can be seen then is indexed.
  @discardableResult
  func requestAccess() async -> PhotoAccess

  /// The system's picker for more photos, under limited access. Returns when what was picked is indexed.
  func pickMore() async

  /// Nil before anyone signed in: nothing is chosen then. Recents first, then the largest.
  func albums(_ account: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error>

  /// All of it or, when an album may not be chosen so, none. Hashing starts again with the new choices.
  func choose(_ account: AccountKey, _ choices: [String: AlbumSelection]) async throws

  /// Looks at the library now. Returns when what can be seen is indexed.
  func refresh() async

  /// Photos that failed are tried again at once.
  func retryFailed() async throws

  // For the uploader.

  /// The checksum of a version, read or sent by somebody else than the hasher. Call it before the server can answer with the
  /// photo: a server photo continues the row of the photo it matches. False when the photo has changed since.
  func storeChecksum(_ key: DeviceKey, _ version: DeviceVersion, sha1: Data, paired: Data?) async throws -> Bool

  /// The server has these bytes of the photo. After an edit they are what the new version replaces.
  func rememberUploaded(_ key: DeviceKey, sha1: Data) async throws
}
