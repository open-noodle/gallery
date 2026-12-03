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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CountState
import de.opennoodle.gallery.core.rest.cleanup.DayState
import de.opennoodle.gallery.core.rest.cleanup.OverviewModel
import de.opennoodle.gallery.core.rest.cleanup.OverviewState
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.core.rest.cleanup.rewindMinutes
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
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
  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        val calendar = state.calendar
        CleanupBar(
          onBack, tr(S.cleanup),
          calendar?.let { tr(S.cleanup_streak, "count" to it.streak) + " · " + tr(S.cleanup_days_reviewed, "count" to it.daysReviewed) },
        ) {
          state.couldFree?.takeIf { it > 0 }?.let { size ->
            Text(
              tr(S.cleanup_could_still_free, "size" to bytes(size)), Modifier.padding(end = 12.dp).testTag("could-free"),
              style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            )
          }
        }
        val day = state.day
        if (day is DayState.Failed && day.error.isServerAway && support !is Support.Supported) {
          Missing(day.error, onRetry)
          return@Column
        }
        PullToRefreshBox(state.refreshing, onRefresh, Modifier.fillMaxSize().testTag("refresh")) {
          Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp),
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
      SnackbarHost(host, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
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
    Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
      .padding(16.dp).testTag("today"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Text(tr(S.cleanup_banner_today, "date" to dayName(today, long = true)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    when (val day = state.day) {
      DayState.Loading -> Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) { CircularProgressIndicator(Modifier.testTag("today-loading")) }
      is DayState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr(if (day.error.isServerAway) S.cleanup_needs_server else S.cleanup_overview_load_failed), Modifier.weight(1f).testTag("today-failed"))
        TextButton(onRetry, Modifier.heightIn(min = 48.dp).testTag("today-retry")) { Text(tr(S.retry)) }
      }
      is DayState.Ready -> {
        val photos = day.photos
        if (photos != null && photos.collage.isNotEmpty()) {
          Row(Modifier.fillMaxWidth().height(140.dp), Arrangement.spacedBy(4.dp)) {
            photos.collage.forEachIndexed { i, photo ->
              Photo(photo, pictures, Modifier.weight(if (i == 0) 2f else 1f).fillMaxSize().clip(RoundedCornerShape(16.dp)))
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
        if (reviewed) Text(tr(S.cleanup_banner_reviewed), Modifier.testTag("today-reviewed"), color = MaterialTheme.colorScheme.tertiary)
        val resume = photos?.resume
        Button(
          { onOpen(today) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("start"), enabled = day.photoCount > 0,
        ) { Text(if (resume != null) tr(S.cleanup_resume_position, "decided" to resume.decided, "total" to resume.total) else tr(S.cleanup_start_todays_rewind)) }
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
    Modifier.width(156.dp).testTag("queue:${queue.wire}").clip(RoundedCornerShape(22.dp)).focusRing(source, RoundedCornerShape(22.dp)).pressed(source, Press.Card)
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
  Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("trash-line"), verticalAlignment = Alignment.CenterVertically) {
    Icon(CleanupIcons.Trash, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(state.trash?.let { tr(S.cleanup_trash_holds, "size" to bytes(it.bytes)) } ?: "", Modifier.weight(1f).padding(start = 8.dp).testTag("trash-size"))
    if (emptyTrash != null && (state.trash?.count ?: 0) > 0) TextButton({ asking = true }, Modifier.heightIn(min = 48.dp).testTag("empty-trash")) { Text(tr(S.empty_trash)) }
  }
  if (asking && emptyTrash != null) {
    Confirm(tr(S.empty_trash), tr(S.empty_trash_confirmation), tr(S.empty_trash), { asking = false; scope.launch { emptyTrash() } }, { asking = false })
  }
}

/** This month's days as on Your year, and the way there. */
@Composable
private fun YearTeaser(state: OverviewState, onOpen: () -> Unit) {
  val month = state.today / 100
  Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().testTag("year-teaser"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(tr(S.cleanup_your_year), Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleSmall)
      TextButton(onOpen, Modifier.heightIn(min = 48.dp).testTag("see-all")) { Text(tr(S.cleanup_see_all) + " ›") }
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
  FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), maxItemsInEachRow = 7) {
    for (d in 1..de.opennoodle.gallery.core.rest.cleanup.daysIn(month)) {
      val monthDay = month * 100 + d
      val day = calendar.day(monthDay)
      val level = day?.let { scale.level(it.photos) } ?: 0
      val fill = when {
        day?.reviewed == true -> colors.tertiary
        level == 0 -> colors.surfaceContainerHighest
        else -> colors.primary.copy(alpha = .25f + .18f * level)
      }
      val label = day?.let { tr(if (it.reviewed) S.cleanup_calendar_day_label_reviewed else S.cleanup_calendar_day_label, "date" to dayName(monthDay, long = true), "count" to it.photos) }
      Box(
        Modifier.size(cell).clip(RoundedCornerShape(cell / 4)).background(fill)
          .then(if (monthDay == today || monthDay == selected) Modifier.border(2.dp, colors.onSurface, RoundedCornerShape(cell / 4)) else Modifier)
          .then(if (onDay != null) Modifier.clickable(role = Role.Button) { onDay(monthDay) } else Modifier)
          .testTag("day:$monthDay").semantics { if (label != null) contentDescription = label },
        Alignment.Center,
      ) {
        if (numbers) Text("$d", style = MaterialTheme.typography.labelMedium, color = if (day?.reviewed == true || level >= 3) colors.onPrimary else colors.onSurface)
      }
    }
  }
}

internal fun monthOf(monthDay: Int) = MonthDay.of(monthDay / 100, monthDay % 100).monthValue
