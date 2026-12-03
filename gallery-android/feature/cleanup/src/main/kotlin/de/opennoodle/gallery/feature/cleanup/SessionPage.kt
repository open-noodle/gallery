package de.opennoodle.gallery.feature.cleanup

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CleanupSettings
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.cleanup.ApplyResult
import de.opennoodle.gallery.core.rest.cleanup.ApplyStatus
import de.opennoodle.gallery.core.rest.cleanup.BlurReason
import de.opennoodle.gallery.core.rest.cleanup.CleanupFilters
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.CleanupPhoto
import de.opennoodle.gallery.core.rest.cleanup.CleanupQueue
import de.opennoodle.gallery.core.rest.cleanup.HogType
import de.opennoodle.gallery.core.rest.cleanup.Load
import de.opennoodle.gallery.core.rest.cleanup.Mark
import de.opennoodle.gallery.core.rest.cleanup.PhotoDetails
import de.opennoodle.gallery.core.rest.cleanup.PhotoSession
import de.opennoodle.gallery.core.rest.cleanup.SessionState
import de.opennoodle.gallery.core.rest.cleanup.Strictness
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.core.rest.cleanup.nextUnreviewedDay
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

/** Where a session leads. [openPhoto] is null while there is no viewer (slice 15); [nextDay] replaces the session with another day's. */
@Stable
class SessionNav(val leave: () -> Unit, val nextDay: (monthDay: Int) -> Unit, val openPhoto: ((RemoteId) -> Unit)? = null)

/** The phases of a session page. Kept across a process death, as the marks are. */
internal enum class Phase { Cards, Finish, Review, Done }

/**
 * One session screen for the rewind and every photo queue (`cleanup_session_scaffold.dart`): the same bar, Swipe or Grid, the progress,
 * the deck or the grid, Done with its count, and the finish phase. Nothing reaches the server before Apply.
 */
@Composable
fun SessionPage(
  session: PhotoSession,
  hub: CleanupHub,
  settings: CleanupSettings,
  changeSettings: ((CleanupSettings) -> CleanupSettings) -> Unit,
  pictures: CleanupPictures,
  nav: SessionNav,
) {
  LaunchedEffect(session) { session.start() }
  val state by session.state.collectAsStateWithLifecycle()
  val support by hub.support.collectAsStateWithLifecycle()
  val host = remember { SnackbarHostState() }
  val question = remember { TrashQuestion() }
  val scope = rememberCoroutineScope()
  var phase by rememberSaveable(session.key) { mutableStateOf(Phase.Cards) }
  var guard by remember { mutableStateOf(false) }
  var lastFinish by remember { mutableStateOf<ApplyResult?>(null) }
  // The first deck's lesson stays for this visit; it counts as seen as soon as it shows (the web explainer's rule).
  var lesson by rememberSaveable(session.key) { mutableStateOf(!settings.overlaySeen) }
  LaunchedEffect(lesson) { if (lesson && !settings.overlaySeen) changeSettings { it.copy(overlaySeen = true) } }
  val strings = LocalStrings.current
  AppliedMessages(hub, host)
  LaunchedEffect(state.restored) { if (state.restored && state.isReady) host.showSnackbar(strings.get(S.cleanup_restored_marks)) }
  val rewind = session.key.queue == CleanupQueue.Rewind

  fun leaveWith(result: ApplyResult) {
    hub.announce(result, session.key.queue, if (rewind) state.decided + 1 else null, session::restoreTrashed)
    nav.leave()
  }

  fun apply(finish: Boolean, keepRest: Boolean) {
    scope.launch {
      val result = if (finish) session.finishDay(keepRest, question::ask) else session.applyAndStop(question::ask)
      when {
        result.status == ApplyStatus.Cancelled -> Unit
        !result.isApplied -> hub.announce(result, session.key.queue, null, session::restoreTrashed)
        result.dayCompleted -> {
          lastFinish = result
          phase = Phase.Done
          if (result.undoable) hub.announce(result, session.key.queue, null, session::restoreTrashed)
        }
        else -> leaveWith(result)
      }
    }
  }

  OnBack(BackLayer.Selection, phase != Phase.Cards || state.pending > 0) {
    when (phase) {
      Phase.Review -> phase = Phase.Finish
      Phase.Finish -> phase = Phase.Cards
      Phase.Done -> nav.leave()
      Phase.Cards -> guard = true
    }
  }

  val grid = settings.isGrid(session.key.queue.wire)
  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
        val what = session.key.monthDay?.let { dayName(it) } ?: tr(session.key.queue.nameKey())
        val title = if (state.isReady && state.total > 0) tr(S.cleanup_session_title, "what" to what, "index" to (state.decided + 1).coerceAtMost(state.total), "total" to state.total) else what
        CleanupBar({ if (state.pending > 0 && phase == Phase.Cards) guard = true else if (phase == Phase.Cards || phase == Phase.Done) nav.leave() else phase = Phase.Cards }, title) {
          if (phase == Phase.Cards) {
            DoneButton(state.pending, { phase = Phase.Finish }, enabled = state.isReady)
            SessionMenu(session, state, settings, changeSettings, grid) { lesson = true }
          }
        }
        if (phase == Phase.Cards || phase == Phase.Finish) {
          ViewSwitch(grid) { g -> changeSettings { it.withGrid(session.key.queue.wire, g) } }
          Progress(state)
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
          when {
            phase == Phase.Done -> DayDone(state, support, lastFinish, nav)
            state.load is Load.Failed -> Missing((state.load as Load.Failed).error, session::retry)
            !state.isReady -> Skeleton(grid)
            phase == Phase.Finish -> Finish(state, rewind, { apply(it.first, it.second) }, { phase = Phase.Review }, { phase = Phase.Cards })
            phase == Phase.Review -> Review(state, pictures, session::rescue)
            grid -> PhotoGrid(session, state, pictures, settings, changeSettings, hub)
            state.undecided.isEmpty() && state.photos.isEmpty() && !state.hasMore ->
              Note(CleanupIcons.Keep, tr(S.cleanup_all_clear) + "\n" + tr(S.cleanup_queue_empty), "all-clear")
            else -> Cards(session, state, pictures, settings, hub, nav, lesson, { lesson = false }) { phase = Phase.Finish }
          }
        }
      }
      SnackbarHost(host, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
    }
  }
  TrashConfirm(question)
  if (guard) {
    CloseGuard(
      state.pending, rewind,
      onApply = { guard = false; apply(finish = false, keepRest = false) },
      onDiscard = { guard = false; session.discard(); nav.leave() },
      onStay = { guard = false },
    )
  }
}

/** Swipe or Grid, the same everywhere, also while loading so that nothing jumps. */
@Composable
private fun ViewSwitch(grid: Boolean, onChange: (Boolean) -> Unit) {
  SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("view")) {
    SegmentedButton(!grid, { onChange(false) }, SegmentedButtonDefaults.itemShape(0, 2), Modifier.testTag("view-swipe"), icon = { Icon(CleanupIcons.Cards, null, Modifier.size(18.dp)) }) {
      Text(tr(S.cleanup_menu_swipe))
    }
    SegmentedButton(grid, { onChange(true) }, SegmentedButtonDefaults.itemShape(1, 2), Modifier.testTag("view-grid"), icon = { Icon(CleanupIcons.Grid, null, Modifier.size(18.dp)) }) {
      Text(tr(S.cleanup_mode_grid))
    }
  }
}

/** How far: one segment per year in a rewind, with the current year's line above it. */
@Composable
private fun Progress(state: SessionState) {
  val total = state.total.coerceAtLeast(1)
  val years = state.years
  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("progress")) {
    if (years.size > 1) {
      val current = years.firstOrNull { y -> y.photos.any { it.id !in state.marks } } ?: years.last()
      val ago = java.time.LocalDate.now().year - current.year
      Text("${current.year} · " + tr(S.cleanup_years_ago, "count" to ago), Modifier.testTag("year-line"), style = MaterialTheme.typography.labelMedium)
      Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(4.dp)) {
        for (y in years) {
          val done = y.count - y.photos.count { it.id !in state.marks }
          LinearProgressIndicator({ done.toFloat() / y.count.coerceAtLeast(1) }, Modifier.weight(y.count.coerceAtLeast(1).toFloat()).height(6.dp).testTag("segment:${y.year}"))
        }
      }
    } else {
      LinearProgressIndicator({ state.decided.toFloat() / total }, Modifier.fillMaxWidth().height(6.dp))
    }
  }
}

@Composable
private fun Skeleton(grid: Boolean) {
  Box(Modifier.fillMaxSize().padding(16.dp).testTag("loading"), Alignment.Center) {
    if (grid) {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(5) { Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { repeat(4) { Box(Modifier.size(84.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) } } }
      }
    } else {
      Box(Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh))
    }
  }
}

/** The deck, with the first-run lesson over it and the details sheet one tap away. */
@Composable
private fun Cards(
  session: PhotoSession, state: SessionState, pictures: CleanupPictures, settings: CleanupSettings, hub: CleanupHub, nav: SessionNav, lesson: Boolean,
  onLessonDone: () -> Unit, onEnd: () -> Unit,
) {
  val cards = state.undecided
  var details by remember { mutableStateOf<CleanupPhoto?>(null) }
  // The last card decided leads to the finish screen; more may still come from the server.
  LaunchedEffect(cards.isEmpty(), state.hasMore, state.loadingMore) { if (cards.isEmpty() && !state.hasMore && state.photos.isNotEmpty()) onEnd() }
  val now = java.time.LocalDate.now().year
  val line: @Composable (CleanupPhoto) -> String = { photo ->
    if (session.key.queue == CleanupQueue.Rewind) {
      val year = photo.year
      if (year != null) "$year · " + tr(S.cleanup_years_ago, "count" to now - year) else ""
    } else takenLine(photo)
  }
  Box(Modifier.fillMaxSize()) {
    Deck(cards, pictures, session.key.queue, settings.buttons, state.canUndo, { photo, mark -> session.mark(photo.id, mark) }, session::undo, { details = it }, nav.openPhoto, line, Modifier.fillMaxSize())
    if (lesson && cards.isNotEmpty()) {
      Lesson(listOf(tr(S.cleanup_shortcut_keep) + " →", "← " + tr(S.trash), "↑ " + tr(S.favorite), tr(S.cleanup_overlay_nothing_deleted)), onLessonDone)
    }
  }
  details?.let { photo ->
    DetailsSheet(photo, hub, session.key.queue, pictures, nav.openPhoto, { details = null }) { mark -> details = null; session.mark(photo.id, mark) }
  }
}

/** The first-run lesson, and the one "How it works" plays again. */
@Composable
internal fun Lesson(lines: List<String>, onDone: () -> Unit) {
  Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)).testTag("lesson"), Alignment.Center) {
    Column(Modifier.widthIn(max = 360.dp).padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
      for (l in lines) Text(l, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
      Button(onDone, Modifier.heightIn(min = 48.dp).testTag("got-it")) { Text(tr(S.cleanup_overlay_got_it)) }
    }
  }
}

@Composable
private fun SessionMenu(
  session: PhotoSession, state: SessionState, settings: CleanupSettings, changeSettings: ((CleanupSettings) -> CleanupSettings) -> Unit, grid: Boolean,
  onLesson: () -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  var filters by remember { mutableStateOf(false) }
  Box {
    IconButton({ open = true }, Modifier.testTag("menu")) { Icon(CleanupIcons.More, tr(S.more)) }
    DropdownMenu(open, { open = false }) {
      DropdownMenuItem({ Text(tr(if (grid) S.cleanup_menu_swipe else S.cleanup_mode_grid)) }, { open = false; changeSettings { it.withGrid(session.key.queue.wire, !grid) } }, Modifier.testTag("menu-view"))
      DropdownMenuItem(
        { Text(tr(if (settings.buttons) S.cleanup_deck_mode_swipe else S.cleanup_deck_mode_buttons)) },
        { open = false; changeSettings { it.copy(buttons = !it.buttons) } }, Modifier.testTag("menu-mode"),
      )
      if (state.filters != null) DropdownMenuItem({ Text(tr(S.filters)) }, { open = false; filters = true }, Modifier.testTag("menu-filters"))
      DropdownMenuItem({ Text(tr(S.cleanup_how_it_works)) }, { open = false; onLesson() }, Modifier.testTag("menu-how"))
    }
  }
  val current = state.filters
  if (filters && current != null) {
    val scope = rememberCoroutineScope()
    FiltersSheet(session.key.queue, current, { filters = false }) { next -> scope.launch { session.setFilters(next) } }
  }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FiltersSheet(queue: CleanupQueue, filters: CleanupFilters, onClose: () -> Unit, onChange: (CleanupFilters) -> Unit) {
  ModalBottomSheet(onClose, Modifier.semantics { testTagsAsResourceId = true }.testTag("filters")) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      if (queue == CleanupQueue.Blurry) {
        Text(tr(S.cleanup_strictness), style = MaterialTheme.typography.titleSmall)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (s in Strictness.entries) FilterChip(filters.strictness == s, { onChange(filters.copy(strictness = s)) }, { Text(tr(s.key())) }, Modifier.testTag("strictness:${s.wire}"))
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (r in BlurReason.entries) {
            FilterChip(filters.reason == r, { onChange(filters.copy(reason = r)) }, { Text(if (r == BlurReason.All) tr(S.all) else tr(r.key())) }, Modifier.testTag("reason:${r.wire}"))
          }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(tr(S.cleanup_hide_faces), Modifier.weight(1f))
          Switch(filters.hideFaces, { onChange(filters.copy(hideFaces = it)) }, Modifier.testTag("hide-faces"))
        }
      }
      if (queue == CleanupQueue.SpaceHogs) {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (t in HogType.entries) FilterChip(filters.type == t, { onChange(filters.copy(type = t)) }, { Text(tr(t.key())) }, Modifier.testTag("type:${t.wire}"))
        }
        Text(tr(S.cleanup_min_size), style = MaterialTheme.typography.titleSmall)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          for (mib in listOf(50L, 100L, 250L, 500L, 1024L)) {
            val size = mib shl 20
            FilterChip(filters.minSize == size, { onChange(filters.copy(minSize = size)) }, { Text(bytes(size)) }, Modifier.testTag("min:$mib"))
          }
        }
      }
    }
  }
}

private fun Strictness.key() = when (this) {
  Strictness.Lenient -> S.cleanup_strictness_lenient
  Strictness.Balanced -> S.cleanup_strictness_balanced
  Strictness.Strict -> S.cleanup_strictness_strict
}

private fun HogType.key() = when (this) {
  HogType.All -> S.all
  HogType.Image -> S.photos
  HogType.Video -> S.videos
}

/**
 * The grid. The rewind's has year sections, each with "Keep all remaining", and a tap steps a tile's mark (none, keep, favourite,
 * trash). A queue's selects: a tap picks a tile, the bar marks what is picked. A long press opens the details either way.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoGrid(
  session: PhotoSession, state: SessionState, pictures: CleanupPictures, settings: CleanupSettings, changeSettings: ((CleanupSettings) -> CleanupSettings) -> Unit, hub: CleanupHub,
) {
  val rewind = session.key.queue == CleanupQueue.Rewind
  var picked by remember { mutableStateOf(emptySet<RemoteId>()) }
  var details by remember { mutableStateOf<CleanupPhoto?>(null) }
  val grid = rememberLazyGridState()
  val nearEnd by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - 12 } }
  LaunchedEffect(nearEnd, state.photos.size) { if (nearEnd && !rewind) session.loadMore() }
  val now = java.time.LocalDate.now().year
  Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize().testTag("grid"), grid, PaddingValues(start = 8.dp, end = 8.dp, bottom = 120.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      fun tiles(photos: List<CleanupPhoto>) = items(photos, { it.id.toString() }) { photo ->
        Tile(photo, pictures, state.marks[photo.id], photo.id in picked, session.key.queue, {
          if (rewind) session.cycle(photo.id) else picked = if (photo.id in picked) picked - photo.id else picked + photo.id
        }) { details = photo }
      }
      if (rewind) {
        for (year in state.years) {
          item("year:${year.year}", span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
              val city = de.opennoodle.gallery.core.rest.cleanup.dominantCity(year.photos)
              Text(
                listOfNotNull(tr(S.cleanup_years_ago, "count" to now - year.year), city, tr(S.cleanup_photo_count, "count" to year.count)).joinToString(" · "),
                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
              )
              TextButton({ session.keepTheRest(year.year) }, Modifier.heightIn(min = 48.dp).testTag("keep-rest:${year.year}")) { Text(tr(S.cleanup_keep_all_remaining)) }
            }
          }
          tiles(year.photos)
        }
      } else {
        tiles(state.photos)
      }
    }
    if (!rewind) {
      SelectionBar(picked, state, Modifier.align(Alignment.BottomCenter), { picked = state.photos.map { it.id }.toSet() }) { mark ->
        session.markMany(picked.toList(), mark)
        picked = emptySet()
      }
    }
    val hint = rememberSaveable { !settings.gridHintSeen }
    if (hint) {
      Text(
        tr(S.cleanup_grid_hold_hint), Modifier.align(Alignment.TopCenter).padding(8.dp).background(MaterialTheme.colorScheme.inverseSurface, CircleShape).padding(horizontal = 14.dp, vertical = 8.dp).testTag("hold-hint"),
        color = MaterialTheme.colorScheme.inverseOnSurface,
      )
      LaunchedEffect(Unit) { if (!settings.gridHintSeen) changeSettings { it.copy(gridHintSeen = true) } }
    }
  }
  details?.let { photo ->
    DetailsSheet(photo, hub, session.key.queue, pictures, null, { details = null }) { mark -> details = null; session.mark(photo.id, mark) }
  }
}

/** A tile with its mark as on web: keep and favourite a ring and a badge, trash a faded tile with its word. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(photo: CleanupPhoto, pictures: CleanupPictures, mark: Mark?, picked: Boolean, queue: CleanupQueue, onTap: () -> Unit, onHold: () -> Unit) {
  val ring = when (mark) {
    Mark.Keep -> KEEP
    Mark.Favorite -> FAVORITE
    else -> if (picked) MaterialTheme.colorScheme.primary else Color.Transparent
  }
  val said = listOfNotNull(takenLine(photo), mark?.let { tr(it.key()) }, if (picked) tr(S.selected) else null).joinToString(", ")
  Box(
    Modifier.aspectRatio(if (queue == CleanupQueue.Screenshots) 9f / 19.5f else 1f).clip(RoundedCornerShape(6.dp)).border(3.dp, ring, RoundedCornerShape(6.dp))
      .combinedClickable(onLongClick = onHold, role = Role.Button, onClick = onTap).testTag("tile:${photo.id}")
      .semantics { contentDescription = said; stateDescription = mark?.wire ?: "" },
  ) {
    Photo(photo, pictures, Modifier.fillMaxSize().graphicsLayer { alpha = if (mark == Mark.Trash) .35f else 1f }, fit = if (queue == CleanupQueue.Screenshots) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop)
    when (mark) {
      Mark.Trash -> Text(tr(S.trash), Modifier.align(Alignment.Center).background(MaterialTheme.colorScheme.error, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp), color = MaterialTheme.colorScheme.onError, style = MaterialTheme.typography.labelSmall)
      Mark.Keep, Mark.Favorite -> Icon(
        if (mark == Mark.Keep) CleanupIcons.Keep else CleanupIcons.Favorite, null,
        Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).background(ring, CircleShape).padding(3.dp), tint = Color.White,
      )
      null -> Unit
    }
  }
}

internal fun Mark.key() = when (this) {
  Mark.Keep -> S.cleanup_shortcut_keep
  Mark.Favorite -> S.favorite
  Mark.Trash -> S.trash
}

@Composable
private fun SelectionBar(picked: Set<RemoteId>, state: SessionState, modifier: Modifier, onAll: () -> Unit, onMark: (Mark) -> Unit) {
  Surface(modifier.padding(12.dp).testTag("selection-bar"), shape = RoundedCornerShape(24.dp), tonalElevation = 6.dp, shadowElevation = 6.dp) {
    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
      if (picked.isEmpty()) {
        TextButton(onAll, Modifier.heightIn(min = 48.dp).testTag("select-all")) { Text(tr(S.select_all)) }
      } else {
        val size = state.photos.filter { it.id in picked }.sumOf { it.fileSize }
        Text(tr(S.selected_count, "count" to picked.size) + " · " + bytes(size), Modifier.padding(horizontal = 8.dp))
        IconButton({ onMark(Mark.Keep) }, Modifier.testTag("bar-keep")) { Icon(CleanupIcons.Keep, tr(S.cleanup_shortcut_keep), tint = KEEP) }
        IconButton({ onMark(Mark.Favorite) }, Modifier.testTag("bar-favorite")) { Icon(CleanupIcons.Favorite, tr(S.favorite), tint = FAVORITE) }
        TextButton({ onMark(Mark.Trash) }, Modifier.heightIn(min = 48.dp).testTag("bar-trash")) { Text(tr(S.cleanup_trash_selected, "count" to picked.size), color = MaterialTheme.colorScheme.error) }
      }
    }
  }
}

/**
 * Done: what was decided, how far, and the ways on. All decided in a rewind: finish the day. Part way: apply and stop, or keep the rest
 * and finish. A queue applies. With trash: review it first, and the photos on this phone stay.
 */
@Composable
private fun Finish(state: SessionState, rewind: Boolean, onApply: (Pair<Boolean, Boolean>) -> Unit, onReview: () -> Unit, onBack: () -> Unit) {
  val trash = state.count(Mark.Trash)
  val all = state.undecided.isEmpty() && !state.hasMore
  val applying = state.applying
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("finish"),
    verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
      Count(tr(S.cleanup_day_done_kept), state.count(Mark.Keep), "kept")
      Count(tr(S.favorite), state.count(Mark.Favorite), "favorited")
      Count(tr(S.cleanup_finish_to_trash) + if (trash > 0) " · " + bytes(state.bytesOf(Mark.Trash)) else "", trash, "to-trash")
      if (!all) Text(tr(S.cleanup_finish_gone_through, "done" to state.decided, "total" to state.total), Modifier.testTag("gone-through"), color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (trash > 0) Text(tr(S.cleanup_phone_copies_stay), Modifier.testTag("phone-copies"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (applying != null) {
        Text(tr(S.cleanup_finish_applying, "done" to applying.done, "total" to applying.total), Modifier.testTag("applying"))
        LinearProgressIndicator({ applying.done.toFloat() / applying.total.coerceAtLeast(1) }, Modifier.fillMaxWidth())
      }
      val busy = applying != null
      val danger = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
      when {
        rewind && all -> Button(
          { onApply(true to false) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("finish-day"), enabled = !busy, colors = if (trash > 0) danger else ButtonDefaults.buttonColors(),
        ) { Text(if (trash > 0) tr(S.cleanup_finish_move_and_finish, "count" to trash) else tr(S.cleanup_finish_day)) }
        rewind -> {
          Button({ onApply(false to false) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("apply-stop"), enabled = !busy && state.pending > 0) { Text(tr(S.cleanup_finish_apply_and_stop)) }
          OutlinedButton({ onApply(true to true) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("keep-rest-finish"), enabled = !busy) { Text(tr(S.cleanup_finish_keep_rest)) }
        }
        else -> Button({ onApply(false to false) }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("apply"), enabled = !busy && state.pending > 0, colors = if (trash > 0) danger else ButtonDefaults.buttonColors()) {
          Text(if (trash > 0) tr(S.cleanup_move_to_trash, "count" to trash) else tr(S.cleanup_finish_apply))
        }
      }
      if (trash > 0) TextButton(onReview, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("review")) { Text(tr(S.cleanup_finish_review_first, "count" to trash)) }
      TextButton(onBack, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("keep-going"), enabled = !busy) { Text(tr(S.cleanup_finish_keep_going)) }
    }
  }
}

@Composable
private fun Count(label: String, count: Int, tag: String) {
  Row(Modifier.fillMaxWidth().testTag(tag).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    Text("$count", style = MaterialTheme.typography.headlineSmall)
  }
}

/** "Review the N first": the photos marked for trash; a tap keeps one instead. */
@Composable
private fun Review(state: SessionState, pictures: CleanupPictures, onRescue: (RemoteId) -> Unit) {
  val trash = state.photos.filter { state.marks[it.id] == Mark.Trash }
  Column(Modifier.fillMaxSize()) {
    Text(tr(S.cleanup_finish_review_hint), Modifier.padding(16.dp))
    LazyVerticalGrid(GridCells.Adaptive(96.dp), Modifier.fillMaxSize().testTag("review-grid"), contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      items(trash, { it.id.toString() }) { photo ->
        Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp)).combinedClickableCompat { onRescue(photo.id) }.testTag("tile:${photo.id}")) { Photo(photo, pictures, Modifier.fillMaxSize()) }
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit) = combinedClickable(role = Role.Button, onClick = onClick)

/** A finished day: what it came to, the streak, the next day, and the way back. */
@Composable
private fun DayDone(state: SessionState, support: Support, result: ApplyResult?, nav: SessionNav) {
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val ring = remember { androidx.compose.animation.core.Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) {
    haptics.play(Haptic.Confirm)
    ring.animateTo(1f, policy.movement(Spring.Gentle))
  }
  val monthDay = state.key.monthDay ?: return
  val calendar = (support as? Support.Supported)?.calendar
  val next = calendar?.let { nextUnreviewedDay(it.days, monthDay) }
  Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("day-done"), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
    androidx.compose.material3.CircularProgressIndicator({ ring.value }, Modifier.size(120.dp), strokeWidth = 10.dp)
    Text(tr(S.cleanup_day_done_title, "date" to dayName(monthDay, long = true)), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
    result?.let {
      Text(tr(S.cleanup_day_done_kept) + " ${it.kept} · " + tr(S.cleanup_day_done_trashed) + " ${it.trashed.size}", Modifier.testTag("day-counts"))
    }
    calendar?.let { Text(tr(S.cleanup_streak, "count" to it.streak), Modifier.testTag("streak"), color = MaterialTheme.colorScheme.primary) }
    Spacer(Modifier.height(12.dp))
    if (next != null) {
      val photos = calendar.day(next)?.photos ?: 0
      Button({ nav.nextDay(next) }, Modifier.fillMaxWidth().widthIn(max = 480.dp).heightIn(min = 52.dp).testTag("next-day")) {
        Text(tr(S.cleanup_day_done_next, "date" to dayName(next)) + " · " + tr(S.cleanup_photo_count, "count" to photos))
      }
    }
    TextButton(nav.leave, Modifier.heightIn(min = 48.dp).testTag("back-to-cleanup")) { Text(tr(S.cleanup_day_done_hub)) }
  }
}

/**
 * The details of a photo: what its card knows at once, then what the server adds (`GET /assets/{id}`, `GET /albums?assetId=`). A
 * failure there leaves what the card had. Keep, Favourite and Trash close it and mark the photo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DetailsSheet(
  photo: CleanupPhoto, hub: CleanupHub, queue: CleanupQueue, pictures: CleanupPictures, openPhoto: ((RemoteId) -> Unit)?, onClose: () -> Unit, onMark: ((Mark) -> Unit)?,
) {
  val details by produceState<PhotoDetails?>(null, photo.id) { value = runCatching { hub.server.details(photo.id) }.getOrNull() }
  val albums by produceState<List<String>?>(null, photo.id) { value = runCatching { hub.server.albumsOf(photo.id) }.getOrNull() }
  ModalBottomSheet(onClose, Modifier.semantics { testTagsAsResourceId = true }.testTag("details")) {
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Photo(photo, pictures, Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(16.dp)), large = true, fit = androidx.compose.ui.layout.ContentScale.Fit)
      Text(takenLine(photo), style = MaterialTheme.typography.titleMedium)
      city(photo)?.let { Text(it) }
      val d = details
      val dims = (d?.width ?: photo.width)?.let { w -> (d?.height ?: photo.height)?.let { h -> "$w × $h" } }
      Text(listOfNotNull(d?.fileName ?: photo.fileName, dims, bytes(photo.fileSize)).joinToString(" · "), Modifier.testTag("details-file"))
      d?.camera?.let { Text(listOfNotNull(it, d.lens).joinToString(" · "), Modifier.testTag("details-camera")) }
      d?.exposure?.let { Text(it) }
      d?.people?.takeIf { it.isNotEmpty() }?.let { Text(it.joinToString(", ")) }
      albums?.takeIf { it.isNotEmpty() }?.let { Text(tr(S.cleanup_in_album) + ": " + it.joinToString(", "), Modifier.testTag("details-albums")) }
      if (queue == CleanupQueue.Blurry) photo.reason?.let { r -> Text(tr(r.key()) + (photo.sharpness?.let { " · " + tr(S.cleanup_sharpness) + " ${Math.round(it)}" } ?: "")) }
      if (openPhoto != null) TextButton({ onClose(); openPhoto(photo.id) }, Modifier.heightIn(min = 48.dp).testTag("details-open")) { Text(tr(S.cleanup_open_in_library)) }
      if (onMark != null) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
          OutlinedButton({ onMark(Mark.Keep) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("details-keep")) { Text(tr(S.cleanup_shortcut_keep)) }
          OutlinedButton({ onMark(Mark.Favorite) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("details-favorite")) { Text(tr(S.favorite)) }
          OutlinedButton({ onMark(Mark.Trash) }, Modifier.weight(1f).heightIn(min = 48.dp).testTag("details-trash")) { Text(tr(S.trash), color = MaterialTheme.colorScheme.error) }
        }
      }
    }
  }
}
