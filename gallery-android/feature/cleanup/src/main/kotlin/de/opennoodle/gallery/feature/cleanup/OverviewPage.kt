package de.opennoodle.gallery.feature.cleanup

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.isServerAway
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CountState
import de.opennoodle.gallery.core.rest.cleanup.DayState
import de.opennoodle.gallery.core.rest.cleanup.OverviewModel
import de.opennoodle.gallery.core.rest.cleanup.OverviewState
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.core.rest.cleanup.rewindMinutes
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.LoadingSpinner
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.theme.good
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import java.time.MonthDay

/** Where the overview leads. [emptyTrash] is null where it cannot be offered. */
@Stable
class OverviewActions(
  val openRewind: (monthDay: Int) -> Unit,
  val openQueue: (CleanupQueue) -> Unit,
  val openYear: () -> Unit,
  val emptyTrash: (suspend () -> Boolean)? = null,
)

/** The way into Library Cleanup (`cleanup_overview.page.dart`): today's rewind, the quick wins, the trash and Your year. */
@Composable
fun OverviewPage(model: OverviewModel, hub: CleanupHub, pictures: CleanupPictures, actions: OverviewActions, onBack: () -> Unit) {
  LaunchedEffect(model) { model.start() }
  val state by model.state.collectAsStateWithLifecycle()
  val support by hub.support.collectAsStateWithLifecycle()
  val host = remember { SnackbarHostState() }
  AppliedMessages(hub, host)
  val scope = rememberCoroutineScope()
  OverviewScreen(state, support, pictures, actions, { scope.launch { model.refresh() } }, model::retryDay, onBack, host)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(
  state: OverviewState, support: Support, pictures: CleanupPictures, actions: OverviewActions, onRefresh: () -> Unit, onRetry: () -> Unit, onBack: () -> Unit,
  host: SnackbarHostState = remember { SnackbarHostState() },
) {
  val calendar = state.calendar
  CleanupPage(
    tr(S.cleanup), onBack, host,
    calendar?.let { tr(S.cleanup_streak, "count" to it.streak) + " · " + tr(S.cleanup_days_reviewed, "count" to it.daysReviewed) },
    actions = {
      state.couldFree?.takeIf { it > 0 }?.let { size ->
        Text(
          tr(S.cleanup_could_still_free, "size" to bytes(size)), Modifier.padding(end = 4.dp).testTag("could-free"),
          style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
      }
    },
  ) {
    val day = state.day
    if (day is DayState.Failed && day.error.isServerAway && support !is Support.Supported) {
      Missing(day.error, onRetry)
      return@CleanupPage
    }
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().testTag("refresh")) {
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
          Arrive(0) { TodayCard(state, pictures, actions.openRewind, onRetry) }
          Arrive(1) { QuickWins(state, pictures, actions) }
          Arrive(2) { YearTeaser(state, actions.openYear) }
        }
      }
    }
  }
}

/** Sections come up one after the other (6.3); under reduced motion all at once. */
@Composable
private fun Arrive(index: Int, content: @Composable () -> Unit) {
  val policy = LocalMotionPolicy.current
  val shown = remember { Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    if (!policy.reduced) {
      kotlinx.coroutines.delay(index * STAGGER_MS)
      shown.animateTo(1f, policy.movement(Spring.Gentle))
    }
  }
  Box(Modifier.graphicsLayer { alpha = shown.value.coerceIn(0f, 1f); translationY = (1 - shown.value) * 16.dp.toPx() }) { content() }
}

private const val STAGGER_MS = 60L

@Composable
private fun TodayCard(state: OverviewState, pictures: CleanupPictures, onOpen: (Int) -> Unit, onRetry: () -> Unit) {
  val today = state.today
  val reviewed = state.calendar?.day(today)?.reviewed == true
  Column(
    Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .padding(16.dp).testTag("today"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(tr(S.cleanup_banner_today, "date" to dayName(today, long = true)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    when (val day = state.day) {
      DayState.Loading -> Box(Modifier.fillMaxWidth().height(120.dp).testTag("today-loading")) { LoadingSpinner() }
      is DayState.Failed -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).testTag("today-failed")) { Problem(tr(if (day.error.isServerAway) S.cleanup_needs_server else S.cleanup_overview_load_failed)) }
        SecondButton(tr(S.retry), onRetry, Modifier.testTag("today-retry"), fill = false)
      }
      is DayState.Ready -> {
        val photos = day.photos
        if (photos != null && photos.collage.isNotEmpty()) {
          Row(Modifier.fillMaxWidth().height(140.dp), Arrangement.spacedBy(4.dp)) {
            photos.collage.forEachIndexed { i, photo ->
              Photo(photo, pictures, Modifier.weight(if (i == 0) 2f else 1f).fillMaxSize().clip(MaterialTheme.shapes.medium))
            }
          }
        }
        if (day.photoCount == 0) {
          Text(tr(S.cleanup_banner_empty), Modifier.testTag("today-empty"), style = MaterialTheme.typography.titleMedium)
        } else {
          Text(
            tr(S.cleanup_banner_photos_years, "photos" to day.photoCount, "years" to day.years.size), Modifier.testTag("today-count"),
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
          )
          val busiest = day.busiest
          val parts = listOfNotNull(
            rewindMinutes(day.photoCount)?.let { tr(S.cleanup_banner_estimate, "minutes" to it) },
            busiest?.let { y ->
              val city = photos?.city
              if (city != null) tr(S.cleanup_banner_busiest_city, "year" to "${y.year}", "city" to city) else tr(S.cleanup_banner_busiest, "year" to "${y.year}")
            },
          )
          if (parts.isNotEmpty()) Text(parts.joinToString(" "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (reviewed) Text(tr(S.cleanup_banner_reviewed), Modifier.testTag("today-reviewed"), color = MaterialTheme.colorScheme.good)
        val resume = photos?.resume
        MainButton(
          if (resume != null) tr(S.cleanup_resume_position, "decided" to resume.decided, "total" to resume.total) else tr(S.cleanup_start_todays_rewind),
          { onOpen(today) }, Modifier.testTag("start"), enabled = day.photoCount > 0,
        )
      }
    }
  }
}

@Composable
private fun QuickWins(state: OverviewState, pictures: CleanupPictures, actions: OverviewActions) {
  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(tr(S.cleanup_quick_wins), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleSmall)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("quick-wins")) {
      items(state.shownQuickWins, { it.wire }) { queue -> QuickWin(queue, state, pictures) { actions.openQueue(queue) } }
    }
    if (state.trashEnabled) TrashLine(state, actions.emptyTrash)
  }
}

@Composable
private fun QuickWin(queue: CleanupQueue, state: OverviewState, pictures: CleanupPictures, onOpen: () -> Unit) {
  val count = state.counts[queue]
  val loaded = (count as? CountState.Loaded)?.count
  val clear = loaded?.count == 0
  val source = remember { MutableInteractionSource() }
  val name = tr(queue.nameKey())
  val figure = loaded?.let {
    val n = if (queue.isSeries) tr(S.cleanup_queue_count_groups, "count" to it.count) else tr(S.cleanup_queue_count_files, "count" to it.count)
    if (it.isAnalysing) tr(S.cleanup_queue_count_so_far, "count" to n) else n
  }
  Column(
    Modifier.width(156.dp).testTag("queue:${queue.wire}").clip(MaterialTheme.shapes.medium).focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Card)
      .clickable(source, ripple(), role = Role.Button, onClick = onOpen).background(MaterialTheme.colorScheme.surfaceContainer)
      .graphicsLayer { alpha = if (clear) .7f else 1f }.semantics(mergeDescendants = true) {},
  ) {
    val cover = state.covers[queue]
    Box(Modifier.fillMaxWidth().aspectRatio(1.2f).background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
      if (cover != null) Photo(cover, pictures, Modifier.fillMaxSize().testTag("cover:${queue.wire}"))
      else Icon(queue.icon(), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
    }
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
      when {
        clear -> Text(tr(S.cleanup_all_clear), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        count == CountState.Loading -> Spacer(Modifier.height(16.dp))
        figure != null -> {
          Text(figure, style = MaterialTheme.typography.bodySmall)
          if (loaded.bytes > 0) Text(bytes(loaded.bytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
          if (loaded.isAnalysing) Text(tr(S.cleanup_analysing_percent, "percent" to Math.round(loaded.analysedPercent ?: 0.0)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
private fun TrashLine(state: OverviewState, emptyTrash: (suspend () -> Boolean)?) {
  var asking by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val holds = state.trash?.let { tr(S.cleanup_trash_holds, "size" to bytes(it.bytes)) } ?: ""
  if (emptyTrash != null && (state.trash?.count ?: 0) > 0) {
    // Emptying removes: red, as a row (spec "Buttons").
    Group(Modifier.padding(horizontal = 16.dp).testTag("trash-line")) {
      ActionRow(CleanupIcons.Trash, tr(S.empty_trash), "empty-trash", sub = holds, danger = true) { asking = true }
    }
  } else {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("trash-line"), verticalAlignment = Alignment.CenterVertically) {
      Icon(CleanupIcons.Trash, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(holds, Modifier.weight(1f).padding(start = 8.dp).testTag("trash-size"))
    }
  }
  if (asking && emptyTrash != null) {
    Confirm(tr(S.empty_trash), tr(S.empty_trash_confirmation), tr(S.empty_trash), { asking = false; scope.launch { emptyTrash() } }, { asking = false }, danger = true)
  }
}

/** This month's days as on Your year, and the way there. */
@Composable
private fun YearTeaser(state: OverviewState, onOpen: () -> Unit) {
  val month = state.today / 100
  Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().testTag("year-teaser"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(tr(S.cleanup_your_year), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleSmall)
      QuietButton(tr(S.cleanup_see_all), "see-all", onClick = onOpen)
    }
    val calendar = state.calendar
    if (calendar != null) MonthCells(calendar, month, state.today, cell = 22.dp, onDay = null)
  }
}

/** The cells of one month, as Your year draws them: from the 1st, seven across, never under weekdays (a cell is a date of every year). */
@Composable
internal fun MonthCells(
  calendar: de.opennoodle.gallery.core.rest.cleanup.CleanupCalendar,
  month: Int,
  today: Int,
  cell: androidx.compose.ui.unit.Dp,
  onDay: ((Int) -> Unit)?,
  numbers: Boolean = false,
  selected: Int? = null,
) {
  val scale = remember(calendar) { de.opennoodle.gallery.core.rest.cleanup.ShadeScale(calendar.days.map { it.photos }) }
  val colors = MaterialTheme.colorScheme
  // A quarter of the cell: the small cells of a month card are drawn, not shaped like tiles.
  val shape = RoundedCornerShape(cell / 4)
  FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), maxItemsInEachRow = 7) {
    for (d in 1..de.opennoodle.gallery.core.rest.cleanup.daysIn(month)) {
      val monthDay = month * 100 + d
      val day = calendar.day(monthDay)
      val level = day?.let { scale.level(it.photos) } ?: 0
      val fill = when {
        day?.reviewed == true -> colors.good
        level == 0 -> colors.surfaceContainerHighest
        else -> colors.primary.copy(alpha = .25f + .18f * level)
      }
      val label = day?.let { tr(if (it.reviewed) S.cleanup_calendar_day_label_reviewed else S.cleanup_calendar_day_label, "date" to dayName(monthDay, long = true), "count" to it.photos) }
      Box(
        Modifier.size(cell).clip(shape).background(fill)
          .then(if (monthDay == today || monthDay == selected) Modifier.border(2.dp, colors.onSurface, shape) else Modifier)
          .then(if (onDay != null) Modifier.clickable(role = Role.Button) { onDay(monthDay) } else Modifier)
          .testTag("day:$monthDay").semantics { if (label != null) contentDescription = label },
        Alignment.Center,
      ) {
        if (numbers) Text("$d", style = MaterialTheme.typography.labelMedium, color = if (day?.reviewed == true) colors.surface else if (level >= 3) colors.onPrimary else colors.onSurface)
      }
    }
  }
}

internal fun monthOf(monthDay: Int) = MonthDay.of(monthDay / 100, monthDay % 100).monthValue
