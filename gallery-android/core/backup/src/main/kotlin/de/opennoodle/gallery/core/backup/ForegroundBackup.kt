package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Runs the uploader while the app is in front: at once, whenever there is something new to do, and when a failure may be tried again. */
class ForegroundBackup(
  private val scope: CoroutineScope,
  private val engine: BackupEngine,
  private val sessions: SessionPort,
  private val facts: BackupFacts,
  private val foreground: StateFlow<Boolean>,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  fun start() {
    scope.launch {
      combine(sessions.state.map { (it as? SessionState.Active)?.session }, foreground) { session, up -> session.takeIf { up } }
        .distinctUntilChanged().collectLatest { if (it != null) keepRunning(it) }
    }
  }

  @OptIn(FlowPreview::class)
  private suspend fun keepRunning(session: Session) = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    // What is in the way of uploads goes, or the user asks for something: worth a try whatever went wrong before.
    val news = Channel<Unit>(Channel.CONFLATED)
    launch {
      var before: List<Any?>? = null
      combine(engine.gates.facts, engine.journal.changes, engine.retries) { facts, _, retries ->
        // What the uploader itself finds out is no news to it.
        val gate = facts.copy(serverTrouble = false, quotaFull = false, journalWritable = true)
        fun reasons(of: GateFacts) = DeviceFileType.entries.flatMap { type -> UploadKind.entries.map { globalReason(of, it, type) } }
        // A server in trouble is seldom one that always answers: that it does again is worth a try, but not at once.
        val chosen = reasons(gate.copy(link = null)) + engine.journal.manual(session.account).filterNot { it.failed }.map { it.id } + retries
        chosen to reasons(gate)
      }.distinctUntilChanged().collect { (chosen, _) ->
        (if (before == null || before == chosen) wake else news).trySend(Unit)
        before = chosen
      }
    }
    launch { facts.changes.debounce(QUIET).map { engine.outlook(session) }.distinctUntilChanged().collect { wake.trySend(Unit) } }
    var pause = FIRST_PAUSE
    while (true) {
      val failed = try {
        val result = engine.run(RunReason.App)
        val trouble = result.stop == Stop.SessionOver || (result.stop as? Stop.Blocked)?.reason in TROUBLE
        if (!trouble) pause = FIRST_PAUSE
        if (trouble) idle(news, null, pause) else idle(news, wake, result.nextAt?.let { (it - clock()).milliseconds })
        trouble
      } catch (_: CancellationException) {
        // The uploader's own end is none of this one's.
        currentCoroutineContext().ensureActive()
        idle(news, null, pause)
        true
      } catch (_: Exception) {
        // The engine has it in its log.
        idle(news, null, pause)
        true
      }
      if (failed) pause = minOf(pause * 2, LONGEST_PAUSE)
    }
  }

  /** What happened while it ran counts. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private suspend fun idle(news: Channel<Unit>, wake: Channel<Unit>?, atMost: Duration?) = select {
    news.onReceive { }
    wake?.onReceive { }
    onTimeout((atMost ?: LONGEST_PAUSE).coerceIn(1.seconds, LONGEST_PAUSE)) { }
  }

  private companion object {
    val QUIET = 500.milliseconds
    val FIRST_PAUSE = 15.seconds
    val LONGEST_PAUSE = 10.minutes

    /** Only trying tells whether they are over. */
    val TROUBLE = setOf(GlobalReason.ServerTrouble, GlobalReason.DeviceFull)
  }
}
