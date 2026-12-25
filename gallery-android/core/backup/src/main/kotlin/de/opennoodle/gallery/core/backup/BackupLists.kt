package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.SelectedFile
import de.opennoodle.gallery.core.api.SelectedPart
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session

/** What a count of [BackupTotals] is about, as a list. Together they are all that is not simply backed up. */
enum class BackupGroup {
  /** Without those of [Failed]. */
  Waiting,

  /** Tried and waiting for another try, or not readable. */
  Failed,
  Confirming,
  KeptAsDuplicate,
  NeedsAttention,
  InServerTrash,
  NotSupported,
  /** Without those of [KeptOff]. */
  LeftOut,

  /** Kept on this phone after the server deleted them for good. */
  KeptOff,

  /** Others share them with the user, who chose to leave such out: not backed up. */
  Shared,
}

/** [reason] is why it is not uploaded, where that is a question; of [BackupGroup.Shared] [PhotoReason.Next] where the user asked for it. [remote] is what the server has of it, or instead of it. */
class BackupPhoto(val item: BackupItem, val reason: PhotoReason?, val remote: RemoteId? = null)

/** Newest first, except that of [BackupGroup.Failed] those that were tried come first. A page may be short; [next] is null on the last. */
class BackupPhotos(val photos: List<BackupPhoto>, val next: BackupCursor?)

internal class BackupLists(
  private val facts: BackupFacts, private val journal: Journal, private val clock: () -> Long, private val hasRoom: (Long) -> Boolean,
) {
  suspend fun page(session: Session, group: BackupGroup, after: BackupCursor?, limit: Int): BackupPhotos = when (group) {
    BackupGroup.Waiting -> {
      // Those that wait for the user's answer about the server's deletion are on the card of their own.
      val held = heldForAnswer(session, facts, journal)
      selected(session, SelectedPart.Waiting, after, limit) { file, known, attempt ->
        file.reason(attempt).takeIf { known == null && attempt?.ignored != true && attempt?.isFailing(clock()) != true && file.item.device !in held }
      }
    }
    BackupGroup.Failed -> {
      val tried = if (after == null) failing(session) else emptyList()
      val unreadable = selected(session, SelectedPart.Unreadable, after, limit) { _, _, attempt -> PhotoReason.Unreadable.takeIf { attempt?.ignored != true } }
      BackupPhotos(tried + unreadable.photos, unreadable.next)
    }
    BackupGroup.Confirming -> accepted(session, JournalFact.Accepted)
    BackupGroup.KeptAsDuplicate -> accepted(session, JournalFact.KeptDuplicate)
    BackupGroup.NeedsAttention -> accepted(session, JournalFact.TrashedDuplicate)
    BackupGroup.InServerTrash -> {
      val page = facts.selected(session, after, limit, SelectedPart.InServerTrash)
      val copies = facts.copies(session, page.map { checkNotNull(it.item.sha1) })
      BackupPhotos(page.mapIndexed { i, file -> BackupPhoto(file.item, null, copies[i].id) }, next(page, limit))
    }
    BackupGroup.NotSupported -> {
      val page = facts.selected(session, after, limit, SelectedPart.Unsupported)
      BackupPhotos(page.map { BackupPhoto(it.item, null) }, next(page, limit))
    }
    BackupGroup.Shared -> selected(session, SelectedPart.Shared, after, limit) { _, known, _ -> PhotoReason.Next.takeIf { known == null } }.let { page ->
      val asked = journal.manual(session.account).filter { !it.failed }.map { it.source }.toSet()
      BackupPhotos(page.photos.map { photo -> BackupPhoto(photo.item, PhotoReason.Next.takeIf { Source.Device(photo.item.device) in asked }) }, page.next)
    }
    BackupGroup.LeftOut -> left(session, keptOff = false)
    BackupGroup.KeptOff -> left(session, keptOff = true)
  }

  /**
   * What the user left out, or kept off the server, at the version there is now. Why it failed where it did, or could not be read;
   * nothing where it never failed: it is there because the user said so.
   */
  private suspend fun left(session: Session, keptOff: Boolean): BackupPhotos {
    val left = journal.attempts(session.account).filter { it.ignored && it.keptOff == keptOff }
    val files = facts.files(session, left.mapNotNull { (it.source as? Source.Device)?.key }).filter { it.isOpen }
    return BackupPhotos(
      files.mapNotNull { file ->
        val attempt = left.single { (it.source as? Source.Device)?.key == file.item.device }
        val failed = !keptOff && (attempt.error != null || file.hash == FileHash.Unreadable)
        if (attempt.isOf(file.item.version)) BackupPhoto(file.item, if (failed) photoReason(file.hash, attempt, noRoom = false) else null) else null
      },
      null,
    )
  }

  /** The server has none of it and would take it, and it is not left to those who share it. */
  private val SelectedFile.isOpen get() = isTakeable && !isShared

  private val SelectedFile.isTakeable get() = copy == ServerCopy.None && isSupported

  private fun SelectedFile.reason(attempt: Attempt?) =
    photoReason(hash, attempt?.takeIf { it.isOf(item.version) && it.isFailing(clock()) }, noRoom = !hasRoom(item.size))

  private suspend fun failing(session: Session): List<BackupPhoto> {
    val now = clock()
    val attempts = journal.attempts(session.account).filter { it.source is Source.Device && it.isFailing(now) }
    val files = facts.files(session, attempts.map { (it.source as Source.Device).key }).filter { it.isOpen && it.hash != FileHash.Unreadable }
    val accepted = journal.accepted(session.account, files.map { it.sha1 })
    return files.filterIndexed { i, file -> file.item.sha1 == null || accepted[i] == null }.mapNotNull { file ->
      val attempt = attempts.single { (it.source as Source.Device).key == file.item.device }
      if (attempt.error != AttemptError.Changed && !attempt.isOf(file.item.version)) return@mapNotNull null
      BackupPhoto(file.item, photoReason(FileHash.Hashed, attempt, noRoom = false))
    }
  }

  private suspend fun accepted(session: Session, fact: JournalFact): BackupPhotos {
    val entries = journal.accepted(session.account).filter { it.fact == fact }.associateBy { it.sha1 }
    val files = facts.withBytes(session, entries.keys.map { it.bytes }).filter { it.isTakeable && it.hash != FileHash.Unreadable }
    return BackupPhotos(files.map { BackupPhoto(it.item, null, entries.getValue(it.sha1).id) }, null)
  }

  private suspend fun selected(
    session: Session, part: SelectedPart, after: BackupCursor?, limit: Int, reason: (SelectedFile, Accepted?, Attempt?) -> PhotoReason?,
  ): BackupPhotos {
    val page = facts.selected(session, after, limit, part)
    val accepted = journal.accepted(session.account, page.map { it.sha1 })
    val attempts = journal.attempts(session.account, page.map { Source.Device(it.item.device) })
    val photos = page.mapIndexedNotNull { i, file ->
      // Only where it is about the version there is now, or about every one.
      val attempt = attempts[i]?.takeIf { it.isOf(file.item.version) || !it.ignored && it.error == AttemptError.Changed }
      reason(file, accepted[i]?.takeIf { file.item.sha1 != null }, attempt)?.let { BackupPhoto(file.item, it) }
    }
    return BackupPhotos(photos, next(page, limit))
  }

  private val SelectedFile.sha1 get() = item.sha1?.let(::Sha1) ?: NO_SHA1

  private fun next(page: List<SelectedFile>, limit: Int) = page.lastOrNull()?.item?.takeIf { page.size == limit }?.let { BackupCursor(it.createdAt, it.row.low) }

  private companion object {
    val NO_SHA1 = Sha1(ByteArray(Sha1.SIZE))
  }
}
