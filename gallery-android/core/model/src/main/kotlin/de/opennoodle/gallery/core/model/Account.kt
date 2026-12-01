package de.opennoodle.gallery.core.model

import kotlinx.serialization.Serializable

/**
 * What remote tables, the journal, caches, jobs and album choices belong to. [local] is generated at the first sign-in
 * of this user, because servers expose no id of their own and a server's address changes with endpoint switching.
 */
@Serializable
data class AccountKey(val userId: RemoteId, val local: String)

/** One sign-in. [generation] only ever grows, across process restarts too. */
@Serializable
data class Session(val account: AccountKey, val generation: Long)

@Serializable
sealed interface SessionState {
  @Serializable
  data object SignedOut : SessionState

  @Serializable
  data class Active(val session: Session) : SessionState

  /** The server confirmed that the session is over. Backup stays on for [account] and resumes at its next sign-in. */
  @Serializable
  data class Expired(val account: AccountKey) : SessionState
}
