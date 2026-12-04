package de.opennoodle.gallery.feature.photos

import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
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
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.PhotoGridSettings
import de.opennoodle.gallery.core.api.SavedSelection
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.backup.TileUpload
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.DisplayGroup
import de.opennoodle.gallery.ui.design.shell.DisplayOption
import de.opennoodle.gallery.ui.design.shell.DisplayOptions
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.AppGridWords
import de.opennoodle.gallery.ui.timeline.FactsLoader
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridSelection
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
import de.opennoodle.gallery.ui.timeline.overview.OverviewListener
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.cardSizeGroup
import de.opennoodle.gallery.ui.timeline.overview.dayHeadingsOption
import de.opennoodle.gallery.ui.timeline.overview.libraryViewGroup
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewInTab
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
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
  /** A photo to be shown, from elsewhere: as All, and where it is. */
  val show: Flow<RowKey> = emptyFlow(),
  /** Asked while the grid is there, where photos are. */
  val places: (() -> PhotoPlaces?) -> Unit = {},
  /** What is done with a selection (slice 16): its bar, drawn over the photos in place of the dock. */
  val actions: (@Composable BoxScope.(Selection, TabHost) -> Unit)? = null,
)

/** Those of the grid, and those on the cards of Years and Months. They outlive the page and belong to whoever made them. */
class PhotosPictures(val grid: GridPictures, val years: OverviewTiles, val months: OverviewTiles) : AutoCloseable {
  override fun close() {
    grid.close()
    years.close()
    months.close()
  }

  companion object {
    /** [details] are those of the photos that are shown. */
    fun of(images: Images, details: suspend (List<RowKey>) -> List<AssetDetails>): PhotosPictures {
      // Cards beside a grid: on a phone with little memory they have less too.
      val cards = minOf(OverviewTiles.BUDGET, images.budgets.tiles * 3 / 8)
      return PhotosPictures(GridPictures(images, details), OverviewTiles(cards) { images.covers(details, it) }, OverviewTiles(cards) { images.covers(details, it) })
    }
  }
}

/** The Photos tab: every photo, as Years, Months or all of them, and why there is none. */
@Composable
fun PhotosTab(host: TabHost, model: PhotosModel, pictures: PhotosPictures, modifier: Modifier = Modifier, hooks: PhotosHooks = remember { PhotosHooks() }) {
  val state by model.state.collectAsStateWithLifecycle()
  val settings by model.grid.collectAsStateWithLifecycle()
  val timeline = rememberTimelineState()
  val strings = LocalStrings.current
  val scope = rememberCoroutineScope()
  val content = state.content
  val snapshot = (content as? PhotosContent.Photos)?.snapshot
  // An empty list is drawn as nothing, an unknown one as its skeleton.
  val list = snapshot ?: if (content == PhotosContent.Loading) null else noPhotos
  val overview = rememberOverviewState()
  val index = rememberOverviewIndex(list)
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
  val top = remember(timeline) { GridTop(timeline) }
  // Read as they change, not with every pixel scrolled.
  val atTop by remember(top) { derivedStateOf { top.atTop } }
  val underTitle by remember(top) { derivedStateOf { top.underTitle } }
  val told = rememberTitleDates(timeline, snapshot, settings.dayHeadings)
  val selectedText = if (count > 0) tr(S.selected_count, "count" to count) else null
  val options = displayOptions(state, settings, timeline, overview, model, hasLane = hooks.lane != null)
  val overviewTitle = rememberOverviewInTab(host, overview, index)
  val all = overview.current == Grouping.All
  val stands = count == 0 && all && atTop
  val overPhotos = all && snapshot != null && snapshot.size > 0 && underTitle
  SideEffect {
    host.display = options
    host.title = when {
      selectedText != null -> TabTitle(selectedText, order = count.toLong(), kind = KIND_SELECTED)
      overviewTitle != null -> overviewTitle
      // Where the photos carry the dates the title is empty, and fades to it.
      told != null && snapshot != null -> TabTitle(told.line, told.under.ifEmpty { null }, told.order, if (told.line.isEmpty()) KIND_NO_DATE else KIND_TIME)
      else -> null
    }
    // At the very top of All, from the first moment and while the photos load too, the mark and the tab's name stand there.
    host.markStands = stands
    host.overPhotos = overPhotos
    host.selecting = count > 0
  }
  val stopSelecting = tr(S.close)
  LaunchedEffect(host, count > 0, chosen) {
    // The bar of the actions has its own.
    host.actions = if (count == 0 || hooks.actions != null) null else ({ RoundButton(Icons.Close, stopSelecting, "stop-selecting") { chosen?.clear() } })
  }
  DisposableEffect(host) {
    onDispose {
      host.title = null
      host.markStands = false
      host.overPhotos = false
      host.display = null
      host.actions = null
      host.selecting = false
    }
  }
  // Tapped again, or its mark tapped: All, and then its top (iOS `PhotosPage.again`).
  LaunchedEffect(host, timeline, overview) {
    host.taps.collect {
      if (!it.again) return@collect
      if (overview.current == Grouping.All) timeline.scrollToTop() else overview.choose(Grouping.All)
    }
  }

  // Chosen in the settings, it starts there again.
  LaunchedEffect(settings.density, settings.tilesPerRow) { if (settings.density == null) timeline.snapTo(Levels.of(settings.tilesPerRow)) }

  // The time a start takes is until there are photos, or it is known that there are none.
  var shown by remember { mutableStateOf(false) }
  ReportDrawnWhen { shown || overview.current != Grouping.All && index != null || content is PhotosContent.Empty || content == PhotosContent.Failed }

  val room = gridRoom(host)
  val currentHooks by rememberUpdatedState(hooks)
  val currentSnapshot by rememberUpdatedState(snapshot)
  LaunchedEffect(hooks, timeline, overview) {
    hooks.show.collect { row ->
      model.selection.value?.clear()
      val list = currentSnapshot
      val at = list?.positionOf(row) ?: -1
      if (list == null || at < 0) return@collect
      overview.choose(Grouping.All)
      timeline.show(row, list.days[at])
    }
  }
  DisposableEffect(hooks, timeline) {
    hooks.places { timeline.places }
    onDispose { hooks.places { null } }
  }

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

      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) {
        top.scrolled(offset)
        host.dock.scrolled(by, offset, atEnd)
      }

      override fun onLevel(level: Int) = model.change { it.copy(density = level) }
    }
  }
  val cards = remember(host) {
    object : OverviewListener {
      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = host.dock.scrolled(by, offset, atEnd)
    }
  }
  Box(modifier.fillMaxSize().testTag("page:${host.tab}")) {
    TimelineLayers(
      overview, index, pictures.years, pictures.months, state.view, Modifier.fillMaxSize(),
      OverviewRoom(room.topInset, room.bottomInset, room.head, room.foot), listener = cards, isShown = host.isShown, allPhotos = timeline,
    ) { isCovered ->
      Timeline(
        timeline,
        list,
        pictures.grid,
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
        hold = !host.isShown || isCovered,
        lane = hooks.lane.takeIf { snapshot != null && count == 0 && settings.memoryLane },
        // SEE-THROUGH: once ui/timeline's Timeline takes it, pass `seeThroughTop = true` here and remove TitleScrim below.
      )
    }
    TitleScrim(host.overPhotos)
    chosen?.let { selected -> hooks.actions?.invoke(this, selected, host) }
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
private fun displayOptions(state: PhotosState, settings: PhotoGridSettings, timeline: TimelineState, overview: OverviewState, model: PhotosModel, hasLane: Boolean): DisplayOptions {
  val strings = LocalStrings.current
  val canZoomIn = timeline.canZoomIn
  val canZoomOut = timeline.canZoomOut
  val groups = listOfNotNull(
    if (state.canChooseView) libraryViewGroup(strings, state.view, model::choose) else null,
    if (overview.current != Grouping.All) cardSizeGroup(strings, overview) else DisplayGroup(
      null,
      listOfNotNull(
        dayHeadingsOption(strings, settings.dayHeadings) { model.change { it.copy(dayHeadings = !it.dayHeadings) } },
        if (!hasLane) null else DisplayOption(strings.get(S.timeline_show_memories), Icons.Clock, settings.memoryLane, exclusive = false) {
          model.change { it.copy(memoryLane = !it.memoryLane) }
        },
        DisplayOption(strings.get(S.timeline_zoom_in), Icons.ZoomIn, on = false, exclusive = false, isAction = true, enabled = canZoomIn) { timeline.zoomIn() },
        DisplayOption(strings.get(S.timeline_zoom_out), Icons.ZoomOut, on = false, exclusive = false, isAction = true, enabled = canZoomOut) { timeline.zoomOut() },
      ),
    ),
  )
  val icon = when (state.view) {
    LibraryView.Both -> Icons.Tune
    LibraryView.Personal -> Icons.Person
    LibraryView.Spaces -> Icons.Spaces
  }
  return DisplayOptions(groups, icon, narrowed = state.view != LibraryView.Both)
}

private val noPhotos = IndexSnapshot(0, 0, null, LongArray(0), IntArray(0), IntArray(0), IntArray(0), IntArray(0))

private const val KIND_TIME = 3
private const val KIND_SELECTED = 4
private const val KIND_NO_DATE = 5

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
