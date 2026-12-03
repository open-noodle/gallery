package de.opennoodle.gallery.feature.collections.albums

import de.opennoodle.gallery.feature.collections.ResourceIds
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumFilter
import de.opennoodle.gallery.core.api.AlbumOperation
import de.opennoodle.gallery.core.api.AlbumSortMode
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Messages
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.SkeletonRows
import de.opennoodle.gallery.feature.collections.SwipeToAsk
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch

/** The Albums tab (slice 17). Everything here was synced: it is all there without the server, which only adds. */
@Composable
fun AlbumsTab(host: TabHost, model: AlbumsModel, pictures: CollectionPictures, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  var creating by rememberSaveable { mutableStateOf(false) }
  val strings = LocalStrings.current
  val create = state.create
  val label = tr(S.create_album)
  LaunchedEffect(host, create) {
    host.actions = if (create == CollectionAccess.Hidden) null else ({
      IconButton({ creating = true }, Modifier.testTag("create-album"), enabled = create == CollectionAccess.Allowed) { Icon(CollectionIcons.Add, label) }
    })
  }
  DisposableEffect(host) { onDispose { host.actions = null } }
  AlbumsScreen(
    state, pictures, host,
    object : AlbumsActions {
      override fun open(album: RemoteId) = host.open(Route.Album(album))
      override fun sort(mode: AlbumSortMode) = model.sort(mode)
      override fun toggleView() = model.toggleView()
      override suspend fun refresh() = model.refresh()
      override fun delete(album: Album) {
        scope.launch {
          val done = model.delete(album.id).await()
          messages.showSnackbar(strings.get(if (done.isSuccess) S.album_deleted else S.album_viewer_appbar_share_err_delete))
        }
      }
    },
    modifier,
  )
  Box(Modifier.fillMaxSize()) { Messages(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = host.room.bottom)) }
  if (creating) {
    CreateAlbumDialog(
      onCreate = { name, description ->
        val made = model.create(name, description).await()
        made.created?.let { host.open(Route.Album(it)) }
        if (made.created == null) messages.showSnackbar(strings.get(S.errors_failed_to_create_album))
        creating = false
      },
      onDismiss = { creating = false },
    )
  }
}

interface AlbumsActions {
  fun open(album: RemoteId)
  fun sort(mode: AlbumSortMode)
  fun toggleView()
  suspend fun refresh()
  fun delete(album: Album)
}

@Composable
fun AlbumsScreen(state: AlbumsState, pictures: CollectionPictures, host: TabHost, actions: AlbumsActions, modifier: Modifier = Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  var filter by rememberSaveable { mutableStateOf(AlbumFilter.All) }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  var refreshing by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  val policy = LocalMotionPolicy.current
  LaunchedEffect(host) {
    host.taps.collect { tap ->
      if (tap.again) grid.animateScrollToItem(0)
    }
  }
  val albums = state.albums
  val shown = remember(state, query, filter) { state.shown(query, filter) }
  PullToRefreshBox(
    refreshing,
    {
      refreshing = true
      scope.launch {
        actions.refresh()
        refreshing = false
      }
    },
    modifier.fillMaxSize().testTag("page:${host.tab}"),
  ) {
    when {
      albums == null || albums.isEmpty() && state.isFirstSync ->
        Column(Modifier.padding(top = host.room.top + 8.dp)) { SkeletonRows(72.dp, Modifier.testTag("albums-loading")) }
      albums.isEmpty() -> Note(
        CollectionIcons.AddPhoto, tr(S.albums_empty_title), tr(S.albums_empty_hint), "albums-empty",
        Modifier.padding(top = host.room.top, bottom = host.room.bottom),
      )
      else -> LazyVerticalGrid(
        if (state.list.grid) GridCells.Adaptive(cardWidth()) else GridCells.Fixed(1),
        Modifier.fillMaxSize().testTag("albums").foldsDock(host.dock, grid), grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = host.room.top + 4.dp, bottom = host.room.bottom + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(if (state.list.grid) 18.dp else 4.dp),
      ) {
        item("controls", span = { GridItemSpan(maxLineSpan) }) {
          Controls(state, query, { query = it; if (it.isEmpty()) filter = AlbumFilter.All }, filter, { filter = it }, actions)
        }
        if (shown.isEmpty()) {
          item("none", span = { GridItemSpan(maxLineSpan) }) {
            Text(
              tr(S.album_search_not_found), Modifier.fillMaxWidth().padding(24.dp).testTag("albums-none"),
              color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
            )
          }
        }
        items(shown, { it.id.toString() }, contentType = { if (state.list.grid) "card" else "row" }) { album ->
          val delete = state.access(AlbumOperation.Delete, album)
          if (state.list.grid) AlbumCard(album, state, pictures, delete, { actions.open(album.id) }) { deleting = album.id.toString() }
          else SwipeToAsk(delete == CollectionAccess.Allowed, RoundedCornerShape(20.dp), .35f, both = false, { deleting = album.id.toString() }) {
            AlbumRow(album, state, pictures, delete, { actions.open(album.id) }) { deleting = album.id.toString() }
          }
        }
      }
    }
  }
  deleting?.let { id ->
    val album = albums?.firstOrNull { it.id.toString() == id }
    if (album == null) deleting = null
    else Confirm(
      tr(S.delete_album), tr(S.album_delete_confirmation, "album" to album.name) + "\n\n" + tr(S.album_delete_confirmation_description), tr(S.delete),
      {
        deleting = null
        actions.delete(album)
      },
      { deleting = null },
    )
  }
}

/** Search, who the albums are of, their order and their look (`album_selector.widget.dart`). */
@Composable
private fun Controls(
  state: AlbumsState, query: String, onQuery: (String) -> Unit, filter: AlbumFilter, onFilter: (AlbumFilter) -> Unit, actions: AlbumsActions,
) {
  val haptics = LocalHaptics.current
  Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
    OutlinedTextField(
      query, onQuery, Modifier.fillMaxWidth().testTag("albums-query"), singleLine = true, placeholder = { Text(tr(S.search_albums)) },
      leadingIcon = { Icon(Icons.Search, null) }, shape = RoundedCornerShape(28.dp),
      trailingIcon = if (query.isEmpty()) null else ({ IconButton({ onQuery("") }, Modifier.testTag("albums-clear")) { Icon(Icons.Close, tr(S.clear)) } }),
    )
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
      Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for (one in AlbumFilter.entries) {
          FilterChip(
            one == filter, {
              haptics.play(Haptic.Tick)
              onFilter(one)
            },
            { Text(filterLabel(one)) }, Modifier.testTag("albums-filter:${one.name}").heightIn(min = 48.dp),
          )
        }
      }
      SortButton(state.list.sort, state.list.reverse, actions::sort)
      val view = tr(if (state.list.grid) S.album_view_list else S.album_view_grid)
      IconButton(actions::toggleView, Modifier.testTag("albums-view")) { Icon(if (state.list.grid) CollectionIcons.List else CollectionIcons.Grid, view) }
    }
  }
}

@Composable
private fun filterLabel(filter: AlbumFilter) = when (filter) {
  AlbumFilter.All -> tr(S.all)
  AlbumFilter.SharedWithMe -> tr(S.shared_with_me)
  AlbumFilter.Mine -> tr(S.my_albums)
}

@Composable
internal fun sortLabel(mode: AlbumSortMode) = when (mode) {
  AlbumSortMode.Title -> tr(S.library_page_sort_title)
  AlbumSortMode.PhotoCount -> tr(S.library_page_sort_asset_count)
  AlbumSortMode.LastModified -> tr(S.library_page_sort_last_modified)
  AlbumSortMode.Created -> tr(S.library_page_sort_created)
  AlbumSortMode.MostRecent -> tr(S.sort_recent)
  AlbumSortMode.Oldest -> tr(S.sort_oldest)
}

@Composable
private fun SortButton(mode: AlbumSortMode, reverse: Boolean, onChoose: (AlbumSortMode) -> Unit) {
  var isOpen by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  val now = sortLabel(mode)
  Box {
    TextButton({ isOpen = true }, Modifier.testTag("albums-sort").heightIn(min = 48.dp).semantics { stateDescription = now }) {
      Icon(CollectionIcons.Sort, null, Modifier.size(18.dp))
      Text(now, Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    DropdownMenu(isOpen, { isOpen = false }, ResourceIds) {
      for (one in AlbumSortMode.entries) DropdownMenuItem(
        { Text(sortLabel(one)) },
        {
          isOpen = false
          haptics.play(Haptic.Tick)
          onChoose(one)
        },
        Modifier.testTag("albums-sort:${one.name}").semantics {
          selected = one == mode
          role = Role.RadioButton
        },
        leadingIcon = { if (one == mode) Icon(Icons.Check, null) else Box(Modifier.size(24.dp)) },
        trailingIcon = if (one == mode) ({ Text(if (reverse) "↑" else "↓", style = MaterialTheme.typography.labelLarge) }) else null,
      )
    }
  }
}

/** How many photos, and whose. */
@Composable
internal fun albumLine(album: Album, state: AlbumsState): String {
  val count = tr(S.items_count, "count" to album.photos)
  val whose = when {
    album.owner?.id == state.context.viewer -> tr(S.owned)
    album.owner != null -> tr(S.shared_by_user, "user" to album.owner!!.name)
    else -> null
  }
  return if (whose == null) count else "$count · $whose"
}

@Composable
private fun AlbumCard(album: Album, state: AlbumsState, pictures: CollectionPictures, delete: CollectionAccess, onOpen: () -> Unit, onDelete: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val deleteLabel = tr(S.delete_album)
  Column(
    Modifier.fillMaxWidth().testTag("album:${album.id}").clip(RoundedCornerShape(26.dp))
      .clickable(source, null, role = Role.Button, onClick = onOpen)
      .semantics(mergeDescendants = true) {
        if (delete == CollectionAccess.Allowed) customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
      }
      .focusRing(source, RoundedCornerShape(26.dp)).pressed(source, Press.Card),
  ) {
    Thumbnail(album.cover?.ref?.remote, pictures, RoundedCornerShape(26.dp), Modifier.fillMaxWidth().aspectRatio(1f))
    Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(albumLine(album, state), Modifier.padding(start = 4.dp, bottom = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 2)
  }
}

@Composable
private fun AlbumRow(album: Album, state: AlbumsState, pictures: CollectionPictures, delete: CollectionAccess, onOpen: () -> Unit, onDelete: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val deleteLabel = tr(S.delete_album)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 72.dp).testTag("album:${album.id}").clip(RoundedCornerShape(20.dp))
      .background(MaterialTheme.colorScheme.surface)
      .clickable(source, null, role = Role.Button, onClick = onOpen)
      .semantics(mergeDescendants = true) {
        if (delete == CollectionAccess.Allowed) customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
      }
      .focusRing(source, RoundedCornerShape(20.dp)).pressed(source, Press.Card).padding(6.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    Thumbnail(album.cover?.ref?.remote, pictures, RoundedCornerShape(16.dp), Modifier.size(60.dp))
    Column(Modifier.weight(1f)) {
      Text(album.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(albumLine(album, state), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
    }
  }
}

/** Larger words, larger cards. */
@Composable
private fun cardWidth() = 160.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
