package de.opennoodle.gallery.feature.library

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.SelectionState
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.image.Images
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RowKey
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.dockedPhotosRoom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.timeline.AppGridWords
import de.opennoodle.gallery.ui.timeline.GridListener
import de.opennoodle.gallery.ui.timeline.GridPictures
import de.opennoodle.gallery.ui.timeline.GridRoom
import de.opennoodle.gallery.ui.timeline.GridSelection
import de.opennoodle.gallery.ui.timeline.SelectionOnGrid
import de.opennoodle.gallery.ui.timeline.MarkRules
import de.opennoodle.gallery.ui.timeline.Timeline
import de.opennoodle.gallery.ui.timeline.TimelineOptions
import de.opennoodle.gallery.ui.timeline.overview.OverviewRoom
import de.opennoodle.gallery.ui.timeline.overview.OverviewTiles
import de.opennoodle.gallery.ui.timeline.overview.TimelineLayers
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewIndex
import de.opennoodle.gallery.ui.timeline.overview.rememberOverviewState
import de.opennoodle.gallery.ui.timeline.rememberFactsLoader
import de.opennoodle.gallery.ui.timeline.rememberTimelineState
import kotlinx.coroutines.launch

/** The pictures of one page's grid and of its Years and Months. Whoever made them closes them. */
class PagePictures(val grid: GridPictures, val years: OverviewTiles, val months: OverviewTiles) : AutoCloseable {
  override fun close() {
    grid.close()
    years.close()
    months.close()
  }

  companion object {
    fun of(images: Images, details: suspend (List<RowKey>) -> List<AssetDetails>): PagePictures {
      val cards = minOf(OverviewTiles.BUDGET, images.budgets.tiles * 3 / 8)
      return PagePictures(GridPictures(images, details), OverviewTiles(cards) { images.covers(details, it) }, OverviewTiles(cards) { images.covers(details, it) })
    }
  }
}

/** What a list page is told of the rest of the app. [trash] only for the trash; [trashDays] null while the server has not said. */
class ListPageContext(
  val isOnline: Boolean = true,
  val trashDays: Int? = null,
  val trash: TrashActions? = null,
  /** A photo was tapped: the viewer. */
  val open: (RowKey) -> Unit = {},
  /** The bar of a selection, drawn over the photos. Null: nothing can be selected, as in read-only mode. */
  val actions: (@Composable BoxScope.(Selection) -> Unit)? = null,
)

/**
 * Favorites, the trash, a phone's album and the others: photos by day, with Years and Months (`favorite.page.dart`,
 * `trash.page.dart`, `local_album.page.dart`). Everything is the database's, so it is all there without the server; the trash's
 * actions are not, and say so.
 */
@Composable
fun ListPage(
  title: String,
  model: ListPageModel,
  pictures: (details: suspend (List<RowKey>) -> List<AssetDetails>) -> PagePictures,
  context: ListPageContext,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
  empty: String = tr(S.nothing_here_yet),
  /** Over the dock, whose Search searches the list. */
  docked: Boolean = false,
) {
  val state by model.state.collectAsStateWithLifecycle()
  val content = ListPageModel.content(state)
  val snapshot = (content as? ListContent.Photos)?.snapshot
  val list = snapshot ?: if (content == ListContent.Loading) null else noPhotos
  val made = remember(model) { pictures(model::details) }
  DisposableEffect(made) { onDispose { made.close() } }
  val timeline = rememberTimelineState()
  val overview = rememberOverviewState()
  val index = rememberOverviewIndex(list)
  val strings = LocalStrings.current
  val facts = rememberFactsLoader(model, strings, marks = model::marks, count = AppGridWords(strings)::count) { timeline.redraw() }
  val messages = remember { SnackbarHostState() }
  val density = LocalDensity.current
  val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
  val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
  val currentSnapshot by rememberUpdatedState(snapshot)
  val currentOpen by rememberUpdatedState(context.open)
  val listener = remember {
    object : GridListener {
      override fun onOpen(position: Int) {
        currentSnapshot?.takeIf { position < it.size }?.key(position)?.let(currentOpen)
      }
    }
  }
  val isTrash = model.scope == TimelineScope.Trash
  val chosen = model.selection?.takeIf { context.actions != null }
  val onGrid = remember(chosen) { chosen?.let(::SelectionOnGrid) }
  val selected by remember(chosen) { chosen?.state ?: nothingSelected }.collectAsStateWithLifecycle()
  val selecting = selected.size > 0
  OnBack(BackLayer.Selection, selecting) { chosen?.clear() }
  val dock = dockedPhotosRoom(overview.takeIf { snapshot != null }, docked, selecting)
  val head = largePageTop() - top
  val foot = if (dock == null) GROUPING else (dock - bottom).coerceAtLeast(0.dp)
  val room = GridRoom(top, bottom, head, foot)
  val pageTitle = if (selecting) tr(S.selected_count, "count" to selected.size) else title
  LargePage(
    pageTitle, if (selecting) null else onBack, modifier.testTag("list-page"),
    actions = {
      if (selecting) {
        RoundButton(Icons.Close, tr(S.close), "stop-selecting") { chosen?.clear() }
      } else {
        // The title has the count while the list is searched.
        if (snapshot != null && LocalTitleSlot.current == null) {
          Text(tr(S.items_count, "count" to snapshot.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        if (isTrash && context.trash != null) TrashMenu(context.trash, context.isOnline, snapshot != null, messages)
      }
    },
  ) {
    TimelineLayers(
      overview, index, made.years, made.months, model.scope, Modifier.fillMaxSize(), OverviewRoom(top, bottom, head, foot), allPhotos = timeline,
    ) { isCovered ->
      Timeline(
        timeline, list, made.grid, list = model.scope, modifier = Modifier.fillMaxSize().testTag("grid"), room = room,
        options = TimelineOptions(rules = MarkRules.of(model.scope), isSelectable = chosen != null), facts = facts, listener = listener, hold = isCovered,
        selection = onGrid ?: GridSelection.None, selectionVersion = selected.version,
        lane = if (isTrash && context.trashDays != null && snapshot != null) ({ TrashNote(context.trashDays) }) else null,
      )
    }
    when (content) {
      ListContent.Empty -> Note(Icons.PhotosOutline, if (isTrash && context.trashDays != null) tr(S.trash_page_info, "days" to context.trashDays) else empty, null)
      ListContent.Failed -> Note(Icons.Warning, tr(S.failed_to_load_assets), "failed", tr(S.retry), model::retry)
      else -> Unit
    }
    if (snapshot != null && !selecting && dock == null) {
      Surface(
        Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp).width(264.dp).height(44.dp).testTag("grouping"),
        CircleShape, MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp,
      ) { GroupingRow(overview, Modifier.fillMaxSize()) }
    }
    if (chosen != null) context.actions?.invoke(this, chosen)
    ToastHost(messages, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)).padding(bottom = foot))
  }
}

private val nothingSelected = kotlinx.coroutines.flow.MutableStateFlow(SelectionState.Empty)
private val GROUPING = 76.dp

/** Above the photos of the trash: how long they stay (`trash.page.dart`). */
@Composable
private fun TrashNote(days: Int) {
  Text(
    tr(S.trash_page_info, "days" to days), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("trash-info"),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

/** Empty trash and Restore all, each asked first. Without the server they are there and say so, rather than fail after a wait. */
@Composable
private fun TrashMenu(actions: TrashActions, isOnline: Boolean, hasPhotos: Boolean, messages: SnackbarHostState) {
  var open by remember { mutableStateOf(false) }
  var asking by rememberSaveable { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val strings = LocalStrings.current
  val enabled = isOnline && hasPhotos
  Box {
    RoundButton(LibraryIcons.More, tr(S.more), "trash-menu", enabled = hasPhotos) { open = true }
    // A popup is a window of its own and does not inherit it.
    DropdownMenu(open, { open = false }, Modifier.semantics { testTagsAsResourceId = true }) {
      @Composable
      fun item(text: String, icon: ImageVector, tag: String, danger: Boolean = false) = DropdownMenuItem(
        { Text(text) }, { open = false; asking = tag }, Modifier.testTag(tag), leadingIcon = { Icon(icon, null) }, enabled = enabled,
        trailingIcon = if (isOnline) null else ({ Text(tr(S.offline), style = MaterialTheme.typography.labelMedium) }),
        colors = if (danger) MaterialTheme.colorScheme.error.let { MenuDefaults.itemColors(textColor = it, leadingIconColor = it) } else MenuDefaults.itemColors(),
      )
      item(tr(S.restore_all), LibraryIcons.Restore, "restore-all")
      // What removes comes last, after a divider, in red.
      HorizontalDivider()
      item(tr(S.empty_trash), LibraryIcons.DeleteForever, "empty-trash", danger = true)
    }
  }
  val emptying = asking == "empty-trash"
  if (asking != null) {
    Confirm(
      tr(if (emptying) S.empty_trash else S.restore_all), tr(if (emptying) S.empty_trash_confirmation else S.assets_restore_confirmation),
      tr(if (emptying) S.empty_trash else S.restore_all),
      onConfirm = {
        asking = null
        scope.launch {
          val result = if (emptying) actions.empty() else actions.restoreAll()
          haptics.play(if (result.isSuccess) Haptic.Confirm else Haptic.Reject)
          val text = when {
            !result.isSuccess -> strings.get(S.scaffold_body_error_occurred)
            emptying -> strings.get(S.assets_permanently_deleted_count, "count" to result.count)
            else -> strings.get(S.assets_restored_count, "count" to result.count)
          }
          messages.showSnackbar(text)
        }
      },
      onDismiss = { asking = null },
      danger = emptying,
    )
  }
}

/** Instead of photos: none, or none to be read. Comes up once, 8 dp and a fade. [tag] null keeps the empty state's own. */
@Composable
private fun Note(icon: ImageVector, text: String, tag: String?, action: String? = null, onAction: () -> Unit = {}) {
  val policy = LocalMotionPolicy.current
  val rise = remember { Animatable(0f) }
  LaunchedEffect(Unit) { policy.fading { rise.animateTo(1f, policy.fade(Duration.Base)) } }
  val title = tr(S.nothing_here_yet)
  EmptyState(
    icon, if (action == null) title else text, text.takeIf { action == null && it != title },
    Modifier.then(if (tag != null) Modifier.testTag(tag) else Modifier).graphicsLayer {
      alpha = rise.value
      translationY = (1 - rise.value) * 8.dp.toPx() * if (policy.reduced) 0 else 1
    }.semantics { liveRegion = LiveRegionMode.Polite },
    action = action, actionTag = "retry", onAction = onAction,
  )
}

/** The title and the empty text of a list. */
@Composable
fun ListPage(
  list: PhotoList,
  model: ListPageModel,
  pictures: (details: suspend (List<RowKey>) -> List<AssetDetails>) -> PagePictures,
  context: ListPageContext,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) = ListPage(
  tr(list.title), model, pictures, context, onBack, modifier, tr(list.empty),
  // The server's search has no scope for the trash.
  docked = list != PhotoList.Trash,
)
