package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.MergeRefusal
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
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

  /** [isDone]: whether it is closed, where nothing failed. */
  suspend fun run(isDone: () -> Boolean = { true }, save: suspend () -> AppError?) {
    if (isBusy) return
    isBusy = true
    error = null
    error = save()
    isBusy = false
    if (error != null) haptics.play(Haptic.Reject) else if (isDone()) onDone()
  }
}

@Composable
private fun rememberSaving(onDone: () -> Unit): Saving {
  val haptics = LocalHaptics.current
  return remember(haptics) { Saving(onDone, haptics) }
}

/** Giving somebody a name, or finding that they are somebody who has it already. */
interface PersonNaming {
  /** Null when it was done. */
  suspend fun name(person: PersonRef, name: String): AppError?

  /** Whom the name already belongs to. */
  suspend fun namesake(person: PersonRef, name: String): Person? = null

  /** [into] stays. */
  suspend fun merge(person: PersonRef, into: PersonRef, isConfirmed: Boolean): CollectionResult = CollectionResult(AppError.Unsupported)
}

/** An empty name takes it away. A name somebody has already asks first whether they are the same person. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NameDialog(person: Person, faces: FacePictures, naming: PersonNaming, isOnline: Boolean, onClose: () -> Unit) {
  val name = person.name
  var text by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
  var namesake by remember { mutableStateOf<Person?>(null) }
  val saving = rememberSaving(onClose)
  val scope = rememberCoroutineScope()
  val done: () -> Unit = {
    if (text.text.trim() == name.trim()) onClose() else scope.launch {
      saving.run({ namesake == null }) {
        namesake = naming.namesake(person.ref, text.text.trim())
        if (namesake == null) naming.name(person.ref, text.text.trim()) else null
      }
    }
  }
  val other = namesake
  val title = if (other != null) "${tr(S.merge_people)} - ${other.name}" else if (name.isBlank()) tr(S.add_a_name) else tr(S.edit_name)
  Sheet(title, onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    if (other != null) return@Sheet SamePerson(person, other, faces, isOnline, saving, { naming.name(person.ref, text.text.trim()) }) { naming.merge(person.ref, other.ref, it) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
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

/**
 * "No" and closing the sheet are different answers, as on the web: with "no" the name is somebody else's and is saved, closing saves
 * nothing.
 */
@Composable
private fun SamePerson(
  person: Person, other: Person, faces: FacePictures, isOnline: Boolean, saving: Saving, rename: suspend () -> AppError?, merge: suspend (Boolean) -> CollectionResult,
) {
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  var refusal by remember { mutableStateOf<MergeRefusal?>(null) }
  var what by remember { mutableStateOf(S.cannot_merge_people) }
  val yes: (Boolean) -> Unit = { isConfirmed ->
    what = S.cannot_merge_people
    refusal = null
    scope.launch {
      saving.run({ refusal == null }) {
        merge(isConfirmed).also { refusal = it.refusal }.error
      }
      if (refusal != null && refusal != MergeRefusal.NeedsConfirmation) haptics.play(Haptic.Reject)
    }
  }
  val no: () -> Unit = {
    what = S.errors_unable_to_save_name
    refusal = null
    scope.launch { saving.run { rename() } }
  }
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("same-person"), Arrangement.spacedBy(16.dp)) {
    // Who is who is said by the title and the question.
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
      Face(person, 96.dp, faces, isOnline = isOnline)
      Icon(PeopleIcons.Merge, null, Modifier.size(40.dp).rotate(90f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Face(other, 96.dp, faces, isOnline = isOnline)
    }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
      Text(tr(S.are_these_the_same_person), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
      Text(tr(S.they_will_be_merged_together), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
    saving.error?.let { Problem(failure(it, what)) }
    refusal?.let(::words)?.let { Problem(tr(it)) }
    Column {
      MainButton(tr(S.yes), { yes(false) }, Modifier.testTag("same-person-yes"), busy = saving.isBusy)
      QuietButton(tr(S.no), "same-person-no", Modifier.fillMaxWidth(), enabled = !saving.isBusy, onClick = no)
    }
  }
  if (refusal == MergeRefusal.NeedsConfirmation) Confirm(
    tr(S.merge_people_across_owners), tr(S.merge_people_across_owners_confirmation), tr(S.merge), { yes(true) }, { refusal = null }, danger = true,
  )
}

/** Why nothing was merged, in the web's words; null for what is asked instead. */
private fun words(refusal: MergeRefusal): StringKey? = when (refusal) {
  MergeRefusal.NeedsConfirmation -> null
  MergeRefusal.AcrossOwners -> S.merge_people_across_owners_blocked
  MergeRefusal.NotAccessible -> S.merge_error_not_accessible
  MergeRefusal.Conflict -> S.merge_error_conflict
  MergeRefusal.Other -> S.cannot_merge_people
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
