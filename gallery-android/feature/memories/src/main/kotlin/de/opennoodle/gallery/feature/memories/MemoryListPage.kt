package de.opennoodle.gallery.feature.memories

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.MemoryPage
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.PageBar
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.launch

/** Every memory there is, or the saved ones. The choice is the visit's, as in the Flutter app. */
@Composable
fun MemoryListPage(memories: Memories, stage: MemoryStage, onBack: () -> Unit, modifier: Modifier = Modifier) {
  var saved by rememberSaveable { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val page by remember(memories, saved) { memories.all(saved) }.collectAsStateWithLifecycle(MemoryPage())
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
      modifier,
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
fun MemoryListScreen(page: MemoryPage, saved: Boolean, stage: MemoryStage, actions: MemoryListActions, modifier: Modifier = Modifier) {
  val online by stage.online.collectAsStateWithLifecycle()
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        @Suppress("DEPRECATION") PageBar(tr(S.memories), actions::back, Modifier.weight(1f))
        if (!online) Icon(Icons.CloudOff, tr(S.offline), Modifier.padding(end = 8.dp).testTag("offline"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        val label = tr(S.memories_show_saved)
        IconToggleButton(saved, actions::showSaved, Modifier.padding(end = 8.dp).testTag("memories-saved").semantics { contentDescription = label }) {
          Icon(if (saved) MemoryIcons.Favorite else MemoryIcons.FavoriteOutline, null, tint = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
      }
      Content(page, saved, stage, actions)
    }
  }
}

@Composable
private fun Content(page: MemoryPage, saved: Boolean, stage: MemoryStage, actions: MemoryListActions) {
  val memories = page.memories
  when {
    memories == null -> Skeleton()
    memories.isEmpty() && page.error != null -> Note(Icons.CloudOff, tr(S.people_server_unreachable), "memories-missing", tr(S.sharing_needs_server), actions::retry)
    memories.isEmpty() -> Note(MemoryIcons.Memories, tr(if (saved) S.memories_saved_empty else S.memories_empty), "memories-empty")
    else -> Grid(page, stage, actions)
  }
}

@Composable
private fun Grid(page: MemoryPage, stage: MemoryStage, actions: MemoryListActions) {
  val memories = page.memories.orEmpty()
  val grid = rememberLazyGridState()
  val words = rememberWords()
  val radius = with(LocalDensity.current) { 26.dp.toPx() }
  val shown by rememberUpdatedState(memories)
  val cards = remember(radius) { PlacedCards(radius) { id -> shown.indexOfFirst { it.id == id }.let { if (it >= 0) grid.scrollToItem(it + if (page.isLocal) 1 else 0) } } }
  val nearEnd by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - AHEAD } }
  // One that failed waits for the reader to come back to it, and for the server.
  val online by stage.online.collectAsStateWithLifecycle()
  LaunchedEffect(nearEnd, page.hasMore, memories.size, online) { if (nearEnd && page.hasMore && online) actions.more() }
  val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues().calculateBottomPadding()
  LazyVerticalGrid(
    GridCells.Adaptive(cardWidth()), Modifier.fillMaxSize().testTag("memories"), grid, PaddingValues(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 24.dp + bottom),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    if (page.isLocal) item("local", { GridItemSpan(maxLineSpan) }) {
      Text(tr(S.memories_offline_own), Modifier.padding(6.dp).testTag("memories-local"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    itemsIndexed(memories, { _, memory -> "${memory.id}" }, contentType = { _, _ -> "memory" }) { k, memory ->
      MemoryCard(memory, cardText(memory, words.titleInList(memory), null), cards, stage, Modifier.fillMaxWidth().aspectRatio(.72f)) { stage.open(memories, k, cards) }
    }
    if (page.hasMore) item("more", { GridItemSpan(maxLineSpan) }) {
      Box(Modifier.fillMaxWidth().padding(12.dp), Alignment.Center) {
        if (page.isRefreshing) CircularProgressIndicator(Modifier.size(28.dp).testTag("memories-more"), strokeWidth = 3.dp)
        else if (page.error != null) TextButton(actions::more, Modifier.heightIn(min = 48.dp).testTag("memories-more-retry")) { Text(tr(S.retry)) }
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
    items(8) { Box(Modifier.fillMaxWidth().aspectRatio(.72f).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) }
  }
}

/** Says why there is nothing. Comes up softly, once. */
@Composable
private fun Note(icon: ImageVector, title: String, tag: String, text: String? = null, onRetry: (() -> Unit)? = null) {
  val policy = LocalMotionPolicy.current
  val shown = remember { Animatable(0f) }
  LaunchedEffect(Unit) { policy.fading { shown.animateTo(1f, policy.fade()) } }
  Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp).graphicsLayer {
      alpha = shown.value
      translationY = if (policy.reduced) 0f else (1 - shown.value) * 8.dp.toPx()
    }.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    if (text != null) Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    if (onRetry != null) TextButton(onRetry, Modifier.padding(top = 12.dp).heightIn(min = 48.dp).testTag("memories-retry")) { Text(tr(S.retry)) }
  }
}

private const val AHEAD = 12
