package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.BackupItem
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.api.CopyCheck
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgress
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The one uploader. [run] makes it go for as long as somebody wants it to; it never waits for anything but what it sends
 * itself, and says when it would be worth asking again.
 *
 * For each photo: the journal says `sending`, the bytes go out, the journal says `accepted`, and only then what is to be done
 * after. Whatever ends it in between is found in the journal, and the server is asked before anything is sent again.
 */
class BackupEngine(
  private val scope: CoroutineScope,
  private val sessions: SessionPort,
  private val connection: ServerConnection,
  private val facts: BackupFacts,
  private val device: DeviceCatalogPort,
  private val originals: DeviceOriginals,
  private val sync: SyncStatusPort,
  internal val journal: Journal,
  private val conditions: BackupConditions,
  /** Whether a camera app took it: the camera bubble is about nothing else. */
  private val isFromCamera: suspend (DeviceKey) -> Boolean,
  val tasks: TaskProgressStore = TaskProgressStore(),
  private val notifier: BackupNotifier = BackupNotifier.None,
  private val limits: UploadLimits = UploadLimits(),
  private val clock: () -> Long = System::currentTimeMillis,
  private val steps: Steps = Steps { },
  private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
  private val uploads = BackupServer.uploads(connection.client)
  private val linked = LinkedAlbums(sessions, facts, device, sync, journal, clock, steps, log)
  private val settler = Settler(facts, device, sync, journal, clock, steps, log, ::destinations)
  internal val gates = Gates(sessions, connection, device, sync, journal, conditions, clock)
  private val factsVersion = AtomicLong()
  private val running = MutableStateFlow<Map<Source, UploadingFile>>(emptyMap())
  private val tileStates = MutableStateFlow<Map<RowKey, TileUpload>>(emptyMap())

  /**
   * Where an upload goes besides the backup: the server album of its device album, and what the camera bubble chose while it was
   * taken. The bubble is about what is backed up by itself: what the user uploads by hand goes only where they said. And it is
   * about photos taken with a camera app: one that a messenger saved meanwhile is backed up and no more.
   */
  private suspend fun destinations(account: AccountKey, job: UploadJob): List<Destination> {
    val album = linked.target(account, job.album)?.let(Destination::Album)
    return (listOfNotNull(album) + chosenForCamera(account, job)).distinct()
  }

  private suspend fun chosenForCamera(account: AccountKey, job: UploadJob): List<Destination> {
    val key = (job.source as? Source.Device)?.key
    if (key == null || job.kind != UploadKind.Automatic) return emptyList()
    return journal.cameraDestinations(account, job.createdAt).takeIf { it.isNotEmpty() && isFromCamera(key) }.orEmpty()
  }

  /** The files on their way. */
  val uploading: StateFlow<Map<Source, UploadingFile>> = running.asStateFlow()

  /** By row. A row that is not here shows what sync says. */
  val tiles: StateFlow<Map<RowKey, TileUpload>> = tileStates.asStateFlow()

  private val busyNow = MutableStateFlow(false)

  /** The uploader is at work, if only to find out what there is. */
  val isRunning: StateFlow<Boolean> = busyNow.asStateFlow()

  private val results = MutableSharedFlow<RunResult>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** What each run came to that nobody cut short. */
  val finished: SharedFlow<RunResult> = results.asSharedFlow()

  /** The last of them, and for whom. */
  @Volatile
  var lastResult: Pair<AccountKey, RunResult>? = null
    private set

  private val lastStop = MutableStateFlow<Stop?>(null)
  val stopped: StateFlow<Stop?> = lastStop.asStateFlow()

  private val recovered = HashSet<AccountKey>()
  private val typesOf = HashSet<Session>()
  private var resynced: Session? = null
  @Volatile private var deviceId: String? = null

  /** What the account has left, once that mattered; as the server said last, less what was uploaded since. */
  @Volatile private var room: Room? = null
  private var roomOf: AccountKey? = null

  init {
    facts.changes.onEach { factsVersion.incrementAndGet() }.launchIn(scope)
  }

  private val active get() = (sessions.state.value as? SessionState.Active)?.session

  internal fun server(session: Session) = BackupServer(connection, session, uploads)

  // Running

  private class Holder(val reason: RunReason, val budget: Budget, val began: Long) {
    lateinit var loop: Loop
    val result = CompletableDeferred<RunResult>()
    var uploads = 0

    fun isSpent(now: Long) = budget.uploads?.let { uploads >= it } == true || budget.millis?.let { now - began >= it } == true
  }

  private class Loop(val session: Session) {
    lateinit var job: Job
    var ended = false

    /** It was stopped because the job that ran it last ended, as Android ends jobs after about ten minutes. */
    @Volatile var stoppedWithAJob = false
  }

  private val lock = Any()
  private val holders = ArrayList<Holder>()
  private var loop: Loop? = null

  /**
   * Uploads until nothing is left that can go now, whoever else runs it meanwhile. Returns earlier when [budget] is spent.
   * Cancelling the last one that runs it stops what is on its way; the journal knows.
   */
  suspend fun run(reason: RunReason, budget: Budget = Budget.Unlimited): RunResult {
    val session = active ?: return RunResult(Stop.SessionOver)
    val holder = Holder(reason, budget, monotonic())
    synchronized(lock) {
      holder.loop = loop?.takeIf { !it.ended && it.session == session } ?: start(session)
      holders += holder
      whoRuns()
    }
    holder.loop.job.start()
    try {
      return holder.result.await()
    } finally {
      val orphan = synchronized(lock) {
        holders -= holder
        whoRuns()
        holder.loop.takeIf { loop -> !loop.ended && holders.none { it.loop === loop } }
          ?.also {
            it.ended = true
            it.stoppedWithAJob = holder.reason == RunReason.Job
          }?.job
      }
      orphan?.let { withContext(NonCancellable) { it.cancelAndJoin() } }
    }
  }

  private val reasons = MutableStateFlow<Set<RunReason>>(emptySet())

  /** Why it runs, for all who want it to. */
  val heldFor: StateFlow<Set<RunReason>> = reasons.asStateFlow()

  private fun whoRuns() {
    reasons.value = holders.map { it.reason }.toSet()
    gates.inBackground.value = if (holders.isEmpty()) null else holders.all { it.reason == RunReason.Job }
  }

  private fun start(session: Session): Loop {
    val previous = loop?.job
    val next = Loop(session)
    loop = next
    next.job = scope.launch(start = CoroutineStart.LAZY) {
      previous?.join()
      busyNow.value = true
      val result = runCatching { Run(session, next).run() }
      busyNow.value = false
      val waiting = synchronized(lock) {
        next.ended = true
        holders.filter { it.loop === next }
      }
      running.value = emptyMap()
      result.onSuccess { done ->
        lastStop.value = done.stop
        lastResult = session.account to done
        results.tryEmit(done)
        notifier.onStopped(done)
        waiting.forEach { it.result.complete(done) }
      }.onFailure { e ->
        waiting.forEach { it.result.completeExceptionally(e) }
        if (e !is CancellationException) log("the uploader", e)
      }
    }
    return next
  }

  private fun monotonic() = System.nanoTime() / 1_000_000

  /** One after the other is over: an upload that ended, however it did. */
  private class Finished(val job: UploadJob, val end: End)

  private enum class End { Uploaded, Failed, Outdated, Trouble, Withdrawn, Quota, Unauthorized, NoServer, JournalBroken, SessionOver }

  private inner class Run(private val session: Session, private val loop: Loop) {
    private val account = session.account
    private val server = server(session)
    private var uploaded = 0
    private var failures = 0
    private var inARow = 0
    private var outdated = 0
    private var stop: Stop? = null
    private var deviceId = ""
    private val finished = Channel<Finished>(Channel.UNLIMITED)

    private val queue = UploadQueue(
      session, server, sessions, facts, device, originals, sync, journal, settler, limits, clock, steps,
      gate = { kind, type -> gates.reason(kind, type) },
      hasRoom = { size -> room?.left?.let { size <= it } ?: true },
      factsVersion = factsVersion::get,
      onAnswered = ::answered,
      onManualFailed = ::manualFailed,
      destinations = { destinations(account, it) },
      onlyJobs = { synchronized(lock) { holders.filter { it.loop === loop }.let { mine -> mine.isNotEmpty() && mine.all { it.reason == RunReason.Job } } } },
    )

    suspend fun run(): RunResult {
      gates.trouble.value = false
      return try {
        prepare()
        upload()
      } catch (e: JournalException) {
        log("stopped", e)
        gates.journalWritable.value = false
        RunResult(Stop.Blocked(GlobalReason.DeviceFull), uploaded, failures)
      } catch (e: AppException) {
        // Cancelled, rather than without a network.
        currentCoroutineContext().ensureActive()
        log("stopped", e)
        RunResult(stopFor(e.error), uploaded, failures)
      }
    }

    private suspend fun prepare() {
      // What a full disk stopped before may be possible again.
      deviceId = this@BackupEngine.deviceId ?: journal.deviceId().also { this@BackupEngine.deviceId = it }
      gates.journalWritable.value = true
      if (synchronized(recovered) { recovered.add(account) }) {
        journal.recover(account, clock())
        journal.prune(account, clock() - KEEP_ATTEMPTS)
      }
      for (request in journal.manual(account)) show(request)
      // What did not answer may answer now: a run is often begun because of that.
      if (reason(UploadKind.Shared) in UNANSWERED) probe()
      if (roomOf != account) {
        room = null
        roomOf = account
        gates.quotaFull.value = false
      } else if (room != null || gates.quotaFull.value) {
        refreshRoom()
      }
      reason(UploadKind.Shared)?.let { return stopping(Stop.Blocked(it)) }
      if (sync.status.value.completedAt == null && sync.sync()) {
        // It says so a moment later.
        withTimeoutOrNull(limits.settlesMillis) { sync.status.first { it.completedAt != null || it.holdsBackup } }
      }
      refreshTypes()
      // Before anything is accepted, so that it goes into its album as its follow-up.
      linked.organize(session, server, relink = false, often = false)
      settler.adopt(session)
      tidy()
    }

    /** In the way of photos and videos. */
    private suspend fun reason(kind: UploadKind): GlobalReason? = globalReason(gates.now(), kind)

    /** Until it was read once in this session, what was known before counts. */
    private suspend fun refreshTypes() {
      if (session in typesOf) return
      try {
        val types = server.mediaTypes()
        if (sessions.run(session, { }) { facts.acceptTypes(account, types) } == Outcome.Committed) typesOf += session
      } catch (e: AppException) {
        currentCoroutineContext().ensureActive()
        log("file types", e)
      }
    }

    private suspend fun refreshRoom() {
      val now = server.room()
      room = now
      gates.quotaFull.value = now.left != null && now.left <= 0
    }

    private suspend fun tidy() {
      if (settler.settle(session, server) && resynced != session) {
        resynced = session
        log("the server has what a whole sync did not bring", null)
        sync.resync()
      }
      settler.followUp(session, server)
    }

    private fun stopping(with: Stop) {
      if (stop == null) stop = with
    }

    private suspend fun upload(): RunResult = coroutineScope {
      var nothing: Next.Nothing? = null
      while (true) {
        while (stop == null && queue.busy.size < limits.parallel) {
          if (isSpent()) {
            stopping(Stop.Budget)
            break
          }
          nothing = null
          when (val next = next()) {
            is Next.Upload -> begin(this, next.job)
            is Next.Nothing -> {
              nothing = next
              break
            }
            is Next.Blocked -> stopping(Stop.Blocked(next.reason))
            Next.SessionOver -> stopping(Stop.SessionOver)
          }
        }
        if (queue.busy.isEmpty()) break
        // A request of the user's does not wait for what is on its way, if there is a place for it.
        val wake = async { if (stop == null && queue.busy.size < limits.parallel) newRequest() else awaitCancellation() }
        select {
          finished.onReceive { ended(it) }
          wake.onAwait { }
        }
        wake.cancel()
        while (true) ended(finished.tryReceive().getOrNull() ?: break)
      }
      if (stop == null || stop is Stop.Blocked) afterwards()
      // The quota is what all that is left is waiting for.
      if (stop == null && nothing?.noRoom == true) {
        gates.quotaFull.value = true
        stopping(Stop.Blocked(GlobalReason.QuotaFull))
      }
      // All there is was gone through: what is still counted as too large for jobs was deleted, left out or changed since.
      if (stop == null && !queue.leftForLongRuns) journal.uncut(account)
      val again = if (journal.accepted(account).any { it.relation != Relation.Other }) clock() + CONFIRM else null
      val pause = if (stop == Stop.Blocked(GlobalReason.Paused)) settings().pausedUntil else null
      RunResult(stop ?: Stop.Done, uploaded, failures, listOfNotNull(nothing?.nextAt, again, pause).minOrNull())
    }

    private suspend fun settings() = journal.settingsNow(account)

    /** When the server cannot be asked what it wants, what is on its way goes on all the same. */
    private suspend fun next(): Next = try {
      queue.next()
    } catch (e: AppException) {
      currentCoroutineContext().ensureActive()
      log("the check", e)
      when (val stop = stopFor(e.error)) {
        is Stop.Blocked -> Next.Blocked(stop.reason)
        else -> Next.SessionOver
      }
    }

    private suspend fun newRequest() {
      val known = journal.manual(account).map { it.id }.toSet()
      journal.changes.first { journal.manual(account).any { it.id !in known } }
    }

    /** What was uploaded is looked for in a sync, so that it need not be asked about. */
    private suspend fun afterwards() {
      if (reason(UploadKind.Shared) != null || active != session) return
      try {
        if (journal.accepted(account).none { it.relation != Relation.Other }) settler.followUp(session, server) else if (sync.sync()) tidy()
      } catch (e: AppException) {
        currentCoroutineContext().ensureActive()
        log("after the uploads", e)
      }
      val unsettled = journal.accepted(account).mapTo(HashSet()) { it.sha1 }
      for ((row, sha1) in uploadedRows.toMap()) if (sha1 !in unsettled) {
        uploadedRows -= row
        tileStates.update { tiles -> if (tiles[row] == TileUpload.Uploaded) tiles - row else tiles }
      }
    }

    private fun isSpent(): Boolean = synchronized(lock) {
      val now = monotonic()
      // Whoever has had enough goes; the others go on.
      val mine = holders.filter { it.loop === loop }
      val spent = mine.filter { it.isSpent(now) }
      if (spent.size < mine.size) spent.forEach { it.result.complete(RunResult(Stop.Budget, uploaded, failures)) }
      mine.isNotEmpty() && spent.size == mine.size
    }

    private fun begin(scope: CoroutineScope, job: UploadJob) {
      queue.busy[job.source] = job.sha1
      show(job, 0)
      tile(job, TileUpload.Sending(0f))
      tell(job, TaskState.Running(0, job.version.size))
      scope.launch {
        val end = try {
          transfer(job)
        } catch (e: JournalException) {
          log("stopped", e)
          End.JournalBroken
        }
        finished.send(Finished(job, end))
      }
    }

    private suspend fun ended(done: Finished) {
      queue.busy -= done.job.source
      running.update { it - done.job.source }
      when (done.end) {
        End.Uploaded -> {
          uploaded++
          inARow = 0
          outdated = 0
          room = room?.left?.let { Room(it - done.job.version.size) } ?: room
          synchronized(lock) { holders.filter { it.loop === loop }.forEach { it.uploads++ } }
          notifier.onProgress(RunProgress(uploaded, running.value.values.toList()))
        }
        End.Failed -> {
          failures++
          inARow = 0
        }
        End.Outdated -> {
          failures++
          // A store that was rebuilt has none of the files that are indexed. Once: if it does not help, it is something else.
          if (++outdated == OUTDATED) device.refresh()
        }
        End.Trouble -> {
          failures++
          if (++inARow >= limits.trouble) {
            gates.trouble.value = true
            stopping(Stop.Blocked(GlobalReason.ServerTrouble))
          } else {
            stillThere()
          }
        }
        End.Withdrawn -> Unit
        End.Quota -> {
          failures++
          try {
            refreshRoom()
          } catch (e: AppException) {
            currentCoroutineContext().ensureActive()
            room = null
          }
          // The server counts what we cannot see: it says there is none.
          if (room?.left?.let { it >= done.job.version.size } != false) gates.quotaFull.value = true
          if (gates.quotaFull.value) stopping(Stop.Blocked(GlobalReason.QuotaFull))
        }
        End.NoServer -> if (stillThere() && ++inARow >= limits.trouble) stopping(Stop.Blocked(GlobalReason.ServerUnreachable))
        End.Unauthorized -> stopping(Stop.SessionOver)
        End.JournalBroken -> {
          gates.journalWritable.value = false
          stopping(Stop.Blocked(GlobalReason.DeviceFull))
        }
        End.SessionOver -> stopping(Stop.SessionOver)
      }
    }

    /** One connection that broke is no reason to stop if the server answers on another. */
    private suspend fun stillThere(): Boolean {
      if (reason(UploadKind.Shared) in UNANSWERED) probe()
      val reason = reason(UploadKind.Shared) ?: return true
      stopping(Stop.Blocked(reason))
      return false
    }

    private suspend fun probe() {
      // What was found out shows a moment later.
      if (connection.check()) withTimeoutOrNull(limits.settlesMillis) { connection.link.first { it?.state != ServerState.Unreachable } }
    }

    private fun stopFor(error: AppError): Stop = when (error) {
      AppError.Unauthorized -> Stop.SessionOver
      AppError.Offline -> Stop.Blocked(GlobalReason.Offline)
      AppError.LocalNetworkNotAllowed -> Stop.Blocked(GlobalReason.LocalNetworkNotAllowed)
      AppError.UnverifiedNetwork -> Stop.Blocked(GlobalReason.NetworkNotApproved)
      AppError.Unreachable -> Stop.Blocked(GlobalReason.ServerUnreachable)
      else -> {
        gates.trouble.value = true
        Stop.Blocked(GlobalReason.ServerTrouble)
      }
    }

    // One photo

    private suspend fun transfer(job: UploadJob): End {
      var end = End.SessionOver
      val began = clock()
      try {
        val outcome = sessions.run(session, { send(job) }) { end = note(job, it) }
        if (outcome != Outcome.Committed) return End.SessionOver
        // Whatever comes of it: the photo is there.
        if (end == End.Uploaded) settler.followUp(session, server)
        return end
      } catch (e: CancellationException) {
        // Not when a network that comes and goes stopped it early: only what a job's minutes are too few for.
        val cut = loop.stoppedWithAJob && clock() - began >= LONG_INTO_IT
        withContext(NonCancellable) { journal.withdrawn(account, job.source, cut) }
        throw e
      }
    }

    private suspend fun send(job: UploadJob): Sent {
      val key = (job.source as? Source.Device)?.key
      if (key != null) {
        // A media store that cannot answer now is this file's trouble, not the run's.
        val version = try {
          device.currentVersion(key)
        } catch (_: MediaReadException) {
          return Sent.GivenUp(GaveUp.Unreadable)
        } ?: return Sent.GivenUp(GaveUp.Gone)
        if (version.size != job.version.size || version.modifiedAt != job.version.modifiedAt) return Sent.GivenUp(GaveUp.Changed)
        // The row must have it before a server photo can look for it.
        if (!device.storeChecksum(key, version, job.sha1.bytes)) return Sent.GivenUp(GaveUp.Changed)
      }
      journal.sending(account, job.source, job.version, job.sha1, UUID.randomUUID().toString())
      steps.at("upload: before")
      reasonToStop(job)?.let { return Sent.GivenUp(it) }
      val progress = AtomicLong(-1)
      val withdrawn = AtomicBoolean()
      var read = 0L
      val request = UploadRequest(
        job.sha1, job.name, fields(job), job.version.size,
        open = {
          if (key != null) OpenOriginal(originals.open(key, job.type)) else OpenCopy(File(checkNotNull(job.path)))
        },
        isStillThere = { key == null || runBlocking { device.currentVersion(key) } != null },
        isWithdrawn = withdrawn::get,
        onProgress = { sent ->
          progress.set(sent)
          if (sent - read >= PROGRESS || sent == job.version.size) {
            read = sent
            show(job, sent)
            tile(job, TileUpload.Sending(sent.toFloat() / job.version.size))
            tell(job, TaskState.Running(sent, job.version.size))
          }
        },
      )
      val sent = coroutineScope {
        val sending = async { server.upload(request) }
        val stopping = async { untilStopped(job) }
        val hanging = async { stall(job, progress) }
        select<Sent> {
          sending.onAwait { it }
          stopping.onAwait { Sent.Aborted(it) }
          hanging.onAwait { Sent.Aborted(GaveUp.Unreadable) }
        }.also {
          withdrawn.set(true)
          coroutineContext.cancelChildren()
        }
      }
      steps.at("upload: after")
      return sent
    }

    /** Returns once [job] must not go on. */
    private suspend fun untilStopped(job: UploadJob): GaveUp {
      var why: GaveUp? = null
      combine(gates.facts, facts.changes, journal.changes) { _, _, _ -> }.first {
        why = reasonToStop(job)
        why != null
      }
      return checkNotNull(why)
    }

    /** Nobody wants it any more, or its file is another one. That its album was deselected is no reason. */
    private suspend fun reasonToStop(job: UploadJob): GaveUp? {
      val key = (job.source as? Source.Device)?.key
      val asked = journal.manual(account).any { it.source == job.source && !it.failed }
      val reason = if (asked) null else globalReason(gates.now(), UploadKind.Automatic, job.type)
      val item = key?.let { facts.find(it) }
      return when {
        !asked && job.kind != UploadKind.Automatic -> GaveUp.Withdrawn
        reason == GlobalReason.Off || reason == GlobalReason.Paused || reason == GlobalReason.NoUnmeteredNetwork -> GaveUp.Withdrawn
        key != null && item == null -> GaveUp.Gone
        item != null && (item.size != job.version.size || item.modifiedAt != job.version.modifiedAt) -> GaveUp.Changed
        else -> null
      }
    }

    /** Returns when the file gave no bytes for too long. Afterwards it is the server's turn, which has its own limits. */
    private suspend fun stall(job: UploadJob, progress: AtomicLong) {
      while (true) {
        val before = progress.get()
        delay(limits.stallMillis)
        val now = progress.get()
        if (now == before && now < job.version.size) return
      }
    }

    private fun fields(job: UploadJob) = listOf(
      // Asked for by servers before 3.0.
      "deviceAssetId" to when (val source = job.source) {
        is Source.Device -> "${source.key.id}"
        is Source.Shared -> "shared-${source.request}"
      },
      "deviceId" to deviceId,
      "fileCreatedAt" to timestamp(job.createdAt),
      "fileModifiedAt" to timestamp(job.version.modifiedAt),
      "isFavorite" to "${job.isFavorite}",
      "duration" to "${job.durationMs ?: 0}",
    )

    /** In the session and before anybody else's turn: what came of it is on disk before anything is made of it. */
    private suspend fun note(job: UploadJob, sent: Sent): End {
      steps.at("note: before")
      return when (sent) {
        is Sent.Taken -> taken(job, sent)
        is Sent.NotSent -> {
          journal.withdrawn(account, job.source)
          if (sent.error == AppError.Unauthorized) End.Unauthorized else End.NoServer
        }
        // The first time it may go again at once, after it was asked about: a connection that was no longer one says nothing.
        is Sent.Unknown -> {
          failed(job, AttemptPhase.Checking, AttemptError.Failed, null) { tries, _ -> if (tries <= 1) 0 else Backoff.wait(tries - 1) }
          End.Trouble
        }
        is Sent.GivenUp -> {
          // An edit within the second that keeps the size moves nothing the media store reports: only this tells the index.
          val key = (job.source as? Source.Device)?.key
          if (sent.actual != null && key != null) device.storeChecksum(key, job.version, sent.actual.bytes)
          gaveUp(job, sent.why, AttemptPhase.Failed)
        }
        is Sent.Aborted -> gaveUp(job, sent.why, AttemptPhase.Checking)
        is Sent.Refused -> refused(job, sent)
      }
    }

    private suspend fun taken(job: UploadJob, sent: Sent.Taken): End {
      // Not created: it may be another asset that the server keeps instead. Looked up with the next check of what is accepted.
      val relation = if (sent.created) Relation.Same else Relation.Unknown
      val accepted = Accepted(job.sha1, sent.id, relation, false, clock(), sync.status.value.completedAt, null)
      val answered = journal.accept(account, accepted, listOf(job.source), UploadQueue.followups(job, accepted, destinations(account, job)))
      answered(answered, accepted)
      job.row?.let { uploadedRows[it] = job.sha1 }
      tile(job, TileUpload.Uploaded)
      return End.Uploaded
    }

    private suspend fun gaveUp(job: UploadJob, why: GaveUp, phase: AttemptPhase): End {
      when (why) {
        GaveUp.Withdrawn, GaveUp.NotAllowed -> {
          journal.withdrawn(account, job.source)
          tile(job, null)
          tell(job, TaskState.Waiting)
          // Asked again at once it would be refused at once.
          if (why == GaveUp.NotAllowed) stopping(Stop.Blocked(GlobalReason.NeedsLocation))
          return End.Withdrawn
        }
        // The index will say so too, or that it is there after all.
        GaveUp.Gone -> failed(job, phase, AttemptError.Gone, null) { tries, _ -> Backoff.wait(tries) }
        GaveUp.Changed -> failed(job, phase, AttemptError.Changed, null) { _, changes -> Backoff.wait(changes) }
        GaveUp.Unreadable -> failed(job, phase, AttemptError.Unreadable, null) { tries, _ -> Backoff.wait(tries) }
      }
      if (job.kind != UploadKind.Automatic && (why == GaveUp.Gone || why == GaveUp.Unreadable)) {
        manualFailed(journal.manualFailed(account, job.source, if (why == GaveUp.Gone) AttemptError.Gone else AttemptError.Unreadable, null))
      }
      return if (why == GaveUp.Unreadable) End.Failed else End.Outdated
    }

    private suspend fun refused(job: UploadJob, sent: Sent.Refused): End {
      val error = when (sent.why) {
        Refusal.Unauthorized, Refusal.Quota -> {
          journal.withdrawn(account, job.source)
          tile(job, null)
          return if (sent.why == Refusal.Quota) End.Quota else End.Unauthorized
        }
        Refusal.Mismatch -> {
          failed(job, AttemptPhase.Failed, AttemptError.Changed, null) { _, changes -> Backoff.wait(changes) }
          return End.Failed
        }
        Refusal.TooLarge -> AttemptError.TooLarge
        Refusal.Rejected -> AttemptError.Rejected
      }
      failed(job, AttemptPhase.Failed, error, sent.message) { tries, _ -> Backoff.wait(tries, Backoff.REJECTED) }
      if (job.kind != UploadKind.Automatic) manualFailed(journal.manualFailed(account, job.source, error, sent.message))
      // Not this photo's fault when it is one after the other.
      return End.Trouble
    }

    private suspend fun failed(job: UploadJob, phase: AttemptPhase, error: AttemptError, detail: String?, wait: (Int, Int) -> Long) {
      journal.failed(account, job.source, job.version, job.sha1, phase, error, detail, clock(), wait)
      tile(job, TileUpload.Failed)
      tell(job, TaskState.Waiting)
    }

    // What others see of it

    private fun show(job: UploadJob, sent: Long) =
      running.update { it + (job.source to UploadingFile(job.source, job.name, sent, job.version.size, job.kind, job.type == DeviceFileType.Video)) }

    /** Also of one that went out as an automatic upload and was asked for meanwhile. */
    private fun tell(job: UploadJob, state: TaskState) {
      for ((id, source) in requestOf) if (source == job.source) tasks.move(id, state)
    }
  }

  private val requestOf = ConcurrentHashMap<TaskId, Source>()

  /** What [tiles] shows as uploaded, until sync says the same. */
  private val uploadedRows = ConcurrentHashMap<RowKey, Sha1>()

  private fun tile(job: UploadJob, state: TileUpload?) {
    val row = job.row ?: return
    tileStates.update { if (state == null) it - row else it + (row to state) }
  }

  private fun show(request: ManualRequest) {
    val id = taskId(request)
    requestOf[id] = request.source
    if (id !in tasks.tasks.value) {
      tasks.put(TaskProgress(id, request.name, if (request.failed) TaskState.Failed(error(request)) else TaskState.Waiting))
    }
  }

  private fun answered(requests: List<ManualRequest>, accepted: Accepted) = requests.forEach { request ->
    show(request)
    tasks.move(taskId(request), TaskState.Done(accepted.id))
    requestOf -= taskId(request)
  }

  private fun manualFailed(requests: List<ManualRequest>) = requests.forEach { request ->
    show(request)
    tasks.move(taskId(request), TaskState.Failed(error(request)))
  }

  private fun error(request: ManualRequest): AppError = when (request.error) {
    AttemptError.Gone -> AppError.Gone
    AttemptError.TooLarge, AttemptError.Rejected -> AppError.Validation(request.detail)
    AttemptError.Changed, AttemptError.Unreadable, AttemptError.Failed, null -> AppError.Unreachable
  }

  private fun taskId(request: ManualRequest) = TaskId(TaskKind.Upload, "${request.id}")

  // What the user asks for

  /**
   * Uploads files of the phone, whatever album they are in and whatever the network costs, and adds them where they are to go.
   * They go before everything else; a file that is already on its way is one upload. Say [run] to have it happen.
   */
  suspend fun request(files: Collection<DeviceKey>, to: List<Destination> = emptyList()): List<TaskId> {
    val account = active?.account ?: return emptyList()
    val known = files.mapNotNull { facts.find(it) }
    return requested(account, known.map { ManualFile(it.device, null, it.name, it.type, it.createdAt, to) }).also {
      for (item in known) if (item.row !in tileStates.value) tileStates.update { tiles -> tiles + (item.row to TileUpload.Queued) }
    }
  }

  /** The same for files another app shared. They are copies in [SharedFile.path], which the caller deletes when they are done. */
  suspend fun requestShared(files: Collection<SharedFile>, to: List<Destination> = emptyList()): List<TaskId> {
    val account = active?.account ?: return emptyList()
    return requested(account, files.map { ManualFile(null, it.path, it.name, it.type, it.createdAt, to) })
  }

  private suspend fun requested(account: AccountKey, files: List<ManualFile>): List<TaskId> = journal.request(account, files).map { request ->
    val id = taskId(request)
    requestOf[id] = request.source
    tasks.put(TaskProgress(id, request.name, TaskState.Waiting))
    id
  }

  /** The uploads the user asked for that are not over, and whether they failed: after a restart nothing else knows. */
  suspend fun requested(): Map<TaskId, TaskState> {
    val account = active?.account ?: return emptyMap()
    return journal.manual(account).associate { taskId(it) to if (it.failed) TaskState.Failed(error(it)) else TaskState.Waiting }
  }

  /** What is on its way for them stops, unless automatic backup wants it too. */
  suspend fun cancel(ids: Collection<TaskId>) {
    val account = active?.account ?: return
    for (request in journal.cancelManual(account, ids.mapNotNull { it.id.toLongOrNull() })) {
      tasks.move(taskId(request), TaskState.Cancelled)
      requestOf -= taskId(request)
    }
  }

  // What the user chooses, and sees

  /** See [Verifier]. */
  suspend fun verify(onProgress: (VerifyProgress) -> Unit = {}): VerifyOutcome =
    Verifier(sessions, facts, sync, gates, journal, clock, log, ::server).verify(onProgress)

  /** Computed anew whenever something it is about changes, at most four times a second. */
  val status: Flow<BackupStatus> = statuses(250)

  /** The same, with a rest of [millis] in between: in a large library the totals are work. */
  fun statuses(millis: Long): Flow<BackupStatus> = combine(gates.facts, facts.changes, journal.changes, running, busyNow) { _, _, _, _, _ -> }.conflate().transform {
    emit(status())
    delay(millis)
  }.distinctUntilChanged()

  suspend fun status(): BackupStatus = backupStatus(active, gates.now(), facts, journal, sync.status.value, device.access.value, running.value.values.toList(), clock(), busyNow.value, lastStop.value)

  private val lists = BackupLists(facts, journal, clock) { size -> room?.left?.let { size <= it } ?: true }

  /** What a count of [BackupTotals] is about. */
  suspend fun photos(group: BackupGroup, after: BackupCursor?, limit: Int): BackupPhotos =
    active?.let { lists.page(it, group, after, limit) } ?: BackupPhotos(emptyList(), null)

  /** Of [keys] those that are here. */
  suspend fun items(keys: Collection<DeviceKey>): List<BackupItem> = keys.mapNotNull { facts.find(it) }

  /** What there is to do, as far as it can be told without asking anybody. Equal as long as nothing about it changed. */
  internal suspend fun outlook(session: Session): Any {
    val top = (facts.work(session, null, OUTLOOK) as? BackupWork.Page)?.items?.map { it.row to it.sha1?.let(::Sha1) }
    return Triple(facts.summary(session), top, journal.manual(session.account).filterNot { it.failed }.map { it.id })
  }

  fun settings(account: AccountKey) = journal.settings(account)

  /**
   * Puts photos of the chosen device albums into the server albums of their names, making those that are missing ("Organize into
   * albums"). [relink]: the user chose albums or turned this on, so an album that was deleted on the server is made again.
   */
  suspend fun organize(relink: Boolean = false): Organized {
    val session = active ?: return Organized.Off
    if (!journal.settingsNow(session.account).syncAlbums) return Organized.Off
    // What was uploaded from elsewhere goes in too, as Flutter syncs first.
    sync.sync()
    return linked.organize(session, server(session), relink)
  }

  suspend fun choose(account: AccountKey, settings: BackupSettings) = journal.choose(account, settings, clock())

  private val retried = MutableStateFlow(0)

  /** Moves when the user wants something tried again. */
  internal val retries: StateFlow<Int> = retried.asStateFlow()

  /** Automatic backup rests until then, and goes on by itself; null: now. What the user asked for goes on. */
  suspend fun pause(until: Long?) {
    active?.let { journal.pause(it.account, until) }
  }

  /** Everything that failed, at once. */
  suspend fun retryFailed() {
    active?.let { journal.retryFailed(it.account) }
    device.retryFailed()
    retried.update { it + 1 }
  }

  /**
   * Some of them, at once, also those that were left out. One the server deleted for good, kept on this phone, would otherwise wait
   * for the answer about that again: it goes as a requested upload, which nothing holds back.
   */
  suspend fun retry(files: Collection<DeviceKey>) {
    val session = active
    session?.let { journal.retry(it.account, files.map(Source::Device)) }
    device.retryFailed()
    if (session != null) heldForAnswer(session, facts, journal).intersect(files.toSet()).takeIf { it.isNotEmpty() }?.let { request(it) }
    retried.update { it + 1 }
  }

  /** Whether the server of the signed-in user has bytes now, untrashed and the user's own: what a copy on this phone needs to go. */
  val copyCheck: CopyCheck = ServerCopyCheck({ active }, ::server)

  // Deleted on the server, still on this phone

  /** What the backup screen offers to delete from this phone too, newest first. Empty while checking. */
  suspend fun deletedOnServer(): List<DeletedOnServer> = active?.let { offeredDeletedOnServer(it, facts, journal) }.orEmpty()

  /**
   * Kept on this phone and off the server: left out as [leaveOut] does, without a failure, and counted as kept off once the server
   * deleted it for good. [retry] takes it back.
   */
  suspend fun keepOnDevice(files: Collection<DeviceKey>) {
    val items = files.mapNotNull { facts.find(it) }
    active?.let { journal.ignore(it.account, items.map { file -> Source.Device(file.device) to file.version }, clock(), keptOff = true) }
  }

  /** Leaves these versions of them out: they are not tried again, and are no failures any more. [retry] takes it back. */
  suspend fun leaveOut(files: Collection<BackupItem>) {
    active?.let { journal.ignore(it.account, files.map { file -> Source.Device(file.device) to file.version }, clock()) }
  }

  private companion object {
    /** A server that does not answer, or was not asked: without the permission for the local network a VPN may still lead to it. */
    private val UNANSWERED = setOf(GlobalReason.ServerUnreachable, GlobalReason.LocalNetworkNotAllowed)

    /** When to look again for what sync has not brought yet. */
    const val CONFIRM = 60_000L

    const val OUTLOOK = 20
    const val OUTDATED = 5
    const val KEEP_ATTEMPTS = 30 * Backoff.LONGEST

    /** How many bytes are worth telling anybody. */
    const val PROGRESS = 256 * 1024L

    private val format = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val earliest = Instant.parse("0001-01-01T00:00:00Z").toEpochMilli()
    private val latest = Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli()

    fun timestamp(millis: Long): String = format.format(Instant.ofEpochMilli(millis.coerceIn(earliest, latest)))
  }
}

/** [path] is our own copy of it. */
data class SharedFile(val path: String, val name: String, val type: DeviceFileType, val createdAt: Long)
