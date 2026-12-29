import CoreAPI
import CoreModel
import Foundation

/// Of a Live Photo, at the version it is now: whether its video could not be read here, and whether the user chose that it goes
/// without it.
enum MotionFact: Hashable, Sendable {
  case none
  /// The last try found its video missing or damaged, and nobody asked for another one yet.
  case unreadable
  /// Backed up without its video, as the user chose.
  case left
}

/// Everything that decides how one photo stands.
struct PhotoFacts: Hashable, Sendable {
  var copy = ServerCopy.none
  var lacksVideo = false
  var journal = JournalFact.none
  var isSupported = true
  /// See `SelectedPhoto.isShared`.
  var isShared = false
  var hash = PhotoHash.hashed
  /// The user chose that it is never uploaded again.
  var isKeptOff = false
  var motion = MotionFact.none

  /// What backed up means. The server's own copy comes before anything else that is known, whatever the journal still says of it.
  /// What the server has in any form is not uploaded; what it has in none is, also when it was deleted there for good.
  /// A Live Photo without its video on the server gets it by itself, and what the server keeps instead of a photo stands for
  /// it, in the trash too. Only a Live Photo whose video cannot be read here waits for the user, and the user
  /// overrides the rest: what they chose to keep off is never uploaded again, and what they let go without its video is
  /// backed up by its photo.
  var standing: PhotoStanding {
    let standing = chosen
    // A choice about what the server deleted: a photo it has as it is, a duplicate it keeps or an upload it took stays so.
    let isDeleted = copy == .trashed || copy == .none && journal != .accepted && journal != .keptDuplicate
    if isKeptOff, isDeleted, standing == .inServerTrash || standing == .waiting { return .keptOff }
    return standing
  }

  private var chosen: PhotoStanding {
    switch copy {
    case .untrashed, .locked:
      // A video that cannot be read waits for the user; once they chose, the photo is enough.
      if lacksVideo, motion != .left { return motion == .unreadable ? .noMotion : .waiting }
      return copy == .locked ? .backedUpNotCheckable : .backedUp
    case .trashed: return .inServerTrash
    case .none: break
    }
    switch journal {
    case .accepted: return .confirming
    case .keptDuplicate: return .keptAsDuplicate
    case .trashedDuplicate: return .inServerTrash
    case .none: break
    }
    if !isSupported { return .notSupported }
    if isShared { return .shared }
    if hash == .unreadable { return .unreadable }
    return motion == .unreadable ? .noMotion : .waiting
  }
}

/// Why a photo that waits is not uploaded now, when nothing is in the way of all of them. `attempt` is the last one at this
/// version; nil when there was none or it may be tried again now.
func photoReason(_ photo: SelectedPhoto, _ attempt: Attempt?, hasNoRoom: Bool, hasNoSpace: Bool) -> PhotoReason {
  if photo.hash == .unreadable { return .unreadable }
  if let attempt, let error = attempt.error {
    switch error {
    case .changed, .gone: return .changed(retryAt: attempt.nextAt)
    case .unreadable, .noMotion: return .unreadable
    case .cloud: return .cloud(retryAt: attempt.nextAt)
    case .tooLarge: return .tooLarge(retryAt: attempt.nextAt)
    case .rejected: return .rejected(message: attempt.detail, retryAt: attempt.nextAt)
    case .failed: return .failed(retryAt: attempt.nextAt)
    }
  }
  if hasNoRoom { return .noRoom }
  // Its photo is on the server already: only the video is read and sent.
  if photo.lacksVideo { return .video }
  if hasNoSpace { return .noSpace }
  if photo.item.inCloud { return .inCloud }
  return photo.hash == .pending ? .hashing : .next
}

/// The one true sentence. Never "backed up" for what is not.
func backupSentence(
  reason: BackupReason?, photos: BackupReason?, videos: BackupReason?, totals: BackupTotals?, isUploading: Bool, onlyPicked: Bool,
  hasSelection: Bool
) -> BackupSentence {
  switch reason {
  case .signedOut, .signedOutByServer, .off, .noPhotoAccess, .cannotReadServer: return .blocked(reason ?? .off)
  default: break
  }
  guard let totals else { return .blocked(reason ?? .checking) }
  if !hasSelection { return .noAlbumSelected }
  if totals.waiting > 0 {
    if isUploading { return .uploading(left: totals.waiting) }
    if let reason = reason ?? photos ?? videos { return .waiting(left: totals.waiting, reason: reason) }
    if totals.handed > 0 { return .uploading(left: totals.waiting) }
    let failing = totals.failing.values.reduce(0, +)
    return failing == totals.waiting ? .failed(failing) : .waiting(left: totals.waiting, reason: nil)
  }
  if totals.confirming > 0 { return .confirming(totals.confirming) }
  let attention = totals.unreadable + totals.noMotion + totals.inServerTrash
  if attention > 0 { return .attention(attention) }
  return .backedUp(totals.backedUp, onlyPicked: onlyPicked)
}
