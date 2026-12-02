import CoreModel
import Foundation

// Photos as files: shared (16.5) and saved to the photo library (16.6).

/// Of the selection, whatever its size: what decides what can be done with each photo.
public protocol SelectionLibrary: Sendable {
  /// Those that are there, in no order.
  func rows(of keys: [RowKey]) async throws -> [ViewerRow]

  /// Emits when one of them may have changed.
  func rowChanges() -> AsyncThrowingStream<Void, any Error>
}

extension ActionPhoto {
  /// `viewer` is whose photos are one's own.
  public init(_ row: ViewerRow, viewer: RemoteId?, isDeviceRow: Bool = false) {
    self.init(
      row.ref, isOwned: row.owner != nil && row.owner == viewer, visibility: Visibility(rawValue: row.visibility.rawValue) ?? .timeline,
      isTrashed: row.isTrashed, isFavorite: row.isFavorite, stack: row.stack?.description, isDeviceRow: isDeviceRow
    )
  }
}

public protocol DeviceFiles: Sendable {
  /// Writes a photo of the library as it is now, or the video of a Live Photo. `progress` is from 0 to 1, and only comes while
  /// it is fetched from iCloud.
  func write(_ key: DeviceKey, video: Bool, to url: URL, progress: @escaping @Sendable (Double) -> Void) async throws
}

// MARK: Sharing

public enum ShareQuality: String, CaseIterable, Codable, Sendable {
  case original
  /// About the size of a screen, as the server made it. Videos are shared as they are.
  case preview
}

/// `video` is the moving part of a Live Photo.
public struct SharedFile: Hashable, Sendable {
  public let url: URL
  public let video: URL?

  public init(url: URL, video: URL? = nil) {
    self.url = url
    self.video = video
  }
}

public protocol ShareFiles: Sendable {
  /// Files to hand out, in the order of `photos`, without those that could not be had. `progress` is from 0 to 1, of all.
  /// Cancelled, it leaves nothing behind.
  func prepare(_ photos: [ViewerRow], _ quality: ShareQuality, progress: @escaping @Sendable (Double) -> Void) async throws
    -> [SharedFile]

  /// They were handed out.
  func discard(_ files: [SharedFile])

  /// What an earlier run left behind.
  func sweep()
}

// MARK: Downloads

public enum DownloadProblem: String, Codable, CaseIterable, Sendable {
  /// The photo library may not be added to.
  case notAllowed
  case noSpace
  case offline
  /// The server does not have it any more, or does not give it.
  case gone
  /// The library does not take it.
  case refused
  /// The app ended while it ran.
  case interrupted
  case failed
}

public struct Download: Hashable, Sendable, Identifiable {
  public enum State: Hashable, Sendable {
    case waiting
    /// 0 to 1; nil while the size is not known.
    case running(Double?)
    case saving
    case saved
    case failed(DownloadProblem)

    public var isOver: Bool {
      switch self {
      case .saved, .failed: true
      case .waiting, .running, .saving: false
      }
    }
  }

  public let id: RemoteId
  public let name: String
  public var state: State

  public init(id: RemoteId, name: String, state: State) {
    self.id = id
    self.name = name
    self.state = state
  }
}

public protocol Downloads: Sendable {
  /// Of this session and this process, the oldest first, with what an earlier process did not finish.
  var all: LiveValue<[Download]> { get }

  /// Those of `photos` that are on the server and not on this device. Returns how many there are. Each is added to the photo
  /// library, hashed, and not backed up again.
  @discardableResult
  func add(_ photos: [ViewerRow]) async -> Int

  func cancel(_ id: RemoteId) async
  func retry(_ id: RemoteId) async

  /// Cancels what runs and forgets the rest.
  func clear() async
}

/// A file that is to be a photo of the library.
public enum SavedMedia: Hashable, Sendable {
  case image(URL)
  case video(URL)
  case livePhoto(image: URL, video: URL)
}

public enum SaveError: Error, Hashable, Sendable {
  case notAllowed
  case noSpace
  /// The library does not take it as it is: a pair whose halves are not of one Live Photo, a format it does not know.
  case refused
  case failed(String)
}

/// Adds to the photo library, and can do nothing else with it.
public protocol PhotoSaver: Sendable {
  /// Asks the user when it was never asked.
  func mayAdd() async -> Bool

  /// The photo it became, where the library says.
  func save(_ media: SavedMedia, name: String) async throws -> DeviceKey?
}
