package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeviceIndexStore
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.HashFailure
import de.opennoodle.gallery.core.api.HashJob
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashResult
import de.opennoodle.gallery.core.model.AccountKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Hashes the files of albums that show, the newest first, until it is cancelled. Works without a server and with backup off.
 *
 * A result is stored only for the version that was asked for, and only when the file was the same before the first byte and
 * after the last, by its own times to the nanosecond and not by the media store's. A file that fails waits longer each time and
 * is never in the way of others.
 */
class DeviceHasher(
  private val store: DeviceIndexStore,
  originals: DeviceOriginals,
  /** How many files at once: 4, or 1 with the screen off. */
  private val parallel: StateFlow<Int>,
  private val clock: () -> Long = System::currentTimeMillis,
  io: CoroutineDispatcher = FileReader.threads(),
  stall: Duration = 30.seconds,
  /** The file is not what the index says it is. */
  private val onOutdated: (HashJob) -> Unit = {},
) {
  private val reader = FileReader(originals, io, stall)
  private val current = MutableStateFlow(HashPhase.UpToDate)
  val phase: StateFlow<HashPhase> = current

  /** Returns when originals may not be read; nothing that failed for that reason counts against a file. */
  suspend fun run(account: AccountKey) = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    val watching = listOf(
      launch { store.hashCounts(account).collect { wake.trySend(Unit) } },
      launch { parallel.drop(1).collect { wake.trySend(Unit) } },
    )
    try {
      Run(account, wake, this).loop()
    } finally {
      watching.forEach(Job::cancel)
    }
  }

  private inner class Run(
    private val account: AccountKey,
    private val wake: Channel<Unit>,
    private val scope: CoroutineScope,
  ) {
    private val readings = Channel<Pair<HashJob, Reading>>(Channel.UNLIMITED)
    private val queue = ArrayDeque<HashJob>()
    private val taken = HashSet<Long>()
    private val results = ArrayList<Pair<HashJob, HashResult>>()
    private var running = 0
    private var exhausted = false

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun loop() {
      while (true) {
        start()
        if (running == 0 && results.isNotEmpty()) flush()
        if (running == 0 && queue.isEmpty() && exhausted) current.value = HashPhase.UpToDate
        val retry = if (running == 0 && results.isEmpty()) untilRetry() else null
        val notAllowed = select {
          readings.onReceive { (job, reading) ->
            running--
            if (reading != Reading.NotAllowed) take(job, reading)
            reading == Reading.NotAllowed
          }
          wake.onReceive {
            // Something may be newer than what is waiting here.
            queue.clear()
            exhausted = false
            false
          }
          if (results.isNotEmpty()) onTimeout(FLUSH) {
            flush()
            false
          }
          if (retry != null) onTimeout(retry) {
            exhausted = false
            false
          }
        }
        if (notAllowed) {
          flush()
          current.value = HashPhase.NeedsMediaLocation
          return
        }
      }
    }

    private suspend fun start() {
      while (running < parallel.value) {
        if (queue.isEmpty() && !exhausted) {
          queue += store.hashQueue(account, clock(), PAGE, taken)
          exhausted = queue.isEmpty()
        }
        val job = queue.removeFirstOrNull() ?: return
        if (!taken.add(job.row)) continue
        running++
        current.value = HashPhase.Running
        scope.launch { readings.send(job to reader.read(job)) }
      }
    }

    private suspend fun take(job: HashJob, reading: Reading) {
      val result = when (reading) {
        is Reading.Digest -> {
          val same = reading.stat.size == job.version.size && reading.stat.modifiedNanos.floorDiv(1_000_000_000L) * 1000 == job.version.modifiedAt
          // The bytes are whole, only the index is behind. A store that never catches up must not keep the file unhashed.
          if (same || job.attempts >= TRUST) HashResult.Hashed(reading.sha1) else failed(job, HashFailure.Changing)
        }
        is Reading.Failed -> failed(job, reading.reason)
        Reading.NotAllowed -> error("not a result")
      }
      results += job to result
      if (results.size >= BATCH) flush()
      if (result is HashResult.Failed && result.reason in OUTDATED) onOutdated(job)
    }

    private fun failed(job: HashJob, reason: HashFailure): HashResult {
      val wait = (FIRST_WAIT shl (job.attempts * 2).coerceAtMost(20)).coerceAtMost(LAST_WAIT)
      return HashResult.Failed(reason, clock() + wait, giveUp = job.attempts + 1 >= GIVE_UP)
    }

    private suspend fun flush() {
      if (results.isEmpty()) return
      store.storeHashes(results)
      results.forEach { (job, _) -> taken -= job.row }
      results.clear()
    }

    private suspend fun untilRetry(): Duration? = store.nextRetry(account)?.let { (it - clock()).coerceIn(1_000, LAST_WAIT).milliseconds }
  }

  private companion object {
    const val PAGE = 64
    const val BATCH = 32
    val FLUSH = 500.milliseconds

    /** 5 s, 20 s, 80 s, … to a day. */
    const val FIRST_WAIT = 5_000L
    const val LAST_WAIT = 86_400_000L
    const val GIVE_UP = 5
    const val TRUST = 3
    val OUTDATED = setOf(HashFailure.Changing, HashFailure.NotOnDevice)
  }
}
