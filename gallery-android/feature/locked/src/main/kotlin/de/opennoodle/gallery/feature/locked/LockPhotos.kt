package de.opennoodle.gallery.feature.locked

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.LockQuestion
import de.opennoodle.gallery.core.api.Locking
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Moves photos into the locked folder: of a selection, or the one the viewer shows. Asks first where that is called for. */
@Stable
class LockPhotos internal constructor(
  private val mutations: AssetMutationsPort,
  private val scope: CoroutineScope,
  private val say: suspend (MutationResult) -> Unit,
) {
  internal class Asked(val locking: Locking, val onBegin: (Locking) -> Unit, val onEnd: (MutationResult) -> Unit)

  internal var asked by mutableStateOf<Asked?>(null)
    private set

  /**
   * What `eligibility` says of `AssetAction.Lock`. [onBegin] comes when it is certain, so that a selection can be told that its photos
   * leave; [onEnd] with what the server did.
   */
  fun start(eligible: Eligibility.Enabled, onBegin: (Locking) -> Unit = {}, onEnd: (MutationResult) -> Unit = {}) {
    val locking = Locking.of(eligible) ?: return
    val next = Asked(locking, onBegin, onEnd)
    if (locking.question == null) perform(next) else asked = next
  }

  internal fun answer(yes: Boolean) {
    val known = asked ?: return
    asked = null
    if (yes) perform(known)
  }

  private fun perform(what: Asked) {
    what.onBegin(what.locking)
    val change = mutations.start(what.locking.mutation)
    scope.launch {
      val result = change.await()
      what.onEnd(result)
      say(result)
    }
  }
}

/** With its question and what it says afterwards, in [messages]. Locking cannot be taken back here: that takes the PIN. */
@Composable
fun rememberLockPhotos(mutations: AssetMutationsPort, messages: SnackbarHostState): LockPhotos {
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val lock = remember(mutations, messages, strings) {
    LockPhotos(mutations, scope) { result ->
      if (result.done.isNotEmpty()) messages.showSnackbar(strings.get(S.move_to_lock_folder_action_prompt, "count" to result.done.size))
      if (result.failed.isNotEmpty()) messages.showSnackbar(strings.get(S.locked_folder_action_failed, "count" to result.failed.size))
    }
  }
  lock.asked?.let { asked ->
    val copies = (asked.locking.mutation as? de.opennoodle.gallery.core.api.Mutation.Lock)?.deviceCopies?.size ?: 0
    Confirm(
      tr(S.move_to_locked_folder),
      when (asked.locking.question) {
        LockQuestion.DeviceCopiesGo -> tr(S.delete_dialog_alert_local)
        else -> tr(S.locked_folder_device_copy_stays, "count" to copies)
      },
      tr(S.confirm), { lock.answer(true) }, { lock.answer(false) },
    )
  }
  return lock
}
