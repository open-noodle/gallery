package de.opennoodle.gallery.feature.cleanup

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.DayPhotos
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.core.rest.cleanup.busiestYear
import de.opennoodle.gallery.core.rest.cleanup.daysIn
import de.opennoodle.gallery.core.rest.cleanup.rewindMinutes
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * Your year (`cleanup_year.page.dart`, `cleanup_month.page.dart`): twelve month cards, and a month of large day cells; a day opens a
 * sheet with its count, a few photos and "Rewind this day". [month] null is the year.
 */
@Composable
fun YearPage(hub: CleanupHub, today: Int, month: Int?, pictures: CleanupPictures, openMonth: (Int) -> Unit, openRewind: (Int) -> Unit, onBack: () -> Unit) {
  val support by hub.support.collectAsStateWithLifecycle()
  LaunchedEffect(hub) {
    val said = hub.probe().await()
    if (said is Support.Supported && said.calendar == null) hub.refreshCalendar()
  }
  val calendar = (support as? Support.Supported)?.calendar
  var shownMonth by rememberSaveable(month) { mutableStateOf(month) }
  var day by rememberSaveable { mutableStateOf<Int?>(null) }
  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
      val locale = LocalStrings.current.locale.locale
      val m = shownMonth
      if (m == null) {
        CleanupBar(onBack, tr(S.cleanup_your_year), calendar?.let { tr(S.cleanup_days_reviewed, "count" to it.daysReviewed) })
      } else {
        val days = daysIn(m)
        val reviewed = calendar?.days?.count { it.monthDay / 100 == m && it.reviewed } ?: 0
        CleanupBar(onBack, monthName(m, locale), tr(S.cleanup_month_progress, "reviewed" to reviewed, "total" to days, "left" to days - reviewed)) {
          IconButton({ shownMonth = if (m == 1) 12 else m - 1; day = null }, Modifier.testTag("previous-month")) { Icon(CleanupIcons.Previous, tr(S.previous)) }
          IconButton({ shownMonth = if (m == 12) 1 else m + 1; day = null }, Modifier.testTag("next-month").graphicsLayer { scaleX = -1f }) { Icon(CleanupIcons.Previous, tr(S.next)) }
        }
      }
      when {
        calendar == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
          if (support is Support.Unavailable) Missing(de.opennoodle.gallery.core.model.AppError.Unreachable) { hub.probe() } else CircularProgressIndicator(Modifier.testTag("loading"))
        }
        m == null -> Months(calendar, today) { openMonth(it) }
        else -> MonthDays(calendar, m, today, day, { shownMonth = if (it > 0) (if (m == 12) 1 else m + 1) else (if (m == 1) 12 else m - 1) }) { day = it }
      }
    }
  }
  day?.let { d -> if (calendar != null) DaySheet(hub, calendar, d, pictures, { day = null }) { day = null; openRewind(d) } }
}

@Composable
private fun Months(calendar: CleanupCalendar, today: Int, onMonth: (Int) -> Unit) {
  val locale = LocalStrings.current.locale.locale
  LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.fillMaxSize().testTag("months"), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    items((1..12).toList(), { it }) { m ->
      val reviewed = calendar.days.count { it.monthDay / 100 == m && it.reviewed }
      val current = today / 100 == m
      Column(
        Modifier.clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
          .then(if (current) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(18.dp)) else Modifier)
          .clickable(role = Role.Button) { onMonth(m) }.padding(10.dp).testTag("month:$m"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
      ) {
        Text(monthName(m, locale), style = MaterialTheme.typography.titleSmall, maxLines = 1)
        MonthCells(calendar, m, today, cell = 10.dp, onDay = null)
        Text("$reviewed/${daysIn(m)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun MonthDays(calendar: CleanupCalendar, month: Int, today: Int, selected: Int?, onSwipe: (Int) -> Unit, onDay: (Int) -> Unit) {
  Box(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).pointerInput(month) {
      var moved = 0f
      detectHorizontalDragGestures(onDragStart = { moved = 0f }, onDragEnd = { if (kotlin.math.abs(moved) > 120) onSwipe(if (moved < 0) 1 else -1) }) { _, d -> moved += d }
    }.padding(16.dp).testTag("month"),
    Alignment.TopCenter,
  ) {
    Box(Modifier.widthIn(max = 420.dp)) { MonthCells(calendar, month, today, cell = 48.dp, onDay = onDay, numbers = true, selected = selected) }
  }
}

/** One date: how many from how many years, a few photos, and the way into its rewind. Another date swaps it in place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DaySheet(hub: CleanupHub, calendar: CleanupCalendar, monthDay: Int, pictures: CleanupPictures, onClose: () -> Unit, onRewind: () -> Unit) {
  val years by produceState<List<RewindYear>?>(null, monthDay) { value = runCatching { hub.yearsOf(monthDay).await() }.getOrNull() }
  val photos by produceState<DayPhotos?>(null, years) { years?.let { y -> value = runCatching { hub.dayPhotos(monthDay, y) }.getOrNull() } }
  val day = calendar.day(monthDay)
  ModalBottomSheet(onClose, Modifier.semantics { testTagsAsResourceId = true }.testTag("day-sheet")) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Text(dayName(monthDay, long = true), style = MaterialTheme.typography.titleLarge)
      val count = years?.sumOf { it.count } ?: day?.photos ?: 0
      if (count == 0) {
        Text(tr(S.cleanup_banner_empty), Modifier.testTag("day-empty"))
        return@Column
      }
      years?.let { y ->
        Text(tr(S.cleanup_banner_photos_years, "photos" to count, "years" to y.size), Modifier.testTag("day-count"))
        val busiest = busiestYear(y)
        val line = listOfNotNull(
          rewindMinutes(count)?.let { tr(S.cleanup_banner_estimate, "minutes" to it) },
          busiest?.let { b -> photos?.city?.let { tr(S.cleanup_banner_busiest_city, "year" to "${b.year}", "city" to it) } ?: tr(S.cleanup_banner_busiest, "year" to "${b.year}") },
        )
        if (line.isNotEmpty()) Text(line.joinToString(" "), color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      if (day?.reviewed == true) Text(tr(S.cleanup_banner_reviewed), Modifier.testTag("day-reviewed"), color = MaterialTheme.colorScheme.tertiary)
      photos?.preview?.takeIf { it.isNotEmpty() }?.let { preview ->
        Row(Modifier.fillMaxWidth().height(84.dp), Arrangement.spacedBy(4.dp)) {
          for (p in preview) Photo(p, pictures, Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(10.dp)))
        }
      }
      Button(onRewind, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("rewind-day")) {
        Text(photos?.resume?.let { tr(S.cleanup_resume_position, "decided" to it.decided, "total" to it.total) } ?: tr(S.cleanup_rewind_this_day))
      }
    }
  }
}
