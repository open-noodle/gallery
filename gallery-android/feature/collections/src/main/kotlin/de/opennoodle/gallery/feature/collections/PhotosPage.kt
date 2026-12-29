package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.shell.LocalBarAboveField
import de.opennoodle.gallery.ui.design.shell.LocalPageDock
import de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.LightBarIcons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.timeline.GridSkeleton
import de.opennoodle.gallery.ui.timeline.overview.OverviewState
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** What a page of photos offers while some are selected: buttons in its bar, which act on [selection]. */
fun interface SelectionBar {
  @Composable
  fun RowScope.Buttons(state: SelectionState, selection: Selection)
}

/**
 * A page of an album or a space: its bar, Years, Months and All of its photos under [header], and what is said where there are none.
 * [canSelect] where the viewer may act on some; [onOpen] null where photos do not open yet. With [cover] its photos open on it, under
 * the bar, which stays empty until the cover has scrolled by; [header] is then for while there are no photos. The cover stands
 * while they load too: a page that does not know yet that there are any passes none.
 */
@Composable
internal fun PhotosPage(
  title: String,
  photos: ScopePhotos,
  grid: PhotoGrid,
  onBack: () -> Unit,
  messages: SnackbarHostState,
  modifier: Modifier = Modifier,
  canSelect: Boolean = true,
  /** A picker: a tap selects, as a long press does elsewhere. */
  tapSelects: Boolean = false,
  onOpen: ((RemoteId) -> Unit)? = null,
  overview: OverviewState = rememberOverviewState(),
  /** Told whether the page's header is on screen: once it is not, the bar says the name, which needs the room. */
  actions: @Composable RowScope.(headerShown: Boolean) -> Unit = {},
  bar: SelectionBar? = null,
  empty: @Composable () -> Unit = {},
  cover: PageCover? = null,
  /** Under the dock, with its Years, Months and All there, as iOS keeps its tab bar under an album or a space. */
  docked: Boolean = false,
  header: @Composable () -> Unit,
) {
  KeepSelection(photos)
  val shown by photos.state.collectAsStateWithLifecycle()
  val selection by photos.selection.collectAsStateWithLifecycle()
  val chosen = selection.takeIf { canSelect }
  val selected by remember(chosen) { chosen?.state ?: Nothing }.collectAsStateWithLifecycle()
  val count = selected.size
  OnBack(BackLayer.Selection, count > 0) { chosen?.clear() }
  // The selection bar's Search: lent by App, also to the pages drawing a bar of their own. While the page is searched
  // its bar gives way to the one the search stands above its field, and the photos keep the room the search's chrome leaves them.
  val search = LocalSelectionSearch.current
  val aboveField = LocalBarAboveField.current
  val barShown = count > 0 && !aboveField
  val scope = rememberCoroutineScope()
  val open by rememberUpdatedState(onOpen)
  val system = WindowInsets.safeDrawing.asPaddingValues()
  val dock = LocalPageDock.current?.takeIf { docked }
  DisposableEffect(dock) {
    dock?.wanted = true
    onDispose {
      dock?.wanted = false
      dock?.grouping = null
      dock?.selecting = false
    }
  }
  val inDock = dock?.isShown == true
  SideEffect {
    dock?.grouping = overview.takeIf { shown is PagePhotos.Shown }
    dock?.selecting = count > 0
  }
  // In the dock, or over the photos.
  val hasGrouping = shown is PagePhotos.Shown && count == 0 && !inDock
  val head = largePageTop()
  // While the page is searched its title holds the search's count: the cover, the words on it and what stands under
  // it give way, so that the results start under the bar and the count is said once.
  val searched = LocalTitleSlot.current != null
  val shownHeader: @Composable () -> Unit = if (searched) ({}) else header
  // On its cover: as tall as iOS's, less of a short window. It scrolls away with the photos, or with the years or months. While
  // they load it stands already, where it will stay.
  val hero: Dp? = if (!searched && cover != null && (shown is PagePhotos.Shown || shown == PagePhotos.Loading)) minOf(COVER, with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } * .62f) else null
  val scroll = remember { PageScroll() }
  val scrolled = { if (overview.current == Grouping.All) scroll.y else overview.offsetOf(overview.current) }
  val density = LocalDensity.current
  val heroPx = with(density) { hero?.toPx() }
  val headPx = with(density) { head.toPx() }
  val underBar by remember(heroPx, headPx) { derivedStateOf { heroPx != null && heroPx - scrolled() > headPx } }
  val over by animateFloatAsState(if (underBar) 1f else 0f, LocalMotionPolicy.current.fade(Duration.Base), label = "over")
  LightBarIcons(underBar)
  // The header is past at the same place, and back a little further: a finger resting there does not make what depends on it blink.
  var past by remember(heroPx, headPx, overview) { mutableStateOf(heroPx != null && !underBar) }
  val back = with(density) { BACK.toPx() }
  LaunchedEffect(heroPx, headPx, overview, back) {
    if (heroPx != null) snapshotFlow { heroPx - scrolled() - headPx }.collect { left -> past = left <= if (past) back else 0f }
  }
  val headerShown = !searched && !past
  val top: Dp = (hero ?: head) + if (hasGrouping) GROUPING else 0.dp
  val bottom: Dp = when {
    barShown -> system.calculateBottomPadding() + BAR
    inDock -> dock.room
    // Without the keyboard: it goes as a finger throws the photos, and a grid whose room changes stops.
    else -> WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  }
  // While some are chosen the header says how many, and its button lets go of them. Over the cover it says nothing; past it, the
  // name and the time on screen.
  val named = when {
    count > 0 -> tr(S.selected_count, "count" to count)
    underBar -> ""
    else -> title
  }
  val dates = scroll.time.takeIf { hero != null && count == 0 && !underBar && overview.current == Grouping.All }
  LargePage(
    named, onBack.takeIf { count == 0 }, modifier.testTag("photos-page"),
    actions = { if (count > 0) RoundButton(Icons.Close, tr(S.close), "stop-selecting") { chosen?.clear() } else actions(headerShown) },
    subtitle = dates, overCover = over,
  ) {
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      when (val now = shown) {
        // Squares at the density the photos will come at, under what comes above them.
        PagePhotos.Loading -> Column(Modifier.fillMaxSize().padding(top = top)) {
          if (hero != null) cover!!.lane() else shownHeader()
          GridSkeleton(grid.level(), Modifier.weight(1f).testTag("photos-loading"))
        }
        PagePhotos.Empty -> Column(Modifier.fillMaxSize().padding(top = top, bottom = bottom)) {
          shownHeader()
          // The note scrolls by itself where it does not fit.
          Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { empty() }
        }
        PagePhotos.Failed -> Box(Modifier.padding(top = top)) { MissingNote(de.opennoodle.gallery.core.model.AppError.Bug(null), tr(S.scaffold_body_error_occurred), photos::retry) }
        is PagePhotos.Shown -> grid.Photos(
          GridPage(
            now.source, now.snapshot, chosen, overview,
            onOpen = { row ->
              val position = now.snapshot.positionOf(row)
              if (tapSelects && chosen != null) {
                if (position >= 0) chosen.toggle(now.snapshot, position)
              } else open?.let { to -> scope.launch { now.source.details(listOf(row)).firstOrNull()?.ref?.remote?.let(to) } }
            },
            top = top, bottom = bottom, scroll = scroll.takeIf { hero != null },
          ),
          if (hero != null) cover!!.lane else shownHeader,
        )
      }
      // Under the header, over the photos, which scroll under both; under the cover, with it.
      if (hasGrouping) {
        Box(
          Modifier.then(if (hero == null) Modifier.padding(top = head) else Modifier.graphicsLayer { translationY = heroPx!! - scrolled() })
            .fillMaxWidth().height(GROUPING).background(MaterialTheme.colorScheme.surface),
          Alignment.TopCenter,
        ) {
          GroupingRow(overview, Modifier.padding(horizontal = 14.dp).widthIn(max = 420.dp).fillMaxWidth().height(GROUPING - 8.dp).testTag("grouping"))
        }
      }
      if (barShown && chosen != null && bar != null) {
        Box(
          Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .height(BAR).padding(horizontal = 8.dp).testTag("selection-bar"),
          Alignment.Center,
        ) {
          // Centred; on a narrow phone, with the Search item after the page's own, it scrolls sideways.
          Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            with(bar) { Buttons(selected, chosen) }
            if (search != null) BarButton(Icons.Search, tr(S.search), "selection-search", onClick = search)
          }
        }
      }
      Messages(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = if (barShown) BAR else if (inDock) (bottom - system.calculateBottomPadding()).coerceAtLeast(0.dp) else 0.dp))
    }
    // Edge to edge, over the photos and under the bar.
    if (hero != null) CoverHeader(cover!!, hero, scrolled)
  }
}

/** A button of a selection's bar: its icon over its word. */
@Composable
internal fun BarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tag: String, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val ink = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
  Column(
    Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp).testTag(tag).focusRing(source, MaterialTheme.shapes.medium).clip(MaterialTheme.shapes.medium)
      .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else .38f).padding(horizontal = 8.dp, vertical = 4.dp),
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Icon(icon, null, tint = ink)
    Text(text, color = ink, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/** A button of a page's bar. */
@Composable
internal fun BarIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) =
  RoundButton(icon, label, tag, enabled = enabled, onClick = onClick)

private val Nothing = MutableStateFlow(SelectionState.Empty)
private val BAR = 64.dp
private val GROUPING = 52.dp

/** How far the cover comes back before the bar counts it as shown again. */
private val BACK = 24.dp
