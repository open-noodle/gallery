package de.opennoodle.gallery.feature.actions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.ShareQuality
import androidx.compose.material3.ExperimentalMaterial3Api
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What is asked before an action, and the wait while photos are got ready for another app. A question that was open when the process
 * ended is asked again of what is selected then.
 */
@Composable
fun ActionQuestions(actions: SelectionActions) {
  val asked by actions.asked.collectAsStateWithLifecycle()
  val offered by actions.offered.collectAsStateWithLifecycle()
  val sharing by actions.sharing.collectAsStateWithLifecycle()
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  var restoring by remember { mutableStateOf(open != null) }
  LaunchedEffect(offered, restoring) {
    if (!restoring || offered == null) return@LaunchedEffect
    when (open) {
      QUALITY -> actions.runChoosing(AssetAction.Share)
      DELETE -> actions.run(AssetAction.Delete)
      REMOVE -> actions.run(AssetAction.RemoveDeviceCopy)
    }
    restoring = false
  }
  LaunchedEffect(asked, restoring) {
    if (!restoring) open = when (asked) {
      is Question.Quality -> QUALITY
      is Question.Trash, is Question.DeleteForever, is Question.DeleteFromDevice -> DELETE
      is Question.RemoveDeviceCopies -> REMOVE
      null -> null
    }
  }

  when (val question = asked) {
    is Question.Trash -> Confirm(
      tr(S.control_bottom_app_bar_trash_from_immich),
      listOfNotNull(
        tr(S.actions_trash_text, "count" to question.count),
        question.copiesStay.takeIf { it > 0 }?.let { tr(S.actions_device_copies_stay, "count" to it) },
        question.copiesGo.takeIf { it > 0 }?.let { tr(S.actions_device_copies_go, "count" to it) },
      ).joinToString(" "),
      tr(S.trash), { actions.answer(yes = true) }, { actions.answer(yes = false) }, danger = true,
    )
    is Question.DeleteForever -> Confirm(
      tr(S.delete_dialog_title),
      listOfNotNull(
        tr(S.actions_delete_forever_text, "count" to question.count),
        question.copiesStay.takeIf { it > 0 }?.let { tr(S.actions_device_copies_stay, "count" to it) },
        question.copiesGo.takeIf { it > 0 }?.let { tr(S.actions_device_copies_go, "count" to it) },
      ).joinToString(" "),
      tr(S.delete_permanently), { actions.answer(yes = true) }, { actions.answer(yes = false) }, danger = true,
    )
    is Question.DeleteFromDevice -> Confirm(
      tr(S.control_bottom_app_bar_delete_from_local), tr(if (question.ofOthers) S.actions_delete_device_others_text else S.actions_delete_device_text, "count" to question.count),
      tr(S.delete), { actions.answer(yes = true) }, { actions.answer(yes = false) }, danger = true,
    )
    is Question.RemoveDeviceCopies -> Confirm(
      tr(S.control_bottom_app_bar_delete_from_local), tr(S.actions_remove_copies_text),
      tr(S.delete), { actions.answer(yes = true) }, { actions.answer(yes = false) }, danger = true,
    )
    is Question.Quality -> Quality(question.choices, { actions.answer(yes = true, it) }) { actions.answer(yes = false) }
    null -> Unit
  }
  sharing?.let { Preparing(it.fraction, actions::cancelShare) }
}

private const val QUALITY = "quality"
private const val DELETE = "delete"
private const val REMOVE = "remove"

/** Choosing from a list: a sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Quality(choices: List<ShareQuality>, onChoose: (ShareQuality) -> Unit, onDismiss: () -> Unit) {
  val original = tr(S.share_original)
  val preview = tr(S.share_preview)
  ChoiceSheet(
    tr(S.select_quality), choices, { if (it == ShareQuality.Original) original else preview }, onChoose, onDismiss, Modifier.testTag("quality"),
    tag = { "$it" }, icon = { if (it == ShareQuality.Original) ActionIcons.Original else ActionIcons.Preview },
  )
}

/** What is being made ready to share, and the way out of it. Going away calls it off. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Preparing(fraction: Float?, onCancel: () -> Unit) {
  Sheet(tr(S.share_dialog_preparing), onCancel, Modifier.testTag("preparing")) {
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
      if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
      else {
        LinearProgressIndicator({ fraction.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
        Text("${(fraction.coerceIn(0f, 1f) * 100).toInt()}%", Modifier.padding(top = 8.dp))
      }
    }
    QuietButton(tr(S.cancel), "cancel", Modifier.align(Alignment.End), onClick = onCancel)
  }
}

/** What is said after an action, in [host]; an undo where it can be. */
@Composable
fun ActionMessages(actions: SelectionActions, host: SnackbarHostState) {
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  LaunchedEffect(actions, strings) {
    actions.messages.collect { message ->
      val failed = message is ActionMessage.NotChanged || message is ActionMessage.ShareFailed || message == ActionMessage.Offline ||
        message is ActionMessage.Downloaded && message.result.failed > 0
      haptics.play(if (failed) Haptic.Reject else Haptic.Confirm)
      val undo = (message as? ActionMessage.Changed)?.undo
      // Each is said whole; a new one does not wait for the last to go.
      host.currentSnackbarData?.dismiss()
      launchSay(host, strings.say(message), undo?.let { strings.get(S.undo) }, failed) { undo?.let(actions::undo) }
    }
  }
}

private fun CoroutineScope.launchSay(host: SnackbarHostState, text: String, action: String?, long: Boolean, onAction: () -> Unit) {
  launch {
    val answer = host.showSnackbar(text, action, duration = if (action != null || long) SnackbarDuration.Long else SnackbarDuration.Short)
    if (answer == SnackbarResult.ActionPerformed) onAction()
  }
}
