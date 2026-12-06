package de.opennoodle.gallery.feature.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridStyle
import de.opennoodle.gallery.ui.timeline.Levels
import de.opennoodle.gallery.ui.timeline.MarkRules
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.overview.OverviewListener
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewInTab
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The pictures of search's grid and of its Years and Months. They outlive one answer: what is drawn is keyed by photo. */
@androidx.compose.runtime.Stable
class SearchPictures(val grid: GridPictures, val years: OverviewTiles, val months: OverviewTiles) : AutoCloseable {
  @Volatile internal var index: ResultsIndex? = null

  override fun close() {
    grid.close()
    years.close()
    months.close()
  }

  companion object {
    fun of(images: Images): SearchPictures {
      lateinit var pictures: SearchPictures
      val details: suspend (List<RowKey>) -> List<AssetDetails> = { rows -> pictures.index?.details(rows).orEmpty() }
      val cards = minOf(OverviewTiles.BUDGET, images.budgets.tiles * 3 / 8)
      pictures = SearchPictures(GridPictures(images, details), OverviewTiles(cards) { images.covers(details, it) }, OverviewTiles(cards) { images.covers(details, it) })
      return pictures
    }
  }
}

/** What search hands on: a photo to open, where that is possible yet, and the faces of people. */
@Stable
class SearchHooks(
  /** A photo of the results, among those read so far. Null: photos do not open. */
  val open: ((RemoteId, List<RemoteId>) -> Unit)? = null,
  val face: suspend (de.opennoodle.gallery.core.image.ImageSubject.Face, Int) -> android.graphics.Bitmap? = { _, _ -> null },
  val dayHeadings: Boolean = false,
  val tilesPerRow: Int = 4,
)

/**
 * Search on one screen: the field, the chips and the count above the photos of the newest answer, with sheets for every filter, or a
 * pane of them beside the photos where the window is wide. It lies over the screen it searches, which it never touches.
 */
@Composable
fun SearchScreen(host: TabHost, model: SearchModel, pictures: SearchPictures, hooks: SearchHooks, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  val options by model.options.collectAsStateWithLifecycle()
  val index by model.index.collectAsStateWithLifecycle()
  val answer by model.answer.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val online by model.online.collectAsStateWithLifecycle()
  val capabilities by model.core.capabilities.collectAsStateWithLifecycle()
  val prefs by model.prefs.collectAsStateWithLifecycle()
  val timelineState by (index?.state ?: remember { MutableStateFlow(TimelineState.Loading) }).collectAsStateWithLifecycle()
  val snapshot = (timelineState as? TimelineState.Ready)?.snapshot
  val strings = LocalStrings.current
  val words = remember(strings) { Words(strings) }
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  SideEffect { pictures.index = index }

  var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
  // The pane beside the photos is no longer kept in the settings (Android search spec D10: it goes with the Filters page).
  var paneChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
  val ranked = index?.isRanked == true
  val timeline = rememberTimelineState()
  val overview = rememberOverviewState()
  val overviewIndex = rememberOverviewIndex(snapshot.takeUnless { ranked })
  // Search's own Years, Months and All, in the bar while it is open; none where the answer has no dates.
  if (!ranked) rememberOverviewInTab(host, overview, overviewIndex) else SideEffect { host.grouping = null }
  LaunchedEffect(ranked) { if (ranked) overview.choose(Grouping.All) }
  DisposableEffect(host) { onDispose { host.grouping = null } }

  // The entrance, once per opening.
  val entered = rememberSaveable { mutableStateOf(false) }
  val enter = remember { Animatable(if (entered.value) 1f else 0f) }
  LaunchedEffect(Unit) {
    if (!entered.value) {
      entered.value = true
      haptics.play(Haptic.Tick)
      policy.fading { enter.animateTo(1f, policy.fade(Duration.Base)) }
    }
  }

  // The grid a frame after the field and chips: composed together they were one frame of 23 ms when search opened.
  var gridReady by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    withFrameNanos { }
    gridReady = true
  }

  val density = LocalDensity.current
  var headHeight by remember { mutableIntStateOf(0) }
  val head = with(density) { headHeight.toDp() }
  val dim by animateFloatAsState(if (answer == Answer.Searching && index != null) .38f else 1f, policy.fade(Duration.Quick), label = "dim")

  BoxWithConstraints(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("search").graphicsLayer { alpha = enter.value }) {
    val wide = maxWidth >= WIDE
    val paneOpen = wide && (paneChoice ?: (maxHeight >= 480.dp))
    Row(Modifier.fillMaxSize()) {
      Box(Modifier.weight(1f).fillMaxHeight()) {
        val shown = snapshot
        if (shown != null && gridReady) {
          Results(
            host, model, pictures, hooks, shown, ranked, timeline, overview, overviewIndex, head,
            Modifier.fillMaxSize().graphicsLayer { alpha = dim },
          )
        }
        Head(
          model, state, options, capabilities, answer, total, online, words, wide, paneOpen,
          onSheet = { haptics.play(Haptic.Tick); sheet = it },
          onPane = { paneChoice = !paneOpen },
          modifier = Modifier.fillMaxWidth().onSizeChanged { headHeight = it.height },
        )
        Message(answer, state.isEmpty, words, model::retry, Modifier.align(Alignment.Center).padding(top = head))
      }
      AnimatedVisibility(paneOpen, enter = fadeIn(policy.fade()), exit = fadeOut(policy.fade())) {
        Pane(model, state, options, words, Modifier.width(PANE).fillMaxHeight().statusBarsPadding().padding(bottom = host.room.bottom))
      }
    }
    sheet?.let { open -> FilterSheet(open, model, state, options, words) { sheet = null } }
  }
  val currentScope by rememberUpdatedState(scope)
  LaunchedEffect(model) {
    // A tag or a similar photo handed in from elsewhere starts at the top.
    model.state.first()
    currentScope.launch { timeline.scrollToTop() }
  }
}

/** The photos of the newest answer, as Years, Months and All. */
@Composable
private fun Results(
  host: TabHost,
  model: SearchModel,
  pictures: SearchPictures,
  hooks: SearchHooks,
  snapshot: de.opennoodle.gallery.core.api.IndexSnapshot,
  ranked: Boolean,
  timeline: de.opennoodle.gallery.ui.timeline.TimelineState,
  overview: de.opennoodle.gallery.ui.timeline.overview.OverviewState,
  overviewIndex: de.opennoodle.gallery.ui.timeline.overview.OverviewIndex?,
  head: Dp,
  modifier: Modifier,
) {
  val index by model.index.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val currentIndex by rememberUpdatedState(index)
  val currentHooks by rememberUpdatedState(hooks)
  // Not safeDrawing: it holds the keyboard, which would compose the grid anew at every frame of its coming.
  val top = WindowInsets.systemBars.union(WindowInsets.displayCutout).asPaddingValues().calculateTopPadding()
  val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val room = GridRoom(top, bottom, (head - top).coerceAtLeast(0.dp), (host.room.bottom - bottom).coerceAtLeast(0.dp))
  // Every answer is a list of its own, which starts at the top.
  val list: Any = index?.results?.let { it.round to it.forState } ?: Unit
  val listener = remember(model, host) {
    object : GridListener {
      override fun onOpen(position: Int) {
        val row = currentIndex?.snapshot?.takeIf { position < it.size }?.key(position) ?: return
        val index = currentIndex ?: return
        val id = index.idOf(row) ?: return
        currentHooks.open?.invoke(id, index.shownIds())
      }

      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) {
        host.dock.scrolled(by, offset, atEnd)
        if (atEnd) currentIndex?.let { index -> scope.launch { index.loadMore() } }
      }
    }
  }
  val cards = remember(host) {
    object : OverviewListener {
      override fun onScrolled(by: Float, offset: Float, atEnd: Boolean) = host.dock.scrolled(by, offset, atEnd)
    }
  }
  TimelineLayers(
    overview, overviewIndex, pictures.years, pictures.months, list, modifier,
    OverviewRoom(room.topInset, room.bottomInset, room.head, room.foot), listener = cards, isShown = host.isShown, allPhotos = timeline,
  ) { isCovered ->
    Timeline(
      timeline, snapshot, pictures.grid, list, Modifier.fillMaxSize().testTag("search-grid"), room,
      TimelineOptions(
        level = Levels.of(hooks.tilesPerRow),
        // A few photos read better by month than one row per day.
        style = GridStyle(dayHeadings = hooks.dayHeadings && !ranked, sparse = snapshot.size < SPARSE),
        rules = MarkRules(storage = false),
        hasScrubber = !ranked,
        // Slice 16 acts on a selection.
        isSelectable = false,
      ),
      listener = listener, hold = !host.isShown || isCovered,
    )
  }
}

/** What stands where the photos would: nothing found, a failure, no server. */
@Composable
internal fun Message(answer: Answer, isEmpty: Boolean, words: Words, retry: () -> Unit, modifier: Modifier) {
  val text = when (answer) {
    Answer.Nothing -> words.noMatches
    Answer.Failed -> words.failed
    Answer.Offline -> words.needsServer
    else -> null
  } ?: return
  // On a surface of its own: offline it lies on the last photos, and has to be read on any of them, light or dark.
  Surface(
    modifier.padding(32.dp).testTag("search-message").semantics { liveRegion = LiveRegionMode.Polite },
    MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 2.dp,
  ) {
    Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
      Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
      if (answer == Answer.Failed) SecondButton(words.retry, retry, Modifier.padding(top = 12.dp).testTag("search-retry"), fill = false)
      if (answer == Answer.Nothing && isEmpty) Text(words.emptyAccount, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

/** Which sheet is open. */
enum class Sheet { People, When, Places, Tags, Filters }

/** From here the filters stand beside the photos. */
internal val WIDE = 700.dp
internal val PANE = 360.dp

/** Fewer than these are grouped by month where days have headings. */
private const val SPARSE = 600

internal fun SearchCapabilities?.smart() = this?.smartSearch == true
