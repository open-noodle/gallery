package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import de.opennoodle.gallery.ui.design.components.CardCells
import de.opennoodle.gallery.ui.design.components.CardSizeChoice
import de.opennoodle.gallery.ui.design.components.columnsAdding
import de.opennoodle.gallery.ui.design.components.pinchesCards
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.SpaceFilter
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.listSearchRoom
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.feature.collections.ChoiceButton
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.DangerEntry
import de.opennoodle.gallery.feature.collections.Messages
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.OfflineMark
import de.opennoodle.gallery.feature.collections.ResourceIds
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.albums.NameDialog
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.avatarColor
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** The Spaces tab (slice 18). Spaces are synced; what only the server knows of them is added where it has said it. */
@Composable
fun SpacesTab(host: TabHost, model: SpacesModel, pictures: CollectionPictures, modifier: Modifier = Modifier, search: ListSearch? = null) {
  val state by model.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  val strings = LocalStrings.current
  var creating by rememberSaveable { mutableStateOf(false) }
  // Every tap asks the server again; a page that comes later asks by itself.
  LaunchedEffect(host) { host.taps.collect { model.refresh() } }
  SpacesScreen(
    state, pictures, host,
    object : SpacesActions {
      override fun open(space: RemoteId) = host.open(Route.Space(space))
      override fun sort(mode: SpaceSortMode) = model.sort(mode)
      override suspend fun refresh() = model.refresh()
      override fun create() {
        creating = true
      }

      override suspend fun edit(space: Space, name: String, description: String, color: String?): String? {
        val done = model.edit(space.id, name, description, color).await()
        if (done.isSuccess) messages.showSnackbar(strings.get(S.spaces_edit_success))
        return if (done.isSuccess) null else strings.get(S.errors_unable_to_update_space)
      }

      override fun delete(space: Space) {
        scope.launch {
          val done = model.delete(space.id).await()
          messages.showSnackbar(strings.get(if (done.isSuccess) S.spaces_deleted else S.spaces_delete_failed))
        }
      }

      override fun density(to: CardDensity) = model.density(to)
    },
    modifier, search,
  )
  Box(Modifier.fillMaxSize()) { Messages(messages, Modifier.align(Alignment.BottomCenter).padding(bottom = host.room.bottom)) }
  if (creating) NameDialog(
    tr(S.spaces_create), tr(S.create), nameLabel = tr(S.name), descriptionLabel = tr(S.spaces_create_description_label),
    onSave = { name, description ->
      val made = model.create(name, description).await()
      val id = made.created
      if (id == null) strings.get(S.spaces_create_failed, "error" to (made.error?.toString() ?: ""))
      else {
        creating = false
        host.open(Route.Space(id))
        null
      }
    },
    onDismiss = { creating = false },
  )
}

interface SpacesActions {
  fun open(space: RemoteId)
  fun sort(mode: SpaceSortMode)
  suspend fun refresh()
  fun create()

  /** Null when it was done. */
  suspend fun edit(space: Space, name: String, description: String, color: String?): String?
  fun delete(space: Space)

  /** Pinched, or chosen in the sort sheet. */
  fun density(to: CardDensity) {}
}

@Composable
fun SpacesScreen(state: SpacesState, pictures: CollectionPictures, host: TabHost, actions: SpacesActions, modifier: Modifier = Modifier, search: ListSearch? = null) {
  // The list's search (search spec 4.7, table 2): the field at the bottom is App's; what it holds filters the list here.
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Spaces }
  val query = searched?.query ?: ListQuery()
  // Only while searching, and gone with the search.
  var filter by rememberSaveable { mutableStateOf(SpaceFilter.All) }
  val isSearching = searched != null
  LaunchedEffect(isSearching) { if (!isSearching) filter = SpaceFilter.All }
  var refreshing by remember { mutableStateOf(false) }
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  // In the bar, as on iOS: the order and the size of the cards beside the plus.
  val now by rememberUpdatedState(state)
  val acting by rememberUpdatedState(actions)
  val createLabel = tr(S.spaces_create)
  DisposableEffect(host) {
    host.actions = {
      SortButton(now.sort, now.reverse, acting::sort) { CardSizeChoice(now.density, acting::density) }
      if (now.create != CollectionAccess.Hidden) {
        RoundButton(CollectionIcons.Add, createLabel, "create-space", enabled = now.create == CollectionAccess.Allowed) { acting.create() }
      }
    }
    onDispose { host.actions = null }
  }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  LaunchedEffect(host) { host.taps.collect { if (it.again) grid.animateScrollToItem(0) } }
  val spaces = state.spaces
  val shown = remember(state, query, filter) { state.shown(query, filter) }
  KeepsPlaceWhileSearched(isSearching, grid)
  val room = listSearchRoom(isSearching)
  val large = cardWidth()
  val gap = when (state.density) {
    CardDensity.Large -> 12.dp
    CardDensity.Medium -> 12.dp
    CardDensity.Small -> 10.dp
  }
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
      spaces == null || spaces.isEmpty() && state.isFirstSync ->
        Column(Modifier.padding(top = host.room.top + 8.dp)) { SkeletonRows(200.dp, Modifier.testTag("spaces-loading"), rows = 3) }
      spaces.isEmpty() -> Note(
        CollectionIcons.Group, tr(S.spaces_empty_title), tr(S.spaces_empty_subtitle), "spaces-empty", Modifier.padding(top = host.room.top, bottom = host.room.bottom),
        action = if (state.create != CollectionAccess.Hidden) tr(S.spaces_create) else null, actionTag = "empty-create", onAction = actions::create,
        actionEnabled = state.create == CollectionAccess.Allowed,
      )
      else -> LazyVerticalGrid(
        remember(state.density, large) { CardCells { state.density.columnsAdding(it, large, gap) } },
        Modifier.fillMaxSize().testTag("spaces").foldsDock(host.dock, grid).pinchesCards(state.density, actions::density, grid) { it !in NOT_CARDS },
        grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = host.room.top + 4.dp, bottom = host.room.bottom + 24.dp + room),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
      ) {
        item("controls", span = { GridItemSpan(maxLineSpan) }) { Controls(state, query, isSearching, filter, { filter = it }, shown.size) }
        if (shown.isEmpty()) item("none", span = { GridItemSpan(maxLineSpan) }) {
          // Only a member or the filter row set, nothing typed: no text to quote. Clear keeps the search open.
          val typed = query.words.trim()
          Note(
            Icons.Search, if (typed.isEmpty()) tr(S.search_mode_no_matches) else tr(S.spaces_no_match, "query" to typed), null, "spaces-none",
            action = tr(S.clear), actionTag = "spaces-clear",
            onAction = {
              filter = SpaceFilter.All
              search?.clear()
            },
          )
        }
        items(shown, { it.id.toString() }) { space ->
          SpaceCard(space, state, pictures, state.density, { actions.open(space.id) }, { editing = space.id.toString() }, { deleting = space.id.toString() })
        }
      }
    }
  }
  editing?.let { id ->
    val space = spaces?.firstOrNull { it.id.toString() == id }
    if (space == null) editing = null else SpaceEditDialog(space, { name, description, color ->
      actions.edit(space, name, description, color).also { if (it == null) editing = null }
    }) { editing = null }
  }
  deleting?.let { id ->
    val space = spaces?.firstOrNull { it.id.toString() == id }
    if (space == null) deleting = null else Confirm(tr(S.spaces_delete), tr(S.spaces_delete_confirmation, "name" to space.name), tr(S.delete), {
      deleting = null
      actions.delete(space)
    }, { deleting = null }, danger = true)
  }
}

/**
 * How many spaces, and of how many while the list's search narrows them; while searching, the filter row (search spec 4.7). The field
 * is the dock's Search (D13).
 */
@Composable
private fun Controls(state: SpacesState, query: ListQuery, isSearching: Boolean, filter: SpaceFilter, onFilter: (SpaceFilter) -> Unit, shown: Int) {
  val haptics = LocalHaptics.current
  Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
    if (isSearching && state.spaces.orEmpty().isNotEmpty()) {
      SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("spaces-filter")) {
        SpaceFilter.entries.forEachIndexed { i, one ->
          SegmentedButton(
            one == filter,
            {
              if (one != filter) haptics.play(Haptic.Tick)
              onFilter(one)
            },
            SegmentedButtonDefaults.itemShape(i, SpaceFilter.entries.size), Modifier.heightIn(min = 48.dp).testTag("spaces-filter:${one.name}"),
            icon = {},
          ) {
            Text(
              when (one) {
                SpaceFilter.All -> tr(S.all)
                SpaceFilter.Mine -> tr(S.my_spaces)
                SpaceFilter.SharedWithMe -> tr(S.shared_with_me)
              },
              maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      val total = state.spaces.orEmpty().size
      val typed = query.words.trim()
      val narrowed = typed.isNotEmpty() || query.tokens.isNotEmpty() || filter != SpaceFilter.All
      Text(
        when {
          !narrowed -> tr(S.spaces_result_count, "count" to total)
          // A member or the filter row narrows it without text: how many of all, with no empty quotes.
          typed.isEmpty() -> tr(S.spaces_page_filtered_count, "count" to shown, "total" to total)
          else -> tr(S.spaces_page_search_result_count, "count" to shown, "total" to total, "query" to typed)
        },
        Modifier.weight(1f).padding(start = 4.dp).testTag("spaces-count"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (state.isStale) OfflineMark()
    }
  }
}

@Composable
internal fun spaceSortLabel(mode: SpaceSortMode) = when (mode) {
  SpaceSortMode.Name -> tr(S.name)
  SpaceSortMode.RecentActivity -> tr(S.sort_recent_activity)
  SpaceSortMode.DateCreated -> tr(S.sort_date_created)
  SpaceSortMode.Members -> tr(S.sort_members)
  SpaceSortMode.Photos -> tr(S.sort_photos)
}

@Composable
private fun SortButton(mode: SpaceSortMode, reverse: Boolean, onChoose: (SpaceSortMode) -> Unit, more: @Composable ColumnScope.() -> Unit) = ChoiceButton(
  CollectionIcons.Options, tr(S.sort_by_label, "label" to spaceSortLabel(mode)), "spaces-sort", mode, SpaceSortMode.entries, { spaceSortLabel(it) }, onChoose,
  // Choosing it again turns it round.
  chosenWords = { "${spaceSortLabel(it)} ${if (reverse) "↑" else "↓"}" },
  more = more,
)

/** What is new, and who added the last of it ("Anna added 12 new"). */
@Composable
internal fun newLine(space: Space): String? {
  val count = space.newPhotos?.takeIf { it > 0 } ?: return null
  val shown = if (count > NEW_CAP) "$NEW_CAP+" else count.toString()
  return space.lastContributor?.let { tr(S.spaces_card_added_new, "name" to it, "count" to shown) } ?: tr(S.spaces_card_new, "count" to shown)
}

/** The cover with what is new and who is in it; smaller, it says less, and what it no longer shows is still read out. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpaceCard(
  space: Space, state: SpacesState, pictures: CollectionPictures, density: CardDensity, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit,
) {
  val source = remember { MutableInteractionSource() }
  val haptics = LocalHaptics.current
  val menu = state.cardActions(space)
  var isOpen by remember { mutableStateOf(false) }
  val editLabel = tr(S.spaces_edit)
  val deleteLabel = tr(S.spaces_delete)
  val shape = if (density == CardDensity.Small) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
  val photos = tr(S.space_album_photo_count, "count" to space.photos)
  val members = tr(S.group_member_count, "count" to space.members.size)
  val news = newLine(space)
  val size = when (density) {
    CardDensity.Large -> Modifier.aspectRatio(1.6f)
    CardDensity.Medium -> Modifier.height(190.dp)
    CardDensity.Small -> Modifier.height(128.dp)
  }
  val said = listOfNotNull(space.name, news, "$photos · $members").joinToString(", ")
  Box(
    Modifier.fillMaxWidth().then(size).testTag("space:${space.id}").clip(shape)
      .combinedClickable(
        source, null, role = Role.Button, onClick = onOpen,
        // A viewer's card has no menu, and a long press does not open the space either (`space_card_test.dart`).
        onLongClick = {
          if (menu.isNotEmpty()) {
            haptics.play(Haptic.LongPress)
            isOpen = true
          }
        },
      )
      .semantics(mergeDescendants = true) {
        // Smaller cards do not show it all: they say it.
        if (density != CardDensity.Large) contentDescription = said
        if (menu.isNotEmpty()) customActions = menu.map { operation ->
          when (operation) {
            SpaceOperation.Delete -> CustomAccessibilityAction(deleteLabel) { onDelete(); true }
            else -> CustomAccessibilityAction(editLabel) { onEdit(); true }
          }
        }
      }
      .focusRing(source, shape).pressed(source, Press.Card),
  ) {
    Collage(space, pictures, Modifier.fillMaxSize())
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, .7f to OnPhoto.scrim, 1f to OnPhoto.scrim.copy(alpha = .9f))))
    when (density) {
      CardDensity.Large -> Words(space, news, photos, members, pictures, Modifier.align(Alignment.BottomStart))
      CardDensity.Medium -> FewerWords(space, news, photos, Modifier.align(Alignment.BottomStart).clearAndSetSemantics { })
      CardDensity.Small -> Name(space, news, Modifier.align(Alignment.BottomStart).clearAndSetSemantics { })
    }
    DropdownMenu(isOpen, { isOpen = false }, ResourceIds) {
      if (SpaceOperation.Edit in menu) DropdownMenuItem({ Text(editLabel) }, { isOpen = false; onEdit() }, Modifier.testTag("card-edit"), leadingIcon = { Icon(CollectionIcons.Edit, null) })
      if (SpaceOperation.Delete in menu) {
        if (SpaceOperation.Edit in menu) HorizontalDivider()
        DangerEntry(deleteLabel, CollectionIcons.Delete, "card-delete") {
          isOpen = false
          onDelete()
        }
      }
    }
  }
}

/** One to a row: its colour and name, what is new, how many photos and members, and their faces. */
@Composable
private fun Words(space: Space, news: String?, photos: String, members: String, pictures: CollectionPictures, modifier: Modifier) {
  Row(modifier.fillMaxWidth().padding(start = 18.dp, end = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.Bottom) {
    Column(Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        space.color?.let(::avatarColor)?.let { Box(Modifier.size(11.dp).background(OnPhoto.content, CircleShape).padding(2.dp).background(it, CircleShape)) }
        if (news != null) NewDot(Modifier.padding(start = 6.dp))
        Text(
          space.name, Modifier.padding(start = 8.dp).testTag("space-name"), color = OnPhoto.content, style = MaterialTheme.typography.titleLarge,
          maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
      if (news != null) Text(news, color = OnPhoto.content, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text("$photos · $members", color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
    Row(Modifier.testTag("member-faces"), horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
      for (member in space.members.take(4)) {
        UserAvatar(
          member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 30.dp,
          Modifier.border(2.dp, OnPhoto.content, CircleShape).clip(CircleShape),
        )
      }
      if (space.members.size > 4) Text("+${space.members.size - 4}", Modifier.padding(start = 12.dp), color = OnPhoto.content, style = MaterialTheme.typography.labelLarge)
    }
  }
}

/** Two to a row: its name and how many photos; who is in it is said, not drawn. */
@Composable
private fun FewerWords(space: Space, news: String?, photos: String, modifier: Modifier) {
  Column(modifier.fillMaxWidth().padding(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        space.name, Modifier.weight(1f, fill = false).testTag("space-name"), color = OnPhoto.content, style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
      )
      if (news != null) NewDot(Modifier.padding(start = 6.dp))
    }
    Text(photos, color = OnPhoto.content.copy(alpha = .85f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, maxLines = 1)
  }
}

/** Three to a row: its name only, on one line. */
@Composable
private fun Name(space: Space, news: String?, modifier: Modifier) {
  Row(modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(
      space.name, Modifier.weight(1f, fill = false).testTag("space-name"), color = OnPhoto.content, style = MaterialTheme.typography.labelLarge,
      fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
    if (news != null) NewDot(Modifier.padding(start = 4.dp))
  }
}

@Composable
private fun NewDot(modifier: Modifier) = Box(modifier.size(9.dp).background(MaterialTheme.colorScheme.primary, CircleShape).testTag("new-dot"))

/** The cover, or up to four of the newest photos, or the space's color. */
@Composable
internal fun Collage(space: Space, pictures: CollectionPictures, modifier: Modifier = Modifier) {
  val cover = space.cover?.ref?.remote
  val recent = space.recent.mapNotNull { it.ref.remote }
  val ground = space.color?.let(::avatarColor) ?: MaterialTheme.colorScheme.primaryContainer
  val shape = androidx.compose.ui.graphics.RectangleShape
  when {
    cover != null -> Thumbnail(cover, pictures, shape, modifier, ground)
    recent.isEmpty() -> Box(modifier.background(Brush.linearGradient(listOf(ground, ground.copy(alpha = .55f)))), Alignment.Center) {
      Icon(CollectionIcons.Group, null, Modifier.size(48.dp), tint = OnPhoto.content.copy(alpha = .9f))
    }
    recent.size == 1 -> Thumbnail(recent[0], pictures, shape, modifier, ground)
    recent.size < 4 -> Row(modifier, Arrangement.spacedBy(2.dp)) {
      Thumbnail(recent[0], pictures, shape, Modifier.weight(1f).fillMaxSize(), ground)
      Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { recent.drop(1).forEach { Thumbnail(it, pictures, shape, Modifier.weight(1f).fillMaxWidth(), ground) } }
    }
    else -> Column(modifier, Arrangement.spacedBy(2.dp)) {
      for (row in recent.take(4).chunked(2)) Row(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
        row.forEach { Thumbnail(it, pictures, shape, Modifier.weight(1f).fillMaxSize(), ground) }
      }
    }
  }
}

/** Name, description and color of a space (`space_edit_sheet.widget.dart`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpaceEditDialog(space: Space, onSave: suspend (String, String, String?) -> String?, onDismiss: () -> Unit) {
  var color by rememberSaveable { mutableStateOf(space.color) }
  NameDialog(
    tr(S.spaces_edit), tr(S.save), space.name, space.description.orEmpty(), nameLabel = tr(S.name), descriptionLabel = tr(S.description),
    onSave = { name, description -> onSave(name, description, color) },
    onDismiss = onDismiss,
  ) {
    Text(tr(S.color), style = MaterialTheme.typography.labelLarge)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
      for (name in SPACE_COLORS) {
        val shown = avatarColor(name) ?: MaterialTheme.colorScheme.primary
        val chosen = name == (color ?: "primary")
        Box(
          Modifier.size(36.dp).clip(CircleShape).background(shown).testTag("color:$name")
            .then(if (chosen) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
            .semantics {
              selected = chosen
              role = Role.RadioButton
              stateDescription = name
            }
            .clickable { color = name },
        )
      }
    }
  }
}

/** The controls and the note of nothing found are no cards. */
private val NOT_CARDS = setOf("controls", "none")

private val SPACE_COLORS = listOf("primary", "pink", "red", "yellow", "blue", "green", "purple", "orange", "gray", "amber")
private const val NEW_CAP = 99

@Composable
private fun cardWidth() = 320.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
