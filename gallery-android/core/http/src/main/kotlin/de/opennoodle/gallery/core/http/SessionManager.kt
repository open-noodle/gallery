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
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/**
 * Signed out, active, expired. A session ends in a fixed order: the state changes, so no late result is committed; its
 * work is cancelled and joined; then the hooks wipe. Transitions run in [parent], not in the caller, because the caller is
 * often work of the session that is ending.
 */
class SessionManager private constructor(
  parent: CoroutineScope,
  private val store: SessionStore,
  private val hooks: List<SessionEndHook>,
  private val onFailure: (Throwable) -> Unit,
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

  /** Grows with every sign-in. */
  val generation: Long get() = stored.lastGeneration

  override suspend fun signIn(account: AccountKey, secret: SessionSecret): Session = signIn(account, secret, after = null)

  /** With [after], only if nobody signed in since that [generation]. */
  suspend fun signIn(account: AccountKey, secret: SessionSecret, after: Long?): Session {
    val step = AtomicReference(Step.Pending)
    var signedIn: Session? = null
    var waited = false
    try {
      return scope.async {
        transitions.withLock {
          check(after == null || after == stored.lastGeneration) { "someone signed in meanwhile" }
          waited = accountOf(current.value) == account
          activate(account, secret, step).also { signedIn = it }
        }
      }.await()
    } catch (e: CancellationException) {
      // A caller that was cancelled never learns of the session, so there is none.
      if (!step.compareAndSet(Step.Pending, Step.Cancelled)) {
        withContext(NonCancellable) {
          transition {
            // An account that was there before waits for its next sign-in, as it did.
            val (reason, state) = if (waited) SessionEnd.Expired to SessionState.Expired(account) else SessionEnd.SignedOut to SessionState.SignedOut
            signedIn?.let { if (isCurrent(it)) end(it.account, reason, state) }
          }
        }
      }
      throw e
    }
  }

  private fun accountOf(state: SessionState): AccountKey? = when (state) {
    is SessionState.Active -> state.session.account
    is SessionState.Expired -> state.account
    SessionState.SignedOut -> null
  }

  private enum class Step { Pending, Cancelled, Active }

  private suspend fun activate(account: AccountKey, secret: SessionSecret, step: AtomicReference<Step>): Session {
    if (step.get() == Step.Cancelled) throw CancellationException("cancelled")
    check(finishEnd()) { "the previous account is not cleared yet" }
    when (val now = current.value) {
      is SessionState.Active ->
        if (now.session.account == account) stopWork() else end(now.session.account, SessionEnd.Replaced, SessionState.SignedOut)
      is SessionState.Expired ->
        if (now.account != account) end(now.account, SessionEnd.Replaced, SessionState.SignedOut)
      SessionState.SignedOut -> Unit
    }
    check(stored.unfinished == null) { "the previous account is not cleared yet" }
    val before = stored
    val session = Session(account, stored.lastGeneration + 1)
    val next = StoredSession(SessionState.Active(session), session.generation, secret = secret)
    try {
      // On disk first: a session that is gone after the next start must not look like one now.
      store.save(next)
      if (!step.compareAndSet(Step.Pending, Step.Active)) throw CancellationException("cancelled")
    } catch (e: Throwable) {
      withContext(NonCancellable) { forget(before, session, e) }
      throw e
    }
    live = newLive(session)
    set(next)
    return session
  }

  /** The account that was there is left for its next sign-in, and for whoever signs in instead to clear. */
  private suspend fun forget(before: StoredSession, session: Session, cause: Throwable) {
    val account = accountOf(before.state)
    val none = when {
      account == null -> StoredSession(lastGeneration = session.generation)
      before.state is SessionState.Expired -> before.copy(lastGeneration = session.generation)
      else -> StoredSession(SessionState.Expired(account), session.generation, UnfinishedEnd(account, SessionEnd.Expired))
    }
    set(none)
    stopWork()
    try {
      store.save(none)
    } catch (e: Exception) {
      cause.addSuppressed(e)
      try {
        store.destroySecret(none.unfinished?.reason ?: if (account == null) SessionEnd.SignedOut else SessionEnd.Expired)
      } catch (undone: Exception) {
        cause.addSuppressed(undone)
      }
    }
    finishEnd()
  }

  /**
   * Does nothing, and is false, once [session] is not the current one or when the disk is full. A key store that fails ends
   * the session, as it would at the next start.
   */
  suspend fun update(session: Session, change: (SessionSecret) -> SessionSecret): Boolean = transition {
    val secret = stored.secret
    if (!isCurrent(session) || secret == null) return@transition false
    val next = stored.copy(secret = change(secret))
    try {
      store.save(next)
      set(next)
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      onFailure(e)
      false
    } catch (e: Exception) {
      onFailure(e)
      end(session.account, SessionEnd.Expired, SessionState.Expired(session.account))
      false
    }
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
      // Signing in again to the same account stops the work while this session is still the current one.
      if (isCurrent(session) && live.job.isActive) throw e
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
    val before = stored
    val ended = stored.copy(state = next, unfinished = UnfinishedEnd(account, reason), secret = null)
    // From here on nothing is committed.
    set(ended)
    try {
      // Saved before anything is wiped: if the process dies now, the next start finishes it.
      store.save(ended)
    } catch (e: Exception) {
      onFailure(e)
      try {
        store.destroySecret(reason)
      } catch (undone: Exception) {
        set(before)
        throw IllegalStateException("the token can neither be removed nor destroyed", undone)
      }
    }
    stopWork()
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
    failures.forEach(onFailure)
    if (failures.isNotEmpty()) return false
    val done = stored.copy(unfinished = null)
    set(done)
    try {
      store.save(done)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // The hooks run once more at the next start.
      onFailure(e)
    }
    return true
  }

  private fun currentOf(stored: StoredSession): Current? {
    val session = (stored.state as? SessionState.Active)?.session
    val secret = stored.secret
    return if (session != null && secret != null) Current(session, secret) else null
  }

  private fun set(next: StoredSession) {
    stored = next
    active = currentOf(next)
    current.value = next.state
  }

  companion object {
    /** Reads the stored session and finishes an end that a process death interrupted. */
    suspend fun restore(
      scope: CoroutineScope,
      store: SessionStore,
      hooks: List<SessionEndHook>,
      onFailure: (Throwable) -> Unit,
    ): SessionManager =
      SessionManager(scope, store, hooks, onFailure, whole(store.load())).also { manager -> manager.transition { manager.finishEnd() } }

    /** A session without a secret that nobody explains was signed out, or the process died on the way. */
    private fun whole(stored: StoredSession): StoredSession {
      val account = (stored.state as? SessionState.Active)?.session?.account
      if (account == null || stored.secret != null) return stored
      return stored.copy(state = SessionState.SignedOut, unfinished = UnfinishedEnd(account, SessionEnd.SignedOut))
    }
  }
}
