import CoreModel
import Foundation

/// What the server says of a photo the editor opens: what decides which tools it has and what a crop counts in.
public struct EditableAsset: Hashable, Sendable {
  public var id: RemoteId
  public var kind: EditorFacts.Kind
  public var owner: RemoteId?
  /// Gallery's own answer; nil on stock Immich and older Gallery.
  public var canEdit: Bool?
  /// After the EXIF orientation; empty when the server does not know it, and then nothing can be cropped.
  public var size: PixelSize
  /// Of the video as it plays now, which is the trimmed one.
  public var durationSeconds: Double?
  public var isTrashed: Bool
  public var isLocked: Bool

  public init(
    id: RemoteId, kind: EditorFacts.Kind, owner: RemoteId?, canEdit: Bool? = nil, size: PixelSize,
    durationSeconds: Double? = nil, isTrashed: Bool = false, isLocked: Bool = false
  ) {
    self.id = id
    self.kind = kind
    self.owner = owner
    self.canEdit = canEdit
    self.size = size
    self.durationSeconds = durationSeconds
    self.isTrashed = isTrashed
    self.isLocked = isLocked
  }
}

/// A trim as the server holds it.
public struct TrimRead: Hashable, Sendable {
  public var start: Double
  public var end: Double
  public var originalDuration: Double
  public init(start: Double, end: Double, originalDuration: Double) {
    self.start = start
    self.end = end
    self.originalDuration = originalDuration
  }
}

/// A new photo made of another one's edits.
public struct EditCopy: Hashable, Sendable {
  public var id: RemoteId
  /// It lies in one stack with the photo it was made of.
  public var isStacked: Bool
  public init(id: RemoteId, isStacked: Bool) {
    self.id = id
    self.isStacked = isStacked
  }
}

/// The editor's server calls. Each waits for the server; nothing is queued while it cannot be asked. Nothing
/// here writes to the photo library: an edit is the server's, kept beside the original.
public protocol EditorServer: Sendable {
  func asset(_ id: RemoteId) async throws -> EditableAsset
  func edits(_ id: RemoteId) async throws -> EditList
  /// Replaces them all; never called with none.
  func setEdits(_ id: RemoteId, _ edits: [AssetEdit]) async throws
  func removeEdits(_ id: RemoteId) async throws
  /// Neutral when there is none, and which values this server knows.
  func adjust(_ id: RemoteId) async throws -> AdjustRead
  /// Sends only what the server knows; it keeps what it is not told of.
  func setAdjust(_ id: RemoteId, _ adjust: ImageAdjust, _ support: AdjustSupport) async throws
  func removeAdjust(_ id: RemoteId) async throws
  /// A new photo with these edits; the one it is made of keeps its own. No adjustment is none, also where the photo has
  /// one; a given one keeps what the server knows and this app does not. The same again gives the same copy.
  func saveCopy(_ id: RemoteId, _ edits: [AssetEdit], _ adjust: ImageAdjust?, _ support: AdjustSupport) async throws -> EditCopy
  /// Where the faces are, on the photo with its edits.
  func faces(_ id: RemoteId) async throws -> [UnitRect]
  /// Nil when the video is not trimmed.
  func trim(_ id: RemoteId) async throws -> TrimRead?
  func setTrim(_ id: RemoteId, start: Double, end: Double) async throws
  func removeTrim(_ id: RemoteId) async throws
  /// Of these, the ones the server lets this user edit (`POST /assets/editable`).
  func editable(_ ids: [RemoteId]) async throws -> Set<RemoteId>
}

/// Photos whose edited files the server has finished (`AssetEditReadyV1`, `V2`), as the sync stores them. Trims and
/// adjustments end with the same event.
public protocol EditReadiness: Sendable {
  func edited() -> AsyncStream<RemoteId>
}
