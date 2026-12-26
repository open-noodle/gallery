package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.FileMark
import de.opennoodle.gallery.core.api.JournalMarks
import de.opennoodle.gallery.core.api.MarkedFile
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.Session

/**
 * Files of the albums selected for backup, by [Standing]. [total] is the sum of all but [notSupported], [leftOut], [keptOff], [shared], [hashing]
 * and [failing]; the last two are some of [waiting].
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
  /** The user said so. */
  val leftOut: Int = 0,
  /** Kept on this phone after the server deleted them for good: the user said so, and they count as [leftOut] does, apart from it. */
  val keptOff: Int = 0,
  /** Deleted on the server and still on this phone, offered to be deleted here too; some in [inServerTrash] or [heldForAnswer] too. */
  val deletedOnServer: Int = 0,
  /** Of [deletedOnServer], those the server deleted for good: in [total], not uploaded until the user answers, and in no other count. */
  val heldForAnswer: Int = 0,
  /** Not backed up, because others share them with the user, who chose to leave such out ([BackupFacts.skipShared]). */
  val shared: Int = 0,
)

/**
 * [reason] is in the way of all; where it is null, [photos] or [videos] may have one of their own (mobile data). [totals] is null
 * while nothing is known. [onlyPicked]: Android shows us only some of the photos, so "all" is never true. [checkedAt] is the end
 * of the last complete sync, [verifiedAt] when every photo was asked about. [running]: the uploader is at work, if only to find out
 * what there is. [leftForNow]: it ended by itself, with nothing that can go now.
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
  val enabled: Boolean = false,
  val running: Boolean = false,
  val leftForNow: Boolean = false,
  val verifiedAt: Long? = null,
)

internal suspend fun backupStatus(
  session: Session?, gate: GateFacts, facts: BackupFacts, journal: Journal, synced: SyncStatus, access: DeviceAccess, uploading: List<UploadingFile>,
  now: Long, running: Boolean, stop: Stop?,
): BackupStatus {
  val (photos, videos) = DeviceFileType.entries.map { globalReason(gate, UploadKind.Automatic, it) }
  return BackupStatus(
    photos?.takeIf { videos != null }, photos, videos, session?.let { backupTotals(it, facts, journal, now) }, access.media == MediaAccess.Partial, uploading,
    synced.completedAt, synced.held, gate.enabled, running, stop == Stop.Done, session?.let { journal.verifiedAt(it.account) },
  )
}

internal suspend fun backupTotals(session: Session, facts: BackupFacts, journal: Journal, now: Long): BackupTotals? {
  val accepted = journal.accepted(session.account)
  val acceptedSha1s = accepted.mapTo(HashSet()) { it.sha1 }
  val attempts = journal.attempts(session.account).filter { it.source is Source.Device && it.sha1 !in acceptedSha1s && (it.ignored || it.isFailing(now)) }
  val marks = JournalMarks(accepted.map { it.sha1.bytes }, attempts.map { it.mark() })
  val (counts, marked) = facts.marked(session, marks) ?: return null
  // What the server took, or keeps another asset for, is the user's own now, whoever else shares it.
  fun of(fact: JournalFact) = accepted.indices.filter { accepted[it].fact == fact }.sumOf { marked.bySha1[it] + marked.shared[it] }
  val takenOfShared = marked.shared.sum()
  val known = JournalFact.entries.filter { it != JournalFact.None }.associateWith(::of)
  val leftOut = attempts.indices.filter { attempts[it].ignored }.groupingBy { marked.byFile[it] }.eachCount()
  val leftWaiting = leftOut[FileMark.Waiting] ?: 0
  val leftUnreadable = leftOut[FileMark.Unreadable] ?: 0
  // Of those, what was kept off the server; one in the server's trash is counted there still.
  val keptOff = attempts.indices.count { attempts[it].keptOff && marked.byFile[it] != FileMark.Other }
  val offered = offeredDeletedOnServer(session, facts, journal)
  // What waits for the user's answer about the server's deletion is not uploaded meanwhile: it leaves those that wait.
  val heldKeys = offered.filterNot { it.isInTrash }.map { it.device }
  val failingKeys = attempts.filter { !it.ignored }.mapNotNullTo(HashSet()) { (it.source as? Source.Device)?.key }
  val held = if (heldKeys.isEmpty()) 0 else facts.files(session, heldKeys).count {
    it.copy == ServerCopy.None && it.isSupported && !it.isShared && it.hash == FileHash.Hashed && it.item.device !in failingKeys
  }
  return BackupTotals(
    total = counts.total + takenOfShared - leftWaiting - leftUnreadable, backedUp = counts.backedUp, inServerTrash = counts.inServerTrash, confirming = known.getValue(JournalFact.Accepted),
    keptAsDuplicate = known.getValue(JournalFact.KeptDuplicate), needsAttention = known.getValue(JournalFact.TrashedDuplicate),
    // Never below zero (immich-26215): both come from one moment of the core.
    waiting = counts.waiting - (known.values.sum() - takenOfShared) - leftWaiting - held, unreadable = counts.unreadable - leftUnreadable, notSupported = counts.unsupported, hashing = counts.hashing,
    failing = attempts.filterIndexed { i, attempt -> !attempt.ignored && marked.byFile[i] == FileMark.Waiting }.groupingBy { it.error!! }.eachCount(),
    leftOut = leftWaiting + leftUnreadable - keptOff, keptOff = keptOff, deletedOnServer = offered.size, heldForAnswer = held,
    shared = counts.shared - takenOfShared,
  )
}

/** It was tried and waits for another try. */
internal fun Attempt.isFailing(now: Long) = !ignored && error != null && !Backoff.isDue(now, failedAt, nextAt)

/** A file that keeps changing is left alone at whatever version it is, as in the queue. */
internal fun Attempt.mark() = MarkedFile((source as Source.Device).key, version.takeIf { ignored || error != AttemptError.Changed })
