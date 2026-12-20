import CoreModel
import Foundation

/// What a timeline shows.
public enum TimelineScope: Hashable, Sendable {
  /// The Photos tab: what is on the server, and of this device what is selected for backup.
  case main(LibraryView)
  case album(RemoteId)
  case space(RemoteId)
  /// One album of a space, also where the space leaves it out of its photos.
  case spaceAlbum(space: RemoteId, album: RemoteId)
  /// An album of the photo library, whether it is chosen for backup or not.
  case deviceAlbum(String)
}

public enum TimelineState: Sendable {
  /// Nothing was read yet, or the account changed.
  case loading
  case ready(IndexSnapshot)
  /// The index cannot be read. What was shown before is gone, not empty.
  case failed
}

public enum PhotoKind: Hashable, Sendable { case image, video, other }

/// What a tile's picture and marks need beyond the index.
public struct PhotoFacts: Hashable, Sendable {
  public var ref: AssetRef
  /// Nil for what is only on this device.
  public var owner: RemoteId?
  public var kind: PhotoKind
  public var name: String
  public var createdAt: Int64
  public var width: Int?
  public var height: Int?
  public var milliseconds: Int64?
  public var isEdited: Bool
  public var isAnimated: Bool
  /// Kept nowhere, and shown in the locked folder alone.
  public var isLocked: Bool
  public var thumbHash: [UInt8]?
  /// Of the device file's content. Nil without one.
  public var deviceVersion: Int64?
  /// The device file's bytes are only in iCloud, as last seen.
  public var inCloud: Bool
  /// Photos of its stack that may be shown, itself included. 0 without one.
  public var stack: Int
  public var city: String?

  public init(
    ref: AssetRef, owner: RemoteId? = nil, kind: PhotoKind = .image, name: String = "", createdAt: Int64 = 0, width: Int? = nil,
    height: Int? = nil, milliseconds: Int64? = nil, isEdited: Bool = false, isAnimated: Bool = false, isLocked: Bool = false,
    thumbHash: [UInt8]? = nil, deviceVersion: Int64? = nil, inCloud: Bool = false, stack: Int = 0, city: String? = nil
  ) {
    self.ref = ref
    self.owner = owner
    self.kind = kind
    self.name = name
    self.createdAt = createdAt
    self.width = width
    self.height = height
    self.milliseconds = milliseconds
    self.isEdited = isEdited
    self.isAnimated = isAnimated
    self.isLocked = isLocked
    self.thumbHash = thumbHash
    self.deviceVersion = deviceVersion
    self.inCloud = inCloud
    self.stack = stack
    self.city = city
  }

  /// Changes whenever the picture does, stays when only a mark does, and is the same in every run of the app. What is drawn or
  /// kept belongs to the row and this. The server makes a new thumbhash for each edit.
  public var contentVersion: Int64 {
    var sum = StableHash()
    if let thumbHash { sum.add(thumbHash) } else { sum.add(deviceVersion ?? 0) }
    sum.add(isEdited ? 1 : 0)
    return sum.value
  }
}

/// FNV-1a: what is on the disk is found again by it, which Swift's own hash does not allow.
public struct StableHash: Sendable {
  private var state: UInt64 = 0xCBF2_9CE4_8422_2325
  public init() {}

  public mutating func add(_ bytes: some Sequence<UInt8>) { for byte in bytes { state = (state ^ UInt64(byte)) &* 0x0000_0100_0000_01B3 } }

  public mutating func add(_ number: Int64) {
    let bits = UInt64(bitPattern: number)
    add((0..<8).lazy.map { UInt8(truncatingIfNeeded: bits >> UInt64($0 * 8)) })
  }

  public var value: Int64 { Int64(bitPattern: state) }
}

/// One timeline. Nothing is read while nobody reads `states`; what was shown last is kept.
public protocol TimelineSource: Sendable {
  var scope: TimelineScope { get }

  /// What to show now and after everything that changes it: one build at a time, however much changed meanwhile. For one reader
  /// at a time; the next goes on where the last one ended.
  func states() -> AsyncStream<TimelineState>

  /// The user asks: what changed is read at once.
  func refresh()
}

public protocol TimelinePort: Sendable {
  func open(_ scope: TimelineScope) -> any TimelineSource

  /// One of the viewer's spaces is on their timeline, so that Both, Personal and Spaces differ. Nil until it is known.
  var hasTimelineSpace: LiveValue<Bool?> { get }

  /// Of those of `rows` that are here, never of a locked photo.
  func facts(_ rows: [RowKey]) async throws -> [RowKey: PhotoFacts]

  /// Something that `facts` reads has changed.
  func factChanges() -> AsyncStream<Void>

  /// The row of a server's photo, to find it in a timeline. Nil when it is not here, or locked.
  func row(of asset: RemoteId) async throws -> RowKey?
}

/// Why a timeline shows nothing.
public enum EmptyTimeline: Hashable, Sendable {
  /// The first sync is not through: photos may be on their way.
  case arriving
  /// They may be, but the server cannot be reached.
  case unreachable
  /// The library view leaves everything out.
  case nothingInView
  /// There is nothing, and the photos of this device may not be seen.
  case noAccess
  /// There is nothing.
  case nothingHere

  /// `status` is nil when nobody is signed in. A narrowed view counts before a running sync, and nothing is said to be empty
  /// while it may only not have arrived (`timeline_empty_state.widget.dart` knows only whether a sync runs).
  public init(_ scope: TimelineScope, _ status: SyncStatus?, reachable: Bool, access: PhotoAccess) {
    if case let .main(view) = scope, view != .both {
      self = .nothingInView
    } else if case .deviceAlbum = scope {
      self = access.canRead ? .nothingHere : .noAccess
    } else if let status, status.isRunning {
      self = .arriving
    } else if let status, status.completedAt == nil {
      self = reachable ? .arriving : .unreachable
    } else {
      self = access.canRead ? .nothingHere : .noAccess
    }
  }
}
