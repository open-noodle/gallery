import CoreModel
import Foundation

/// One photo as the viewer shows it: what decides what is loaded and what is offered.
public struct ViewerRow: Hashable, Sendable {
  public enum Visibility: String, CaseIterable, Sendable { case timeline, archive, locked, hidden }

  public var ref: AssetRef
  public var isVideo = false
  /// An image that moves by itself.
  public var isAnimated = false
  /// The moving part of a Live Photo or an Android motion photo, on the server.
  public var motion: RemoteId?
  /// The device copy is a Live Photo of its own.
  public var isDeviceLive = false
  /// The bytes of the device copy are only in iCloud, as last seen.
  public var isInCloud = false
  public var width: Int?
  public var height: Int?
  public var durationMs: Int64?
  public var name = ""
  /// Nil for a photo that is on this device only.
  public var owner: RemoteId?
  public var isFavorite = false
  /// A model picked it (AI stars), the same for everybody.
  public var isAiStarred = false
  public var isEdited = false
  public var isTrashed = false
  public var visibility = Visibility.timeline
  public var stack: RemoteId?
  public var thumbHash: Data?
  /// When it was taken, in milliseconds.
  public var createdAt: Int64
  /// The wall clock where it was taken, as if it were UTC.
  public var localDateTime: Int64?

  public init(ref: AssetRef, createdAt: Int64) {
    self.ref = ref
    self.createdAt = createdAt
  }

  /// Has a part that moves.
  public var isMotion: Bool { !isVideo && (motion != nil || isDeviceLive) }
  public var ratio: Double? {
    guard let width, let height, width > 0, height > 0 else { return nil }
    return Double(width) / Double(height)
  }
}

/// What the details of a photo say beyond its row. As the server read them from the file.
public struct PhotoDetails: Hashable, Sendable {
  public var takenAt: Int64?
  public var timeZone: String?
  public var description = ""
  public var city: String?
  public var state: String?
  public var country: String?
  public var latitude: Double?
  public var longitude: Double?
  public var make: String?
  public var model: String?
  public var lens: String?
  public var exposureTime: String?
  public var fNumber: Double?
  public var focalLength: Double?
  public var iso: Int?
  public var fileSize: Int64?
  /// Stars, 1 to 5; nil for none.
  public var rating: Int?
  /// Name of who it belongs to, when that is somebody else.
  public var ownerName: String?
  public init() {}
}

/// What the viewer reads of the library.
public protocol ViewerLibrary: Sendable {
  func row(_ key: RowKey) async throws -> ViewerRow?
  /// At once and after every change. Nil while there is none: a viewer keeps what it had.
  func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error>
  func facts(_ key: RowKey) async throws -> PhotoDetails?
  /// The photos of a stack, its cover first. Empty for what is in none.
  func stack(_ id: RemoteId) async throws -> [ViewerRow]
  /// A space the viewer is in that holds the photo.
  func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId?
}
