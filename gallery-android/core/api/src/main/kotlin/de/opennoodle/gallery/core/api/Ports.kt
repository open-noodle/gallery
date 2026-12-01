package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.flow.StateFlow

// The six ports of spec 4.1 and 4.10: operations and results, no rows, no SQL, no screen state. Each slice adds the
// operations it needs to the port it needs them on.

interface SessionPort {
  val state: StateFlow<SessionState>

  suspend fun signIn(account: AccountKey): Session

  /** Returns when the session's work has ended and every [SessionEndHook] has run. */
  suspend fun signOut()

  /**
   * The server answered 401 to a request of [session]. Does nothing unless [session] is the current one and the answer
   * came from a host already verified as this account's server: another machine at the local address proves nothing.
   */
  suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean)

  /**
   * Runs [work] as part of [session] and hands its result to [commit], which never starts once the session is over and
   * always finishes before sign-out wipes anything.
   */
  suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome
}

enum class Outcome { Committed, Dropped }

enum class SessionEnd { SignedOut, Expired, Replaced }

/** Clears one thing that belongs to [account] (tables, token, widget credentials) after its work has stopped. */
fun interface SessionEndHook {
  suspend fun onEnd(account: AccountKey, reason: SessionEnd)
}

/** Remembers the session across process death. */
interface SessionStore {
  suspend fun load(): StoredSession

  suspend fun save(stored: StoredSession)
}

/**
 * [lastGeneration] outlives the session, so a generation is never handed out twice. [unfinished] is a session whose hooks
 * have not all run; the process may have died between them.
 */
data class StoredSession(
  val state: SessionState = SessionState.SignedOut,
  val lastGeneration: Long = 0,
  val unfinished: UnfinishedEnd? = null,
)

data class UnfinishedEnd(val account: AccountKey, val reason: SessionEnd)

/** Scopes, snapshots, details in batches. Slice 13. */
interface TimelinePort

/** Favorite, archive, trash and the rest. Slice 16. */
interface AssetMutationsPort

/** Albums, spaces, people. Slice 17. */
interface CollectionsPort

/** Device albums, rows and hashes. Slice 7. */
interface DeviceCatalogPort

/** Slice 6. */
interface SyncStatusPort
