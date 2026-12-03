package de.opennoodle.gallery.feature.collections.spaces

import de.opennoodle.gallery.feature.collections.ResourceIds
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Messages
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.OfflineMark
import de.opennoodle.gallery.feature.collections.SkeletonRows
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.albums.NameDialog
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.avatarColor
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.launch

/** The Spaces tab (slice 18). Spaces are synced; what only the server knows of them is added where it has said it. */
@Composable
fun SpacesTab(host: TabHost, model: SpacesModel, pictures: CollectionPictures, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  val strings = LocalStrings.current
  var creating by rememberSaveable { mutableStateOf(false) }
  val create = state.create
  val label = tr(S.spaces_create)
  LaunchedEffect(host, create) {
    host.actions = if (create == CollectionAccess.Hidden) null else ({
      IconButton({ creating = true }, Modifier.testTag("create-space"), enabled = create == CollectionAccess.Allowed) { Icon(CollectionIcons.Add, label) }
    })
  }
  DisposableEffect(host) { onDispose { host.actions = null } }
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
    },
    modifier,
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
}

@Composable
fun SpacesScreen(state: SpacesState, pictures: CollectionPictures, host: TabHost, actions: SpacesActions, modifier: Modifier = Modifier) {
  var query by rememberSaveable { mutableStateOf("") }
  var refreshing by remember { mutableStateOf(false) }
  var editing by rememberSaveable { mutableStateOf<String?>(null) }
  var deleting by rememberSaveable { mutableStateOf<String?>(null) }
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  LaunchedEffect(host) { host.taps.collect { if (it.again) grid.animateScrollToItem(0) } }
  val spaces = state.spaces
  val shown = remember(state, query) { state.shown(query) }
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
      ) {
        if (state.create != CollectionAccess.Hidden) Button(actions::create, Modifier.heightIn(min = 48.dp).testTag("empty-create"), enabled = state.create == CollectionAccess.Allowed) {
          Text(tr(S.spaces_create))
        }
      }
      else -> LazyVerticalGrid(
        GridCells.Adaptive(cardWidth()), Modifier.fillMaxSize().testTag("spaces").foldsDock(host.dock, grid), grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = host.room.top + 4.dp, bottom = host.room.bottom + 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        item("controls", span = { GridItemSpan(maxLineSpan) }) { Controls(state, query, { query = it }, shown.size, actions) }
        if (shown.isEmpty()) item("none", span = { GridItemSpan(maxLineSpan) }) {
          Text(
            tr(S.spaces_no_match, "query" to query.trim()), Modifier.fillMaxWidth().padding(24.dp).testTag("spaces-none"),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge,
          )
        }
        items(shown, { it.id.toString() }) { space ->
          SpaceCard(space, state, pictures, { actions.open(space.id) }, { editing = space.id.toString() }, { deleting = space.id.toString() })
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
    }, { deleting = null })
  }
}

@Composable
private fun Controls(state: SpacesState, query: String, onQuery: (String) -> Unit, shown: Int, actions: SpacesActions) {
  Column(Modifier.fillMaxWidth().padding(bottom = 4.dp), Arrangement.spacedBy(6.dp)) {
    OutlinedTextField(
      query, onQuery, Modifier.fillMaxWidth().testTag("spaces-query"), singleLine = true, placeholder = { Text(tr(S.spaces_search_hint)) },
      leadingIcon = { Icon(Icons.Search, null) }, shape = RoundedCornerShape(28.dp),
      trailingIcon = if (query.isEmpty()) null else ({ IconButton({ onQuery("") }, Modifier.testTag("spaces-clear")) { Icon(Icons.Close, tr(S.clear)) } }),
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      val total = state.spaces.orEmpty().size
      Text(
        if (query.isBlank()) tr(S.spaces_result_count, "count" to total) else tr(S.spaces_page_search_result_count, "count" to shown, "total" to total, "query" to query.trim()),
        Modifier.weight(1f).padding(start = 4.dp).testTag("spaces-count"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (state.isStale) OfflineMark()
      SortButton(state.sort, state.reverse, actions::sort)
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
private fun SortButton(mode: SpaceSortMode, reverse: Boolean, onChoose: (SpaceSortMode) -> Unit) {
  var isOpen by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  val now = spaceSortLabel(mode)
  Box {
    TextButton({ isOpen = true }, Modifier.testTag("spaces-sort").heightIn(min = 48.dp).semantics { stateDescription = now }) {
      Icon(CollectionIcons.Sort, null, Modifier.size(18.dp))
      Text(tr(S.sort_by_label, "label" to now), Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    DropdownMenu(isOpen, { isOpen = false }, ResourceIds) {
      for (one in SpaceSortMode.entries) DropdownMenuItem(
        { Text(spaceSortLabel(one)) },
        {
          isOpen = false
          haptics.play(Haptic.Tick)
          onChoose(one)
        },
        Modifier.testTag("spaces-sort:${one.name}").semantics {
          selected = one == mode
          role = Role.RadioButton
        },
        leadingIcon = { if (one == mode) Icon(Icons.Check, null) else Box(Modifier.size(24.dp)) },
        trailingIcon = if (one == mode) ({ Text(if (reverse) "↑" else "↓", style = MaterialTheme.typography.labelLarge) }) else null,
      )
    }
  }
}

/** What is new, and who added the last of it ("Anna added 12 new"). */
@Composable
internal fun newLine(space: Space): String? {
  val count = space.newPhotos?.takeIf { it > 0 } ?: return null
  val shown = if (count > NEW_CAP) "$NEW_CAP+" else count.toString()
  return space.lastContributor?.let { tr(S.spaces_card_added_new, "name" to it, "count" to shown) } ?: tr(S.spaces_card_new, "count" to shown)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpaceCard(space: Space, state: SpacesState, pictures: CollectionPictures, onOpen: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val haptics = LocalHaptics.current
  val menu = state.cardActions(space)
  var isOpen by remember { mutableStateOf(false) }
  val editLabel = tr(S.spaces_edit)
  val deleteLabel = tr(S.spaces_delete)
  val shape = RoundedCornerShape(28.dp)
  val photos = tr(S.space_album_photo_count, "count" to space.photos)
  val members = tr(S.group_member_count, "count" to space.members.size)
  val news = newLine(space)
  Box(
    Modifier.fillMaxWidth().aspectRatio(1.6f).testTag("space:${space.id}").clip(shape)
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
    val dark = Color(0xFF101418)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.25f to Color.Transparent, .7f to dark.copy(alpha = .62f), 1f to dark.copy(alpha = .95f))))
    Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 18.dp, end = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          space.color?.let(::avatarColor)?.let { Box(Modifier.size(11.dp).background(Color.White, CircleShape).padding(2.dp).background(it, CircleShape)) }
          if (news != null) Box(Modifier.padding(start = 6.dp).size(9.dp).background(MaterialTheme.colorScheme.primary, CircleShape).testTag("new-dot"))
          Text(
            space.name, Modifier.padding(start = 8.dp), color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
          )
        }
        if (news != null) Text(news, color = Color.White, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("$photos · $members", color = Color.White.copy(alpha = .85f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
      }
      Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        for (member in space.members.take(4)) {
          UserAvatar(
            member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 30.dp,
            Modifier.border(2.dp, Color.White, CircleShape).clip(CircleShape),
          )
        }
        if (space.members.size > 4) Text("+${space.members.size - 4}", Modifier.padding(start = 12.dp), color = Color.White, style = MaterialTheme.typography.labelLarge)
      }
    }
    DropdownMenu(isOpen, { isOpen = false }, ResourceIds) {
      if (SpaceOperation.Edit in menu) DropdownMenuItem({ Text(editLabel) }, { isOpen = false; onEdit() }, Modifier.testTag("card-edit"), leadingIcon = { Icon(CollectionIcons.Edit, null) })
      if (SpaceOperation.Delete in menu) DropdownMenuItem({ Text(deleteLabel) }, { isOpen = false; onDelete() }, Modifier.testTag("card-delete"), leadingIcon = { Icon(CollectionIcons.Delete, null) })
    }
  }
}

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
      Icon(CollectionIcons.Group, null, Modifier.size(48.dp), tint = Color.White.copy(alpha = .9f))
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

private val SPACE_COLORS = listOf("primary", "pink", "red", "yellow", "blue", "green", "purple", "orange", "gray", "amber")
private const val NEW_CAP = 99

@Composable
private fun cardWidth() = 320.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
