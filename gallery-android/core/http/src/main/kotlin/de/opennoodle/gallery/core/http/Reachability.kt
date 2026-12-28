package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.ServerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Whether the server answers, learned from every request and from probes. After one failure requests fail at once; a probe
 * tries again while a screen is up, and at once when the network changes or a screen comes up. A VPN that passes traffic again
 * after a while is no network change, so the pauses stay short for the first minutes and grow only then.
 *
 * [probe] is true when the server itself answered, null when there is none to ask.
 */
class Reachability(
  private val scope: CoroutineScope,
  private val foreground: StateFlow<Boolean>,
  private val now: () -> Long,
  /** An upload fills the line, so a slow probe says nothing. */
  private val busy: () -> Boolean = { false },
  private val waits: ServerWaits = ServerWaits(),
  /** What a probe asks, such as the address: an answer about another than the one asked now says nothing of it. */
  private val target: () -> Any? = { null },
  private val probe: suspend () -> Boolean?,
) {
  private val current = MutableStateFlow(ServerState.Unknown)
  val state: StateFlow<ServerState> = current.asStateFlow()

  private val epoch = MutableStateFlow(0)
  @Volatile private var failedAt = 0L
  private var running: Probe? = null

  private class Probe(val target: Any?, val result: CompletableDeferred<Boolean> = CompletableDeferred())

  init {
    scope.launch { foreground.collectLatest { if (it) check() } }
    scope.launch {
      combine(current, foreground, epoch) { state, up, epoch -> if (up && state == ServerState.Unreachable) epoch else null }
        .distinctUntilChanged()
        .collectLatest { due ->
          if (due == null) return@collectLatest
          val since = now()
          var pause = FIRST_PAUSE
          while (true) {
            delay(pause)
            if (check()) break
            pause = minOf(pause * 2, if (now() - since < SHORT_PAUSES_FOR) SHORT_PAUSE else LONGEST_PAUSE)
          }
        }
    }
  }

  /** In the background nothing probes, so a job may try again once the failure is a while ago. */
  fun mayTry(): Boolean =
    current.value != ServerState.Unreachable || (!foreground.value && now() - failedAt >= RETRY_IN_BACKGROUND)

  fun answered() {
    current.value = ServerState.Reachable
  }

  fun failed() {
    failedAt = now()
    current.value = ServerState.Unreachable
  }

  /** Nothing is known about the new network. A screen finds out at once, and the pauses start over. */
  fun networkChanged() {
    if (foreground.value) {
      epoch.value++
      scope.launch { check() }
    } else {
      current.value = ServerState.Unknown
    }
  }

  /** Another server, or none. */
  fun forget() {
    current.value = ServerState.Unknown
  }

  /** Asks now. Callers at the same time share one probe, unless it asks about another target than this one. */
  suspend fun check(): Boolean {
    val about = target()
    val (probing, mine) = synchronized(this) {
      running?.takeIf { it.target == about }?.let { it to false } ?: Probe(about).let { running = it; it to true }
    }
    val result = probing.result
    if (mine) {
      // Not in the caller: a screen that closes must not end the probe others wait for.
      scope.launch {
        var silent = false
        val answer = try {
          withTimeout(waits.probe) { probe() }
        } catch (_: TimeoutCancellationException) {
          silent = true
          false
        } catch (_: Exception) {
          false
        }
        synchronized(this@Reachability) { if (running === probing) running = null }
        val inconclusive = silent && busy() && current.value != ServerState.Unreachable
        // Moved meanwhile: what the probe found is about where the app no longer is.
        if (target() == about) {
          if (answer == true) answered() else if (answer == false && !inconclusive) failed()
        }
        result.complete(answer == true || inconclusive)
      }
    }
    return result.await()
  }

  /** A request without an answer is doubted after [ServerWaits.patience]: either the server still answers a probe, or [giveUp] runs. */
  fun watch(giveUp: () -> Unit): Job = scope.launch {
    delay(waits.patience)
    while (check()) delay(waits.doubtAgain)
    giveUp()
  }

  companion object {
    /** Together at most 5 s before a screen in front knows it is offline. */
    const val PATIENCE = 1_500L
    const val PROBE_TIMEOUT = 3_000L
    const val DOUBT_AGAIN = 5_000L
    const val FIRST_PAUSE = 1_000L
    const val SHORT_PAUSE = 5_000L
    const val SHORT_PAUSES_FOR = 120_000L
    const val LONGEST_PAUSE = 60_000L
    const val RETRY_IN_BACKGROUND = 30_000L
  }
}
