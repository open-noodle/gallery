package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.SelectedFile
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState

/** What the server itself says about a photo, and for the last three what is known without asking it. */
enum class VerifyGroup(internal val copy: ServerCopy?) {
  BackedUp(ServerCopy.Untrashed),

  /** Locked: it is there and cannot be looked at. */
  BackedUpNotCheckable(ServerCopy.Locked),
  InServerTrash(ServerCopy.Trashed),
  KeptAsDuplicate(ServerCopy.None),
  NeedsAttention(ServerCopy.None),
  Missing(ServerCopy.None),

  /** The server has none of the user's own, and others share it with them, who chose to leave such out. */
  Shared(ServerCopy.None),
  NotHashed(null),
  Unreadable(null),
  NotSupported(null),
}

/** [files] holds the photos of every group that is not simply backed up. */
data class VerifyResult(
  val counts: Map<VerifyGroup, Int>,
  val files: Map<VerifyGroup, List<DeviceKey>>,
  val checkedAt: Long,
  /** The server did not agree with what was synced, so everything is synced again: it may have been restored from an old backup. */
  val resynced: Boolean,
)

sealed interface VerifyProgress {
  /** What the server sent since the last time is fetched first. */
  data object Syncing : VerifyProgress

  data class Checking(val checked: Int) : VerifyProgress

  /** The server did not agree with what was synced. */
  data object LoadingAgain : VerifyProgress
}

sealed interface VerifyOutcome {
  data class Checked(val result: VerifyResult) : VerifyOutcome

  data class NotPossible(val reason: GlobalReason) : VerifyOutcome
}

/** "Check every photo": asks the server about every selected photo, whatever is believed of it. */
internal class Verifier(
  private val sessions: SessionPort,
  private val facts: BackupFacts,
  private val sync: SyncStatusPort,
  private val gates: Gates,
  private val journal: Journal,
  private val clock: () -> Long,
  private val log: (String, Throwable?) -> Unit,
  private val serverOf: (Session) -> BackupServer,
) {
  suspend fun verify(onProgress: (VerifyProgress) -> Unit): VerifyOutcome {
    val session = (sessions.state.value as? SessionState.Active)?.session ?: return VerifyOutcome.NotPossible(GlobalReason.SignedOut)
    globalReason(gates.now().copy(serverTrouble = false, quotaFull = false), UploadKind.Shared)?.let { return VerifyOutcome.NotPossible(it) }
    onProgress(VerifyProgress.Syncing)
    return try {
      if (sync.sync()) check(session, onProgress) else VerifyOutcome.NotPossible(GlobalReason.Checking)
    } catch (e: AppException) {
      log("verify", e)
      VerifyOutcome.NotPossible(
        when (e.error) {
          AppError.Unauthorized -> GlobalReason.SignedOut
          AppError.Offline -> GlobalReason.Offline
          else -> GlobalReason.ServerUnreachable
        },
      )
    }
  }

  private suspend fun check(session: Session, onProgress: (VerifyProgress) -> Unit): VerifyOutcome {
    if (sync.status.value.holdsBackup) return VerifyOutcome.NotPossible(GlobalReason.CannotReadServer)
    val server = serverOf(session)
    val groups = LinkedHashMap<DeviceKey, VerifyGroup>()
    val disagreed = ArrayList<SelectedFile>()
    var cursor: BackupCursor? = null
    while (true) {
      val page = facts.selected(session, cursor, PAGE)
      for ((file, group) in page.zip(groups(session, server, page))) {
        groups[file.item.device] = group
        if (group.copy != null && group.copy != file.copy) disagreed += file
      }
      onProgress(VerifyProgress.Checking(groups.size))
      if (page.size < PAGE) break
      cursor = page.last().item.let { BackupCursor(it.createdAt, it.row.low) }
    }
    val resynced = disagreed.isNotEmpty() && disagrees(session, server, disagreed, groups)
    if (resynced) {
      log("the server does not agree with what was synced", null)
      onProgress(VerifyProgress.LoadingAgain)
      sync.resync()
    }
    if (sessions.state.value == SessionState.Active(session)) journal.verified(session.account, clock())
    val byGroup = groups.entries.groupBy({ it.value }, { it.key })
    return VerifyOutcome.Checked(
      VerifyResult(byGroup.mapValues { it.value.size }, byGroup - VerifyGroup.BackedUp, clock(), resynced),
    )
  }

  /** Once more, after another sync: something may just have been uploaded or deleted elsewhere. */
  private suspend fun disagrees(
    session: Session, server: BackupServer, files: List<SelectedFile>, groups: MutableMap<DeviceKey, VerifyGroup>,
  ): Boolean {
    if (!sync.sync()) return true
    var still = false
    for (part in files.chunked(PAGE)) {
      val copies = facts.copies(session, part.map { checkNotNull(it.item.sha1) })
      val answers = groups(session, server, part)
      part.forEachIndexed { i, file ->
        var group = answers[i]
        // Two assets may have the same bytes, one of them in an external library. The check tells of any of them.
        val id = copies[i].id
        if (group.copy != copies[i].copy && copies[i].copy == ServerCopy.Untrashed && id != null) {
          val asset = server.asset(id) as? AssetAnswer.Found
          if (asset != null && !asset.isTrashed && asset.sha1 == Sha1(checkNotNull(file.item.sha1))) group = VerifyGroup.BackedUp
        }
        groups[file.item.device] = group
        if (group.copy != copies[i].copy) still = true
      }
    }
    return still
  }

  private suspend fun groups(session: Session, server: BackupServer, files: List<SelectedFile>): List<VerifyGroup> {
    val asked = files.filter { it.hash == FileHash.Hashed && it.item.sha1 != null }
    val answers = if (asked.isEmpty()) emptyMap() else asked.zip(server.check(asked.map { Sha1(checkNotNull(it.item.sha1)) })).toMap()
    val has = answers.values.filterIsInstance<CheckAnswer.Has>()
    val synced = has.map { it.id }.zip(facts.assets(session, has.map { it.id })).toMap()
    return files.map { file ->
      val sha1 = file.item.sha1?.let(::Sha1)
      when (val answer = answers[file]) {
        is CheckAnswer.Has -> {
          val asset = synced[answer.id]?.takeIf { it.owner == session.account.userId }
          when {
            asset == null -> asked(server, sha1, answer)
            Sha1(asset.sha1) != sha1 -> if ((server.asset(answer.id) as? AssetAnswer.Found)?.isTrashed ?: asset.isTrashed) VerifyGroup.NeedsAttention else VerifyGroup.KeptAsDuplicate
            answer.isTrashed -> VerifyGroup.InServerTrash
            asset.isLocked -> VerifyGroup.BackedUpNotCheckable
            else -> VerifyGroup.BackedUp
          }
        }
        is CheckAnswer.Wanted, is CheckAnswer.Refused -> when {
          !file.isSupported -> VerifyGroup.NotSupported
          else -> (if (file.isShared) VerifyGroup.Shared else VerifyGroup.Missing).also { if (sha1 != null) journal.settled(session.account, listOf(sha1)) }
        }
        null -> when (file.hash) {
          FileHash.Unreadable -> VerifyGroup.Unreadable
          FileHash.Pending -> VerifyGroup.NotHashed
          FileHash.Hashed -> VerifyGroup.Missing
        }
      }
    }
  }

  private suspend fun asked(server: BackupServer, sha1: Sha1?, answer: CheckAnswer.Has): VerifyGroup = when (val asset = server.asset(answer.id)) {
    AssetAnswer.Unreadable -> VerifyGroup.BackedUpNotCheckable
    is AssetAnswer.Found -> when {
      asset.sha1 == sha1 -> if (asset.isTrashed) VerifyGroup.InServerTrash else VerifyGroup.BackedUp
      asset.isTrashed -> VerifyGroup.NeedsAttention
      else -> VerifyGroup.KeptAsDuplicate
    }
  }

  private companion object {
    const val PAGE = 500
  }
}
