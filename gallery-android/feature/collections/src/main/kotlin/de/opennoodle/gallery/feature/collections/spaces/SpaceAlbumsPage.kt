package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AppSettingsPort
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionResult
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.FolderProblem
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceFolder
import de.opennoodle.gallery.core.api.SpaceFolders
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.albumsToLink
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.api.folderProblem
import de.opennoodle.gallery.core.api.sortSpaceAlbums
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.feature.collections.BarIcon
import de.opennoodle.gallery.feature.collections.ChoiceButton
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.DangerEntry
import de.opennoodle.gallery.feature.collections.MenuEntry
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.ResourceIds
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.albums.NameDialog
import de.opennoodle.gallery.feature.collections.bottomRoom
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch

/** Why a change of folders failed, in the server's terms where it said them (`space_album_folder_errors.dart`). */
internal fun folderText(result: CollectionResult, otherwise: StringKey, strings: Strings): String = when (folderProblem(result.error)) {
  FolderProblem.TooDeep -> strings.get(S.space_album_folder_depth_exceeded)
  FolderProblem.TooMany -> strings.get(S.space_album_folder_limit_reached)
  FolderProblem.NameTaken -> strings.get(S.space_album_folder_name_taken)
  null -> strings.get(otherwise)
}

private sealed interface Asked {
  data object NewFolder : Asked
  data object NewAlbum : Asked
  data object Link : Asked
  data class Rename(val folder: String) : Asked
  data class DeleteFolder(val folder: String) : Asked
  data class Unlink(val album: String) : Asked
  data class Move(val folder: String?, val album: String?) : Asked
}

/**
 * The albums of a space, at the top or in [folder]. A folder opens a page like this one, so back goes up a level
 * (`space_albums_duplicate_guard.dart`). Synced: it is there without the server. [search]: the dock's Search, which looks for albums here
 * and in every folder.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SpaceAlbumsPage(model: SpaceModel, folder: RemoteId?, collections: CollectionsPort, settings: AppSettingsPort, pictures: CollectionPictures, hooks: CollectionHooks, search: ListSearch? = null, onBack: () -> Unit) {
  val state by model.state.collectAsStateWithLifecycle()
  val chosen by settings.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val list = SearchedList.SpaceAlbums("${model.space}", folder?.toString())
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == list }?.query?.text
  val room = dockedListRoom(searched != null)
  val query = searched.orEmpty()
  var asked by remember { mutableStateOf<Asked?>(null) }
  fun say(text: String) {
    scope.launch { messages.showSnackbar(text) }
  }
  fun run(change: CollectionChange, failed: StringKey, done: String? = null, then: (CollectionResult) -> Unit = {}): Deferred<CollectionResult> {
    val result = model.change(change)
    scope.launch {
      val made = result.await()
      if (made.isSuccess) {
        done?.let(::say)
        then(made)
      } else say(folderText(made, failed, strings))
    }
    return result
  }
  val folders = remember(state.albums) { SpaceFolders(state.albums.folders, state.albums.albums) }
  val here = folder?.let { folders[it] }
  val writer = state.access(SpaceOperation.CreateAlbum)
  val foldersAllowed = state.access(SpaceOperation.CreateFolder)
  val title = here?.name ?: tr(S.space_albums_page_title)
  CollectionPage(
    title, onBack, messages = messages, line = state.space?.name, room = room,
    actions = {
      if (foldersAllowed == CollectionAccess.Allowed) BarIcon(CollectionIcons.Folder, tr(S.space_album_folder_new), "new-folder") { asked = Asked.NewFolder }
      if (writer == CollectionAccess.Allowed) BarIcon(CollectionIcons.Add, tr(S.space_album_new), "new-album") { asked = Asked.NewAlbum }
      if (state.access(SpaceOperation.LinkAlbum) == CollectionAccess.Allowed) BarIcon(CollectionIcons.Link, tr(S.link), "link-albums") { asked = Asked.Link }
    },
  ) {
    val contents = folders.contents(folder)
    val albums = sortSpaceAlbums(contents.albums, "", chosen.spaceAlbumSort, chosen.spaceAlbumSortReverse)
    val hits = folders.search(query)
    when {
      state.space == null && !state.isRead -> SkeletonRows(120.dp)
      folder != null && here == null -> Note(CollectionIcons.Folder, tr(S.space_album_folder_empty), null, "folder-gone")
      else -> LazyVerticalGrid(
        GridCells.Adaptive(160.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)), Modifier.fillMaxSize().testTag("space-albums"),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = bottomRoom() + room),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
      ) {
        item("controls", span = { GridItemSpan(maxLineSpan) }) {
          Row(Modifier.fillMaxWidth(), Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            SortMenu(chosen.spaceAlbumSort, chosen.spaceAlbumSortReverse) { mode ->
              settings.change { if (it.spaceAlbumSort == mode) it.copy(spaceAlbumSortReverse = !it.spaceAlbumSortReverse) else it.copy(spaceAlbumSort = mode, spaceAlbumSortReverse = false) }
            }
          }
        }
        if (query.isNotBlank()) {
          if (hits.isEmpty()) item("none", span = { GridItemSpan(maxLineSpan) }) {
            Text(tr(S.space_albums_no_match, "query" to query.trim()), Modifier.padding(24.dp).testTag("space-albums-none"), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          items(hits, { "hit:${it.album.id}" }) { hit ->
            AlbumCard(
              hit.album, hit.path.joinToString(" › ").ifEmpty { null }, pictures, state, model, ::say, { hooks.open(Route.SpaceAlbum(model.space, hit.album.id)) },
              { hooks.open(Route.NewLink(LinkSource.Album(hit.album.id, model.space))) },
            ) { asked = it }
          }
        } else {
          if (contents.folders.isEmpty() && albums.isEmpty()) item("empty", span = { GridItemSpan(maxLineSpan) }) {
            Note(
              CollectionIcons.Folder, tr(if (folder == null) S.space_albums_empty else S.space_album_folder_empty), null, "space-albums-empty",
              Modifier.heightIn(min = 320.dp),
              action = if (folder == null && state.access(SpaceOperation.LinkAlbum) == CollectionAccess.Allowed) tr(S.space_albums_empty_editor_cta) else null,
              actionTag = "empty-link", onAction = { asked = Asked.Link },
            )
          }
          items(contents.folders.sortedBy { it.name.lowercase() }, { "folder:${it.id}" }) { one ->
            FolderCard(one, folders.summary(one.id).albums, folders.summary(one.id).previews.firstOrNull()?.cover?.ref?.remote, pictures, state, {
              hooks.open(Route.SpaceAlbums(model.space, one.id))
            }) { asked = it }
          }
          items(albums, { "album:${it.id}" }) { album ->
            AlbumCard(
              album, null, pictures, state, model, ::say, { hooks.open(Route.SpaceAlbum(model.space, album.id)) },
              { hooks.open(Route.NewLink(LinkSource.Album(album.id, model.space))) },
            ) { asked = it }
          }
        }
      }
    }
  }

  when (val now = asked) {
    Asked.NewFolder -> NameDialog(tr(S.space_album_folder_new), tr(S.create), nameLabel = tr(S.space_album_folder_name_label), onSave = { name, _ ->
      val made = model.change(CollectionChange.CreateFolder(model.space, name, folder)).await()
      if (made.isSuccess) {
        asked = null
        null
      } else folderText(made, S.space_album_folder_error_create, strings)
    }, onDismiss = { asked = null })
    Asked.NewAlbum -> NameDialog(tr(S.space_album_new), tr(S.create), onSave = { name, _ ->
      val made = model.change(CollectionChange.CreateSpaceAlbum(model.space, name, folder)).await()
      when {
        made.isSuccess -> {
          asked = null
          made.created?.let { hooks.open(Route.SpaceAlbum(model.space, it)) }
          null
        }
        made.created != null -> strings.get(S.space_album_error_link_after_create)
        else -> strings.get(S.space_album_error_create)
      }
    }, onDismiss = { asked = null })
    Asked.Link -> LinkAlbums(collections, state.albums.albums.mapTo(HashSet()) { it.id }, pictures, { asked = null }) { ids ->
      asked = null
      run(CollectionChange.LinkAlbums(model.space, ids, folder), S.spaces_linked_albums_error_link, strings.get(S.space_album_linked_success, "count" to ids.size))
    }
    is Asked.Rename -> folders[RemoteId.parse(now.folder)!!]?.let { one ->
      NameDialog(tr(S.space_album_folder_rename), tr(S.save), one.name, nameLabel = tr(S.space_album_folder_name_label), onSave = { name, _ ->
        val made = model.change(CollectionChange.RenameFolder(model.space, one.id, name)).await()
        if (made.isSuccess) {
          asked = null
          null
        } else folderText(made, S.space_album_folder_error_rename, strings)
      }, onDismiss = { asked = null })
    }
    is Asked.DeleteFolder -> folders[RemoteId.parse(now.folder)!!]?.let { one ->
      Confirm(tr(S.space_album_folder_delete), tr(S.space_album_folder_delete_confirm, "name" to one.name), tr(S.delete), {
        asked = null
        run(CollectionChange.DeleteFolder(model.space, one.id), S.space_album_folder_error_delete)
      }, { asked = null }, danger = true)
    }
    is Asked.Unlink -> Confirm(tr(S.space_album_unlink_title), tr(S.space_album_unlink_confirmation), tr(S.space_album_unlink_action), {
      asked = null
      run(CollectionChange.UnlinkAlbum(model.space, RemoteId.parse(now.album)!!), S.spaces_linked_albums_error_unlink, strings.get(S.space_album_unlinked_success))
    }, { asked = null }, danger = true)
    is Asked.Move -> MoveDialog(folders, now.folder?.let(RemoteId::parse), { asked = null }) { to ->
      asked = null
      val change = now.album?.let { CollectionChange.MoveSpaceAlbum(model.space, RemoteId.parse(it)!!, to) }
        ?: CollectionChange.MoveFolder(model.space, RemoteId.parse(now.folder!!)!!, to)
      run(change, S.space_album_folder_error_move)
    }
    null -> Unit
  }
}

@Composable
private fun SortMenu(mode: SpaceAlbumSortMode, reverse: Boolean, onChoose: (SpaceAlbumSortMode) -> Unit) = ChoiceButton(
  CollectionIcons.Sort, tr(S.sort_albums_by), "space-albums-sort", mode, SpaceAlbumSortMode.entries, { spaceAlbumSortLabel(it) }, onChoose,
  // Choosing it again turns it round.
  chosenWords = { "${spaceAlbumSortLabel(it)} ${if (reverse) "↑" else "↓"}" },
)

@Composable
private fun spaceAlbumSortLabel(mode: SpaceAlbumSortMode) = when (mode) {
  SpaceAlbumSortMode.Name -> tr(S.sort_title)
  SpaceAlbumSortMode.PhotoCount -> tr(S.sort_items)
  SpaceAlbumSortMode.RecentlyUpdated -> tr(S.sort_modified)
  SpaceAlbumSortMode.DateCreated -> tr(S.sort_created)
  SpaceAlbumSortMode.MostRecentPhoto -> tr(S.sort_recent)
  SpaceAlbumSortMode.OldestPhoto -> tr(S.sort_oldest)
  SpaceAlbumSortMode.RecentlyLinked -> tr(S.sort_recently_linked)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderCard(folder: SpaceFolder, count: Int, cover: RemoteId?, pictures: CollectionPictures, state: SpaceState, onOpen: () -> Unit, onAsk: (Asked) -> Unit) {
  val edit = state.access(SpaceOperation.EditFolder) == CollectionAccess.Allowed
  val labels = listOf(tr(S.space_album_folder_rename), tr(S.space_album_folder_move), tr(S.space_album_folder_delete))
  var menu by remember { mutableStateOf(false) }
  Column(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).testTag("folder:${folder.id}")
      .combinedClickable(role = Role.Button, onClick = onOpen, onLongClick = if (edit) ({ menu = true }) else null)
      .semantics(mergeDescendants = true) {
        if (edit) customActions = listOf(
          CustomAccessibilityAction(labels[0]) { onAsk(Asked.Rename(folder.id.toString())); true },
          CustomAccessibilityAction(labels[1]) { onAsk(Asked.Move(folder.id.toString(), null)); true },
          CustomAccessibilityAction(labels[2]) { onAsk(Asked.DeleteFolder(folder.id.toString())); true },
        )
      },
  ) {
    Box {
      Thumbnail(cover, pictures, MaterialTheme.shapes.medium, Modifier.fillMaxWidth().aspectRatio(1f))
      Icon(CollectionIcons.Folder, null, Modifier.align(Alignment.TopStart).padding(10.dp), tint = OnPhoto.content)
      DropdownMenu(menu, { menu = false }, ResourceIds) {
        MenuEntry(labels[0], CollectionIcons.Edit, "folder-rename") { menu = false; onAsk(Asked.Rename(folder.id.toString())) }
        MenuEntry(labels[1], CollectionIcons.Folder, "folder-move") { menu = false; onAsk(Asked.Move(folder.id.toString(), null)) }
        HorizontalDivider()
        DangerEntry(labels[2], CollectionIcons.Delete, "folder-delete") { menu = false; onAsk(Asked.DeleteFolder(folder.id.toString())) }
      }
    }
    Text(folder.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(tr(S.space_album_folder_albums_count, "count" to count), Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumCard(
  album: SpaceAlbum, path: String?, pictures: CollectionPictures, state: SpaceState, model: SpaceModel, say: (String) -> Unit, onOpen: () -> Unit,
  onShareLink: () -> Unit, onAsk: (Asked) -> Unit,
) {
  val scope = rememberCoroutineScope()
  var menu by remember { mutableStateOf(false) }
  val hidden = album.isHiddenFromMyTimeline || !album.showsInSpace
  Column(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).testTag("space-album:${album.id}")
      .combinedClickable(role = Role.Button, onClick = onOpen, onLongClick = { menu = true }).semantics(mergeDescendants = true) { },
  ) {
    Box {
      Thumbnail(album.cover?.ref?.remote, pictures, MaterialTheme.shapes.medium, Modifier.fillMaxWidth().aspectRatio(1f))
      if (hidden) Icon(Icons.Hide, tr(S.space_albums_hidden), Modifier.align(Alignment.TopEnd).padding(10.dp).size(20.dp), tint = OnPhoto.content)
      DropdownMenu(menu, { menu = false }, ResourceIds) {
        SpaceAlbumEntries(album, state, model, say, scope, { menu = false }, { onAsk(Asked.Unlink(album.id.toString())) }, { onAsk(Asked.Move(null, album.id.toString())) }, onShareLink)
      }
    }
    Text(album.name, Modifier.padding(start = 4.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val line = tr(S.space_album_photo_count, "count" to album.photos) + if (hidden) " · " + tr(S.space_albums_hidden) else ""
    Text(line, Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    if (path != null) Text(path, Modifier.padding(start = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
  }
}

/** What can be done to an album of a space: as a member, hide it from one's own timeline; as an editor, the rest. */
@Composable
internal fun SpaceAlbumEntries(
  album: SpaceAlbum, state: SpaceState, model: SpaceModel, say: (String) -> Unit, scope: kotlinx.coroutines.CoroutineScope, close: () -> Unit, onUnlink: () -> Unit,
  onMove: (() -> Unit)?,
  onShareLink: () -> Unit,
) {
  val strings = LocalStrings.current
  // #1387: a space Owner or Editor shares the album as the space shows it (#1018), as on the web.
  MenuEntry(tr(S.create_shared_link), CollectionIcons.Link, "album-share-link", state.access(SpaceOperation.ShareLink)) { close(); onShareLink() }
  MenuEntry(
    tr(if (album.showsInSpace) S.space_albums_hide_from_space_photos else S.spaces_linked_albums_show_in_timeline), Icons.Hide, "album-in-space",
    state.access(SpaceOperation.ShowAlbumInSpace),
  ) {
    close()
    scope.launch { model.change(CollectionChange.ShowAlbumInSpace(model.space, album.id, !album.showsInSpace)).await() }
  }
  MenuEntry(
    tr(if (album.isHiddenFromMyTimeline) S.space_albums_show_in_my_timeline else S.space_albums_hide_from_my_timeline), Icons.Hide, "album-my-timeline",
    state.access(SpaceOperation.HideAlbumFromMyTimeline),
  ) {
    close()
    scope.launch {
      val hide = !album.isHiddenFromMyTimeline
      val done = model.change(CollectionChange.HideAlbumFromMyTimeline(model.space, album.id, hide)).await()
      say(strings.get(if (!done.isSuccess) S.space_album_timeline_update_failed else if (hide) S.space_album_timeline_hidden else S.space_album_timeline_shown))
    }
  }
  if (onMove != null) MenuEntry(tr(S.space_album_folder_move), CollectionIcons.Folder, "album-move", state.access(SpaceOperation.MoveAlbum)) { close(); onMove() }
  val unlink = state.access(SpaceOperation.UnlinkAlbum, album)
  if (unlink != CollectionAccess.Hidden) HorizontalDivider()
  DangerEntry(tr(S.space_album_unlink_from_space), CollectionIcons.Link, "album-unlink", unlink) { close(); onUnlink() }
}

/** Where to: the space itself or one of its folders, but never into what is moved. */
@Composable
private fun MoveDialog(folders: SpaceFolders, moving: RemoteId?, onDismiss: () -> Unit, onChoose: (RemoteId?) -> Unit) {
  val places = listOf(Destination(null, tr(S.space_album_folder_root))) +
    folders.destinations(moving).map { one -> Destination(one.id, folders.path(one.id).joinToString(" › ") { it.name }) }
  ChoiceSheet(
    tr(S.space_album_folder_move), places, Destination::name, { onChoose(it.folder) }, onDismiss, Modifier.testTag("move-to"),
    tag = { "move:${it.folder ?: "root"}" }, icon = { CollectionIcons.Folder },
  )
}

/** A folder to move into; null: the space itself. */
private data class Destination(val folder: RemoteId?, val name: String)

/** The viewer's albums that can be linked, chosen together (`space_link_album.page.dart`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LinkAlbums(collections: CollectionsPort, linked: Set<RemoteId>, pictures: CollectionPictures, onDismiss: () -> Unit, onLink: (List<RemoteId>) -> Unit) {
  val albums by produceState(emptyList<Album>(), collections) { collections.albums.collect { value = it } }
  var query by rememberSaveable { mutableStateOf("") }
  val chosen = remember { mutableStateListOf<RemoteId>() }
  // The fuzzy matcher, as typing's, in the picker's order.
  val candidates = remember(albums, linked, query) { ListMatch.kept(albumsToLink(albums, linked).sortedBy { it.name.lowercase() }, query) { listOf(it.name) } }
  Sheet(tr(S.space_link_album_page_title), onDismiss, Modifier.testTag("link-albums-picker"), rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    OutlinedTextField(
      query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text(tr(S.search_albums)) }, leadingIcon = { Icon(Icons.Search, null) },
      shape = CircleShape,
    )
    if (candidates.isEmpty()) Text(tr(S.spaces_linked_albums_no_albums), Modifier.testTag("no-albums-to-link"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Group {
      LazyColumn(Modifier.heightIn(max = 360.dp)) {
        listItems(candidates, { it.id.toString() }) { album ->
          val on = album.id in chosen
          Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("link:${album.id}")
              .toggleable(on, role = Role.Checkbox) { if (on) chosen -= album.id else chosen += album.id }.padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
          ) {
            Thumbnail(album.cover?.ref?.remote, pictures, MaterialTheme.shapes.small, Modifier.size(40.dp))
            Text(album.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            androidx.compose.material3.Checkbox(on, null)
          }
        }
      }
    }
    Column {
      MainButton(
        if (chosen.isEmpty()) tr(S.link) else tr(S.space_link_album_confirm_count, "count" to chosen.size), { onLink(chosen.toList()) }, Modifier.testTag("confirm"),
        enabled = chosen.isNotEmpty(),
      )
      QuietButton(tr(S.cancel), "other", Modifier.fillMaxWidth(), onClick = onDismiss)
    }
  }
}
