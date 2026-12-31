import CoreModel
import Foundation

// Free up space: copies on this device of photos the user's server has, taken out of the photo library. Only what the
// server has may be offered; each one goes only after its bytes were read again and the server asked again,
// through `DeviceDeletion`, and the system asks the user.

/// What stays on this device whatever the server has.
public enum FreeUpKeep: String, CaseIterable, Sendable {
  case nothing
  /// Only videos go.
  case photos
  /// Only photos go.
  case videos
}

public struct FreeUpRules: Hashable, Sendable {
  /// Photos taken at or before this, epoch milliseconds, may go.
  public var before: Int64
  public var keepFavorites: Bool
  public var keep: FreeUpKeep
  /// Device albums, by their library ids, whose photos stay.
  public var keptAlbums: Set<String>

  public init(before: Int64, keepFavorites: Bool = true, keep: FreeUpKeep = .nothing, keptAlbums: Set<String> = []) {
    self.before = before
    self.keepFavorites = keepFavorites
    self.keep = keep
    self.keptAlbums = keptAlbums
  }
}

/// A copy on this device that the user's server has, as far as this device knows: the live check comes later.
public struct FreeUpPhoto: Hashable, Sendable {
  public let device: DeviceKey
  public let row: RowKey
  public let name: String
  public let createdAt: Int64
  /// The server's size of the file, 0 where it does not say.
  public let bytes: Int64

  public init(device: DeviceKey, row: RowKey, name: String, createdAt: Int64, bytes: Int64) {
    self.device = device
    self.row = row
    self.name = name
    self.createdAt = createdAt
    self.bytes = bytes
  }
}

public struct FreeUpScan: Hashable, Sendable {
  /// The newest first.
  public var photos: [FreeUpPhoto]
  /// Would have been offered, but have parts that are never uploaded: the unedited original behind an edit, a RAW beside a JPEG.
  public var partsNotUploaded: Int
  /// Taken before the cutoff and not kept, but not on the server as far as this device knows: not uploaded yet, only in its
  /// trash, a Live Photo without its video, or not hashed yet.
  public var notOnServer: Int

  public init(photos: [FreeUpPhoto] = [], partsNotUploaded: Int = 0, notOnServer: Int = 0) {
    self.photos = photos
    self.partsNotUploaded = partsNotUploaded
    self.notOnServer = notOnServer
  }

  public var bytes: Int64 { photos.reduce(0) { $0 + $1.bytes } }
}

/// The copies that may be offered. Never one only in iCloud (it takes almost no room here, and deleting it deletes it from
/// iCloud), never one in an iCloud shared album, never one the server has only in its trash, never a Live Photo whose video it
/// lacks.
public protocol FreeUpSource: Sendable {
  /// Nil while it is not known what the server has: before a whole sync of this session, or signed out.
  func scan(_ rules: FreeUpRules) async throws -> FreeUpScan?
}

/// How a removal ended.
public struct FreeUpOutcome: Hashable, Sendable {
  public var deleted = 0
  /// Read again or asked again, and not what the server has; or gone, or only in iCloud by now.
  public var kept: [CopyRefusal: Int] = [:]
  /// The user said no to the system, which ends it; what went before stays gone.
  public var declined = false

  public init(deleted: Int = 0, kept: [CopyRefusal: Int] = [:], declined: Bool = false) {
    self.deleted = deleted
    self.kept = kept
    self.declined = declined
  }

  public var keptCount: Int { kept.values.reduce(0, +) }
}

/// Takes what Free up space offered off this device: in batches, each read again and asked of the server again a few at a
/// time, then one question of the system for what passed. A batch the user declines ends it; what went before stays gone.
public enum FreeUpRemoval {
  /// As many as the system is asked about at once: each needs every one of them read first.
  public static let batch = 1000

  /// `progress` is told how many were checked so far. Cancelled, nothing more is asked of the system.
  public static func remove(
    _ photos: [DeviceKey], with deletion: any DeviceDeletion, batch: Int = FreeUpRemoval.batch, step: Int = 50,
    progress: @escaping @Sendable (Int) -> Void = { _ in }
  ) async -> FreeUpOutcome {
    var outcome = FreeUpOutcome()
    guard deletion.isAllowed else { return outcome }
    var seen = Set<DeviceKey>()
    let all = photos.filter { seen.insert($0).inserted }
    var checkedSoFar = 0
    for start in stride(from: 0, to: all.count, by: max(batch, 1)) {
      let part = Array(all[start..<min(start + max(batch, 1), all.count)])
      var checked = CheckedCopies()
      for first in stride(from: 0, to: part.count, by: max(step, 1)) {
        if Task.isCancelled { return outcome }
        let piece = Array(part[first..<min(first + max(step, 1), part.count)])
        let found = await deletion.check(piece)
        checked.sure.merge(found.sure) { a, _ in a }
        checked.kept.merge(found.kept) { a, _ in a }
        checked.frames.merge(found.frames) { a, _ in a }
        checkedSoFar += piece.count
        progress(checkedSoFar)
      }
      if Task.isCancelled { return outcome }
      let gone = await deletion.remove(checked)
      outcome.deleted += gone.deleted.count
      for reason in gone.kept.values { outcome.kept[reason, default: 0] += 1 }
      if gone.declined, !checked.sure.isEmpty {
        outcome.declined = true
        return outcome
      }
    }
    return outcome
  }
}
