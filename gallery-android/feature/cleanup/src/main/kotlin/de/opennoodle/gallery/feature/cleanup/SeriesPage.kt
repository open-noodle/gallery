package de.opennoodle.gallery.feature.cleanup

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.cleanup.ApplyStatus
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.CleanupSeries
import de.opennoodle.gallery.core.rest.cleanup.Load
import de.opennoodle.gallery.core.rest.cleanup.Mark
import de.opennoodle.gallery.core.rest.cleanup.OutcomeKind
import de.opennoodle.gallery.core.rest.cleanup.SeriesMarks
import de.opennoodle.gallery.core.rest.cleanup.SeriesPick
import de.opennoodle.gallery.core.rest.cleanup.SeriesSession
import de.opennoodle.gallery.core.rest.cleanup.SeriesState
import de.opennoodle.gallery.ui.design.components.DangerButton
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch

/** The primary button's words for a series' selection, which a swipe right does too. */
@Composable
internal fun outcomeLabel(marks: SeriesMarks, series: CleanupSeries): String {
  val o = marks.outcome(series)
  return when (o.kind) {
    OutcomeKind.KeepTrash -> tr(S.cleanup_series_apply_keep_trash, "keep" to o.keep, "trash" to o.trash)
    OutcomeKind.KeepAll -> tr(S.cleanup_series_apply_keep_all, "count" to o.keep)
    OutcomeKind.TrashAll -> tr(S.cleanup_series_apply_trash_all, "count" to o.trash)
    OutcomeKind.Stack -> tr(S.cleanup_series_apply_stack, "count" to o.keep)
    OutcomeKind.Dismiss -> tr(S.cleanup_series_not_duplicates)
    OutcomeKind.Refused -> tr(S.cleanup_series_keep_one_copy)
  }
}

/**
 * Bursts and Duplicates (`cleanup_series_queue.dart`): each card is a whole series. Tapping a frame flips it between keep and trash; the
 * chips select and never apply; the button applies exactly what it says, and so does a swipe right. A swipe left skips; a swipe up stacks
 * a burst. Duplicates never trash every copy.
 */
@Composable
fun SeriesPage(
  session: SeriesSession, hub: CleanupHub, settings: CleanupSettings, changeSettings: ((CleanupSettings) -> CleanupSettings) -> Unit, pictures: CleanupPictures,
  nav: SessionNav,
) {
  LaunchedEffect(session) { session.start() }
  val state by session.state.collectAsStateWithLifecycle()
  val host = remember { SnackbarHostState() }
  val question = remember { TrashQuestion() }
  val scope = rememberCoroutineScope()
  var finishing by rememberSaveable(session.queue) { mutableStateOf(false) }
  var guard by remember { mutableStateOf(false) }
  val lesson = rememberSaveable(session.queue) { mutableStateOf(!settings.seriesOverlaySeen) }
  LaunchedEffect(lesson.value) { if (lesson.value && !settings.seriesOverlaySeen) changeSettings { it.copy(seriesOverlaySeen = true) } }
  val strings = LocalStrings.current
  AppliedMessages(hub, host)
  LaunchedEffect(state.restored) { if (state.restored && state.isReady) host.showSnackbar(strings.get(S.cleanup_restored_marks)) }
  fun apply() {
    scope.launch {
      val result = session.apply(question::ask)
      if (result.status == ApplyStatus.Cancelled) return@launch
      hub.announce(result, session.queue, null, session::restoreTrashed)
      if (result.isApplied) nav.leave()
    }
  }
  // While marks are being applied, back waits: they could otherwise be discarded or applied twice under the commit.
  val applying = state.applying != null
  OnBack(BackLayer.Selection, applying || finishing || state.pending > 0) { if (applying) Unit else if (finishing) finishing = false else guard = true }
  val grid = settings.isGrid(session.queue.wire)
  val what = tr(session.queue.nameKey())
  val title = if (state.isReady && state.total > 0) tr(S.cleanup_session_title, "what" to what, "index" to (state.decided + 1).coerceAtMost(state.total), "total" to state.total) else what
  CleanupPage(
    title, { if (applying) Unit else if (finishing) finishing = false else if (state.pending > 0) guard = true else nav.leave() }, host,
    actions = { if (!finishing) DoneButton(state.pending, { finishing = true }, enabled = state.isReady) },
  ) {
    if (!finishing) {
      ViewSwitch(grid) { g -> changeSettings { it.withGrid(session.queue.wire, g) } }
      LinearProgressIndicator({ state.decided.toFloat() / state.total.coerceAtLeast(1) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("progress"))
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      when {
        state.load is Load.Failed -> Missing((state.load as Load.Failed).error, session::retry)
        !state.isReady -> Box(Modifier.fillMaxSize().padding(16.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh).testTag("loading"))
        finishing -> SeriesFinish(state, pictures, session, ::apply) { finishing = false }
        state.series.isEmpty() -> Note(CleanupIcons.Keep, tr(S.cleanup_all_clear), "all-clear", tr(S.cleanup_queue_empty))
        grid -> SeriesList(session, state, pictures)
        else -> {
          val top = state.undecided.firstOrNull()
          LaunchedEffect(top == null) { if (top == null) finishing = true }
          if (top != null) SeriesCard(session, hub, state, top, pictures, nav.showDay)
          if (lesson.value && top != null) {
            Lesson(
              listOfNotNull(
                tr(S.cleanup_series_lesson_right) + " →", "← " + tr(S.skip), if (session.queue == CleanupQueue.Bursts) "↑ " + tr(S.stack) else null,
                tr(S.cleanup_series_frames_hint),
              ),
            ) { lesson.value = false }
          }
        }
      }
    }
  }
  TrashConfirm(question)
  if (guard) CloseGuard(state.pending, false, { guard = false; apply() }, { guard = false; session.discard(); nav.leave() }, { guard = false })
}

/** The series on top: big frame, filmstrip, chips, Undo · the button · Skip. */
@Composable
private fun SeriesCard(
  session: SeriesSession, hub: CleanupHub, state: SeriesState, series: CleanupSeries, pictures: CleanupPictures, showDay: ((java.time.LocalDate) -> Unit)?,
) {
  val marks = state.marks
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val scope = rememberCoroutineScope()
  var shown by remember(series.id) { mutableStateOf(series.photos.firstOrNull { it.id in series.suggested }?.id ?: series.photos.first().id) }
  val frame = series.photos.firstOrNull { it.id == shown } ?: series.photos.first()
  val offset = remember(series.id) { Animatable(Offset.Zero, Offset.VectorConverter) }
  val current by rememberUpdatedState(state)
  val canApply = marks.decisionFor(series) != null
  val bursts = session.queue == CleanupQueue.Bursts
  var details by remember { mutableStateOf<RemoteId?>(null) }
  fun go(to: Offset, then: () -> Unit) {
    scope.launch {
      haptics.play(Haptic.Confirm)
      if (!policy.reduced) offset.animateTo(to, policy.movement(Spring.Flight))
      then()
    }
  }
  Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
    val header = if (bursts) tr(S.cleanup_series_burst_header, "count" to series.photos.size, "seconds" to seconds(series)) else tr(S.cleanup_series_copies, "count" to series.photos.size)
    Text(listOfNotNull(header, takenLine(series.photos.first()), series.photos.firstNotNullOfOrNull(::city)).joinToString(" · "), Modifier.testTag("series-header"), style = MaterialTheme.typography.titleSmall)
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
      val width = constraints.maxWidth.toFloat()
      val height = constraints.maxHeight.toFloat()
      val fling = with(LocalDensity.current) { DeckRules.FLING_DP.dp.toPx() }
      var leaning by remember(series.id) { mutableStateOf<Throw?>(null) }
      val kept = marks.shownKept(series, frame.id)
      Box(
        Modifier.fillMaxSize().graphicsLayer { translationX = offset.value.x; translationY = offset.value.y; rotationZ = offset.value.x / width * 6f }
          .clip(MaterialTheme.shapes.large).background(Color.Black).testTag("big-frame")
          .semantics {
            stateDescription = if (kept) "keep" else "trash"
            customActions = listOf(CustomAccessibilityAction("apply") { session.applySeries(series.id) }, CustomAccessibilityAction("skip") { session.skip(series.id); true })
          }
          .clickable(role = Role.Button) { session.flip(series.id, frame.id) }
          .pointerInput(series.id) {
            val tracker = VelocityTracker()
            detectDragGestures(
              onDragStart = { tracker.resetTracking() },
              onDragEnd = {
                val v = tracker.calculateVelocity()
                val o = offset.value
                val way = DeckRules.decide(o, Offset(v.x, v.y), width, height, fling)
                leaning = null
                val s = current
                when {
                  way == Throw.Right && s.marks.decisionFor(series) != null -> go(Offset(width * 1.6f, o.y)) { session.applySeries(series.id) }
                  way == Throw.Left -> go(Offset(-width * 1.6f, o.y)) { session.skip(series.id) }
                  way == Throw.Up && bursts -> go(Offset(o.x, -height * 1.6f)) { session.stackSeries(series.id) }
                  else -> {
                    // A refused apply and a duplicate's swipe up resist and come back.
                    if (way != null) haptics.play(Haptic.Reject)
                    scope.launch { offset.animateTo(Offset.Zero, policy.movement(Spring.Recoil)) }
                  }
                }
              },
              onDragCancel = { leaning = null; scope.launch { offset.animateTo(Offset.Zero, policy.movement(Spring.Recoil)) } },
            ) { change, drag ->
              change.consume()
              tracker.addPosition(change.uptimeMillis, change.position)
              scope.launch { offset.snapTo(offset.value + drag) }
              val now = DeckRules.leaning(offset.value + drag, width, height)
              if (now != leaning) {
                if (now != null) haptics.play(Haptic.ThresholdOn)
                leaning = now
              }
            }
          },
      ) {
        Photo(frame, pictures, Modifier.fillMaxSize(), large = true, fit = ContentScale.Fit)
        if (frame.isVideo) CardVideo(frame, pictures, whole = true, covered = details != null)
        Text(
          tr(S.cleanup_frame_position, "index" to series.photos.indexOf(frame) + 1, "total" to series.photos.size),
          Modifier.align(Alignment.TopStart).padding(12.dp).background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp),
          color = OnPhoto.content, style = MaterialTheme.typography.labelMedium,
        )
        if (frame.id in series.suggested) {
          Text(
            if (bursts) "★ " + tr(S.cleanup_sharpest) else tr(S.cleanup_series_suggested),
            Modifier.align(Alignment.TopEnd).padding(12.dp).background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small).padding(horizontal = 8.dp, vertical = 4.dp).testTag("suggested"),
            color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium,
          )
        }
        val mark = if (kept) Mark.Keep else Mark.Trash
        Text(
          tr(mark.key()),
          Modifier.align(Alignment.BottomStart).padding(12.dp).background(mark.tone(), MaterialTheme.shapes.small).padding(horizontal = 10.dp, vertical = 4.dp).testTag("frame-mark"),
          color = mark.onTone(), fontWeight = FontWeight.Bold,
        )
        RoundButton(CleanupIcons.Info, tr(S.cleanup_photo_details), "frame-info", Modifier.align(Alignment.BottomEnd), tint = OnPhoto.content) { details = frame.id }
        leaning?.let { way ->
          val words = when (way) {
            Throw.Right -> if (canApply) outcomeLabel(marks, series) else tr(S.cleanup_series_keep_one_copy)
            Throw.Left -> tr(S.skip)
            Throw.Up -> if (bursts) tr(S.cleanup_series_apply_stack, "count" to series.photos.size) else ""
          }
          if (words.isNotEmpty()) {
            Text(
              words.uppercase(), Modifier.align(Alignment.Center).background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(12.dp).testTag("stamp"), color = OnPhoto.content,
              style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            )
          }
        }
      }
    }
    Filmstrip(series, marks, pictures, shown) { id -> shown = id; session.flip(series.id, id) }
    Chips(session, series, marks)
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
      DeckButton(CleanupIcons.Undo, tr(S.undo), "undo", state.canUndo, small = true, onClick = session::undo)
      val refused = !canApply
      val danger = marks.outcome(series).kind == OutcomeKind.TrashAll
      val label = outcomeLabel(marks, series)
      if (danger) DangerButton(label, { session.applySeries(series.id) }, Modifier.weight(1f).testTag("apply-series"), enabled = !refused, fill = false)
      else MainButton(label, { session.applySeries(series.id) }, Modifier.weight(1f).testTag("apply-series"), enabled = !refused, fill = false)
      DeckButton(CleanupIcons.Skip, tr(S.skip), "skip", small = true) { session.skip(series.id) }
    }
  }
  details?.let { id ->
    val photo = series.photos.firstOrNull { it.id == id } ?: return@let
    DetailsSheet(photo, hub, session.queue, pictures, null, { details = null }, showDay) { mark ->
      details = null
      session.setFrame(photo.id, mark != Mark.Trash)
    }
  }
}

private fun seconds(series: CleanupSeries): String {
  val times = series.photos.mapNotNull(::takenAt)
  val first = times.minOrNull() ?: return "0"
  val last = times.maxOrNull() ?: return "0"
  return java.time.Duration.between(first, last).seconds.toString()
}

@Composable
private fun Filmstrip(series: CleanupSeries, marks: SeriesMarks, pictures: CleanupPictures, shown: RemoteId, onTap: (RemoteId) -> Unit) {
  val largest = series.photos.maxByOrNull { it.fileSize }?.id
  val sharpest = series.photos.maxByOrNull { (it.width ?: 0).toLong() * (it.height ?: 0) }?.id
  LazyRow(Modifier.fillMaxWidth().testTag("filmstrip"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    items(series.photos, { it.id.toString() }) { photo ->
      val kept = marks.shownKept(series, photo.id)
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
          Modifier.size(64.dp).clip(MaterialTheme.shapes.small)
            .border(3.dp, if (photo.id == shown) MaterialTheme.colorScheme.primary else Color.Transparent, MaterialTheme.shapes.small)
            .clickable(role = Role.Button) { onTap(photo.id) }.testTag("frame:${photo.id}")
            .semantics { stateDescription = if (kept) "keep" else "trash"; contentDescription = takenAtLine(photo) },
        ) {
          Photo(photo, pictures, Modifier.fillMaxSize().graphicsLayer { alpha = if (kept) 1f else .35f })
          if (!kept) Icon(CleanupIcons.Trash, null, Modifier.align(Alignment.Center).size(22.dp), tint = MaterialTheme.colorScheme.error)
        }
        if (marks.isDuplicates) {
          val dims = photo.width?.let { w -> photo.height?.let { h -> "$w×$h" } }
          Text(dims ?: "", style = MaterialTheme.typography.labelSmall, color = if (photo.id == sharpest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
          Text(bytes(photo.fileSize), style = MaterialTheme.typography.labelSmall, color = if (photo.id == largest) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

private fun takenAtLine(photo: de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto) = photo.fileName

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Chips(session: SeriesSession, series: CleanupSeries, marks: SeriesMarks) {
  val all = series.photos.all { marks.isKept(series, it.id) } && !marks.isInstead(series)
  val suggestedOnly = series.photos.all { marks.isKept(series, it.id) == (it.id in series.suggested) } && !marks.isInstead(series)
  val bursts = !marks.isDuplicates
  // At a large font the chips wrap rather than squeeze.
  androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    FilterChip(suggestedOnly, { session.pick(series.id, SeriesPick.Suggested) }, { Text(if (bursts) "★ " + tr(S.cleanup_series_best_only) else tr(S.cleanup_series_suggested_only)) }, Modifier.testTag("chip-suggested"))
    FilterChip(all, { session.pick(series.id, SeriesPick.All) }, { Text(tr(S.cleanup_keep_all)) }, Modifier.testTag("chip-all"))
    FilterChip(marks.isInstead(series), { session.pick(series.id, SeriesPick.Instead) }, { Text(if (bursts) tr(S.cleanup_stack_instead) else tr(S.cleanup_series_not_duplicates)) }, Modifier.testTag("chip-instead"))
  }
}

/** Grid mode: every series in a list, each with its chips and its own button; "Keep the suggestion for all". */
@Composable
private fun SeriesList(session: SeriesSession, state: SeriesState, pictures: CleanupPictures) {
  LazyColumn(Modifier.fillMaxSize().testTag("series-list"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    item("all") {
      SecondButton(tr(S.cleanup_series_keep_suggestion_all), session::keepSuggestionForAll, Modifier.padding(horizontal = 16.dp).testTag("suggestion-for-all"))
    }
    items(state.series, { it.id.toString() }) { series ->
      val marks = state.marks
      val applied = marks.isPending(series)
      Column(Modifier.padding(horizontal = 16.dp).testTag("series:${series.id}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Filmstrip(series, marks, pictures, series.photos.first().id) { id -> session.flip(series.id, id) }
        Chips(session, series, marks)
        val label = outcomeLabel(marks, series)
        // Applied shows filled with its tick; a tap takes it back.
        if (applied) MainButton(label, { session.takeBack(series.id) }, Modifier.testTag("applied"), icon = Icons.Check)
        else SecondButton(label, { session.applySeries(series.id) }, Modifier.testTag("apply"), enabled = marks.decisionFor(series) != null)
      }
    }
  }
}

@Composable
private fun SeriesFinish(state: SeriesState, pictures: CleanupPictures, session: SeriesSession, onApply: () -> Unit, onBack: () -> Unit) {
  val trash = state.toTrash
  var review by remember { mutableStateOf(false) }
  val applying = state.applying
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("finish"), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Text(tr(S.cleanup_finish_to_trash) + " · ${trash.size} · " + bytes(trash.sumOf { it.fileSize }), Modifier.testTag("to-trash"), style = MaterialTheme.typography.titleMedium)
      if (trash.isNotEmpty()) Text(tr(S.cleanup_phone_copies_stay), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (applying != null) {
        Text(tr(S.cleanup_finish_applying, "done" to applying.done, "total" to applying.total), Modifier.testTag("applying"))
        LinearProgressIndicator({ applying.done.toFloat() / applying.total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
      }
      val enabled = applying == null && state.pending > 0
      if (trash.isNotEmpty()) DangerButton(tr(S.cleanup_finish_apply), onApply, Modifier.testTag("apply"), enabled = enabled)
      else MainButton(tr(S.cleanup_finish_apply), onApply, Modifier.testTag("apply"), enabled = enabled)
      if (trash.isNotEmpty()) QuietButton(tr(S.cleanup_finish_review_first, "count" to trash.size), "review", Modifier.fillMaxWidth()) { review = !review }
      if (review) {
        Text(tr(S.cleanup_finish_review_hint))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          for (photo in trash) Photo(photo, pictures, Modifier.size(84.dp).clip(MaterialTheme.shapes.small).clickable { session.rescue(photo.id) }.testTag("tile:${photo.id}"))
        }
      }
      QuietButton(tr(S.cleanup_finish_keep_going), "keep-going", Modifier.fillMaxWidth(), onClick = onBack)
    }
  }
}

