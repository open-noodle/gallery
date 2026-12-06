package de.opennoodle.gallery.feature.locked

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.DeviceDeletionSwitch
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.LockQuestion
import de.opennoodle.gallery.core.api.Locking
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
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
  internal class Asked(val locking: Locking, val onBegin: (Locking) -> Unit, val onEnd: (MutationResult) -> Unit, val onDeclined: () -> Unit)

  internal var asked by mutableStateOf<Asked?>(null)
    private set

  /**
   * What `eligibility` says of `AssetAction.Lock`. [onBegin] comes when it is certain, so that a selection can be told that its photos
   * leave; [onEnd] with what the server did; [onDeclined] when the question was answered no, and nothing happens.
   */
  fun start(eligible: Eligibility.Enabled, onBegin: (Locking) -> Unit = {}, onDeclined: () -> Unit = {}, onEnd: (MutationResult) -> Unit = {}) {
    // The phone's copies go into the locked folder too, where the switch lets them (16d).
    val locking = Locking.of(eligible, DeviceDeletionSwitch.isOn) ?: return
    val next = Asked(locking, onBegin, onEnd, onDeclined)
    if (locking.question == null) perform(next) else asked = next
  }

  internal fun answer(yes: Boolean) {
    val known = asked ?: return
    asked = null
    if (yes) perform(known) else known.onDeclined()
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

/** What is said after locking: how many went, and how many did not. */
fun lockedTexts(result: MutationResult, strings: Strings): List<String> = listOfNotNull(
  result.done.size.takeIf { it > 0 }?.let { strings.get(S.move_to_lock_folder_action_prompt, "count" to it) },
  result.failed.size.takeIf { it > 0 }?.let { strings.get(S.locked_folder_action_failed, "count" to it) },
)

/** With its question and what it says afterwards, in [messages]. Locking cannot be taken back here: that takes the PIN. */
@Composable
fun rememberLockPhotos(mutations: AssetMutationsPort, messages: SnackbarHostState): LockPhotos =
  rememberLockPhotos(
    mutations,
    remember(messages) {
      val say: suspend (MutationResult, Strings) -> Unit = { result, strings -> for (text in lockedTexts(result, strings)) messages.showSnackbar(text) }
      say
    },
  )

/** The same, where [say] tells what came of it (the viewer, with its own messages). */
@Composable
fun rememberLockPhotos(mutations: AssetMutationsPort, say: suspend (MutationResult, Strings) -> Unit): LockPhotos {
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val saying by rememberUpdatedState(say)
  val lock = remember(mutations, strings) { LockPhotos(mutations, scope) { result -> saying(result, strings) } }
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
