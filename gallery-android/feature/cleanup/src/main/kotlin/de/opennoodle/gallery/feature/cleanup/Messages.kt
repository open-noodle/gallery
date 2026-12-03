package de.opennoodle.gallery.feature.cleanup

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import de.opennoodle.gallery.core.rest.cleanup.Applied
import de.opennoodle.gallery.core.rest.cleanup.ApplyResult
import de.opennoodle.gallery.core.rest.cleanup.ApplyStatus
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.TrashCheck
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CompletableDeferred

/** What the hub says was applied, said once on whichever page shows it, with the trash's undo where there is one. */
@Composable
fun AppliedMessages(hub: CleanupHub, host: SnackbarHostState) {
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  LaunchedEffect(hub, strings) {
    hub.applied.collect { applied ->
      if (applied == null) return@collect
      hub.applied.value = null
      haptics.play(if (applied.result.isApplied) Haptic.Confirm else Haptic.Reject)
      val answer = host.showSnackbar(saidOf(strings, applied), applied.takeIf { it.result.undoable }?.let { strings.get(S.undo) }, duration = SnackbarDuration.Long)
      if (answer == SnackbarResult.ActionPerformed) applied.undo()
    }
  }
}

/** "Saved · 8 moved to trash · pick up at photo 17 any time", or what went wrong. */
internal fun saidOf(strings: Strings, applied: Applied): String {
  val result = applied.result
  val trashed = result.trashed.size
  val parts = mutableListOf<String>()
  when (result.status) {
    ApplyStatus.Failed -> parts += if (result.stepsDone > 0) strings.get(S.cleanup_apply_partly_failed, "count" to result.applied.size) else strings.get(S.cleanup_apply_failed)
    ApplyStatus.LookupFailed -> parts += strings.get(S.cleanup_trash_check_failed)
    ApplyStatus.Cancelled -> Unit
    ApplyStatus.Applied -> parts += when {
      applied.queue == CleanupQueue.Duplicates && trashed > 0 -> strings.get(S.cleanup_duplicates_trashed_toast, "count" to trashed)
      applied.resumeAt != null && trashed > 0 && result.undoable -> strings.get(S.cleanup_saved_toast_trashed, "count" to trashed, "position" to (applied.resumeAt ?: 0))
      applied.resumeAt != null && trashed > 0 -> strings.get(S.cleanup_saved_toast_deleted, "count" to trashed, "position" to (applied.resumeAt ?: 0))
      applied.resumeAt != null -> strings.get(S.cleanup_saved_toast, "position" to (applied.resumeAt ?: 0))
      trashed > 0 -> strings.get(S.cleanup_marked_moved, "count" to trashed)
      else -> strings.get(S.saved)
    }
  }
  if (result.skipped.isNotEmpty()) parts += strings.get(S.cleanup_skipped_count, "count" to result.skipped.size)
  return parts.joinToString(" · ")
}

/** Asked once a commit holds trash that needs confirming: a shared space, an external library, or a trash that is off. */
@Stable
class TrashQuestion {
  var asked by mutableStateOf<Pair<TrashCheck, CompletableDeferred<Boolean>>?>(null)
    private set

  suspend fun ask(check: TrashCheck): Boolean {
    val answer = CompletableDeferred<Boolean>()
    asked = check to answer
    return try {
      answer.await()
    } finally {
      asked = null
    }
  }
}

/** The web's `confirmCleanupTrash` sentences, and that the phone's copies stay. */
@Composable
internal fun TrashConfirm(question: TrashQuestion) {
  val (check, answer) = question.asked ?: return
  val permanent = !check.trashEnabled
  val external = if (check.external > 0) listOf(tr(S.cleanup_external_library_warning, "count" to check.external)) else emptyList()
  val text = if (permanent) {
    listOfNotNull(
      tr(S.cleanup_permanent_delete_prompt, "count" to check.trashCount),
      if (check.inSpaces > 0) tr(S.cleanup_permanent_delete_space_warning, "count" to check.inSpaces) else null,
    ) + external
  } else {
    listOfNotNull(if (check.inSpaces > 0) tr(S.cleanup_space_warning, "count" to check.inSpaces) else null) + external
  }
  AlertDialog(
    onDismissRequest = { answer.complete(false) },
    modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("trash-confirm"),
    title = if (permanent) ({ Text(tr(S.permanently_delete)) }) else null,
    text = { Text((text + tr(S.cleanup_phone_copies_stay)).joinToString(" ")) },
    confirmButton = {
      TextButton({ answer.complete(true) }, Modifier.testTag("confirm")) {
        Text(tr(if (permanent) S.permanently_delete else S.trash), color = MaterialTheme.colorScheme.error)
      }
    },
    dismissButton = { TextButton({ answer.complete(false) }, Modifier.testTag("cancel")) { Text(tr(S.cancel)) } },
  )
}

/** Leaving with marks: Apply (and stop), Discard marks, Keep going. */
@Composable
internal fun CloseGuard(pending: Int, rewind: Boolean, onApply: () -> Unit, onDiscard: () -> Unit, onStay: () -> Unit) {
  AlertDialog(
    onDismissRequest = onStay,
    modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("close-guard"),
    title = { Text(tr(S.cleanup_close_title, "count" to pending)) },
    text = { Text(tr(S.cleanup_close_body)) },
    confirmButton = { TextButton(onApply, Modifier.testTag("close-apply")) { Text(tr(if (rewind) S.cleanup_close_apply else S.cleanup_finish_apply)) } },
    dismissButton = {
      androidx.compose.foundation.layout.Row {
        TextButton(onDiscard, Modifier.testTag("close-discard")) { Text(tr(S.cleanup_close_discard), color = MaterialTheme.colorScheme.error) }
        TextButton(onStay, Modifier.testTag("close-stay")) { Text(tr(S.cleanup_finish_keep_going)) }
      }
    },
  )
}

internal fun ApplyResult.leaves(): Boolean = status == ApplyStatus.Applied
