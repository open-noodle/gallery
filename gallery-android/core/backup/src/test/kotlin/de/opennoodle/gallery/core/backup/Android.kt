package de.opennoodle.gallery.core.backup

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Android's job scheduler with its habits as they were measured (specs/research/2026-12-01-native-android-background-spike.md):
 * putting a job that runs ends it and tells the app so; a job runs when its constraints hold, and ends when they do not; a reboot
 * keeps what is persisted, a force stop keeps nothing, "Stop" in the Task Manager ends the process and the transfer without a
 * word; a transfer begins only while the app is visible. Outlives the processes of the app.
 */
class Android(private val clock: () -> Long) : BackgroundJobs {
  class Job(val spec: JobSpec) {
    @Volatile var photos = false
    @Volatile var isRunning = false

    /** It has said so, and is listed until Android has come to it. */
    @Volatile var isOver = false

    /** Not before half of its period is over, as it is asked for. */
    @Volatile var isDue = spec.periodMillis == null

    /** Android's own pause after a run that asks for another. */
    @Volatile var notBefore = 0L
  }

  var sdk = 36
  @Volatile var visible = false
  @Volatile var network = NetworkKind.Unmetered
  @Volatile var charging = false
  @Volatile var batteryLow = false
  val jobs = ConcurrentHashMap<RunKind, Job>()
  val puts = CopyOnWriteArrayList<JobSpec>()
  val begun = CopyOnWriteArrayList<RunKind>()
  val exits = CopyOnWriteArrayList<Exit>()
  @Volatile var alarmAt: Long? = null
  @Volatile var refuseTransfers = false
  @Volatile var refuseAll = false

  /** What is there in the process that runs now. */
  @Volatile var app: BackgroundBackup? = null

  override val transfers get() = if (sdk >= 34) BackgroundJobs.Transfers.Jobs else BackgroundJobs.Transfers.Service

  override fun scheduled() = jobs.values.map { ScheduledJob(it.spec.kind, it.spec.terms, it.spec.at) }

  override fun put(spec: JobSpec): Boolean {
    if (refuseAll) return false
    if (spec.kind == RunKind.Transfer && (!visible || refuseTransfers)) return false
    val before = jobs.put(spec.kind, Job(spec))
    puts += spec
    if (before?.isRunning == true) app?.stopped(spec.kind, CANCELLED_BY_APP)
    return true
  }

  override fun cancel(kind: RunKind) {
    val job = jobs.remove(kind) ?: return
    if (job.isRunning) app?.stopped(kind, CANCELLED_BY_APP)
  }

  @Volatile var service = false

  override fun startService(): Boolean {
    if (!visible || refuseTransfers || sdk >= 34) return false
    service = true
    begun += RunKind.Service
    app!!.started(RunKind.Service) { service = false }
    return true
  }

  override fun alarm(at: Long?) {
    alarmAt = at
  }

  override fun conditions() = "$network"

  override fun exits(): List<Exit> = exits.sortedByDescending { it.at }

  private fun holds(spec: JobSpec) = when (spec.network) {
    NetworkNeed.None -> true
    NetworkNeed.Any -> network != NetworkKind.None
    NetworkNeed.Unmetered -> network == NetworkKind.Unmetered
  } && (!spec.charging || charging) && (!spec.batteryNotLow || !batteryLow)

  private fun canBegin(job: Job): Boolean {
    val now = clock()
    val spec = job.spec
    return !job.isRunning && !job.isOver && holds(spec) && now >= spec.at && now >= job.notBefore && (spec.photos == null || job.photos) &&
      job.isDue
  }

  /** Those that have ended are gone now. */
  fun sweep() {
    for ((kind, job) in jobs) if (job.isOver) jobs.remove(kind, job)
  }

  /** Begins what can begin, and ends what may not go on. */
  fun tick() {
    val app = app ?: return
    sweep()
    for ((kind, job) in jobs) {
      if (job.isRunning && !holds(job.spec)) stop(kind, if (job.spec.network != NetworkNeed.None) CONNECTIVITY else 6)
      else if (canBegin(job)) {
        job.isRunning = true
        job.isDue = job.spec.periodMillis == null
        job.photos = false
        begun += kind
        app.started(kind) { again ->
          job.isRunning = false
          // Over for good, unless it was put again meanwhile.
          if (again) job.notBefore = clock() + 30_000 else if (job.spec.periodMillis == null) job.isOver = true
        }
      }
    }
  }

  fun stop(kind: RunKind, reason: Int) {
    val job = jobs[kind] ?: return
    if (!job.isRunning) return
    job.isRunning = false
    val again = app?.stopped(kind, reason) == true
    if (again) job.notBefore = clock() + 30_000 else if (job.spec.periodMillis == null) jobs.remove(kind, job)
  }

  fun photo() {
    jobs[RunKind.NewPhotos]?.photos = true
  }

  /** Hours pass: periodic ones are due again. */
  fun period() {
    jobs.values.forEach { it.isDue = true }
  }

  /** The process ends; Android begins what ran anew. */
  fun killed() {
    app = null
    service = false
    jobs.values.removeIf { it.isOver }
    for (job in jobs.values) if (job.isRunning) {
      job.isRunning = false
      job.isDue = true
      if (job.spec.photos != null) job.photos = true
    }
  }

  fun reboot() {
    killed()
    visible = false
    jobs.values.removeIf { !it.spec.persisted }
    alarmAt = null
  }

  fun taskManager() {
    killed()
    visible = false
    jobs -= RunKind.Transfer
    exits += Exit(clock(), ExitReason.TaskManager, "[STOP APP] fully stop")
  }

  fun forceStop() {
    killed()
    visible = false
    jobs.clear()
    alarmAt = null
    exits += Exit(clock(), ExitReason.ForceStop, "stop de.opennoodle.gallery due to from pid 1")
  }

  companion object {
    const val CANCELLED_BY_APP = 1
    const val TIMEOUT = 3
    const val CONNECTIVITY = 7
    const val QUOTA = 10
  }
}
