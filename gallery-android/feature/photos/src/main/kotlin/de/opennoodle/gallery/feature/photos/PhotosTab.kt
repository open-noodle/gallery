package de.opennoodle.gallery.feature.photos

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.backup.TileUpload
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.DisplayGroup
import de.opennoodle.gallery.ui.design.shell.DisplayOption
import de.opennoodle.gallery.ui.design.shell.DisplayOptions
import de.opennoodle.gallery.ui.design.shell.DisplayOptionsButton
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.FactsLoader
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridSelection
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.MarkRules
import de.opennoodle.gallery.ui.timeline.PhotoPlaces
import de.opennoodle.gallery.ui.timeline.RowUploads
import de.opennoodle.gallery.ui.timeline.SelectionOnGrid
import de.opennoodle.gallery.ui.timeline.TileUploads
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.TimelineState
import de.opennoodle.gallery.ui.timeline.AppGridWords
import de.opennoodle.gallery.ui.timeline.rememberTimeOnScreen
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.Json

/** What the Photos tab hands on. Slice 15 opens the photo, slice 16 acts on what is selected, slice 25 fills the lane. */
@Stable
class PhotosHooks(
  /** A photo was tapped; [PhotoPlaces] says where it is, now and when it comes back. */
  val open: (RowKey, PhotoPlaces) -> Unit = { _, _ -> },
  /** A finger rests on it. */
  val preload: (RowKey) -> Unit = {},
  val setUpBackup: (() -> Unit)? = null,
  val uploads: Flow<Map<RowKey, TileUpload>> = emptyFlow(),
  val lane: (@Composable () -> Unit)? = null,
)

/** The Photos tab: every photo, and why there is none. [pictures] outlive the page and belong to whoever made them. */
@Composable
fun PhotosTab(host: TabHost, model: PhotosModel, pictures: GridPictures, modifier: Modifier = Modifier, hooks: PhotosHooks = remember { PhotosHooks() }) {
  val state by model.state.collectAsStateWithLifecycle()
  val settings by model.grid.collectAsStateWithLifecycle()
  val timeline = rememberTimelineState()
  val strings = LocalStrings.current
  val scope = rememberCoroutineScope()
  val content = state.content
  val snapshot = (content as? PhotosContent.Photos)?.snapshot
  val canSelect = !host.policy.readOnly

  KeepSelection(model)
  val chosen by model.selection.collectAsStateWithLifecycle()
  val selection = remember(chosen) { chosen?.let(::SelectionOnGrid) }
  val selectionState by remember(chosen) { chosen?.state ?: NothingSelected }.collectAsStateWithLifecycle()
  val count = selectionState.size
  LaunchedEffect(canSelect, chosen) { if (!canSelect) chosen?.clear() }
  OnBack(BackLayer.Selection, count > 0) { chosen?.clear() }

  val uploads = remember { RowUploads() }
  LaunchedEffect(hooks.uploads) {
    hooks.uploads.collect { tiles ->
      uploads.set(tiles.mapValues { it.value.mark })
      timeline.redraw()
    }
  }

  val facts = remember(model, strings, scope) {
    val words = AppGridWords(strings)
    FactsLoader(scope, model::marks, words::count) { timeline.redraw() }.also { it.start() }
  }

  // ---- the shell's header and dock
  val told = rememberTimeOnScreen(timeline, snapshot, settings.dayHeadings)
  val selectedText = if (count > 0) tr(S.selected_count, "count" to count) else null
  val options = displayOptions(state, settings, timeline, model)
  SideEffect {
    host.title = when {
      selectedText != null -> TabTitle(selectedText, order = count.toLong(), kind = KIND_SELECTED)
      told != null && snapshot != null -> TabTitle(told.line, told.under.ifEmpty { null }, told.order, KIND_TIME)
      else -> null
    }
    host.selecting = count > 0
  }
  val stopSelecting = tr(S.close)
  LaunchedEffect(host, options, count > 0, chosen) {
    host.actions = {
      if (count > 0) IconButton({ chosen?.clear() }, Modifier.testTag("stop-selecting")) { Icon(Icons.Close, stopSelecting) }
      // Until slice 14 brings the row of Years, Months and All, which has a place for it.
      else DisplayOptionsButton(options)
    }
  }
  DisposableEffect(host) {
    onDispose {
      host.title = null
      host.actions = null
      host.selecting = false
    }
  }
  LaunchedEffect(host, timeline) { host.taps.collect { if (it.again) timeline.scrollToTop() } }

  // Chosen in the settings, it starts there again.
  LaunchedEffect(settings.density, settings.tilesPerRow) { if (settings.density == null) timeline.snapTo(Levels.of(settings.tilesPerRow)) }

  // The time a start takes is until there are photos, or it is known that there are none.
  var shown by remember { mutableStateOf(false) }
  ReportDrawnWhen { shown || content is PhotosContent.Empty || content == PhotosContent.Failed }

  val room = gridRoom(host)
  val currentHooks by rememberUpdatedState(hooks)
  val currentSnapshot by rememberUpdatedState(snapshot)
  val listener = remember(timeline, host, model) {
    object : GridListener {
      override fun onOpen(position: Int) {
        val row = currentSnapshot?.takeIf { position < it.size }?.key(position) ?: return
        timeline.places?.let { currentHooks.open(row, it) }
      }

      override fun onPress(position: Int) {
        currentSnapshot?.takeIf { position < it.size }?.let { currentHooks.preload(it.key(position)) }
      }

      override fun onShown() {
        shown = true
      }

      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = host.dock.scrolled(by, offset, atEnd)

      override fun onLevel(level: Int) = model.change { it.copy(density = level) }
    }
  }
  Box(modifier.fillMaxSize().testTag("page:${host.tab}")) {
    Timeline(
      timeline,
      // An empty list is drawn as nothing, an unknown one as its skeleton.
      snapshot ?: if (content == PhotosContent.Loading) null else noPhotos,
      pictures,
      list = state.view,
      modifier = Modifier.fillMaxSize().testTag("grid"),
      room = room,
      options = TimelineOptions(
        level = settings.density?.coerceIn(0, Levels.last) ?: Levels.of(settings.tilesPerRow),
        style = GridStyle(dayHeadings = settings.dayHeadings),
        rules = MarkRules.of(TimelineScope.Main(state.view), settings.storageIndicator, settings.spaceBadges),
        smoothScrubbing = settings.smoothScrubbing,
        isSelectable = canSelect,
      ),
      facts = facts,
      selection = selection ?: GridSelection.None,
      selectionVersion = selectionState.version,
      uploads = uploads,
      listener = listener,
      hold = !host.isShown,
      lane = hooks.lane.takeIf { snapshot != null && count == 0 },
    )
    if (snapshot == null) {
      EmptyPhotos(
        content, state.view, EmptyActions({ model.choose(LibraryView.Both) }, model::retry, hooks.setUpBackup),
        Modifier.padding(top = host.room.top, bottom = host.room.bottom),
      )
    }
  }
}

/** The shell says what it covers with the system's bars; the grid wants to know them apart. */
@Composable
private fun gridRoom(host: TabHost): GridRoom {
  val top: Dp = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
  val bottom: Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  return GridRoom(top, bottom, (host.room.top - top).coerceAtLeast(0.dp), (host.room.bottom - bottom).coerceAtLeast(0.dp))
}

@Composable
private fun displayOptions(state: PhotosState, settings: PhotoGridSettings, timeline: TimelineState, model: PhotosModel): DisplayOptions {
  val both = tr(S.library_view_both)
  val personal = tr(S.library_view_personal)
  val spaces = tr(S.library_view_spaces)
  val shown = tr(S.library_view)
  val headings = tr(S.timeline_day_headings)
  val larger = tr(S.timeline_zoom_in)
  val smaller = tr(S.timeline_zoom_out)
  val canZoomIn = timeline.canZoomIn
  val canZoomOut = timeline.canZoomOut
  return remember(state.view, state.canChooseView, settings.dayHeadings, canZoomIn, canZoomOut, both, model, timeline) {
    val view = DisplayGroup(
      shown,
      listOf(Triple(both, Icons.Photos, LibraryView.Both), Triple(personal, Icons.Person, LibraryView.Personal), Triple(spaces, Icons.Spaces, LibraryView.Spaces))
        .map { (label, icon, one) -> DisplayOption(label, icon, state.view == one, exclusive = true) { model.choose(one) } },
    )
    val grid = DisplayGroup(
      null,
      listOf(
        DisplayOption(headings, Icons.Tune, settings.dayHeadings, exclusive = false) { model.change { it.copy(dayHeadings = !it.dayHeadings) } },
        DisplayOption(larger, Icons.ZoomIn, on = false, exclusive = false, isAction = true, enabled = canZoomIn) { timeline.zoomIn() },
        DisplayOption(smaller, Icons.ZoomOut, on = false, exclusive = false, isAction = true, enabled = canZoomOut) { timeline.zoomOut() },
      ),
    )
    val icon = when (state.view) {
      LibraryView.Both -> Icons.Tune
      LibraryView.Personal -> Icons.Person
      LibraryView.Spaces -> Icons.Spaces
    }
    DisplayOptions(if (state.canChooseView) listOf(view, grid) else listOf(grid), icon, narrowed = state.view != LibraryView.Both)
  }
}

private val noPhotos = IndexSnapshot(0, 0, null, LongArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0))

private const val KIND_TIME = 3
private const val KIND_SELECTED = 4

private val NothingSelected = MutableStateFlow(SelectionState.Empty)

/** What is selected comes back with the page, after the process ended too. Many rows are in a file of the selection's own. */
@Composable
private fun KeepSelection(model: PhotosModel) {
  rememberSaveable(
    saver = Saver<Unit, String>(
      save = { model.saveSelection()?.let { Json.encodeToString(it) } ?: "" },
      restore = { saved -> if (saved.isNotEmpty()) runCatching { Json.decodeFromString<SavedSelection>(saved) }.getOrNull()?.let(model::restoreSelection) },
    ),
  ) { }
}

/** As [TileUploads] has it. */
internal val TileUpload.mark: Float
  get() = when (this) {
    TileUpload.Queued -> TileUploads.WAITING
    is TileUpload.Sending -> fraction.coerceIn(0f, 1f)
    TileUpload.Uploaded -> TileUploads.DONE
    TileUpload.Failed -> TileUploads.FAILED
  }
