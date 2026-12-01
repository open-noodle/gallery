package de.opennoodle.gallery.feature.sharing.links

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.links.LinkOptions
import de.opennoodle.gallery.feature.sharing.LocalClock
import de.opennoodle.gallery.feature.sharing.RoundButton
import de.opennoodle.gallery.feature.sharing.SharingIcons
import de.opennoodle.gallery.feature.sharing.bottomRoom
import de.opennoodle.gallery.feature.sharing.dayAndTime
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

/** What is typed outlives the process, and goes nowhere else. */
internal val optionsSaver = listSaver<LinkOptions, Any?>(
  save = { listOf(it.description, it.password, it.slug, it.expiresAt, it.allowUpload, it.allowDownload, it.showMetadata) },
  restore = { LinkOptions(it[0] as String, it[1] as String, it[2] as String, it[3] as Long?, it[4] as Boolean, it[5] as Boolean, it[6] as Boolean) },
)

@Composable
internal fun FormColumn(content: @Composable ColumnScope.() -> Unit) {
  Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
    Column(
      Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = bottomRoom()), Arrangement.spacedBy(16.dp), content = content,
    )
  }
}

@Composable
internal fun LinkForm(options: LinkOptions, enabled: Boolean, slugTaken: Boolean, onChange: (LinkOptions) -> Unit) {
  Field(tr(S.description), tr(S.shared_link_edit_description_hint), options.description, "description", enabled, single = false) { onChange(options.copy(description = it)) }
  Password(options.password, enabled) { onChange(options.copy(password = it)) }
  Slug(options.slug, enabled, slugTaken) { onChange(options.copy(slug = it)) }
  Column {
    Option(tr(S.show_metadata), options.showMetadata, "metadata", enabled) { onChange(options.copy(showMetadata = it)) }
    Option(tr(S.allow_public_user_to_download), options.mayDownload, "download", enabled && options.showMetadata) { onChange(options.copy(allowDownload = it)) }
    Option(tr(S.allow_public_user_to_upload), options.allowUpload, "upload", enabled) { onChange(options.copy(allowUpload = it)) }
  }
  ExpiryChoice(options.expiresAt, enabled) { onChange(options.copy(expiresAt = it)) }
}

@Composable
private fun Field(label: String, hint: String, value: String, tag: String, enabled: Boolean, single: Boolean, onChange: (String) -> Unit) {
  OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().testTag(tag), enabled, label = { Text(label) }, placeholder = { Text(hint) }, singleLine = single,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), shape = MaterialTheme.shapes.large,
  )
}

@Composable
private fun Password(value: String, enabled: Boolean, onChange: (String) -> Unit) {
  var shown by rememberSaveable { mutableStateOf(false) }
  OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().testTag("password"), enabled, label = { Text(tr(S.password)) }, placeholder = { Text(tr(S.shared_link_edit_password_hint)) }, singleLine = true,
    trailingIcon = {
      IconButton({ shown = !shown }, Modifier.testTag("password-shown")) { Icon(if (shown) Icons.Hide else Icons.Show, tr(if (shown) S.hide_password else S.show_password)) }
    },
    visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Password, ImeAction.Done), shape = MaterialTheme.shapes.large,
  )
}

@Composable
private fun Slug(value: String, enabled: Boolean, taken: Boolean, onChange: (String) -> Unit) {
  val warning = when {
    taken -> tr(S.shared_link_slug_taken)
    '/' in value -> tr(S.shared_link_custom_url_warning)
    else -> null
  }
  OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().testTag("slug"), enabled, label = { Text(tr(S.shared_link_custom_url_title)) },
    prefix = if (value.isEmpty()) null else ({ Text("/s/") }), supportingText = { Text(warning ?: tr(S.shared_link_custom_url_description)) }, isError = taken, singleLine = true,
    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Done), shape = MaterialTheme.shapes.large,
  )
}

@Composable
private fun Option(title: String, on: Boolean, tag: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
  val haptics = LocalHaptics.current
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).toggleable(on, enabled, Role.Switch) {
      haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
      onChange(it)
    }.alpha(if (enabled) 1f else .5f).padding(vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    Switch(on, null, Modifier.clearAndSetSemantics { }, enabled = enabled)
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExpiryChoice(expiresAt: Long?, enabled: Boolean, onChange: (Long?) -> Unit) {
  val clock = LocalClock.current
  val locale = LocalStrings.current.locale.locale
  // Which of them was chosen here: the time alone does not say.
  var preset by rememberSaveable { mutableStateOf(if (expiresAt == null) ExpiryPreset.Never else null) }
  var picking by rememberSaveable { mutableStateOf(false) }
  Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Column(Modifier.semantics(mergeDescendants = true) { }) {
      Text(tr(S.expire_after), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
      Text(
        if (expiresAt == null) tr(S.shared_link_expires_never) else dayAndTime(expiresAt, locale), Modifier.testTag("expires"),
        color = if (expiresAt != null && expiresAt <= clock()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
      )
    }
    FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(0.dp)) {
      for (one in ExpiryPreset.entries) {
        FilterChip(
          preset == one,
          {
            preset = one
            onChange(one.expiresAt(clock()))
          },
          { Text(text(one)) }, Modifier.heightIn(min = 48.dp).testTag("expiry:$one"), enabled,
        )
      }
    }
    OutlinedButton({ picking = true }, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("expiry-time"), enabled) {
      Icon(Icons.Clock, null, Modifier.padding(end = 10.dp))
      Text(tr(S.edit_date_and_time))
    }
  }
  if (picking) PickTime(expiresAt, clock(), { picking = false }) {
    picking = false
    preset = null
    onChange(it)
  }
}

/** Today to two years from now; what has passed today is now. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickTime(expiresAt: Long?, now: Long, onDismiss: () -> Unit, onPick: (Long) -> Unit) {
  val zone = ZoneId.systemDefault()
  val today = remember(now) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate() }
  val first = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
  val last = first + TimeUnit.DAYS.toMillis(MOST_DAYS)
  val start = maxOf(Instant.ofEpochMilli(expiresAt ?: (now + TimeUnit.DAYS.toMillis(7))).atZone(zone).toLocalDate(), today)
  var day by rememberSaveable { mutableStateOf<Long?>(null) }
  val chosen = day
  if (chosen == null) {
    val date = rememberDatePickerState(
      start.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), yearRange = today.year..today.year + 2,
      selectableDates = object : SelectableDates {
        override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in first..last
      },
    )
    DatePickerDialog(
      onDismiss, { TextButton({ day = date.selectedDateMillis }, Modifier.testTag("date"), date.selectedDateMillis != null) { Text(tr(S.next)) } },
      dismissButton = { TextButton(onDismiss) { Text(tr(S.cancel)) } },
    ) { DatePicker(date) }
  } else {
    val isToday = chosen == first
    val noon = if (isToday) Instant.ofEpochMilli(now).atZone(zone).toLocalTime() else LocalTime.NOON
    val time = rememberTimePickerState(noon.hour, noon.minute)
    AlertDialog(
      onDismiss, { TextButton({ onPick(timeOf(chosen, time.hour, time.minute, now, zone)) }, Modifier.testTag("time")) { Text(tr(S.done)) } },
      dismissButton = { TextButton({ day = null }) { Text(tr(S.back)) } },
      text = { Box(Modifier.verticalScroll(rememberScrollState())) { TimePicker(time) } },
    )
  }
}

/** [day] is its midnight in UTC. Never in the past. */
internal fun timeOf(day: Long, hour: Int, minute: Int, now: Long, zone: ZoneId): Long =
  maxOf(now, Instant.ofEpochMilli(day).atZone(ZoneOffset.UTC).toLocalDate().atTime(hour, minute).atZone(zone).toInstant().toEpochMilli())

private const val MOST_DAYS = 365L * 2

/** An address to copy by touching it, or to share. */
@Composable
internal fun AddressCard(address: String, onCopy: () -> Unit, onShare: () -> Unit, modifier: Modifier = Modifier) {
  Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.extraLarge, MaterialTheme.colorScheme.surfaceContainerHigh) {
    Row(Modifier.padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(
        address,
        Modifier.weight(1f).testTag("address").clickable(onClickLabel = tr(S.copy_link), role = Role.Button, onClick = onCopy).padding(vertical = 16.dp),
        style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr, fontFamily = FontFamily.Monospace),
      )
      RoundButton(SharingIcons.Copy, tr(S.copy_link), "copy-link", onClick = onCopy)
      RoundButton(SharingIcons.Share, tr(S.share), "share-link", onClick = onShare)
    }
  }
}
