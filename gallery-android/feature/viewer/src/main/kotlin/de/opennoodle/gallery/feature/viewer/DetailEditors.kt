package de.opennoodle.gallery.feature.viewer

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PickerZone
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.chosen
import de.opennoodle.gallery.core.api.initialZone
import de.opennoodle.gallery.core.api.pickerZones
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private enum class Step { Main, Date, Time, Zone }

/**
 * A date, a time and a zone for one photo or many (`date_time_picker.dart`, as rolling v4.0 counts a zone's offset). [start] is the
 * wall clock it opens on, [zone] its zone. Kept across rotation and process death.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateTimeDialog(start: LocalDateTime, zone: String, onSave: (OffsetDateTime) -> Unit, onDismiss: () -> Unit) {
  var at by rememberSaveable { mutableStateOf(start.withSecond(0).withNano(0).toString()) }
  var zoneId by rememberSaveable { mutableStateOf(zone) }
  var step by rememberSaveable { mutableStateOf(Step.Main) }
  val moment = LocalDateTime.parse(at)
  val chosenZone = remember(zoneId) { runCatching { ZoneId.of(zoneId) }.getOrDefault(ZoneOffset.UTC) }
  val locale = LocalStrings.current.locale.locale
  val is24 = DateFormat.is24HourFormat(LocalContext.current)
  when (step) {
    Step.Main -> AlertDialog(
      onDismissRequest = onDismiss,
      modifier = Modifier.testTag("date-time-dialog").inWindow(),
      title = { Text(tr(S.date_and_time)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
          Field(
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24) "yMMMdHHmm" else "yMMMdhmma"), locale).format(moment),
            tr(S.edit_date_and_time), "date-time-field",
          ) { step = Step.Date }
          Field("${zoneId} (${gmt(chosen(moment, chosenZone).offset).removePrefix("GMT")})", tr(S.timezone), "zone-field") { step = Step.Zone }
        }
      },
      confirmButton = { TextButton({ onSave(chosen(moment, chosenZone)) }, Modifier.testTag("date-time-save")) { Text(tr(S.action_common_update)) } },
      dismissButton = { TextButton(onDismiss) { Text(tr(S.cancel)) } },
    )
    Step.Date -> {
      val today = LocalDate.now()
      val state = rememberDatePickerState(
        // A date in the future opens on today, as the Flutter app does.
        initialSelectedDateMillis = minOf(moment.toLocalDate(), today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = 1800..today.year,
        selectableDates = object : SelectableDates {
          override fun isSelectableDate(utcTimeMillis: Long) = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() <= today
          override fun isSelectableYear(year: Int) = year <= today.year
        },
      )
      DatePickerDialog(
        onDismissRequest = { step = Step.Main },
        confirmButton = {
          TextButton({
            state.selectedDateMillis?.let { at = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().atTime(moment.toLocalTime()).toString() }
            step = Step.Time
          }, Modifier.testTag("date-next")) { Text(tr(S.action_common_update)) }
        },
        dismissButton = { TextButton({ step = Step.Main }) { Text(tr(S.cancel)) } },
        modifier = Modifier.inWindow(),
      ) { DatePicker(state) }
    }
    Step.Time -> {
      val state = rememberTimePickerState(moment.hour, moment.minute, is24)
      AlertDialog(
        onDismissRequest = { step = Step.Main },
        modifier = Modifier.inWindow(),
        text = { TimePicker(state) },
        confirmButton = {
          TextButton({
            at = moment.withHour(state.hour).withMinute(state.minute).toString()
            step = Step.Main
          }, Modifier.testTag("time-next")) { Text(tr(S.action_common_update)) }
        },
        dismissButton = { TextButton({ step = Step.Main }) { Text(tr(S.cancel)) } },
      )
    }
    Step.Zone -> ZonePicker(moment, zoneId, { zoneId = it; step = Step.Main }) { step = Step.Main }
  }
}

/** Where a [DateTimeDialog] for the camera's date of a photo opens: on that, in its zone. [here] is the phone's zone. */
fun pickerStart(taken: java.time.ZonedDateTime, timeZone: String?, here: ZoneId): Pair<LocalDateTime, PickerZone> =
  taken.toLocalDateTime() to initialZone(timeZone, taken.offset, taken.toLocalDateTime(), here)

@Composable
private fun Field(value: String, label: String, tag: String, onClick: () -> Unit) {
  Surface(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHighest,
  ) {
    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
      }
      Icon(ViewerIcons.Edit, null, tint = MaterialTheme.colorScheme.primary)
    }
  }
}

/** Every place, by its offset on the chosen day; a search narrows them (`search_timezone`). */
@Composable
private fun ZonePicker(at: LocalDateTime, current: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
  var query by rememberSaveable { mutableStateOf("") }
  val zones = remember(at.toLocalDate()) { pickerZones(at) }
  val shown = remember(zones, query) {
    val words = query.trim().lowercase().replace(' ', '_')
    if (words.isEmpty()) zones else zones.filter { words in it.id.lowercase() || words in gmt(it.offset).lowercase() }
  }
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("zone-picker").inWindow(),
    title = { Text(tr(S.timezone)) },
    text = {
      Column {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("zone-search"), placeholder = { Text(tr(S.search_timezone)) }, singleLine = true)
        LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 420.dp)) {
          items(shown, key = { it.id }) { zone ->
            Row(
              Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(zone.id) }.padding(horizontal = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(zone.id.replace('_', ' '), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (zone.id == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
              Text(gmt(zone.offset), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = { TextButton(onDismiss) { Text(tr(S.cancel)) } },
  )
}

/**
 * The viewer's tags to put on photos, and new ones to make (`tag_picker.dart`). [on] are there already and stay. [onSave] gets the
 * chosen ones and the names of new ones; the dialog says when the server could not be asked.
 */
@Composable
fun TagPicker(load: suspend () -> List<Tag>?, on: Set<RemoteId>, onSave: (Set<RemoteId>, Set<String>) -> Unit, onDismiss: () -> Unit) {
  var all by remember { mutableStateOf<List<Tag>?>(null) }
  var failed by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    val loaded = load()
    failed = loaded == null
    all = loaded.orEmpty()
  }
  var query by rememberSaveable { mutableStateOf("") }
  var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
  var made by rememberSaveable { mutableStateOf(listOf<String>()) }
  val name = query.trim().trim('/')
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.testTag("tag-picker").inWindow(),
    title = { Text(tr(S.add_tag), Modifier.semantics { heading() }) },
    text = {
      Column {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("tag-search"), placeholder = { Text(tr(S.filter_tags)) }, singleLine = true)
        val tags = all
        when {
          tags == null -> CircularProgressIndicator(Modifier.padding(24.dp).align(Alignment.CenterHorizontally))
          failed -> Text(tr(S.details_tags_offline), Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
          else -> LazyColumn(Modifier.padding(top = 8.dp).heightIn(max = 420.dp)) {
            // Making one: the Flutter app offers what was typed when no tag has that name.
            if (name.isNotEmpty() && tags.none { it.value.equals(name, ignoreCase = true) }) item(key = "new") {
              Choice("${tr(S.create_tag)}: $name", name in made, "tag-create") { made = if (name in made) made - name else made + name }
            }
            items(made.filter { it != name }, key = { "made $it" }) { Choice(it, true, "tag-made") { made = made - it } }
            items(tags.filter { name.isEmpty() || name.lowercase() in it.value.lowercase() }, key = { "${it.id}" }) { tag ->
              val there = tag.id in on
              Choice(tag.value, there || "${tag.id}" in picked, "pick-${tag.value}", enabled = !there) {
                picked = if ("${tag.id}" in picked) picked - "${tag.id}" else picked + "${tag.id}"
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        { onSave(picked.mapNotNull(RemoteId::parse).toSet(), made.toSet()) }, Modifier.testTag("tag-save"), enabled = picked.isNotEmpty() || made.isNotEmpty(),
      ) { Text(tr(S.action_common_update)) }
    },
    dismissButton = { TextButton(onDismiss) { Text(tr(S.cancel)) } },
  )
}

@Composable
private fun Choice(text: String, on: Boolean, tag: String, enabled: Boolean = true, onToggle: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag).toggleable(on, enabled, Role.Checkbox) { onToggle() }.padding(horizontal = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Checkbox(on, null, enabled = enabled)
    Text(text, Modifier.padding(start = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
  }
}

/** A dialog is a window of its own: its tags are named to UI Automator there too. */
private fun Modifier.inWindow() = semantics { testTagsAsResourceId = true }
