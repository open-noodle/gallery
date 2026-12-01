package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.api.UnfinishedEnd
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Signed out, active, expired. A session ends in a fixed order: the state changes, so no late result is committed; its
 * work is cancelled and joined; then the hooks wipe. Transitions run in [parent], not in the caller, because the caller is
 * often work of the session that is ending.
 */
class SessionManager private constructor(
  parent: CoroutineScope,
  private val store: SessionStore,
  private val hooks: List<SessionEndHook>,
  private val onHookFailure: (Throwable) -> Unit,
  private var stored: StoredSession,
) : SessionPort {
  private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext.job))
  private val transitions = Mutex()

  /** The session work runs in, and its parent job. Replaced as one, so [run] needs no lock. */
  private class Live(val session: Session, val job: Job)

  @Volatile private var live: Live? = (stored.state as? SessionState.Active)?.let { newLive(it.session) }

  /** The current session with its secret, replaced as one. */
  internal class Current(val session: Session, val secret: SessionSecret)

  @Volatile internal var active: Current? = currentOf(stored)
    private set
  private val current = MutableStateFlow(stored.state)

  /** The current session's; null while nobody is signed in. Not in the port: no screen sees a token. */
  val secret: SessionSecret? get() = active?.secret

  override val state: StateFlow<SessionState> = current.asStateFlow()

  override suspend fun signIn(account: AccountKey, secret: SessionSecret): Session = transition {
    if (!finishEnd()) throw IllegalStateException("the previous account is not cleared yet")
    when (val now = current.value) {
      is SessionState.Active ->
        if (now.session.account == account) stopWork() else end(now.session.account, SessionEnd.Replaced, SessionState.SignedOut)
      is SessionState.Expired ->
        if (now.account != account) end(now.account, SessionEnd.Replaced, SessionState.SignedOut)
      SessionState.SignedOut -> Unit
    }
    if (stored.unfinished != null) throw IllegalStateException("the previous account is not cleared yet")
    val session = Session(account, stored.lastGeneration + 1)
    live = newLive(session)
    try {
      save(StoredSession(SessionState.Active(session), session.generation, secret = secret))
    } catch (e: Throwable) {
      // A session that is gone after the next start must not look like one now.
      withContext(NonCancellable) {
        try {
          save(StoredSession(lastGeneration = session.generation))
        } catch (undo: Exception) {
          e.addSuppressed(undo)
        }
        stopWork()
      }
      throw e
    }
    session
  }

  /** Does nothing, and is false, once [session] is not the current one. */
  suspend fun update(session: Session, change: (SessionSecret) -> SessionSecret): Boolean = transition {
    val secret = stored.secret
    if (!isCurrent(session) || secret == null) return@transition false
    save(stored.copy(secret = change(secret)))
    true
  }

  override suspend fun signOut(): Unit = transition {
    when (val now = current.value) {
      is SessionState.Active -> end(now.session.account, SessionEnd.SignedOut, SessionState.SignedOut)
      is SessionState.Expired -> end(now.account, SessionEnd.SignedOut, SessionState.SignedOut)
      SessionState.SignedOut -> Unit
    }
  }

  override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) {
    if (!fromVerifiedServer) return
    transition {
      if (isCurrent(session)) end(session.account, SessionEnd.Expired, SessionState.Expired(session.account))
    }
  }

  override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
    val live = this.live
    if (live?.session != session || !isCurrent(session)) return Outcome.Dropped
    val task = CoroutineScope(scope.coroutineContext + live.job).async {
      val result = work()
      ensureActive()
      if (!isCurrent(session)) return@async Outcome.Dropped
      withContext(NonCancellable) { commit(result) }
      Outcome.Committed
    }
    return try {
      task.await()
    } catch (e: Throwable) {
      if (e is CancellationException) {
        task.cancel()
        currentCoroutineContext().ensureActive()
      }
      if (isCurrent(session)) throw e
      Outcome.Dropped
    }
  }

  private fun isCurrent(session: Session) = current.value == SessionState.Active(session)

  private suspend fun <T> transition(block: suspend () -> T): T = scope.async { transitions.withLock { block() } }.await()

  private fun newLive(session: Session) = Live(session, SupervisorJob(scope.coroutineContext.job))

  private suspend fun stopWork() {
    live?.job?.cancelAndJoin()
  }

  private suspend fun end(account: AccountKey, reason: SessionEnd, next: SessionState) {
    // Saved before anything is wiped: if the process dies now, the next start finishes it.
    // If it cannot be saved the work still stops, and the next sign-in finishes the rest.
    try {
      save(stored.copy(state = next, unfinished = UnfinishedEnd(account, reason), secret = null))
    } finally {
      stopWork()
    }
    finishEnd()
  }

  /** False when a hook failed. It is retried at the next sign-in or start, and no one signs in before it worked. */
  private suspend fun finishEnd(): Boolean {
    val end = stored.unfinished ?: return true
    val failures = hooks.mapNotNull { hook ->
      try {
        hook.onEnd(end.account, end.reason)
        null
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        e
      }
    }
    failures.forEach(onHookFailure)
    if (failures.isEmpty()) save(stored.copy(unfinished = null))
    return failures.isEmpty()
  }

  private fun currentOf(stored: StoredSession): Current? {
    val session = (stored.state as? SessionState.Active)?.session
    val secret = stored.secret
    return if (session != null && secret != null) Current(session, secret) else null
  }

  private suspend fun save(next: StoredSession) {
    stored = next
    active = currentOf(next)
    current.value = next.state
    store.save(next)
  }

  companion object {
    /** Reads the stored session and finishes an end that a process death interrupted. */
    suspend fun restore(
      scope: CoroutineScope,
      store: SessionStore,
      hooks: List<SessionEndHook>,
      onHookFailure: (Throwable) -> Unit,
    ): SessionManager =
      SessionManager(scope, store, hooks, onHookFailure, store.load()).also { manager -> manager.transition { manager.finishEnd() } }
  }
}
