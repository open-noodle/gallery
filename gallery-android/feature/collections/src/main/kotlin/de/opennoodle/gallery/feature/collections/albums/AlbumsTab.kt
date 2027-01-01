package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import de.opennoodle.gallery.ui.design.components.GroupHeading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import de.opennoodle.gallery.ui.design.components.CardCells
import de.opennoodle.gallery.ui.design.components.CardSizeChoice
import de.opennoodle.gallery.ui.design.components.columnsHalving
import de.opennoodle.gallery.ui.design.components.pinchesCards
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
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
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.listSearchRoom
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.feature.collections.ChoiceButton
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Messages
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.collections.SwipeToAsk
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.CoverRow
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.RoundButton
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
import kotlinx.coroutines.launch

/** The Albums tab. Everything here was synced: it is all there without the server, which only adds. */
@Composable
fun AlbumsTab(host: TabHost, model: AlbumsModel, pictures: CollectionPictures, modifier: Modifier = Modifier, search: ListSearch? = null) {
  val state by model.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  var creating by rememberSaveable { mutableStateOf(false) }
  val strings = LocalStrings.current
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

      override fun density(to: CardDensity) = model.density(to)
      override fun choose(tag: RemoteId?) = model.choose(tag)
      override fun create() {
        creating = true
      }
    },
    modifier, search, shows = model.shows.collectAsStateWithLifecycle().value,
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

  /** Pinched, or chosen in the options. */
  fun density(to: CardDensity) {}

  /** The list with this tag's albums only; null is every album. */
  fun choose(tag: RemoteId?) {}

  fun create() {}
}

@Composable
fun AlbumsScreen(state: AlbumsState, pictures: CollectionPictures, host: TabHost, actions: AlbumsActions, modifier: Modifier = Modifier, search: ListSearch? = null, shows: Int = 0) {
  // The list's search: the field at the bottom is App's; what it holds filters the list here.
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Albums }
  val query = searched?.query ?: ListQuery()
  var filter by rememberSaveable { mutableStateOf(AlbumFilter.All) }
  // Led here by an album's tag: nothing but it narrows the list.
  var began by rememberSaveable { mutableStateOf(shows) }
  LaunchedEffect(shows) {
    if (began != shows) {
      began = shows
      filter = AlbumFilter.All
      search?.clear()
    }
  }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  var refreshing by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  val policy = LocalMotionPolicy.current
  // In the bar, as on iOS: the look and the order beside the plus, so that whose albums they are has a line of its own.
  val now by rememberUpdatedState(state)
  val acting by rememberUpdatedState(actions)
  val createLabel = tr(S.create_album)
  DisposableEffect(host) {
    host.actions = {
      OptionsButton(now, acting)
      if (now.create != CollectionAccess.Hidden) {
        RoundButton(CollectionIcons.Add, createLabel, "create-album", enabled = now.create == CollectionAccess.Allowed) { acting.create() }
      }
    }
    onDispose { host.actions = null }
  }
  LaunchedEffect(host) {
    host.taps.collect { tap ->
      if (tap.again) grid.animateScrollToItem(0)
    }
  }
  val albums = state.albums
  val shown = remember(state, query, filter) { state.shown(query, filter) }
  KeepsPlaceWhileSearched(searched != null, grid)
  val room = listSearchRoom(searched != null)
  val density = state.density
  val medium = cardWidth()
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
        if (state.list.grid) remember(density, medium) { CardCells { density.columnsHalving(it, medium, 14.dp) } } else GridCells.Fixed(1),
        Modifier.fillMaxSize().testTag("albums").foldsDock(host.dock, grid)
          .then(if (state.list.grid) Modifier.pinchesCards(density, actions::density, grid) { it !in NOT_CARDS } else Modifier),
        grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = host.room.top + 4.dp, bottom = host.room.bottom + 24.dp + room),
        horizontalArrangement = Arrangement.spacedBy(if (density == CardDensity.Small) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(
          when {
            !state.list.grid -> 4.dp
            density == CardDensity.Small -> 14.dp
            else -> 20.dp
          },
        ),
      ) {
        item("controls", span = { GridItemSpan(maxLineSpan) }) {
          Column {
            Controls(filter) { filter = it }
            if (state.tagChoices.isNotEmpty()) TagRow(state, actions)
          }
        }
        if (shown.isEmpty()) {
          // Everything again: nothing typed, no owner, all of them; a search stays open (iOS `clearSearch`).
          item("none", span = { GridItemSpan(maxLineSpan) }) {
            Note(
              Icons.Search, tr(S.album_search_not_found), null, "albums-none", action = tr(S.all_albums), actionTag = "albums-all",
              onAction = {
                filter = AlbumFilter.All
                actions.choose(null)
                search?.clear()
              },
            )
          }
        }
        items(shown, { it.id.toString() }, contentType = { if (state.list.grid) "card" else "row" }) { album ->
          val delete = state.access(AlbumOperation.Delete, album)
          if (state.list.grid) AlbumCard(album, state, pictures, density, delete, { actions.open(album.id) }) { deleting = album.id.toString() }
          else SwipeToAsk(delete == CollectionAccess.Allowed, MaterialTheme.shapes.medium, .35f, both = false, { deleting = album.id.toString() }) {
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
      tr(S.delete_album), tr(S.album_delete_confirmation, "album" to album.name) + "\n\n" + tr(S.album_delete_confirmation_description), tr(S.delete_album),
      {
        deleting = null
        actions.delete(album)
      },
      { deleting = null }, danger = true,
    )
  }
}

/**
 * Whose albums are shown, on a line of their own (`album_selector.widget.dart`), always, and before the list's search. Its field is
 * the dock's Search.
 */
@Composable
private fun Controls(filter: AlbumFilter, onFilter: (AlbumFilter) -> Unit) {
  val haptics = LocalHaptics.current
  Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("albums-filter")) {
      AlbumFilter.entries.forEachIndexed { i, one ->
        SegmentedButton(
          one == filter,
          {
            if (one != filter) haptics.play(Haptic.Tick)
            onFilter(one)
          },
          SegmentedButtonDefaults.itemShape(i, AlbumFilter.entries.size), Modifier.heightIn(min = 48.dp).testTag("albums-filter:${one.name}"),
          contentPadding = PaddingValues(horizontal = 6.dp),
          // The words have the room: no tick beside them.
          icon = {},
        ) { OneLine(filterLabel(one)) }
      }
    }
  }
}

/** The viewer's tags that find an album, in one line. The one that is on, tapped again, is off. */
@Composable
private fun TagRow(state: AlbumsState, actions: AlbumsActions) {
  val haptics = LocalHaptics.current
  val label = tr(S.filter_albums_by_tag)
  val row = rememberLazyListState()
  // The one that is on is in sight: after a tap on it in an album too.
  LaunchedEffect(state.tag) {
    val at = state.tagChoices.indexOfFirst { it.id == state.tag }
    if (at >= 0 && row.layoutInfo.visibleItemsInfo.none { it.index == at && it.offset >= 0 }) row.scrollToItem(at)
  }
  LazyRow(Modifier.fillMaxWidth().padding(bottom = 8.dp).semantics { contentDescription = label }.testTag("albums-tags"), row, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    items(state.tagChoices, { "${it.id}" }) { tag ->
      val on = tag.id == state.tag
      FilterChip(
        on,
        {
          haptics.play(Haptic.Tick)
          actions.choose(if (on) null else tag.id)
        },
        { Text(tag.value, maxLines = 1, overflow = TextOverflow.Ellipsis) }, Modifier.testTag("albums-tag:${tag.value}"),
      )
    }
  }
}

/** One line, as iOS's segments: words that do not fit get a little smaller rather than a second line. */
@Composable
private fun OneLine(words: String) {
  val style = LocalTextStyle.current
  BasicText(
    words, style = style.copy(color = LocalContentColor.current, textAlign = TextAlign.Center), maxLines = 1, overflow = TextOverflow.Ellipsis,
    autoSize = TextAutoSize.StepBased(minFontSize = style.fontSize * SMALLEST_WORDS, maxFontSize = style.fontSize),
  )
}

private const val SMALLEST_WORDS = .75f

/** The order of the albums, and their look: a grid or a list, and while a grid, the size of its cards. */
@Composable
private fun OptionsButton(state: AlbumsState, actions: AlbumsActions) = ChoiceButton(
  CollectionIcons.Options, tr(S.display_options), "albums-sort", state.list.sort, AlbumSortMode.entries, { sortLabel(it) }, actions::sort,
  // Choosing it again turns it round.
  chosenWords = { "${sortLabel(it)} ${if (state.list.reverse) "↑" else "↓"}" },
  more = {
    ViewChoice(state.list.grid) { if (it != state.list.grid) actions.toggleView() }
    // The size is of cards: a list has none.
    if (state.list.grid) CardSizeChoice(state.density, actions::density)
  },
)

@Composable
private fun ViewChoice(grid: Boolean, onChoose: (Boolean) -> Unit) {
  val haptics = LocalHaptics.current
  Column(Modifier.fillMaxWidth()) {
    GroupHeading(tr(S.view))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
      listOf(true, false).forEachIndexed { i, one ->
        SegmentedButton(
          one == grid,
          {
            if (one != grid) haptics.play(Haptic.Tick)
            onChoose(one)
          },
          SegmentedButtonDefaults.itemShape(i, 2), Modifier.testTag("albums-view:${if (one) "Grid" else "List"}"),
          icon = { Icon(if (one) CollectionIcons.Grid else CollectionIcons.List, null) },
        ) { Text(tr(if (one) S.cleanup_mode_grid else S.list), maxLines = 1, overflow = TextOverflow.Ellipsis) }
      }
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
  AlbumSortMode.Title -> tr(S.sort_title)
  AlbumSortMode.PhotoCount -> tr(S.sort_items)
  AlbumSortMode.LastModified -> tr(S.sort_modified)
  AlbumSortMode.Created -> tr(S.sort_created)
  AlbumSortMode.MostRecent -> tr(S.sort_recent)
  AlbumSortMode.Oldest -> tr(S.sort_oldest)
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

/** Its cover, name and line; the smaller, the less it says, and what it no longer shows is still read out. */
@Composable
private fun AlbumCard(
  album: Album, state: AlbumsState, pictures: CollectionPictures, density: CardDensity, delete: CollectionAccess, onOpen: () -> Unit, onDelete: () -> Unit,
) {
  val source = remember { MutableInteractionSource() }
  val deleteLabel = tr(S.delete_album)
  val shape = if (density == CardDensity.Small) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
  val line = albumLine(album, state)
  val said = "${album.name}, $line"
  Column(
    Modifier.fillMaxWidth().testTag("album:${album.id}").clip(shape)
      .clickable(source, null, role = Role.Button, onClick = onOpen)
      .semantics(mergeDescendants = true) {
        if (density == CardDensity.Small) contentDescription = said
        if (delete == CollectionAccess.Allowed) customActions = listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true })
      }
      .focusRing(source, shape).pressed(source, Press.Card),
  ) {
    Box {
      Thumbnail(album.cover?.ref?.remote, pictures, shape, Modifier.fillMaxWidth().aspectRatio(if (density == CardDensity.Large) 4f / 3f else 1f))
      if (album.isPinned) PinBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when (density) {
      CardDensity.Large -> {
        Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(line, Modifier.padding(start = 4.dp, bottom = 4.dp), color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
      }
      CardDensity.Medium -> {
        Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(line, Modifier.padding(start = 4.dp, bottom = 4.dp), color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
      }
      // Three to a row: its name only; the rest is said, not drawn.
      CardDensity.Small -> Text(
        album.name, Modifier.padding(start = 2.dp, top = 4.dp, bottom = 2.dp).clearAndSetSemantics { }, style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun AlbumRow(album: Album, state: AlbumsState, pictures: CollectionPictures, delete: CollectionAccess, onOpen: () -> Unit, onDelete: () -> Unit) {
  val deleteLabel = tr(S.delete_album)
  val actions = if (delete == CollectionAccess.Allowed) listOf(CustomAccessibilityAction(deleteLabel) { onDelete(); true }) else emptyList()
  CoverRow(album.name, albumLine(album, state), "album:${album.id}", onOpen, actions = actions, afterName = if (album.isPinned) ({ PinMark() }) else null) { modifier ->
    Thumbnail(album.cover?.ref?.remote, pictures, MaterialTheme.shapes.small, modifier)
  }
}

/** A pinned album's mark on its cover: the pin in a small disc of the surface, top right (`album_tile.dart`). */
@Composable
private fun PinBadge(modifier: Modifier = Modifier) {
  Box(
    modifier.testTag("album-pinned").shadow(2.dp, CircleShape).background(MaterialTheme.colorScheme.surface, CircleShape).padding(3.dp),
  ) { PinGlyph() }
}

/** In the list, after the name. */
@Composable
private fun PinMark() = Box(Modifier.testTag("album-pinned")) { PinGlyph() }

@Composable
private fun PinGlyph() = Icon(CollectionIcons.Pinned, tr(S.pinned_album), Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)

/** Larger words, larger cards: the width of a card of the middle size. */
@Composable
private fun cardWidth() = 150.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

/** The controls and the note of nothing found are no cards. */
private val NOT_CARDS = setOf("controls", "none")
