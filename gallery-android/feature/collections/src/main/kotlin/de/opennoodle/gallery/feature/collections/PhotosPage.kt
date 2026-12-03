package de.opennoodle.gallery.feature.collections

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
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
 * [canSelect] where the viewer may act on some; [onOpen] null where photos do not open yet.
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
  actions: @Composable RowScope.() -> Unit = {},
  bar: SelectionBar? = null,
  empty: @Composable () -> Unit = {},
  header: @Composable () -> Unit,
) {
  KeepSelection(photos)
  val shown by photos.state.collectAsStateWithLifecycle()
  val selection by photos.selection.collectAsStateWithLifecycle()
  val chosen = selection.takeIf { canSelect }
  val selected by remember(chosen) { chosen?.state ?: Nothing }.collectAsStateWithLifecycle()
  val count = selected.size
  OnBack(BackLayer.Selection, count > 0) { chosen?.clear() }
  val scope = rememberCoroutineScope()
  val open by rememberUpdatedState(onOpen)
  val system = WindowInsets.safeDrawing.asPaddingValues()
  val hasGrouping = shown is PagePhotos.Shown && count == 0
  val top: Dp = system.calculateTopPadding() + BAR + if (hasGrouping) GROUPING else 0.dp
  val bottom: Dp = system.calculateBottomPadding() + if (count > 0) BAR else 0.dp
  Surface(modifier.fillMaxSize().testTag("photos-page"), color = MaterialTheme.colorScheme.surface) {
    Box(Modifier.fillMaxSize()) {
      when (val now = shown) {
        PagePhotos.Loading -> Column(Modifier.fillMaxSize().padding(top = top)) {
          header()
          SkeletonRows(96.dp, Modifier.testTag("photos-loading"), rows = 4)
        }
        PagePhotos.Empty -> Column(Modifier.fillMaxSize().padding(top = top, bottom = bottom)) {
          header()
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
            top = top, bottom = bottom,
          ),
          header,
        )
      }
      // The bar lies over the photos, which scroll under it.
      Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = .94f))
          .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
      ) {
        Row(Modifier.fillMaxWidth().height(BAR).padding(horizontal = 6.dp), Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
          if (count > 0) {
            RoundButton(Icons.Close, tr(S.close), "stop-selecting") { chosen?.clear() }
            Text(
              tr(S.selected_count, "count" to count), Modifier.weight(1f).padding(start = 4.dp).testTag("selected"),
              style = MaterialTheme.typography.titleLarge, maxLines = 1,
            )
          } else {
            RoundButton(Icons.Back, tr(S.back), "back", onClick = onBack)
            Text(
              title, Modifier.weight(1f).padding(start = 4.dp).semantics { heading() }.testTag("title"),
              style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            actions()
          }
        }
        if (hasGrouping) GroupingRow(overview, Modifier.padding(horizontal = 14.dp).widthIn(max = 420.dp).fillMaxWidth().height(GROUPING - 8.dp).testTag("grouping"))
      }
      if (count > 0 && chosen != null && bar != null) {
        Row(
          Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .height(BAR).padding(horizontal = 8.dp).testTag("selection-bar"),
          Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
        ) { with(bar) { Buttons(selected, chosen) } }
      }
      Messages(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = if (count > 0) BAR else 0.dp))
    }
  }
}

/** A button of a selection's bar: its icon over its word. */
@Composable
internal fun BarButton(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
  TextButton(onClick, Modifier.heightIn(min = 48.dp).testTag(tag), enabled = enabled) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Icon(icon, null)
      Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
}

/** A button of a page's bar. */
@Composable
internal fun BarIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
  IconButton(onClick, Modifier.testTag(tag), enabled = enabled) { Icon(icon, label) }
}

private val Nothing = MutableStateFlow(SelectionState.Empty)
private val BAR = 64.dp
private val GROUPING = 52.dp
