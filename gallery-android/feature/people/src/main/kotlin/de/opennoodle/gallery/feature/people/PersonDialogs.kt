package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** What was open when the process ended is open again. */
internal val PersonRefSaver = Saver<PersonRef?, String>(
  save = { ref -> ref?.let(::key).orEmpty() },
  restore = { text ->
    val parts = text.split(' ')
    RemoteId.parse(parts[0])?.let { PersonRef(it, parts.getOrNull(1)?.let(RemoteId::parse)) }
  },
)

/** One thing that is saved: busy while it is, and what came of it when it was not. */
private class Saving(private val onDone: () -> Unit, private val haptics: Haptics) {
  var isBusy by mutableStateOf(false)
    private set
  var error by mutableStateOf<AppError?>(null)
    private set

  suspend fun run(save: suspend () -> AppError?) {
    if (isBusy) return
    isBusy = true
    error = null
    error = save()
    isBusy = false
    if (error == null) onDone() else haptics.play(Haptic.Reject)
  }
}

@Composable
private fun rememberSaving(onDone: () -> Unit): Saving {
  val haptics = LocalHaptics.current
  return remember(haptics) { Saving(onDone, haptics) }
}

/** An empty name takes it away. [save] returns null when it was done. */
@Composable
internal fun NameDialog(name: String, save: suspend (String) -> AppError?, onClose: () -> Unit) {
  var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
  val saving = rememberSaving(onClose)
  val scope = rememberCoroutineScope()
  val focus = remember { FocusRequester() }
  val done: () -> Unit = {
    if (text.text.trim() == name.trim()) onClose() else scope.launch { saving.run { save(text.text.trim()) } }
  }
  LaunchedEffect(Unit) { focus.requestFocus() }
  AlertDialog(
    onClose,
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = { Text(if (name.isBlank()) tr(S.add_a_name) else tr(S.edit_name)) },
    text = {
      Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
          text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("person-name-field"), enabled = !saving.isBusy, label = { Text(tr(S.name)) },
          singleLine = true, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
          keyboardActions = KeyboardActions { done() },
        )
        saving.error?.let { Problem(failure(it, S.errors_unable_to_save_name)) }
      }
    },
    confirmButton = { TextButton(done, Modifier.testTag("save"), enabled = !saving.isBusy) { Text(tr(S.save)) } },
    dismissButton = { TextButton(onClose, Modifier.testTag("cancel")) { Text(tr(S.cancel)) } },
  )
}

/** A day that has been. Without one before, thirty years ago, as in Flutter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BirthdayDialog(day: LocalDate?, save: suspend (LocalDate) -> AppError?, onClose: () -> Unit, today: LocalDate = LocalDate.now()) {
  val saving = rememberSaving(onClose)
  val scope = rememberCoroutineScope()
  val start = day ?: LocalDate.of(today.year - 30, 1, 1)
  // The calendar does not fit a low window; typing does.
  val density = LocalDensity.current
  val isLow = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < LOW_WINDOW || density.fontScale > 1.5f
  val state = rememberDatePickerState(
    millis(start), yearRange = FIRST_YEAR..today.year, initialDisplayMode = if (isLow) DisplayMode.Input else DisplayMode.Picker,
    selectableDates = object : SelectableDates {
      override fun isSelectableDate(utcTimeMillis: Long) = dayOf(utcTimeMillis) <= today
      override fun isSelectableYear(year: Int) = year <= today.year
    },
  )
  val chosen = state.selectedDateMillis?.let(::dayOf)
  DatePickerDialog(
    onClose,
    confirmButton = {
      TextButton(
        { chosen?.let { scope.launch { saving.run { save(it) } } } }, Modifier.testTag("save"), enabled = chosen != null && !saving.isBusy,
      ) { Text(tr(S.save)) }
    },
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    dismissButton = { TextButton(onClose, Modifier.testTag("cancel")) { Text(tr(S.cancel)) } },
  ) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
      saving.error?.let { Problem(failure(it, S.errors_unable_to_save_date_of_birth), Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp)) }
      val title = if (day == null) tr(S.add_birthday) else tr(S.edit_birthday)
      DatePicker(state, Modifier.testTag("birthday"), title = { Text(title, Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) })
    }
  }
}

private fun millis(day: LocalDate) = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
private const val FIRST_YEAR = 1800
private val LOW_WINDOW = 560.dp

/** What can be done with somebody. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OptionsSheet(hasBirthday: Boolean, isOnline: Boolean, onName: () -> Unit, onBirthday: () -> Unit, onClose: () -> Unit) {
  ModalBottomSheet(
    onClose, Modifier.semantics { testTagsAsResourceId = true }, rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
  ) { OptionsContent(hasBirthday, isOnline, onName, onBirthday) }
}

@Composable
internal fun OptionsContent(hasBirthday: Boolean, isOnline: Boolean, onName: () -> Unit, onBirthday: () -> Unit) {
  Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp).testTag("person-options")) {
    Option(PeopleIcons.Edit, tr(S.edit_name), "option-name", isOnline, onName)
    Option(PeopleIcons.Cake, if (hasBirthday) tr(S.edit_birthday) else tr(S.add_birthday), "option-birthday", isOnline, onBirthday)
  }
}

@Composable
private fun Option(icon: ImageVector, label: String, tag: String, isOnline: Boolean, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val ink = if (isOnline) colors.onSurface else colors.onSurface.copy(alpha = .38f)
  Row(
    Modifier.fillMaxWidth().testTag(tag).clickable(isOnline, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = ink)
    Column {
      Text(label, color = ink, style = MaterialTheme.typography.titleMedium)
      if (!isOnline) Text(tr(S.offline), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}
