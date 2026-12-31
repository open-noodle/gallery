import CoreAPI
import CoreModel
import Foundation

enum AttemptPhase: String, CaseIterable, Sendable {
  /// It is read. In a new process: the process ended while it was.
  case reading
  /// The video of a Live Photo is on its way, or the photo is. In a new process it means that nobody knows how it ended.
  case video, sending
  /// The server may or may not have it: ask before it is sent again.
  case checking
  /// The server does not have it.
  case failed
  /// The missing video of a Live Photo was sent and attached. Sync has yet to say so.
  case attached
}

/// The last try to upload a version of a photo.
struct Attempt: Hashable, Sendable {
  let device: DeviceKey
  let version: DeviceVersion
  /// Nil when the photo could not even be read.
  let sha1: Data?
  let phase: AttemptPhase
  let tries: Int
  /// How often in a row the photo was not what it had just been.
  let changes: Int
  let failedAt: Int64
  let nextAt: Int64
  let error: UploadError?
  let detail: String?

  /// Whether it may be tried now.
  func isDue(_ now: Int64) -> Bool { Backoff.isDue(now, failedAt: failedAt, nextAt: nextAt) }
}

/// When something that failed may be tried again. Milliseconds.
enum Backoff {
  static let first: Int64 = 5_000
  static let longest: Int64 = 86_400_000
  /// What the server rejected it will reject again, unless it was updated.
  static let rejected: Int64 = 6 * 3_600_000

  /// 5 s, 20 s, 80 s and so on, to a day. `tries` are those that failed, this one included.
  static func wait(_ tries: Int, from first: Int64 = first) -> Int64 {
    min(first << (min(max(tries - 1, 0), 10) * 2), longest)
  }

  /// A clock that was set back is no reason to wait: not before the failure, nor longer than the longest pause.
  static func isDue(_ now: Int64, failedAt: Int64, nextAt: Int64) -> Bool {
    now >= nextAt || now < failedAt || nextAt - now > longest
  }
}

/// What the server's id has to do with the bytes.
enum Relation: String, CaseIterable, Sendable { case same, other, unknown }

/// What the journal knows about some bytes that the last complete sync has not settled.
enum JournalFact: CaseIterable, Sendable {
  case none
  /// The server took them, or said that it has them and what it has could not be looked at.
  case accepted
  /// The server keeps another asset instead, and that one is not in the trash.
  case keptDuplicate
  case trashedDuplicate
}

/// Bytes the server took or has in another form. `absentAt` is the end of the first complete sync after `syncedAt` that did not
/// bring `id`.
struct Accepted: Hashable, Sendable {
  let sha1: Data
  let id: RemoteId
  var relation: Relation
  var isTrashed: Bool
  let acceptedAt: Int64
  let syncedAt: Int64?
  var absentAt: Int64?

  var fact: JournalFact {
    if relation != .other { return .accepted }
    return isTrashed ? .trashedDuplicate : .keptDuplicate
  }
}

enum Followup: Hashable, Sendable {
  /// What the server has of the photo now; the photo's next edit replaces it.
  case remember(DeviceKey)
  /// On top of the asset with the bytes of `previous`.
  case stack(previous: Data)
  /// Into the server albums linked to the selected device albums the photo is in, if album sync is on when it is accepted.
  case albums(DeviceKey)
  /// Into one stack with the other frames of its burst, under the one Photos shows.
  case burst(DeviceKey)
}

struct PendingFollowup: Hashable, Sendable {
  let row: Int64
  let sha1: Data
  let remote: RemoteId
  let what: Followup
  let tries: Int
  let failedAt: Int64
  let nextAt: Int64
}

/// A photo the user asked to upload.
struct ManualRequest: Hashable, Sendable {
  let id: Int64
  let device: DeviceKey
  let name: String
  let type: DeviceAssetType
  let isFailed: Bool
  let error: UploadError?
  let detail: String?

  var upload: ManualUpload {
    ManualUpload(id: id, device: device, name: name, state: isFailed ? .failed(error ?? .failed, message: detail) : .waiting)
  }
}

/// Told of every write to the journal, before and after it, and of every step of a request. A test ends the process there.
typealias Steps = @Sendable (String) async -> Void

/// A photo of this device that is to go into an album or a space once the server has it.
struct CollectionRequest: Hashable, Sendable {
  let id: Int64
  let device: DeviceKey
  let name: String
  /// Nil: it was written by a later version of the app.
  let target: CollectionTarget?
  /// What the server has of it; nil while it is not uploaded.
  let remote: RemoteId?
  let tries: Int
  let failedAt: Int64
  let nextAt: Int64
  /// The server will not have it there.
  let isRefused: Bool
  let detail: String?
}

extension CollectionTarget {
  /// As the journal keeps it.
  var journalText: String {
    switch self {
    case let .album(id): "album \(id)"
    case let .space(id): "space \(id)"
    case let .spaceAlbum(space, album): "spaceAlbum \(space) \(album)"
    }
  }

  init?(journalText: String) {
    let parts = journalText.split(separator: " ").map(String.init)
    switch (parts.first, parts.count) {
    case ("album", 2):
      guard let id = RemoteId(parts[1]) else { return nil }
      self = .album(id)
    case ("space", 2):
      guard let id = RemoteId(parts[1]) else { return nil }
      self = .space(id)
    case ("spaceAlbum", 3):
      guard let space = RemoteId(parts[1]), let album = RemoteId(parts[2]) else { return nil }
      self = .spaceAlbum(space: space, album: album)
    default: return nil
    }
  }
}
