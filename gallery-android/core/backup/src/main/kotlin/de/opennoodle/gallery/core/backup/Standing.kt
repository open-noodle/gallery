package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.SelectedFile
import de.opennoodle.gallery.core.api.ServerCopy

/** What the journal knows about some bytes that the last complete sync has not settled. */
enum class JournalFact {
  None,

  /** The server took them, or said that it has them and what it has could not be looked at. */
  Accepted,

  /** The server keeps another asset instead of them, and that one is not in the trash. */
  KeptDuplicate,
  TrashedDuplicate,
}

/** Everything that decides how one photo stands. [supported]: the server takes its type. [shared]: see [SelectedFile.isShared]. */
data class PhotoFacts(val server: ServerCopy, val journal: JournalFact, val supported: Boolean, val hash: FileHash, val shared: Boolean = false)

/** Whether the file on the phone may be deleted. Never for anything but [AfterLiveCheck], and then only after one. */
enum class FreeUp { Never, AfterLiveCheck }

/** The table "what backed up means". */
enum class Standing(val upload: Boolean = false, val freeUp: FreeUp = FreeUp.Never, val inTotals: Boolean = true) {
  BackedUp(freeUp = FreeUp.AfterLiveCheck),

  /** Backed up, in the locked folder: it cannot be looked at, so its file never goes. */
  BackedUpNotCheckable,
  Confirming,
  InServerTrash,
  KeptAsDuplicate,
  NeedsAttention,

  /** Not backed up: others share it with the user, who chose to leave such out. */
  Shared(inTotals = false),
  Waiting(upload = true),
  NotSupported(inTotals = false),
}

/**
 * The server's own copy comes before anything else is known, whatever the journal still says of it. What the server has in any
 * form is not uploaded; what it has in none is, also when it was deleted there for good.
 */
fun standing(facts: PhotoFacts): Standing = when (facts.server) {
  ServerCopy.Untrashed -> Standing.BackedUp
  ServerCopy.Locked -> Standing.BackedUpNotCheckable
  ServerCopy.Trashed -> Standing.InServerTrash
  ServerCopy.None -> when (facts.journal) {
    JournalFact.Accepted -> Standing.Confirming
    JournalFact.KeptDuplicate -> Standing.KeptAsDuplicate
    JournalFact.TrashedDuplicate -> Standing.NeedsAttention
    JournalFact.None -> when {
      !facts.supported -> Standing.NotSupported
      facts.shared -> Standing.Shared
      else -> Standing.Waiting
    }
  }
}

/** Why a photo that waits is not uploaded now, when nothing is in the way of all of them. */
sealed interface PhotoReason {
  /** Nothing is in its way. */
  data object Next : PhotoReason

  data object Hashing : PhotoReason

  /** The file cannot be read. */
  data object Unreadable : PhotoReason

  /** It was written to while it was read or sent. */
  data class Changed(val retryAt: Long) : PhotoReason

  /** A proxy or the server takes no request of its size. */
  data class TooLarge(val retryAt: Long) : PhotoReason

  /** The account has less room left than it needs. */
  data object NoRoom : PhotoReason

  /** [message] is the server's own. */
  data class Rejected(val message: String?, val retryAt: Long) : PhotoReason

  /** The server failed, or the connection did. */
  data class Failed(val retryAt: Long) : PhotoReason
}

/** [attempt] is the last one at this version, null when there was none or it may be tried again now. */
fun photoReason(hash: FileHash, attempt: Attempt?, noRoom: Boolean): PhotoReason = when {
  hash == FileHash.Unreadable -> PhotoReason.Unreadable
  hash == FileHash.Pending -> PhotoReason.Hashing
  attempt != null -> when (attempt.error) {
    AttemptError.Changed, AttemptError.Gone -> PhotoReason.Changed(attempt.nextAt)
    AttemptError.Unreadable -> PhotoReason.Unreadable
    AttemptError.TooLarge -> PhotoReason.TooLarge(attempt.nextAt)
    AttemptError.Rejected -> PhotoReason.Rejected(attempt.detail, attempt.nextAt)
    AttemptError.Failed, null -> PhotoReason.Failed(attempt.nextAt)
  }
  noRoom -> PhotoReason.NoRoom
  else -> PhotoReason.Next
}
