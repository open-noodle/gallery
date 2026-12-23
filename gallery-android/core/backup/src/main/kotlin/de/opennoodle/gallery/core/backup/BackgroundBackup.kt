package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** What Android offers for running without a screen. Any call may be refused: that is an answer, not an error. */
interface BackgroundJobs {
  enum class Transfers {
    /** Jobs for what the user asked for. */
    Jobs,

    /** A service in the foreground, started while the app is visible. */
    Service,
  }

  val transfers: Transfers

  fun scheduled(): List<ScheduledJob>

  /** Replaces what has the same kind, and ends it if it runs. */
  fun put(spec: JobSpec): Boolean

  fun cancel(kind: RunKind)

  /** Works only while the app is visible. */
  fun startService(): Boolean

  /** About then, however the phone sleeps; null: not any more. */
  fun alarm(at: Long?)

  /** Standby bucket, network and charger, in plain words. */
  fun conditions(): String

  /** How processes of the app ended, newest first. */
  fun exits(): List<Exit>
}

/** A job or a service that runs. [finish] tells Android that it is over; [again] asks for another try, later. */
fun interface Execution {
  fun finish(again: Boolean)
}

/** What the phone may be doing for background backup, for whoever looks into it and for the backup screens. */
data class BackgroundReport(
  val scheduled: List<ScheduledJob>, val running: Set<RunKind>, val runs: List<BackgroundRun>, val interruption: Interruption?, val goodAt: Long?,
  /** Since when backup has been on for the account signed in with its triggers set, as far as is known. */
  val armedAt: Long? = null,
)

/**
 * Backup while no screen of the app is up: which jobs there are, and what each of them does. Android calls [started] and
 * [stopped]; everything else it finds out by itself. There is one uploader, which all of them hold as long as they run, so it
 * goes on without a gap from one to the next.
 */
class BackgroundBackup(
  private val scope: CoroutineScope,
  private val engine: BackupEngine,
  private val sessions: SessionPort,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val conditions: BackupConditions,
  private val jobs: BackgroundJobs,
  private val notifier: BackupNotifier = BackupNotifier.None,
  private val clock: () -> Long = System::currentTimeMillis,
  /** How it waits between two tries. Not named `pause`: that is what the user does, and a call by that name would be [pause]. */
  private val wait: suspend (millis: Long) -> Unit = { delay(it) },
  private val steps: Steps = Steps { },
  private val log: (String, Throwable?) -> Unit = { _, _ -> },
  /** What else each run does once it has synced, as iOS's background refresh does: the widgets' shelf is written. */
  private val alongside: suspend () -> Unit = {},
) {
  private val journal = engine.journal
  private val active: Session? get() = (sessions.state.value as? SessionState.Active)?.session
  private val ready = CompletableDeferred<Unit>()
  private val turn = Mutex()

  private class Running(val execution: Execution) {
    lateinit var job: Job
    @Volatile var stopped: RunEnd? = null
  }

  private val lock = Any()
  private val executing = HashMap<RunKind, Running>()
  private val kinds = MutableStateFlow<Set<RunKind>>(emptySet())

  /** What runs now. */
  val running: StateFlow<Set<RunKind>> = kinds.asStateFlow()

  /** What was chosen, as far as it has been read: [stopped] has no time to ask. */
  @Volatile private var chosen = BackupSettings()

  @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
  fun start() {
    scope.launch {
      guarded("the start") { lookBack() }
      ready.complete(Unit)
      reconcile()
    }
    val choices = sessions.state.map { (it as? SessionState.Active)?.session }.distinctUntilChanged().flatMapLatest { session ->
      if (session == null) flowOf(null to BackupSettings()) else journal.settings(session.account).map { session to it }
    }.distinctUntilChanged()
    scope.launch {
      var before: Pair<Session?, BackupSettings>? = null
      choices.collect { now ->
        chosen = now.second
        ready.await()
        reconcile()
        val was = before
        before = now
        if (was?.first != null && was.first == now.first && !was.second.enabled && now.second.enabled) scope.launch { firstBackup() }
      }
    }
    // Every job goes with the session, so this is the last moment anything can tell of it: a sync may have met the 401 first, and
    // then no upload ends to say so.
    scope.launch {
      sessions.state.map { it is SessionState.Expired }.distinctUntilChanged().collect { if (it) notifier.onSessionEnded() }
    }
    // Begun while the app is visible, so that it is there to go on when the app is left.
    scope.launch {
      ready.await()
      combine(engine.uploading, conditions.foreground) { files, visible -> visible && files.isNotEmpty() }
        .distinctUntilChanged().collect { if (it) hold() }
    }
    scope.launch {
      ready.await()
      conditions.foreground.collect { visible ->
        if (!visible) return@collect reconcile()
        guarded("the return") { lookBack() }
        // Only an app that is seen may begin one: what no job sends any more goes on when it is left again.
        guarded("what is too large for a job") {
          val session = active ?: return@guarded
          if (chosen.enabled && !Gates.isPaused(chosen.pausedUntil, clock()) && journal.tooLargeForJobs(session.account) > 0) transfer(session)
        }
      }
    }
    scope.launch {
      ready.await()
      // What the user asks for is not lost with the process.
      journal.changes.map { manual() }.distinctUntilChanged().debounce(500.milliseconds).collect { reconcile() }
    }
    scope.launch { engine.finished.collect { result -> if (result.stop == Stop.Done) guarded("the state") { isGood() } } }
  }

  // What Android calls

  /** Called when it begins a job or the service, at once and on any thread. */
  fun started(kind: RunKind, execution: Execution) {
    val running = Running(execution)
    val job = scope.launch(start = CoroutineStart.LAZY) {
      var again = false
      try {
        ready.await()
        steps.at("$kind started")
        again = if (kind == RunKind.NewPhotos) newPhotos() else execute(kind, running)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log("$kind", e)
      } finally {
        withContext(NonCancellable) { over(kind, running, again) }
      }
    }
    running.job = job
    synchronized(lock) {
      executing.put(kind, running)
      kinds.value = executing.keys.toSet()
    }
    job.start()
  }

  private suspend fun over(kind: RunKind, running: Running, again: Boolean) {
    val current = synchronized(lock) {
      (executing[kind] === running).also {
        if (it) executing -= kind
        kinds.value = executing.keys.toSet()
      }
    }
    // Put as the last thing it does: earlier it would end itself, and what comes meanwhile is told to the next one.
    if (kind == RunKind.NewPhotos && running.stopped == null) turn.withLock { active?.let { Schedule.newPhotos(owner(it), chosen) }?.let { jobs.put(it) } }
    if (current && running.stopped == null) running.execution.finish(again)
    steps.at("$kind over")
    if (kind != RunKind.NewPhotos || running.stopped != null) reconcile(ended = kind.takeIf { running.stopped == null })
  }

  /** Android ends it. True: it should begin again when it can. Returns at once. */
  fun stopped(kind: RunKind, reason: Int?): Boolean {
    val running = synchronized(lock) { executing[kind] } ?: return false
    if (running.stopped == null) running.stopped = RunEnd(RunEnded.Stopped, reason?.toString())
    running.job.cancel()
    // A periodic one comes by itself, and the one for new photos is put again when it is over.
    return (kind == RunKind.Upload || kind == RunKind.Transfer) && active != null && chosen.enabled && !Gates.isPaused(chosen.pausedUntil, clock())
  }

  /** The phone was started, the app was updated, the clock was set: whatever is missing is put again, the alarm too. */
  suspend fun wokenUp() {
    ready.await()
    reconcile()
  }

  /** The alarm. */
  suspend fun alarm() {
    ready.await()
    active?.let { session ->
      val since = journal.goodAt(session.account) ?: armedSince(session.account)
      if (chosen.enabled && since != null && clock() - since >= STALE) notifier.onStale(since, engine.status().reason)
    }
    reconcile()
  }

  // What the user asks for

  enum class Begun {
    /** It goes on when the app is left, for hours. */
    Transfer,

    /** Android refused that: it goes on when the app is left, for a while. */
    Job,

    /** Only while the app is open. */
    Nothing,
  }

  /** Everything that waits, now. Call it while the app is visible. */
  suspend fun backUpNow(): Begun {
    val session = active ?: return Begun.Nothing
    journal.pause(session.account, null)
    engine.retryFailed()
    return transfer(session)
  }

  private suspend fun transfer(session: Session): Begun = turn.withLock {
    val settings = journal.settingsNow(session.account)
    val begun = synchronized(lock) { RunKind.Transfer in executing || RunKind.Service in executing } || conditions.foreground.value && when (jobs.transfers) {
      BackgroundJobs.Transfers.Jobs -> jobs.put(Schedule.transfer(owner(session), settings))
      BackgroundJobs.Transfers.Service -> jobs.startService()
    }
    if (begun) return Begun.Transfer
    log("a transfer was refused", null)
    val upload = JobSpec(RunKind.Upload, Schedule.transfer(owner(session), settings).network, settings.chargingOnly, true, clock(), owner = owner(session))
    val isRunning = synchronized(lock) { RunKind.Upload in executing }
    if (isRunning || jobs.put(upload)) Begun.Job else Begun.Nothing
  }

  /** Somebody who turns backup on has asked for it. Where there is little to do, a job does it quietly. */
  private suspend fun firstBackup() {
    val session = active ?: return
    val many = withTimeoutOrNull(1.minutes) { engine.status.first { (it.totals?.waiting ?: 0) >= MANY } } != null
    if (many && conditions.foreground.value && active == session && chosen.enabled) transfer(session)
  }

  suspend fun pause(until: Long?) = engine.pause(until)

  suspend fun report(): BackgroundReport {
    val account = active?.account
    return BackgroundReport(
      jobs.scheduled(), running.value, account?.let { journal.runs(it, 100) }.orEmpty(), journal.watch().interruption, account?.let { journal.goodAt(it) },
      account?.let { armedSince(it) },
    )
  }

  /** Since when backup has been on with its triggers set: not since a sign-in long before it was turned on. */
  private suspend fun armedSince(account: AccountKey): Long? =
    journal.watch().armedAt?.let { armed -> journal.onAt(account)?.let { maxOf(armed, it) } ?: armed }

  /** Emits when [report] may say something else. */
  val changes: Flow<Unit> = combine(journal.changes, running) { _, _ -> }

  /** The user has seen it. */
  suspend fun interruptionSeen() = journal.watch { it.copy(interruption = null) }

  // The jobs

  private fun owner(session: Session) = session.account.local

  /** Nothing is uploaded here: under a second, so that it is put again soon. */
  private suspend fun newPhotos(): Boolean {
    if (kinds.value.any { it != RunKind.NewPhotos }) device.refresh() else reconcile(photos = true)
    return false
  }

  /** Nobody but a run of its own puts the job while it runs. */
  private suspend fun hold() = guarded("a job") {
    turn.withLock {
      val session = active ?: return@withLock
      if (synchronized(lock) { executing.keys.any { it != RunKind.NewPhotos } }) return@withLock
      val outlook = outlook(session).let { it.copy(stop = null, waiting = maxOf(it.waiting, 1)) }
      val spec = Schedule.upload(outlook, owner(session)) ?: return@withLock
      apply(Schedule.changes(listOf(spec), jobs.scheduled().filter { it.kind == spec.kind }, emptySet(), keepTransfer = true))
    }
  }

  /** Tells Android what there should be, as everything is now. */
  private suspend fun reconcile(photos: Boolean = false, ended: RunKind? = null) = guarded("the jobs") {
    turn.withLock {
      val session = active
      val settings = session?.let { journal.settingsNow(it.account) } ?: BackupSettings()
      val running = synchronized(lock) { executing.keys.toSet() }
      // While nobody watched, photos may have been taken that nobody has looked at.
      // Android lists one that has just ended for a moment. A periodic one is there for good.
      val scheduled = jobs.scheduled().filter { it.kind != ended || ended == RunKind.Periodic || ended == RunKind.Charging }
      val unwatched = RunKind.NewPhotos !in running && scheduled.none { it.kind == RunKind.NewPhotos }
      val upload = session?.let {
        val outlook = outlook(it)
        val unseen = outlook.copy(waiting = outlook.waiting + 1, stop = null)
        if (photos || unwatched) Schedule.upload(unseen, owner(it))
        // One that waits may wait for photos that nobody has looked at: only a run of it says that there is nothing.
        else Schedule.upload(outlook, owner(it)) ?: scheduled.firstOrNull { job -> job.kind == RunKind.Upload }?.let { job -> Schedule.upload(unseen, owner(it))?.copy(at = job.at) }
      }
      val wanted = Schedule.plan(session?.let { owner(it) }, settings, upload)
      val transfers = session != null && settings.enabled && !Gates.isPaused(settings.pausedUntil, clock())
      apply(Schedule.changes(wanted, scheduled, running, transfers))
      journal.watch().let { watch -> if ((watch.armedAt != null) != (session != null)) journal.watch { it.copy(armedAt = session?.let { clock() }) } }
      jobs.alarm(session?.takeIf { settings.enabled }?.let { (journal.goodAt(it.account) ?: armedSince(it.account) ?: clock()) + STALE }?.let { maxOf(it, clock() + 1.hours.inWholeMilliseconds) })
    }
  }

  private suspend fun apply(changes: List<Schedule.Change>) {
    for (change in changes) {
      steps.at("$change: before")
      when (change) {
        is Schedule.Change.Put -> if (!jobs.put(change.spec)) log("Android refused a job: ${change.spec.kind}", null)
        is Schedule.Change.Cancel -> jobs.cancel(change.kind)
      }
      steps.at("$change: after")
    }
  }

  private suspend fun manual() = active?.let { session -> journal.manual(session.account).count { !it.failed } } ?: 0

  private suspend fun outlook(session: Session): Outlook {
    val account = session.account
    // Without a sync nobody knows, and everything may.
    val totals = engine.status().totals
    val runs = journal.runs(account, 10).filter { it.end != null && it.kind != RunKind.NewPhotos }
    val stop = engine.lastResult?.takeIf { it.first == account }?.second
    return Outlook(
      journal.settingsNow(account), stop?.stop, stop?.nextAt, totals?.waiting ?: 1, device.hashing.first().counts.let { it.waiting + it.rechecking }, totals?.confirming ?: 0, manual(),
      runs.takeWhile { it.wasFruitless }.size, conditions.network.value, clock(),
    )
  }

  /** True: again soon, by Android's own pauses. */
  private suspend fun execute(kind: RunKind, running: Running): Boolean {
    val session = active ?: return false
    val run = journal.runBegan(session.account, kind, jobs.conditions(), clock())
    var end = RunEnd(RunEnded.Failed)
    var result = RunResult(Stop.Done)
    try {
      work(kind, session) { result = result.copy(stop = it.stop, uploaded = result.uploaded + it.uploaded, failed = result.failed + it.failed, nextAt = it.nextAt) }
      end = if (active == session) RunEnd.of(result) else RunEnd(RunEnded.SignedOut)
      if (end.why == RunEnded.Done) isGood()
    } catch (e: CancellationException) {
      end = running.stopped ?: if (active == session) RunEnd(RunEnded.Failed, "cancelled") else RunEnd(RunEnded.SignedOut)
      throw e
    } catch (e: Exception) {
      end = RunEnd(RunEnded.Failed, e.javaClass.simpleName)
      throw e
    } finally {
      withContext(NonCancellable) {
        try {
          journal.runEnded(run, end, result.uploaded, result.failed, clock())
        } catch (e: JournalException) {
          log("a run's end", e)
        }
      }
    }
    return false
  }

  private suspend fun work(kind: RunKind, session: Session, took: (RunResult) -> Unit) {
    device.refresh()
    // Android keeps the network from an app that nobody sees until its job has begun, and says so a moment later.
    withTimeoutOrNull(A_MOMENT) { conditions.network.first { it != NetworkKind.None } }
    // The same of the charger, where the job asked for one.
    if ((kind == RunKind.Upload || kind == RunKind.Charging) && chosen.chargingOnly) withTimeoutOrNull(A_MOMENT) { conditions.charging.first { it } }
    if (!journal.settingsNow(session.account).enabled && manual() == 0) {
      sync.sync()
      guarded("what else a run does") { alongside() }
      withTimeoutOrNull(HASH_ONLY) { hashed() }
      return
    }
    val syncedAt = sync.status.value.completedAt
    if (syncedAt == null || clock() - syncedAt >= FRESH || clock() < syncedAt) sync.sync()
    guarded("what else a run does") { alongside() }
    val reason = if (kind == RunKind.Transfer || kind == RunKind.Service) RunReason.Transfer else RunReason.Job
    if (reason == RunReason.Job) return upload(reason, session, took)
    coroutineScope {
      // What it holds the uploader with from now on costs none of a job's minutes.
      val takesOver = launch {
        engine.heldFor.first { RunReason.Transfer in it }
        giveWay()
        // Nobody begins a service again whose process has ended: a job does, unless it is put off in time.
        while (kind == RunKind.Service) {
          turn.withLock { rescue(session)?.let { jobs.put(it) } }
          delay(RESCUE / 2)
        }
      }
      upload(reason, session, took)
      takesOver.cancelAndJoin()
      if (kind == RunKind.Service && synchronized(lock) { RunKind.Upload !in executing }) jobs.cancel(RunKind.Upload)
    }
  }

  private suspend fun rescue(session: Session): JobSpec? =
    Schedule.upload(outlook(session).let { it.copy(stop = null, waiting = maxOf(it.waiting, 1)) }, owner(session))?.copy(at = clock() + RESCUE)

  private fun giveWay() {
    val job = synchronized(lock) { executing[RunKind.Upload] } ?: return
    job.stopped = RunEnd(RunEnded.Done, "a transfer took over")
    job.job.cancel()
    jobs.cancel(RunKind.Upload)
  }

  private suspend fun upload(reason: RunReason, session: Session, took: (RunResult) -> Unit) {
    var patience = if (reason == RunReason.Transfer) PATIENCE.size else 0
    var retries = RETRIES
    while (active == session) {
      // Before the plan is read: what is hashed while it is read is in none of them.
      val hashed = device.hashing.first().counts.hashed
      val result = engine.run(reason)
      took(result)
      val retryIn = result.nextAt?.let { it - clock() }
      val why = (result.stop as? Stop.Blocked)?.reason
      if (result.uploaded > 0) {
        if (reason == RunReason.Transfer) patience = PATIENCE.size
        retries = RETRIES
      }
      when {
        result.stop == Stop.Done && moreHashed(hashed) -> Unit
        // One long run instead of two: Android counts them.
        result.stop == Stop.Done && retryIn != null && retryIn <= SOON && retries-- > 0 -> wait(retryIn.coerceAtLeast(1_000))
        why in TRANSIENT && patience > 0 -> wait(PATIENCE[PATIENCE.size - patience--])
        else -> return
      }
    }
  }

  /** What cannot be read is no reason to wait for. */
  private suspend fun hashed() = device.hashing.first { status -> status.phase !in HASHING || status.counts.let { it.waiting + it.rechecking } == 0 }

  /** Waits while checksums are made. True: there are more of them than [before]. */
  private suspend fun moreHashed(before: Int): Boolean {
    while (true) {
      val now = device.hashing.first()
      if (now.counts.hashed != before) return true
      if (now.phase !in HASHING || now.counts.let { it.waiting + it.rechecking } == 0) return false
      // It begins a moment after the scan has found something.
      val changed = withTimeoutOrNull(NOTHING_HASHED) { device.hashing.first { it.counts.hashed != before || it.phase !in HASHING } }
      if (changed == null && device.hashing.first().phase != HashPhase.Running) return false
    }
  }

  /** All that is selected is backed up, as far as a complete sync can tell. */
  private suspend fun isGood() {
    val session = active ?: return
    val status = engine.status()
    val totals = status.totals ?: return
    // A photo the hasher gave up on is tried again only much later: until then it is not backed up, and so not good.
    if (!chosen.enabled || status.checkedAt == null || status.onlyPicked || totals.waiting + totals.confirming + totals.unreadable > 0) return
    val before = journal.goodAt(session.account)
    // Not at every photo: it is written to disk.
    if (before == null || clock() - before >= GOOD_EVERY || clock() < before) journal.good(session.account, clock())
  }

  // After a pause

  /** Called when the process is new, and when the app is opened: what ended meanwhile, and whether all triggers were gone. */
  private suspend fun lookBack() = turn.withLock {
    val watch = journal.watch()
    val exits = jobs.exits()
    val newest = exits.firstOrNull { it.at > watch.lookedAt }
    // None of this process has begun yet, whatever the clock says.
    if (!ready.isCompleted) journal.runsDied(Long.MAX_VALUE, newest?.at, newest?.let { "${it.why}: ${it.detail}".take(200) })
    val lastRun = active?.let { journal.runs(it.account, 1).firstOrNull() }?.let { it.endedAt ?: it.beganAt }
    val interruption = interruption(watch, jobs.scheduled().any { it.kind == RunKind.Periodic || it.kind == RunKind.Charging }, exits, lastRun)
    if (interruption != null) log("backup could not run since ${interruption.at}: ${interruption.by}", null)
    if (interruption != null || newest != null) {
      journal.watch { it.copy(lookedAt = maxOf(it.lookedAt, newest?.at ?: 0), interruption = interruption ?: it.interruption, armedAt = if (interruption != null) null else it.armedAt) }
    }
  }

  private suspend fun guarded(what: String, block: suspend () -> Unit) {
    try {
      block()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      log(what, e)
    }
  }

  private companion object {
    /** Backup off: how long checksums are made without a screen. */
    val HASH_ONLY = 6.minutes
    val FRESH = 15.minutes.inWholeMilliseconds
    val SOON = 1.minutes.inWholeMilliseconds
    val STALE = 72.hours.inWholeMilliseconds
    val GOOD_EVERY = 1.minutes.inWholeMilliseconds

    /** So many photos make a backup a large one. */
    const val MANY = 20
    const val RETRIES = 5
    val RESCUE = 10.minutes.inWholeMilliseconds
    val A_MOMENT = 3.seconds
    val NOTHING_HASHED = 2.seconds
    val PATIENCE = listOf(5_000L, 15_000, 30_000, 60_000, 120_000)
    val TRANSIENT = setOf(GlobalReason.ServerUnreachable, GlobalReason.ServerTrouble, GlobalReason.Checking)
    val HASHING = setOf(HashPhase.Running, HashPhase.UpToDate)
  }
}
