package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.FileMark
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.JournalMarks
import de.opennoodle.gallery.core.api.MarkedFile
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session

/**
 * Files of the albums selected for backup, by [Standing]. [total] is the sum of all but [notSupported], [leftOut], [keptOff], [hashing]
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
)

/**
 * [reason] is in the way of all; where it is null, [photos] or [videos] may have one of their own (mobile data). [totals] is null
 * while nothing is known. [onlyPicked]: Android shows us only some of the photos, so "all" is never true. [checkedAt] is the end
 * of the last complete sync, [verifiedAt] when every photo was asked about. [running]: the uploader is at work, if only to find out
 * what there is. [leftForNow]: it ended by itself, with nothing that can go now. [newestLeft] is when the newest photo was taken
 * that is not on the server and has nothing of its own in its way, null for none; during a run, of those it has come to.
 * [newestLeftWaits]: none is left of the kind that may go now, and it is one that waits, as videos do for Wi-Fi while photos may use
 * mobile data.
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
  val newestLeft: Long? = null,
  val newestLeftWaits: Boolean = false,
)

internal suspend fun backupStatus(
  session: Session?, gate: GateFacts, facts: BackupFacts, journal: Journal, synced: SyncStatus, access: DeviceAccess, uploading: List<UploadingFile>,
  now: Long, running: Boolean, stop: Stop?, newestBegun: Long?, hasRoom: (Long) -> Boolean,
): BackupStatus {
  val (photos, videos) = DeviceFileType.entries.map { globalReason(gate, UploadKind.Automatic, it) }
  val reason = photos?.takeIf { videos != null }
  val totals = session?.let { backupTotals(it, facts, journal, now) }
  var newest: Long? = null
  var waits = false
  if (totals != null && totals.waiting > totals.failing.values.sum()) {
    // On a full server there is no room for any of them, and that is said once for all.
    val left = NewestLeft(session, facts, journal, now) { reason == GlobalReason.QuotaFull || hasRoom(it) }
    // Videos may wait for Wi-Fi while photos go. Where nothing goes, the first to go again is the newest of all.
    val blocked = if (reason != null) emptySet() else setOfNotNull(DeviceFileType.Image.takeIf { photos != null }, DeviceFileType.Video.takeIf { videos != null })
    // A run sends all it has asked the server about before it looks at what is new since: a photo newer than all it has begun with
    // is not where it is yet.
    newest = newestBegun?.let { left.find(blocked, BackupCursor(it, Long.MAX_VALUE)) } ?: left.find(blocked, null)
    // Only what waits is left.
    if (newest == null && blocked.isNotEmpty()) {
      newest = left.find(emptySet(), null)
      waits = newest != null
    }
  }
  return BackupStatus(
    reason, photos, videos, totals, access.media == MediaAccess.Partial, uploading,
    synced.completedAt, synced.held, gate.enabled, running, stop == Stop.Done, session?.let { journal.verifiedAt(it.account) }, newest, waits,
  )
}

/** Finds [BackupStatus.newestLeft]. What is left out is what the queue leaves out ([UploadQueue]). */
private class NewestLeft(private val session: Session, private val facts: BackupFacts, private val journal: Journal, private val now: Long, private val hasRoom: (Long) -> Boolean) {
  private var held: Set<DeviceKey>? = null

  /** None of the types in [without], and none before [from]. */
  suspend fun find(without: Set<DeviceFileType>, from: BackupCursor?): Long? {
    val held = held ?: heldForAnswer(session, facts, journal).also { held = it }
    var after = from
    // Nearly always the first page has one.
    var limit = UploadQueue.TOP
    do {
      val page = facts.left(session, after, limit) as? BackupWork.Page ?: return null
      val accepted = journal.accepted(session.account, page.items.mapNotNull { it.sha1?.let(::Sha1) }).mapNotNullTo(HashSet()) { it?.sha1 }
      val attempts = journal.attempts(session.account, page.items.map { Source.Device(it.device) })
      page.items.forEachIndexed { i, item ->
        val attempt = attempts[i]
        val goes = item.type !in without && item.device !in held && item.sha1?.let(::Sha1) !in accepted && hasRoom(item.size) &&
          (attempt == null || !(attempt.ignored && attempt.isOf(item.version)) && !attempt.waits(item.version, now))
        if (goes) return item.createdAt
      }
      after = page.next
      limit = 500
    } while (after != null)
    return null
  }
}

internal suspend fun backupTotals(session: Session, facts: BackupFacts, journal: Journal, now: Long): BackupTotals? {
  val accepted = journal.accepted(session.account)
  val acceptedSha1s = accepted.mapTo(HashSet()) { it.sha1 }
  val attempts = journal.attempts(session.account).filter { it.source is Source.Device && it.sha1 !in acceptedSha1s && (it.ignored || it.isFailing(now)) }
  val marks = JournalMarks(accepted.map { it.sha1.bytes }, attempts.map { it.mark() })
  val (counts, marked) = facts.marked(session, marks) ?: return null
  fun of(fact: JournalFact) = accepted.indices.filter { accepted[it].fact == fact }.sumOf { marked.bySha1[it] }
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
    it.copy == ServerCopy.None && it.isSupported && it.hash == FileHash.Hashed && it.item.device !in failingKeys
  }
  return BackupTotals(
    total = counts.total - leftWaiting - leftUnreadable, backedUp = counts.backedUp, inServerTrash = counts.inServerTrash, confirming = known.getValue(JournalFact.Accepted),
    keptAsDuplicate = known.getValue(JournalFact.KeptDuplicate), needsAttention = known.getValue(JournalFact.TrashedDuplicate),
    // Never below zero (immich-26215): both come from one moment of the core.
    waiting = counts.waiting - known.values.sum() - leftWaiting - held, unreadable = counts.unreadable - leftUnreadable, notSupported = counts.unsupported, hashing = counts.hashing,
    failing = attempts.filterIndexed { i, attempt -> !attempt.ignored && marked.byFile[i] == FileMark.Waiting }.groupingBy { it.error!! }.eachCount(),
    leftOut = leftWaiting + leftUnreadable - keptOff, keptOff = keptOff, deletedOnServer = offered.size, heldForAnswer = held,
  )
}

/** A file that keeps changing has to be left alone as whole files that fail do, at whatever version it is. */
internal fun Attempt.waits(version: FileVersion, now: Long) = (isOf(version) || error == AttemptError.Changed) && !Backoff.isDue(now, failedAt, nextAt)

/** It was tried and waits for another try. */
internal fun Attempt.isFailing(now: Long) = !ignored && error != null && !Backoff.isDue(now, failedAt, nextAt)

/** A file that keeps changing is left alone at whatever version it is, as in the queue. */
internal fun Attempt.mark() = MarkedFile((source as Source.Device).key, version.takeIf { ignored || error != AttemptError.Changed })
