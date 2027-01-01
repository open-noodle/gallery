package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.components.CoverRow
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * The tags of one level with a cover and a count, by name (iOS `TagsPage`). A tag with others under it opens the next level, whose first
 * row is all its photos; any other opens its photos. [search]: the dock's Search, over every level below.
 */
@Composable
fun TagsPage(model: TagsModel, path: String?, pictures: LibraryPictures, open: (Route) -> Unit, onBack: () -> Unit, search: ListSearch? = null) {
  val typed = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Tags(path) }?.query?.text
  val room = dockedListRoom(typed != null)
  val state by model.state.collectAsStateWithLifecycle()
  val list = rememberLazyGridState()
  KeepsPlaceWhileSearched(typed != null, list)
  val isSearching = !typed.isNullOrBlank()
  LargePage(path?.let(TagEntry::nameOf) ?: tr(S.tags), onBack, Modifier.testTag("tags-page")) {
    val shown = remember(state, typed, path) { state.tags.matching(typed.orEmpty(), path) }
    when {
      state.phase == TagsState.Phase.Loading -> SkeletonRows(60.dp, Modifier.padding(top = largePageTop()))
      state.phase == TagsState.Phase.Failed -> EmptyState(
        Icons.CloudOff, tr(S.failed_to_load_assets), tr(S.sharing_needs_server), Modifier.aboveDock(room), action = tr(S.retry), actionTag = "retry", onAction = model::retry,
      )
      state.tags.isEmpty -> EmptyState(Icons.Tag, tr(S.filter_no_tags_available), null, Modifier.aboveDock(room))
      shown.isEmpty() && isSearching -> EmptyState(Icons.Search, tr(S.no_results), null, Modifier.aboveDock(room))
      else -> LazyVerticalGrid(
        GridCells.Adaptive(320.dp), Modifier.fillMaxSize().testTag("tag-list").windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), list,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = largePageTop(), bottom = largePageBottom() + room),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
      ) {
        val own = path?.let(state.tags::get)?.takeIf { !isSearching }
        if (own != null) item("all", { GridItemSpan(maxLineSpan) }) {
          TagRow(own, tr(S.all_photos), state, pictures, "all-photos") { open(Route.Tag(own.value, own.ids)) }
        }
        items(shown, { "tag:${it.value}" }) { tag ->
          // A search finds a tag wherever it is, so its row says where.
          TagRow(tag, tag.name, state, pictures, "tag:${tag.value}", tag.parent.takeIf { isSearching }, state.tags.level(tag.value).size) { open(state.route(tag)) }
        }
      }
    }
  }
}

@Composable
private fun TagRow(
  tag: TagEntry, title: String, state: TagsState, pictures: LibraryPictures, testTag: String, under: String? = null, inside: Int = 0, onOpen: () -> Unit,
) {
  val line = listOfNotNull(
    under, tag.count?.let { tr(S.items_count, "count" to it) }, if (inside > 0) tr(S.cmdk_count_tags, "count" to inside) else null,
  ).joinToString(" • ")
  CoverRow(title, line, testTag, onOpen) { TagCover(tag, state, pictures, it.clip(MaterialTheme.shapes.small)) }
}

/** A photo of the tag; the tag's own sign where it has none on this phone. */
@Composable
private fun TagCover(tag: TagEntry, state: TagsState, pictures: LibraryPictures, modifier: Modifier) {
  val cover = state.cover(tag) ?: return Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), Alignment.Center) {
    Icon(Icons.Tag, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
  Cover(cover, pictures, modifier)
}

/** Library's way to tags: those of the first level with the most photos. Nothing while tags are off or there are none. */
@Composable
fun TagsShelf(model: TagsModel, pictures: LibraryPictures, scope: ShelfScope) {
  LaunchedEffect(model, scope) { scope.taps.collect { model.retry() } }
  val state by model.state.collectAsStateWithLifecycle()
  if (state.tags.isEmpty) return
  Column(Modifier.testTag("tags-shelf")) {
    ShelfTitle(tr(S.tags), action = tr(S.all)) { scope.open(Route.Tags()) }
    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      items(state.tags.top(SHELF), { it.value }) { tag ->
        Column(Modifier.width(if (scope.isWide) 128.dp else 96.dp)) {
          Card("shelf-tag:${tag.value}", tag.name, Modifier.fillMaxWidth().aspectRatio(1f), { scope.open(state.route(tag)) }) {
            TagCover(tag, state, pictures, Modifier.fillMaxSize())
          }
          Text(tag.name, Modifier.padding(start = 4.dp, top = 6.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
    }
  }
}

private const val SHELF = 12
