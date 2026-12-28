package de.opennoodle.gallery.feature.memories

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.core.api.RecapList
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.launch

/** Every memory there is, or the saved ones. The choice is the visit's, as in the Flutter app. [search]: the dock's Search, which looks through all of them. */
@Composable
fun MemoryListPage(memories: Memories, stage: MemoryStage, onBack: () -> Unit, modifier: Modifier = Modifier, search: ListSearch? = null) {
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Memories }?.query?.text
  var saved by rememberSaveable { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val page by remember(memories, saved) { memories.all(saved) }.collectAsStateWithLifecycle(MemoryPage())
  val online by stage.online.collectAsStateWithLifecycle()
  LaunchedEffect(stage, online) { if (online) stage.recaps.recaps.refresh() }
  key(saved) {
    MemoryListScreen(
      page, saved, stage,
      object : MemoryListActions {
        override fun back() = onBack()
        override fun showSaved(on: Boolean) {
          saved = on
        }

        override fun more() {
          scope.launch { memories.loadMore(saved) }
        }

        override fun retry() {
          scope.launch { memories.refresh(saved) }
        }
      },
      modifier, searched,
    )
  }
}

interface MemoryListActions {
  fun back()
  fun showSaved(on: Boolean)
  fun more()
  fun retry()
}

@Composable
fun MemoryListScreen(page: MemoryPage, saved: Boolean, stage: MemoryStage, actions: MemoryListActions, modifier: Modifier = Modifier, searched: String? = null) {
  val online by stage.online.collectAsStateWithLifecycle()
  val room = dockedListRoom(searched != null)
  val colors = MaterialTheme.colorScheme
  LargePage(tr(S.memories), actions::back, modifier, actions = {
    if (!online) Icon(Icons.CloudOff, tr(S.offline), Modifier.testTag("offline"), tint = colors.onSurfaceVariant)
    RoundButton(
      if (saved) MemoryIcons.Favorite else MemoryIcons.FavoriteOutline, tr(S.memories_show_saved), "memories-saved",
      Modifier.semantics { toggleableState = ToggleableState(saved) }, tint = if (saved) colors.primary else colors.onSurface,
    ) { actions.showSaved(!saved) }
  }) {
    Box(Modifier.fillMaxSize().padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      Content(page, saved, stage, actions, searched, room)
    }
  }
}

@Composable
private fun Content(page: MemoryPage, saved: Boolean, stage: MemoryStage, actions: MemoryListActions, searched: String?, room: Dp) {
  val memories = page.memories
  val known by stage.recaps.recaps.list.collectAsStateWithLifecycle()
  // The saved ones are a choice of memories, and so is what a search finds.
  val recaps = known.takeIf { !saved && searched.isNullOrBlank() && it.years.isNotEmpty() }
  when {
    memories == null -> Skeleton()
    memories.isEmpty() && page.error != null -> Note(Icons.CloudOff, tr(S.people_server_unreachable), "memories-missing", tr(S.sharing_needs_server), actions::retry)
    memories.isEmpty() && recaps != null -> BelowRecaps(recaps, stage) { Note(MemoryIcons.Memories, tr(S.memories_empty), "memories-empty") }
    memories.isEmpty() -> Note(MemoryIcons.Memories, tr(if (saved) S.memories_saved_empty else S.memories_empty), "memories-empty")
    else -> Grid(page, recaps, stage, actions, searched, room)
  }
}

/** A year of photos may have been taken without a memory of it being due. */
@Composable
private fun BelowRecaps(recaps: RecapList, stage: MemoryStage, note: @Composable () -> Unit) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val room = maxHeight
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
      RecapShelf(recaps, stage, Modifier.padding(top = 6.dp))
      Box(Modifier.fillMaxWidth().heightIn(min = (room - RecapShelfRoom).coerceAtLeast(0.dp)), Alignment.Center) { note() }
    }
  }
}

@Composable
private fun Grid(page: MemoryPage, recaps: RecapList?, stage: MemoryStage, actions: MemoryListActions, searched: String?, room: Dp) {
  val grid = rememberLazyGridState()
  val words = rememberWords()
  // By the title a card shows, in the list's order.
  val memories = remember(page.memories, searched, words) { ListMatch.kept(page.memories.orEmpty(), searched.orEmpty()) { listOf(words.titleInList(it)) } }
  KeepsPlaceWhileSearched(searched != null, grid)
  val isNarrowed = !searched.isNullOrBlank()
  val radius = with(LocalDensity.current) { CardRadius.toPx() }
  val shown by rememberUpdatedState(memories)
  // What stands above the memories.
  val above by rememberUpdatedState((if (page.isLocal) 1 else 0) + if (recaps != null) 1 else 0)
  val cards = remember(radius) { PlacedCards(radius) { id -> shown.indexOfFirst { it.id == id }.let { if (it >= 0) grid.scrollToItem(it + above) } } }
  // They are known a moment later than the memories, and the grid would keep its first memory in place, with them out of sight above it.
  LaunchedEffect(recaps != null) { if (recaps != null && grid.firstVisibleItemIndex <= above && grid.firstVisibleItemScrollOffset == 0) grid.scrollToItem(0) }
  val nearEnd by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - AHEAD } }
  // One that failed waits for the reader to come back to it, and for the server.
  val online by stage.online.collectAsStateWithLifecycle()
  // A search looks through every memory, so the pages not read yet are read.
  val wantsMore = nearEnd || isNarrowed
  LaunchedEffect(wantsMore, page.hasMore, page.memories?.size, online) { if (wantsMore && page.hasMore && online) actions.more() }
  val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
  LazyVerticalGrid(
    GridCells.Adaptive(cardWidth()), Modifier.fillMaxSize().testTag("memories"), grid,
    PaddingValues(start = GridSide, end = GridSide, top = 6.dp, bottom = 24.dp + bottom + room),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (recaps != null) item("recaps", { GridItemSpan(maxLineSpan) }) { RecapShelf(recaps, stage, Modifier.padding(bottom = 4.dp), GridSide) }
    if (page.isLocal) item("local", { GridItemSpan(maxLineSpan) }) {
      Text(tr(S.memories_offline_own), Modifier.padding(6.dp).testTag("memories-local"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    if (memories.isEmpty() && !page.hasMore) item("none", { GridItemSpan(maxLineSpan) }) {
      Box(Modifier.fillMaxWidth().height(320.dp)) { Note(Icons.Search, tr(S.no_results), "memories-none") }
    }
    itemsIndexed(memories, { _, memory -> "${memory.id}" }, contentType = { _, _ -> "memory" }) { k, memory ->
      MemoryCard(memory, cardText(memory, words.titleInList(memory), null), cards, stage, Modifier.fillMaxWidth().aspectRatio(.72f)) { stage.open(memories, k, cards) }
    }
    if (page.hasMore) item("more", { GridItemSpan(maxLineSpan) }) {
      Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) {
        if (page.isRefreshing) CircularProgressIndicator(Modifier.size(28.dp).testTag("memories-more"), strokeWidth = 3.dp)
        else if (page.error != null) SecondButton(tr(S.retry), actions::more, Modifier.testTag("memories-more-retry"), fill = false)
      }
    }
  }
}

/** Two on a phone, whatever the font. */
@Composable
private fun cardWidth() = 160.dp

@Composable
private fun Skeleton() {
  val label = tr(S.loading)
  LazyVerticalGrid(
    GridCells.Adaptive(cardWidth()), Modifier.fillMaxSize().testTag("memories-loading").clearAndSetSemantics { contentDescription = label },
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), userScrollEnabled = false,
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    items(8) { Box(Modifier.fillMaxWidth().aspectRatio(.72f).clip(RoundedCornerShape(CardRadius)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) }
  }
}

/** Says why there is nothing. */
@Composable
private fun Note(icon: ImageVector, title: String, tag: String, text: String? = null, onRetry: (() -> Unit)? = null) {
  EmptyState(
    icon, title, text, Modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite }, action = onRetry?.let { tr(S.retry) }, actionTag = "memories-retry",
    onAction = { onRetry?.invoke() },
  )
}

private val GridSide = 14.dp
private const val AHEAD = 12
