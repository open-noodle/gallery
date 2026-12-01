package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.JournalMarks
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.Session

/**
 * Files of the albums selected for backup, by [Standing]. [total] is the sum of all but [notSupported], [hashing] and [failing];
 * those two are some of [waiting].
 */
data class BackupTotals(
  val total: Int,
  val backedUp: Int,
  val inServerTrash: Int,
  val confirming: Int,
  val keptAsDuplicate: Int,
  val needsAttention: Int,
  val waiting: Int,
  val unreadable: Int,
  val notSupported: Int,
  val hashing: Int,
  /** They were tried and wait for another try. */
  val failing: Map<AttemptError, Int>,
)

/**
 * [reason] is in the way of all; where it is null, [photos] or [videos] may have one of their own (mobile data). [totals] is null
 * while nothing is known. [onlyPicked]: Android shows us only some of the photos, so "all" is never true. [checkedAt] is the end
 * of the last complete sync.
 */
data class BackupStatus(
  val reason: GlobalReason?,
  val photos: GlobalReason?,
  val videos: GlobalReason?,
  val totals: BackupTotals?,
  val onlyPicked: Boolean,
  val uploading: List<UploadingFile>,
  val checkedAt: Long?,
  val held: Set<String>,
)

internal suspend fun backupStatus(
  session: Session?, gate: GateFacts, facts: BackupFacts, journal: Journal, synced: SyncStatus, access: DeviceAccess, uploading: List<UploadingFile>,
  now: Long,
): BackupStatus {
  val (photos, videos) = DeviceFileType.entries.map { globalReason(gate, UploadKind.Automatic, it) }
  return BackupStatus(
    photos?.takeIf { videos != null }, photos, videos, session?.let { totals(it, facts, journal, now) }, access.media == MediaAccess.Partial, uploading,
    synced.completedAt, synced.held,
  )
}

private suspend fun totals(session: Session, facts: BackupFacts, journal: Journal, now: Long): BackupTotals? {
  val accepted = journal.accepted(session.account)
  val attempts = journal.attempts(session.account).filter { it.error != null && it.source is Source.Device && !Backoff.isDue(now, it.failedAt, it.nextAt) }
  val marks = JournalMarks(accepted.map { it.sha1.bytes }, attempts.map { (it.source as Source.Device).key })
  val (counts, marked) = facts.marked(session, marks) ?: return null
  fun of(fact: JournalFact) = accepted.indices.filter { accepted[it].fact == fact }.sumOf { marked.bySha1[it] }
  val known = JournalFact.entries.filter { it != JournalFact.None }.associateWith(::of)
  val acceptedSha1s = accepted.mapTo(HashSet()) { it.sha1 }
  return BackupTotals(
    total = counts.total, backedUp = counts.backedUp, inServerTrash = counts.inServerTrash, confirming = known.getValue(JournalFact.Accepted),
    keptAsDuplicate = known.getValue(JournalFact.KeptDuplicate), needsAttention = known.getValue(JournalFact.TrashedDuplicate),
    // Never below zero (immich-26215): both come from one moment of the core.
    waiting = counts.waiting - known.values.sum(), unreadable = counts.unreadable, notSupported = counts.unsupported, hashing = counts.hashing,
    failing = attempts.filterIndexed { i, attempt -> marked.byFile[i] && attempt.sha1 !in acceptedSha1s }.groupingBy { it.error!! }.eachCount(),
  )
}
