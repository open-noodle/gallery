package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.SyncedAsset
import de.opennoodle.gallery.core.backup.UploadQueue.Companion.job
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Looks ids up, and brings what the journal says about accepted bytes to what the server says by now. */
internal class Settler(
  private val facts: BackupFacts,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val journal: Journal,
  private val clock: () -> Long,
  private val steps: Steps,
  private val log: (String, Throwable?) -> Unit,
  /** Where an upload goes besides the backup. */
  private val destinations: suspend (AccountKey, UploadJob) -> List<Destination> = { _, _ -> emptyList() },
) {
  /** What the server has under each id, for these bytes: from sync where sync knows it, else asked. */
  suspend fun resolve(session: Session, server: BackupServer, found: List<Pair<Sha1, CheckAnswer.Has>>): List<Accepted> {
    val now = clock()
    val syncedAt = sync.status.value.completedAt
    val synced = facts.assets(session, found.map { it.second.id })
    return found.mapIndexed { i, (sha1, has) ->
      val (relation, trashed) = synced[i]?.let { relation(session, sha1, it) } ?: asked(session, server, sha1, has)
      Accepted(sha1, has.id, relation, trashed, now, syncedAt, null)
    }
  }

  private fun relation(session: Session, sha1: Sha1, asset: SyncedAsset): Pair<Relation, Boolean> =
    relation(session, sha1, asset.owner, Sha1(asset.sha1), asset.isTrashed)

  private fun relation(session: Session, sha1: Sha1, owner: RemoteId?, has: Sha1?, trashed: Boolean): Pair<Relation, Boolean> = when {
    owner != session.account.userId || has == null -> Relation.Unknown to trashed
    has == sha1 -> Relation.Same to trashed
    else -> Relation.Other to trashed
  }

  private suspend fun asked(session: Session, server: BackupServer, sha1: Sha1, has: CheckAnswer.Has): Pair<Relation, Boolean> {
    steps.at("asset: before")
    return when (val answer = server.asset(has.id)) {
      is AssetAnswer.Found -> relation(session, sha1, answer.owner, answer.sha1, answer.isTrashed)
      AssetAnswer.Unreadable -> Relation.Unknown to has.isTrashed
    }.also { steps.at("asset: after") }
  }

  /**
   * After a sync. What sync brought needs no entry any more. What two complete syncs in a row did not bring, the second of which
   * began after the upload, is asked about: if the server does not have it, it is uploaded again. True when the server has
   * something that no sync brought for long.
   */
  suspend fun settle(session: Session, server: BackupServer): Boolean {
    val account = session.account
    // Before the rows are read: a sync that ends in between must not be taken for one that did not bring them.
    val completedAt = sync.status.value.completedAt ?: return false
    val entries = journal.accepted(account)
    if (entries.isEmpty()) return false
    val copies = facts.copies(session, entries.map { it.sha1.bytes })
    val assets = facts.assets(session, entries.map { it.id })
    if (sync.status.value.completedAt == null) return false
    var disagrees = false
    var asks = 0
    val settled = ArrayList<Sha1>()
    val missing = ArrayList<Sha1>()
    val back = ArrayList<Sha1>()
    entries.forEachIndexed { i, entry ->
      val asset = assets[i]
      when {
        copies[i].copy != ServerCopy.None -> settled += entry.sha1
        asset != null && asset.owner == account.userId -> {
          if (entry.relation != Relation.Other || entry.trashed != asset.isTrashed) journal.resolve(account, entry.sha1, Relation.Other, asset.isTrashed)
          if (entry.absentAt != null) back += entry.sha1
        }
        entry.relation == Relation.Unknown && asks++ < ASKS && look(session, server, entry) -> Unit
        completedAt == entry.syncedAt || completedAt == entry.absentAt -> Unit
        entry.absentAt == null -> missing += entry.sha1
        // The rest is for the next time.
        asks++ >= ASKS -> Unit
        else -> when (val answer = server.asset(entry.id)) {
          is AssetAnswer.Found -> {
            val (relation, trashed) = relation(session, entry.sha1, answer.owner, answer.sha1, answer.isTrashed)
            journal.resolve(account, entry.sha1, relation, trashed)
            // The server leaves out what it is changing at that moment, as it does with a new photo for a while.
            if (clock() - entry.acceptedAt >= UNSEEN) disagrees = true
            back += entry.sha1
          }
          AssetAnswer.Unreadable -> settled += entry.sha1
        }
      }
    }
    if (settled.isNotEmpty()) journal.settled(account, settled)
    if (missing.isNotEmpty()) journal.absent(account, missing, completedAt)
    if (back.isNotEmpty()) journal.absent(account, back, null)
    return disagrees
  }

  /**
   * Tries that ended without an answer, of bytes that a sync brought since: the plan never asks about those again, so what is to be
   * done after their upload is written down here, as if the server had answered.
   */
  suspend fun adopt(session: Session) {
    val account = session.account
    val completedAt = sync.status.value.completedAt ?: return
    val attempts = journal.attempts(account).filter { it.phase != AttemptPhase.Sending && it.sha1 != null && it.source is Source.Device }
    if (attempts.isEmpty()) return
    val copies = facts.copies(session, attempts.map { checkNotNull(it.sha1).bytes })
    // Rows read while a sync began anew look missing; those of one that ended since are of another moment.
    if (sync.status.value.completedAt != completedAt) return
    val byHand = journal.manual(account).mapTo(HashSet()) { it.source }
    attempts.forEachIndexed { i, attempt ->
      val id = copies[i].id ?: return@forEachIndexed
      val sha1 = checkNotNull(attempt.sha1)
      val item = facts.find((attempt.source as Source.Device).key)?.takeIf { it.sha1?.contentEquals(sha1.bytes) == true } ?: return@forEachIndexed
      // Still to do: the plan asks about it.
      if (facts.isWork(session, item.device)) return@forEachIndexed
      val accepted = Accepted(sha1, id, Relation.Same, copies[i].copy == ServerCopy.Trashed, clock(), completedAt, null)
      val job = item.job(if (attempt.source in byHand) UploadKind.Manual else UploadKind.Automatic)
      journal.accept(account, accepted, listOf(attempt.source), UploadQueue.followups(job, accepted, destinations(account, job)))
    }
  }

  /** True when it could be looked at. */
  private suspend fun look(session: Session, server: BackupServer, entry: Accepted): Boolean {
    val answer = server.asset(entry.id) as? AssetAnswer.Found ?: return false
    val (relation, trashed) = relation(session, entry.sha1, answer.owner, answer.sha1, answer.isTrashed)
    if (relation == Relation.Unknown) return false
    journal.resolve(session.account, entry.sha1, relation, trashed)
    return true
  }

  private val following = Mutex()

  /** What is due of what was left to do. A failure is kept for later or given up; it never says anything about the upload. */
  suspend fun followUp(session: Session, server: BackupServer) = following.withLock {
    for (todo in journal.followups(session.account)) {
      if (!Backoff.isDue(clock(), todo.failedAt, todo.nextAt)) continue
      try {
        if (follow(session, server, todo)) journal.followupDone(todo.row, added = (todo.what as? Followup.Add)?.to is Destination.Album)
      } catch (e: AppException) {
        when (e.error) {
          is AppError.Validation, AppError.Forbidden, AppError.Gone, AppError.Unsupported, is AppError.Bug -> {
            log("given up: ${todo.what.name}: ${e.error}", null)
            journal.followupDone(todo.row)
          }
          else -> {
            val now = clock()
            if (todo.tries + 1 >= GIVE_UP) journal.followupDone(todo.row) else journal.followupFailed(todo.row, now, now + Backoff.wait(todo.tries + 1))
            // Nobody answers the next one either.
            break
          }
        }
      }
    }
  }

  /** True when nothing is left of it. */
  private suspend fun follow(session: Session, server: BackupServer, todo: PendingFollowup): Boolean {
    when (val what = todo.what) {
      is Followup.Remember -> device.rememberUploaded(what.file, todo.sha1.bytes)
      is Followup.Add -> {
        steps.at("add: before")
        when (val to = what.to) {
          is Destination.Album -> server.addToAlbum(to.id, todo.remote)
          is Destination.Space -> server.addToSpace(to.id, todo.remote)
        }
        steps.at("add: after")
      }
      is Followup.Stack -> {
        val below = stackedOn(session, todo, what.previous) ?: return false
        if (below is Below.Asset) {
          steps.at("stack: before")
          server.stack(todo.remote, below.id)
          steps.at("stack: after")
        }
      }
    }
    return true
  }

  private sealed interface Below {
    data class Asset(val id: RemoteId) : Below

    data object Nothing : Below
  }

  /**
   * What the new photo goes on top of. Null: it is not known yet. An asset is never stacked with itself (immich-31851), nor one
   * the server keeps for other bytes, nor one in the trash or the locked folder.
   */
  private suspend fun stackedOn(session: Session, todo: PendingFollowup, previous: Sha1): Below? {
    if (sync.status.value.completedAt == null) return null
    val (copy, before) = facts.copies(session, listOf(todo.sha1.bytes, previous.bytes))
    val (mine, theirs) = journal.accepted(session.account, listOf(todo.sha1, previous))
    if (copy.id != todo.remote) {
      when (mine?.relation) {
        Relation.Same -> Unit
        Relation.Unknown -> return null
        Relation.Other, null -> return Below.Nothing
      }
    }
    val id = before.id?.takeIf { before.copy == ServerCopy.Untrashed } ?: theirs?.takeIf { before.id == null && it.relation == Relation.Same && !it.trashed }?.id
    return if (id == null || id == todo.remote) Below.Nothing else Below.Asset(id)
  }

  private val Followup.name
    get() = when (this) {
      is Followup.Remember -> "remember"
      is Followup.Stack -> "stack"
      is Followup.Add -> "add to ${if (to is Destination.Album) "an album" else "a space"}"
    }

  private companion object {
    const val UNSEEN = 3_600_000L

    /** How many ids are asked about each time. */
    const val ASKS = 200

    /** At a day each, in the end. */
    const val GIVE_UP = 30
  }
}
