package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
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
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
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
internal class Saving(private val onDone: () -> Unit, private val haptics: Haptics) {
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
internal fun rememberSaving(onDone: () -> Unit): Saving {
  val haptics = LocalHaptics.current
  return remember(haptics) { Saving(onDone, haptics) }
}

/** An empty name takes it away. [save] returns null when it was done. */
@OptIn(ExperimentalMaterial3Api::class)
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
  Sheet(if (name.isBlank()) tr(S.add_a_name) else tr(S.edit_name), onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    OutlinedTextField(
      text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("person-name-field"), enabled = !saving.isBusy, label = { Text(tr(S.name)) },
      singleLine = true, keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
      keyboardActions = KeyboardActions { done() },
    )
    saving.error?.let { Problem(failure(it, S.errors_unable_to_save_name)) }
    Column {
      MainButton(tr(S.save), done, Modifier.testTag("save"), busy = saving.isBusy)
      QuietButton(tr(S.cancel), "cancel", Modifier.fillMaxWidth(), onClick = onClose)
    }
  }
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
      QuietButton(tr(S.save), "save", enabled = chosen != null && !saving.isBusy) { chosen?.let { scope.launch { saving.run { save(it) } } } }
    },
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    dismissButton = { QuietButton(tr(S.cancel), "cancel", onClick = onClose) },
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
internal fun OptionsSheet(title: String, hasBirthday: Boolean, isOnline: Boolean, onName: () -> Unit, onBirthday: () -> Unit, onClose: () -> Unit, onPicture: (() -> Unit)? = null) {
  Sheet(title, onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { OptionsContent(hasBirthday, isOnline, onName, onBirthday, onPicture) }
}

@Composable
internal fun OptionsContent(hasBirthday: Boolean, isOnline: Boolean, onName: () -> Unit, onBirthday: () -> Unit, onPicture: (() -> Unit)? = null) {
  val offline = if (isOnline) null else tr(S.offline)
  Group(Modifier.verticalScroll(rememberScrollState()).testTag("person-options")) {
    ActionRow(PeopleIcons.Edit, tr(S.edit_name), "option-name", sub = offline, enabled = isOnline, onClick = onName)
    ActionRow(PeopleIcons.Cake, if (hasBirthday) tr(S.edit_birthday) else tr(S.add_birthday), "option-birthday", sub = offline, enabled = isOnline, onClick = onBirthday)
    if (onPicture != null) ActionRow(Icons.Person, tr(S.select_featured_photo), "option-picture", sub = offline, enabled = isOnline, onClick = onPicture)
  }
}
