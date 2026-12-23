package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.OriginalFile
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException

/** One version of one file that the server was asked about and wants. */
internal class UploadJob(
  val source: Source,
  val row: RowKey?,
  val name: String,
  val type: DeviceFileType,
  val version: FileVersion,
  val sha1: Sha1,
  val previous: Sha1?,
  val createdAt: Long,
  val durationMs: Long?,
  val isFavorite: Boolean,
  val path: String?,
  val kind: UploadKind,
  /** The device album it is in; null for a shared file. */
  val album: DeviceAlbumId? = null,
)

internal sealed interface Next {
  class Upload(val job: UploadJob) : Next

  /** [nextAt] is when something that failed may be tried again, [noRoom] whether something is too large for the account. */
  data class Nothing(val nextAt: Long?, val noRoom: Boolean) : Next

  data class Blocked(val reason: GlobalReason) : Next

  data object SessionOver : Next
}

/**
 * The plan, derived anew each time: what the core says is not on the server, less what the journal knows more about, newest
 * first, with what the user asked for before all of it. Everything is asked about on the server before it is handed out.
 */
internal class UploadQueue(
  private val session: Session,
  private val server: BackupServer,
  private val sessions: SessionPort,
  private val facts: BackupFacts,
  private val device: DeviceCatalogPort,
  private val originals: DeviceOriginals,
  private val sync: SyncStatusPort,
  private val journal: Journal,
  private val settler: Settler,
  private val limits: UploadLimits,
  private val clock: () -> Long,
  private val steps: Steps,
  /** Why none of a kind and type may go now. */
  private val gate: suspend (UploadKind, DeviceFileType) -> GlobalReason?,
  /** Whether the account has room for so much. */
  private val hasRoom: (Long) -> Boolean,
  /** Moves when the core says something else than before. */
  private val factsVersion: () -> Long,
  private val onAnswered: (List<ManualRequest>, Accepted) -> Unit,
  private val onManualFailed: (List<ManualRequest>) -> Unit,
  /** Where an upload from a device album, taken at a time, goes besides the backup. */
  private val destinations: suspend (DeviceAlbumId?, Long) -> List<Destination> = { _, _ -> emptyList() },
  /** Only jobs run it now, which Android stops after about ten minutes. */
  private val onlyJobs: () -> Boolean = { false },
) {
  private val account = session.account
  private val ready = ArrayDeque<UploadJob>()

  /** On their way. Two files with the same bytes are one upload. */
  val busy = HashMap<Source, Sha1>()

  private var cursor: BackupCursor? = null
  private var ended = false
  private var passBegan = -1L
  private var again = false
  private var yielded = false
  private var nextAt: Long? = null
  private var noRoom = false
  private var held = emptySet<DeviceKey>()

  /** A file jobs were stopped in too often ([CUTS]) is still to be sent, as it is: its count is not one of a file gone since. */
  var leftForLongRuns = false
    private set

  suspend fun next(): Next {
    while (true) {
      manual()?.let { return it }
      while (true) {
        val job = ready.removeFirstOrNull() ?: break
        if (job.source in busy || job.sha1 in busy.values) {
          again = true
          continue
        }
        if (stillWanted(job)) return Next.Upload(job)
      }
      gate(UploadKind.Automatic, DeviceFileType.Image)?.let { photos ->
        if (gate(UploadKind.Automatic, DeviceFileType.Video) != null) return Next.Blocked(photos)
      }
      // Deleted on the server on purpose: not uploaded again before the user answers the offer to delete it here too.
      held = heldForAnswer(session, facts, journal)
      val batch = ArrayList<BackupItem>()
      when (val work = facts.work(session, null, TOP)) {
        BackupWork.Checking -> return Next.Blocked(GlobalReason.Checking)
        is BackupWork.Page -> take(work.items, batch)
      }
      while (batch.size < limits.check && !ended) {
        if (cursor == null) passBegan = factsVersion()
        when (val work = facts.work(session, cursor, limits.page)) {
          BackupWork.Checking -> return Next.Blocked(GlobalReason.Checking)
          is BackupWork.Page -> {
            val taken = take(work.items, batch)
            // Those that did not fit are the first of the next page.
            cursor = taken ?: work.next
            ended = taken == null && work.next == null
          }
        }
      }
      if (batch.isEmpty()) {
        // Not again and again while the core is being written to and there is nothing to do: whoever runs this hears of changes.
        if (busy.isEmpty() && (again || yielded && passBegan != factsVersion())) {
          restart()
          continue
        }
        // What came in the way while the plan was read left every photo out: that is no sign that nothing is left.
        gate(UploadKind.Automatic, DeviceFileType.Image)?.let { photos ->
          if (gate(UploadKind.Automatic, DeviceFileType.Video) != null) return Next.Blocked(photos)
        }
        return Next.Nothing(nextAt, noRoom)
      }
      yielded = true
      ask(batch.map { it.job(UploadKind.Automatic) })?.let { return it }
    }
  }

  private fun restart() {
    cursor = null
    ended = false
    yielded = false
    again = false
    nextAt = null
    noRoom = false
  }

  private fun retryAt(at: Long) {
    nextAt = minOf(nextAt ?: at, at)
  }

  /** Adds what can go now to [batch]. Returns where to go on when not all of [items] fit. */
  private suspend fun take(items: List<BackupItem>, batch: MutableList<BackupItem>): BackupCursor? {
    if (items.isEmpty()) return null
    val accepted = journal.accepted(account, items.map { Sha1(checkNotNull(it.sha1)) })
    val attempts = journal.attempts(account, items.map { Source.Device(it.device) })
    val now = clock()
    items.forEachIndexed { i, item ->
      val sha1 = Sha1(checkNotNull(item.sha1))
      val source = Source.Device(item.device)
      val attempt = attempts[i]
      if (attempt != null && attempt.cuts >= CUTS && attempt.isOf(item.version)) leftForLongRuns = true
      when {
        // Answered for through another file with its bytes. Where the server keeps another photo instead no sync ever brings them,
        // so nothing else ends what was left of a try for this one (a send a death cut short): it ends as an answer would.
        accepted[i] != null -> accepted[i]?.takeIf { attempt != null && it.relation == Relation.Other }?.let { had(item.job(UploadKind.Automatic), it) }
        source in busy || ready.any { it.source == source } || batch.any { it.device == item.device } -> Unit
        // The same bytes once: the others are asked about when the server has them.
        sha1 in busy.values || ready.any { it.sha1 == sha1 } || batch.any { it.sha1.contentEquals(item.sha1) } -> again = true
        attempt != null && attempt.ignored && attempt.isOf(item.version) -> Unit
        item.device in held -> Unit
        attempt != null && waits(attempt, item.version, now) -> retryAt(attempt.nextAt)
        attempt != null && attempt.cuts >= CUTS && attempt.isOf(item.version) && onlyJobs() -> Unit
        gate(UploadKind.Automatic, item.type) != null -> Unit
        !hasRoom(item.size) -> noRoom = true
        batch.size == limits.check -> return items[i - 1].let { BackupCursor(it.createdAt, it.row.low) }
        else -> batch += item
      }
    }
    return null
  }

  /** A file that keeps changing has to be left alone as whole files that fail do, at whatever version it is. */
  private fun waits(attempt: Attempt, version: FileVersion, now: Long) =
    (attempt.isOf(version) || attempt.error == AttemptError.Changed) && !Backoff.isDue(now, attempt.failedAt, attempt.nextAt)

  private suspend fun stillWanted(job: UploadJob): Boolean = when {
    gate(job.kind, job.type) != null -> false
    job.kind != UploadKind.Automatic -> journal.manual(account).any { it.source == job.source && !it.failed }
    else -> facts.isWork(session, (job.source as Source.Device).key)
  }

  /** Null when the answers are in the journal, and those the server wants in [ready], before what is there. */
  private suspend fun ask(jobs: List<UploadJob>): Next? {
    var upload = emptyList<UploadJob>()
    val outcome = sessions.run(session, {
      steps.at("check: before")
      val answers = server.check(jobs.map { it.sha1 })
      steps.at("check: after")
      val found = jobs.zip(answers).mapNotNull { (job, answer) -> (answer as? CheckAnswer.Has)?.let { job.sha1 to it } }
      answers to settler.resolve(session, server, found).associateBy { it.sha1 }
    }) { (answers, known) ->
      upload = jobs.filterIndexed { i, job ->
        when (val answer = answers[i]) {
          CheckAnswer.Wanted -> true
          is CheckAnswer.Has -> {
            had(job, known.getValue(job.sha1))
            false
          }
          is CheckAnswer.Refused -> {
            failed(job, AttemptError.Rejected, answer.reason)
            false
          }
          null -> {
            failed(job, AttemptError.Failed, "no answer")
            false
          }
        }
      }
    }
    if (outcome == Outcome.Dropped) return Next.SessionOver
    ready.addAll(0, upload)
    return null
  }

  /** The server has it already, by whatever way. What was to be done after an upload is to be done all the same. */
  private suspend fun had(job: UploadJob, accepted: Accepted) {
    val answered = journal.accept(account, accepted, listOf(job.source), followups(job, accepted, destinations(job.album, job.createdAt)))
    if (answered.isNotEmpty()) onAnswered(answered, accepted)
  }

  private suspend fun failed(job: UploadJob, error: AttemptError, detail: String?) {
    journal.failed(account, job.source, job.version, job.sha1, AttemptPhase.Checking, error, detail, clock()) { tries, _ ->
      if (error == AttemptError.Rejected) Backoff.wait(tries, Backoff.REJECTED) else Backoff.wait(tries)
    }
    if (job.kind != UploadKind.Automatic && error != AttemptError.Failed) onManualFailed(journal.manualFailed(account, job.source, error, detail))
  }

  // What the user asked for

  /** Brings to the front of [ready] what the user asked for since. */
  private suspend fun manual(): Next? {
    val jobs = ArrayList<UploadJob>()
    val now = clock()
    for (request in journal.manual(account)) {
      if (request.failed || request.source in busy || jobs.size >= limits.check) continue
      if (ready.any { it.source == request.source && it.kind != UploadKind.Automatic }) continue
      if (gate(if (request.source is Source.Shared) UploadKind.Shared else UploadKind.Manual, request.type) != null) continue
      val attempt = journal.attempts(account, listOf(request.source)).single()
      if (attempt != null && !Backoff.isDue(now, attempt.failedAt, attempt.nextAt)) {
        retryAt(attempt.nextAt)
        continue
      }
      val job = job(request) ?: continue
      if (job.sha1 in busy.values || jobs.any { it.sha1 == job.sha1 }) again = true else jobs += job
    }
    return if (jobs.isEmpty()) null else ask(jobs)
  }

  /** Null when it is answered, failed or not possible now. */
  private suspend fun job(request: ManualRequest): UploadJob? {
    val job = when (val source = request.source) {
      is Source.Device -> deviceJob(request, source)
      is Source.Shared -> sharedJob(request)
    } ?: return null
    val known = journal.accepted(account, listOf(job.sha1)).single()
      ?: facts.copies(session, listOf(job.sha1.bytes)).single().let { copy ->
        copy.id?.let { Accepted(job.sha1, it, Relation.Same, copy.copy == ServerCopy.Trashed, clock(), sync.status.value.completedAt, null) }
      }
    if (known != null) {
      had(job, known)
      return null
    }
    if (hasRoom(job.version.size)) return job
    noRoom = true
    return null
  }

  private suspend fun deviceJob(request: ManualRequest, source: Source.Device): UploadJob? {
    val item = facts.find(source.key)
    if (item == null) {
      onManualFailed(journal.manualFailed(account, source, AttemptError.Gone, null))
      return null
    }
    if (item.sha1 != null) return item.job(UploadKind.Manual)
    val version = try {
      device.currentVersion(source.key)
    } catch (_: MediaReadException) {
      return unread(request, item.version, AttemptError.Unreadable)
    } ?: return unread(request, item.version, AttemptError.Gone)
    val sha1 = digest { OpenOriginal(originals.open(source.key, item.type)) } ?: return unread(request, version, AttemptError.Unreadable)
    if (!device.storeChecksum(source.key, version, sha1.bytes)) return unread(request, version, AttemptError.Changed)
    return facts.find(source.key)?.takeIf { it.sha1 != null }?.job(UploadKind.Manual)
  }

  private suspend fun sharedJob(request: ManualRequest): UploadJob? {
    val file = File(checkNotNull(request.path))
    val version = FileVersion(file.length(), file.lastModified(), 0)
    val sha1 = digest { OpenCopy(file) } ?: return unread(request, version, AttemptError.Gone)
    return UploadJob(request.source, null, request.name, request.type, version, sha1, null, request.createdAt, null, false, request.path, UploadKind.Shared)
  }

  private suspend fun unread(request: ManualRequest, version: FileVersion, error: AttemptError): UploadJob? {
    journal.failed(account, request.source, version, null, AttemptPhase.Failed, error, null, clock()) { tries, _ -> Backoff.wait(tries) }
    if (error != AttemptError.Changed) onManualFailed(journal.manualFailed(account, request.source, error, null))
    return null
  }

  private suspend fun digest(open: () -> UploadFile): Sha1? = runInterruptible(Dispatchers.IO) {
    try {
      open().use { file ->
        val digest = Sha1.digest()
        val buffer = ByteArray(UploadBody.BUFFER)
        val before = file.stat()
        while (true) {
          val count = file.input.read(buffer)
          if (count < 0) break
          digest.update(buffer, 0, count)
        }
        if (file.stat() == before) Sha1(digest.digest()) else null
      }
    } catch (_: IOException) {
      null
    } catch (_: OriginalsNotAllowedException) {
      null
    }
  }

  companion object {
    /** What is asked for first each time: a photo that is newer than where the pass has come to. */
    const val TOP = 50

    fun BackupItem.job(kind: UploadKind) = UploadJob(
      Source.Device(device), row, uploadName(name, extension), type, version, Sha1(checkNotNull(sha1)), previousSha1?.let(::Sha1), createdAt,
      durationMs, isFavorite, null, kind, album,
    )

    /**
     * What is left to do once the server has [accepted] for it. Stacking only where the server has these very bytes: what it keeps
     * instead of them is no edit of anything. [into]: the albums and spaces it goes into besides the backup.
     */
    fun followups(job: UploadJob, accepted: Accepted, into: List<Destination> = emptyList()): List<Followup> = buildList {
      val key = (job.source as? Source.Device)?.key ?: return@buildList
      if (accepted.relation == Relation.Other) return@buildList
      if (job.previous != null && job.previous != job.sha1) add(Followup.Stack(job.previous))
      add(Followup.Remember(key))
      if (!accepted.trashed) into.distinct().forEach { add(Followup.Add(it)) }
    }
  }
}

/** The name it has on the phone. Some apps name files without an extension (DJI, Fusion): then that of its path. */
internal fun uploadName(name: String, extension: String): String {
  val dot = name.lastIndexOf('.')
  return if (dot > 0 && dot < name.length - 1) name else name.trimEnd('.') + extension
}

internal class OpenOriginal(private val file: OriginalFile) : UploadFile {
  override val input get() = file.input
  override fun stat() = file.stat()
  override fun close() = file.close()
}

internal class OpenCopy(file: File) : UploadFile {
  override val input = file.inputStream()

  override fun stat() = null
  override fun close() = input.close()
}
