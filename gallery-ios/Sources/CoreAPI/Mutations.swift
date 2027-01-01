import CoreModel
import Foundation

/// A change the user asks for, and the photos it is to act on: what the plans of `CoreModel/Actions` gave.
public enum Mutation: Hashable, Sendable {
  /// Of the viewer, for anyone's photos.
  case favorite([RemoteId], Bool)
  /// `copies` of them on this device go first: who declines that declines the whole.
  case trash([RemoteId], copies: [DeviceKey] = [])
  case restore([RemoteId])
  /// The server first, so that nothing goes from this device when it refuses.
  case deleteForGood([RemoteId], copies: [DeviceKey] = [])
  case archive([RemoteId])
  case unarchive([RemoteId])
  /// The photo library would still show `copies`.
  case lock([RemoteId], copies: [DeviceKey] = [])
  /// The server asks for the PIN first.
  case unlock([RemoteId])
  /// The first becomes the cover.
  case stack([RemoteId])
  case unstack([RemoteId], stacks: [RemoteId])
  /// Another photo of a stack becomes the one it is shown by.
  case setStackCover(RemoteId, stack: RemoteId)
  /// Copies on this device alone: those the server has, or photos that are nowhere else.
  case removeCopies([DeviceKey])
  case deleteDevicePhotos([DeviceKey])

  /// On the server. Empty where only this device is concerned.
  public var assets: [RemoteId] {
    switch self {
    case let .favorite(ids, _), let .trash(ids, _), let .restore(ids), let .deleteForGood(ids, _), let .archive(ids),
         let .unarchive(ids), let .lock(ids, _), let .unlock(ids), let .stack(ids), let .unstack(ids, _): ids
    case let .setStackCover(id, _): [id]
    case .removeCopies, .deleteDevicePhotos: []
    }
  }

  public var copies: [DeviceKey] {
    switch self {
    case let .trash(_, copies), let .deleteForGood(_, copies), let .lock(_, copies), let .removeCopies(copies),
         let .deleteDevicePhotos(copies): copies
    default: []
    }
  }

  /// For the log.
  public var name: String { String(describing: self).prefix { $0 != "(" }.description }
}

/// What came of it. What failed is as it was, as far as the server said.
public struct MutationResult: Sendable {
  public var done: [RemoteId]
  public var failed: [RemoteId: AppError]
  /// Takes back what was `done`. Only archiving, the trash, restoring and unlocking can be.
  public var undo: Mutation?
  /// The user declined the system's question about the copies on this device, so nothing was done.
  public var declined: Bool
  public var copiesDeleted: Int
  public var copiesKept: Int
  /// The first reason of what failed.
  public var error: AppError?

  public init(
    done: [RemoteId] = [], failed: [RemoteId: AppError] = [:], undo: Mutation? = nil, declined: Bool = false, copiesDeleted: Int = 0,
    copiesKept: Int = 0, error: AppError? = nil
  ) {
    self.done = done
    self.failed = failed
    self.undo = undo
    self.declined = declined
    self.copiesDeleted = copiesDeleted
    self.copiesKept = copiesKept
    self.error = error
  }

  public var isSuccess: Bool { error == nil && !declined }
}

/// Favorite, archive, trash and the rest.
public protocol AssetMutations: Sendable {
  /// Begins at once and goes on whatever becomes of the caller. The server is told in steps, and what it confirmed shows at
  /// once. Without the server it fails at once, and nothing is kept for later. Those that share photos run in the order
  /// they came.
  func start(_ mutation: Mutation) -> Task<MutationResult, Never>
}

/// Why a copy on this device stays.
public enum CopyRefusal: String, CaseIterable, Sendable {
  /// Edited since it was read, or not what the server has.
  case differs
  /// The server does not have it, has it only in its trash, or could not say.
  case notOnServer
  /// The video of a Live Photo is nowhere else.
  case incomplete
  /// Only in iCloud: it takes no room here, and its bytes cannot be compared.
  case inCloud
  case gone
  case unreadable
}

public struct CopyDeletion: Sendable {
  public var deleted: Set<DeviceKey>
  public var kept: [DeviceKey: CopyRefusal]
  /// The user declined the system's question.
  public var declined: Bool

  public init(deleted: Set<DeviceKey> = [], kept: [DeviceKey: CopyRefusal] = [:], declined: Bool = false) {
    self.deleted = deleted
    self.kept = kept
    self.declined = declined
  }
}

/// Deletes photos of this device, through `DeviceDeletionSwitch`.
public protocol DeviceDeletion: Sendable {
  var isAllowed: Bool { get }

  /// The user was told that they go everywhere, so no copy has to stay anywhere.
  func deleteEverywhere(_ copies: [DeviceKey]) async -> CopyDeletion

  /// Which of them the server has byte for byte, as their bytes are read and the server asked now.
  func check(_ copies: [DeviceKey]) async -> CheckedCopies

  /// Those that are still as they were checked.
  func remove(_ checked: CheckedCopies) async -> CopyDeletion
}

/// `sure` are safe on the server as of these versions.
public struct CheckedCopies: Sendable {
  public var sure: [DeviceKey: DeviceVersion]
  public var kept: [DeviceKey: CopyRefusal]
  /// The other frames of each burst whose cover is among `sure`: they go with it, and are as safe as it is.
  public var frames: [DeviceKey: [DeviceKey: DeviceVersion]]

  public init(
    sure: [DeviceKey: DeviceVersion] = [:], kept: [DeviceKey: CopyRefusal] = [:],
    frames: [DeviceKey: [DeviceKey: DeviceVersion]] = [:]
  ) {
    self.sure = sure
    self.kept = kept
    self.frames = frames
  }
}

/// Between every plan that lists photos of this device and the photo library. On;
/// nothing in the app changes it, and `false` here turns every such deletion off again.
public enum DeviceDeletionSwitch {
  public static let isOn = true
}

/// What there is while it is off.
public struct NoDeviceDeletion: DeviceDeletion {
  public init() {}
  public var isAllowed: Bool { false }
  public func deleteEverywhere(_: [DeviceKey]) async -> CopyDeletion { CopyDeletion() }
  public func check(_: [DeviceKey]) async -> CheckedCopies { CheckedCopies() }
  public func remove(_: CheckedCopies) async -> CopyDeletion { CopyDeletion() }
}

/// Whether the server has these bytes now, in a photo that is not in its trash. `video` is of a Live Photo.
public protocol CopyCheck: Sendable {
  func refusals(_ copies: [DeviceKey: CopyDigest]) async -> [DeviceKey: CopyRefusal]
}

public struct CopyDigest: Hashable, Sendable {
  public let photo: Data
  public let video: Data?
  public init(photo: Data, video: Data? = nil) {
    self.photo = photo
    self.video = video
  }
}
