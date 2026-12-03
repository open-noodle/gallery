package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.MapSettings
import de.opennoodle.gallery.core.api.ThemeChoice
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** How far back, as it is offered. A year is as long as the last one was. */
internal enum class Reach {
  All, Day, Week, Month, Year, ThreeYears;

  fun days(today: LocalDate): Int = when (this) {
    All -> 0
    Day -> 1
    Week -> 7
    Month -> 30
    Year -> ChronoUnit.DAYS.between(today.minusYears(1), today).toInt()
    ThreeYears -> ChronoUnit.DAYS.between(today.minusYears(3), today).toInt()
  }

  companion object {
    /** Years that were chosen on another day may be a day longer. */
    fun of(days: Int): Reach? = entries.firstOrNull {
      when (it) {
        Year -> days in 365..366
        ThreeYears -> days in 1095..1096
        else -> days == it.days(EPOCH)
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapSettingsSheet(settings: MapSettings, choose: ((MapSettings) -> MapSettings) -> Unit, onClose: () -> Unit) {
  Sheet(tr(S.map_settings), onClose, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { MapSettingsContent(settings, choose) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MapSettingsContent(
  settings: MapSettings, choose: ((MapSettings) -> MapSettings) -> Unit, modifier: Modifier = Modifier, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault(),
) {
  val filter = settings.filter
  var custom by rememberSaveable { mutableStateOf(filter.isRange) }
  val change = { edit: (MapFilter) -> MapFilter -> choose { it.copy(filter = edit(it.filter)) } }
  Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 8.dp).testTag("map-options")) {
    val isSystem = settings.theme == ThemeChoice.System
    Group {
      SwitchRow(null, tr(S.theme_setting_system_theme_switch), null, isSystem, "map-theme-system") { on -> choose { it.copy(theme = if (on) ThemeChoice.System else ThemeChoice.Light) } }
      if (!isSystem) SwitchRow(null, tr(S.map_settings_dark_mode), null, settings.theme == ThemeChoice.Dark, "map-theme-dark") { on ->
        choose { it.copy(theme = if (on) ThemeChoice.Dark else ThemeChoice.Light) }
      }
    }
    Group(Modifier.padding(top = 16.dp)) {
      SwitchRow(null, tr(S.map_settings_only_show_favorites), null, filter.onlyFavorites, "map-favorites") { on -> change { it.copy(onlyFavorites = on) } }
      SwitchRow(null, tr(S.map_settings_include_show_archived), null, filter.archived, "map-archived") { on -> change { it.copy(archived = on) } }
      SwitchRow(null, tr(S.map_settings_include_show_partners), null, filter.partners, "map-partners") { on -> change { it.copy(partners = on) } }
    }
    GroupHeading(tr(S.date_range))
    if (custom) {
      Group {
        Range(tr(S.date_after), filter.from, filter.to, "map-from", isFrom = true, today, zone) { at -> change { it.copy(from = at) } }
        Range(tr(S.date_before), filter.to, filter.from, "map-to", isFrom = false, today, zone) { at -> change { it.copy(to = at) } }
      }
    } else {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (reach in Reach.entries) FilterChip(
          Reach.of(filter.days) == reach, { change { it.copy(days = reach.days(today)) } }, { Text(reach.label()) }, Modifier.testTag("map-reach:$reach"),
        )
      }
    }
    // What was chosen one way means nothing the other way.
    QuietButton(tr(if (custom) S.remove_custom_date_range else S.use_custom_date_range), "map-custom", Modifier.padding(top = 8.dp)) {
      custom = !custom
      change { it.copy(days = 0, from = null, to = null) }
    }
  }
}

@Composable
private fun Reach.label(): String = when (this) {
  Reach.All -> tr(S.all)
  Reach.Day -> tr(S.map_settings_date_range_option_day)
  Reach.Week -> tr(S.map_settings_date_range_option_days, "days" to 7)
  Reach.Month -> tr(S.map_settings_date_range_option_days, "days" to 30)
  Reach.Year -> tr(S.map_settings_date_range_option_year)
  Reach.ThreeYears -> tr(S.map_settings_date_range_option_years, "years" to 3)
}

/** One end of a range, which is the start of a day here. The [other] end stays on its side. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Range(label: String, at: Long?, other: Long?, tag: String, isFrom: Boolean, today: LocalDate, zone: ZoneId, onChange: (Long?) -> Unit) {
  var open by rememberSaveable { mutableStateOf(false) }
  val locale = LocalStrings.current.locale.locale
  val shown = remember(at, locale, zone) {
    at?.let { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale).format(Instant.ofEpochMilli(it).atZone(zone)) }
  } ?: tr(S.not_set)
  Row(Modifier.fillMaxWidth().padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(
      Modifier.weight(1f).testTag(tag).clickable(role = Role.Button) { open = true }.semantics(mergeDescendants = true) { }.heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 8.dp),
      Arrangement.Center,
    ) {
      Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      Text(shown, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    if (at != null) IconButton({ onChange(null) }, Modifier.testTag("$tag-clear")) { Icon(Icons.Close, tr(S.clear)) }
  }
  if (!open) return
  val limit = other?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
  val first = limit?.takeIf { !isFrom } ?: EPOCH
  val last = limit?.takeIf { isFrom } ?: today
  val start = (at?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today).coerceIn(first, maxOf(first, last))
  val density = LocalDensity.current
  // The calendar does not fit a low window; typing does.
  val isLow = with(density) { LocalWindowInfo.current.containerSize.height.toDp() } < 560.dp || density.fontScale > 1.5f
  val state = rememberDatePickerState(
    start.utc(), yearRange = EPOCH.year..today.year, initialDisplayMode = if (isLow) DisplayMode.Input else DisplayMode.Picker,
    selectableDates = object : SelectableDates {
      override fun isSelectableDate(utcTimeMillis: Long) = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() in first..last
      override fun isSelectableYear(year: Int) = year in first.year..last.year
    },
  )
  DatePickerDialog(
    { open = false },
    confirmButton = {
      QuietButton(tr(S.select), "date-ok", enabled = state.selectedDateMillis != null) {
        state.selectedDateMillis?.let { onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()) }
        open = false
      }
    },
    modifier = Modifier.semantics { testTagsAsResourceId = true }, dismissButton = { QuietButton(tr(S.cancel), "date-cancel") { open = false } },
  ) { Column(Modifier.verticalScroll(rememberScrollState())) { DatePicker(state) } }
}

private fun LocalDate.utc() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

/** `LocalDate.EPOCH` is Android 14's. */
private val EPOCH: LocalDate = LocalDate.of(1970, 1, 1)
