package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.collections.SpacePersonProfile
import de.opennoodle.gallery.core.rest.collections.SpacePersonRule
import de.opennoodle.gallery.core.rest.collections.SpacePersonRules
import de.opennoodle.gallery.core.rest.model.SpacePersonMode
import de.opennoodle.gallery.core.rest.model.SpacePersonState
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.DangerButton
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

private enum class RuleAction { Save, Resume, Delete }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonRuleSheet(
  space: Space, calls: SpacePersonRules, pictures: CollectionPictures, recognition: Boolean, onChanged: () -> Unit, onDismiss: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var rule by remember { mutableStateOf<SpacePersonRule?>(null) }
  var picked by remember(recognition) { mutableStateOf<SpacePersonProfile?>(null) }
  var editing by remember(recognition) { mutableStateOf(false) }
  var includeExisting by remember(picked) { mutableStateOf(false) }
  var confirmation by remember(recognition) { mutableStateOf<RuleAction?>(null) }
  var busy by remember { mutableStateOf(false) }
  var failure by remember { mutableStateOf<AppError?>(null) }

  fun reset() {
    picked = null
    editing = false
    confirmation = null
  }

  fun request(change: Boolean = true, perform: suspend () -> SpacePersonRule) {
    if (busy) return
    busy = true
    failure = null
    scope.launch {
      try {
        rule = perform()
        reset()
        if (change) onChanged()
      } catch (error: AppException) {
        rule = null
        reset()
        failure = error.error
      } finally {
        busy = false
      }
    }
  }

  fun refresh() = request(change = false) { calls.get(space.id) }
  LaunchedEffect(calls, space.id) { refresh() }

  val current = rule
  val choosing = recognition && current != null && (editing || current.profile == null)
  val person = picked
  val picking = choosing && person == null
  Sheet(
    tr(if (picking) S.select_person else S.space_auto_add), { if (!busy) onDismiss() },
    state = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !busy }),
  ) {
    when {
      failure != null -> {
        Text(tr(if (failure is AppError.Validation) S.space_auto_add_stale else S.scaffold_body_error_occurred))
        SecondButton(tr(S.retry), ::refresh)
      }
      current == null -> CircularProgressIndicator()
      picking -> {
        if (current.state == SpacePersonState.NeedsSelection) Text(tr(S.space_auto_add_missing))
        RulePeople(space.id, calls, pictures) { picked = it }
        if (editing) QuietButton(tr(S.cancel), "rule-cancel") { reset() }
        else if (current.revision != null) {
          DangerButton(tr(S.space_auto_add_delete), { confirmation = RuleAction.Delete }, enabled = !busy)
        }
      }
      else -> Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(14.dp)) {
        if (!recognition) Text(tr(S.space_auto_add_disabled))
        if (choosing && person != null) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            RulePerson(person, pictures, Modifier.weight(1f))
            QuietButton(tr(S.change), "rule-change", enabled = !busy) { picked = null }
          }
          if (current.supportsIncludeExisting) {
            Text(tr(S.space_auto_add_hint), style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
              for (all in listOf(false, true)) {
                ScopeOption(all, all == includeExisting, !busy) { includeExisting = all }
              }
            }
          } else Text(tr(S.space_auto_add_new_hint))
          MainButton(tr(if (current.state == SpacePersonState.Active) S.save else S.enable), { confirmation = RuleAction.Save }, busy = busy)
          if (editing) QuietButton(tr(S.cancel), "rule-cancel", enabled = !busy) { reset() }
        } else {
          val revision = current.revision ?: return@Column
          val profile = current.profile
          if (profile != null) {
            RulePerson(profile, pictures)
            Text(tr(if (current.state == SpacePersonState.Paused) S.paused else S.enabled))
            if (current.mode == SpacePersonMode.Review) Text(tr(S.space_auto_add_review))
            if (current.existingRemaining > 0) {
              Text(tr(S.space_auto_add_remaining, "count" to current.existingRemaining))
              SecondButton(tr(S.refresh), ::refresh, enabled = !busy)
            } else if (recognition) {
              SecondButton(tr(S.edit), { editing = true; picked = profile }, enabled = !busy)
            }
          }
          if (current.state == SpacePersonState.Active) {
            SecondButton(tr(S.pause), { request { calls.pause(space.id, revision) } }, enabled = !busy)
          } else if (recognition && current.state == SpacePersonState.Paused && profile != null) {
            MainButton(tr(S.resume), {
              if (current.mode == SpacePersonMode.Automatic) confirmation = RuleAction.Resume
              else request { calls.resume(space.id, current) }
            }, enabled = !busy)
          }
          DangerButton(tr(S.space_auto_add_delete), { confirmation = RuleAction.Delete }, enabled = !busy)
          Text(tr(S.space_auto_add_pause_hint), style = MaterialTheme.typography.bodySmall)
        }
      }
    }
  }

  val action = confirmation
  if (current != null && action != null) {
    val deleting = action == RuleAction.Delete
    Confirm(
      tr(if (deleting) S.space_auto_add_delete else S.space_auto_add_automatic),
      if (deleting) tr(S.space_auto_add_pause_hint) else tr(S.space_auto_add_warning, "name" to space.name),
      tr(S.confirm), {
        confirmation = null
        when (action) {
          RuleAction.Delete -> current.revision?.let { revision -> request { calls.delete(space.id, revision) } }
          RuleAction.Resume -> if (recognition) request { calls.resume(space.id, current) }
          RuleAction.Save -> if (recognition && person != null) {
            val all = includeExisting
            request { calls.save(space.id, current, person.personGroupId, all) }
          }
        }
      }, { confirmation = null }, danger = deleting,
    )
  }
}

@Composable
private fun ScopeOption(all: Boolean, selected: Boolean, enabled: Boolean, choose: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick = choose).padding(vertical = 10.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    RadioButton(selected, onClick = null, enabled = enabled)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(tr(if (all) S.space_auto_add_all else S.space_auto_add_new), style = MaterialTheme.typography.titleMedium)
      Text(
        tr(if (all) S.space_auto_add_all_hint else S.space_auto_add_new_hint),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
