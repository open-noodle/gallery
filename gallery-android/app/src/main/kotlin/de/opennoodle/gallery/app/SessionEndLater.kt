package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One end hook for what is made after the sessions are: their hooks are fixed when they are restored. What joins clears memory and
 * what the next user could be shown, so it runs at every end; at the start that finishes an ended one, nothing has joined yet and
 * nothing of the kind is held either. Every part runs even when one fails, and the first failure is the hook's.
 */
class SessionEndLater : SessionEndHook {
  private val parts = CopyOnWriteArrayList<suspend () -> Unit>()

  operator fun plusAssign(part: suspend () -> Unit) {
    parts += part
  }

  override suspend fun onEnd(account: AccountKey, reason: SessionEnd) {
    var failure: Throwable? = null
    for (part in parts) {
      try {
        part()
      } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        if (failure == null) failure = e
      }
    }
    failure?.let { throw it }
  }
}
