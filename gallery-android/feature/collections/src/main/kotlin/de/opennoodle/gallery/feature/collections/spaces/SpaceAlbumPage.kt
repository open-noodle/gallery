package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.collections.BarButton
import de.opennoodle.gallery.feature.collections.BarIcon
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.collections.PhotosPage
import de.opennoodle.gallery.feature.collections.ResourceIds
import de.opennoodle.gallery.feature.collections.ScopePhotos
import de.opennoodle.gallery.feature.collections.SelectionBar
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.pick.AddToSheet
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The photos of an album as a space shows them. */
fun spaceAlbumPhotos(scope: CoroutineScope, timelines: TimelinePort, space: RemoteId, album: RemoteId, account: () -> AccountKey? = { null }, files: SelectionFiles? = null) =
  ScopePhotos(scope, timelines, TimelineScope.SpaceAlbum(space, album), account, files)

/** An album of a space, which may be no album of the viewer's (`space_album_detail.page.dart`). */
@Composable
fun SpaceAlbumPage(
  model: SpaceModel, album: RemoteId, photos: ScopePhotos, collections: CollectionsPort, mutations: AssetMutationsPort, grid: PhotoGrid, pictures: CollectionPictures,
  hooks: CollectionHooks, onBack: () -> Unit,
) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  var menu by rememberSaveable { mutableStateOf(false) }
  var unlinking by rememberSaveable { mutableStateOf(false) }
  var adding by rememberSaveable { mutableStateOf(false) }
  fun say(text: String) {
    scope.launch { messages.showSnackbar(text) }
  }
  val space = state.space
  val shown = state.albums.albums.firstOrNull { it.id == album }
  if (state.isRead && (space == null || shown == null && state.albums.albums.isNotEmpty())) {
    CollectionPage(tr(S.album), onBack) { Note(CollectionIcons.AddPhoto, tr(S.activity_album_gone), null, "album-gone") }
    return
  }
  val add = state.access(SpaceOperation.AddToAlbum, shown)
  PhotosPage(
    shown?.name.orEmpty(), photos, grid, onBack, messages,
    docked = true,
    canSelect = space != null && !state.context.policy.readOnly,
    onOpen = hooks.openPhoto?.let { open -> { id: RemoteId -> open(id, null) } },
    actions = {
      if (space == null || shown == null) return@PhotosPage
      if (state.context.isOnline) hooks.search?.let { search -> BarIcon(Icons.Search, tr(S.search), "album-search") { search(album, space.id, shown.name) } }
      if (add != CollectionAccess.Hidden) BarIcon(CollectionIcons.AddPhoto, tr(S.add_photos), "album-add", add == CollectionAccess.Allowed) {
        hooks.open(Route.AddPhotos(album = album, space = space.id))
      }
      Box {
        BarIcon(CollectionIcons.More, tr(S.options), "space-album-menu") { menu = true }
        DropdownMenu(menu, { menu = false }, ResourceIds) {
          SpaceAlbumEntries(shown, state, model, ::say, scope, { menu = false }, { unlinking = true }, null) {
            hooks.open(Route.NewLink(LinkSource.Album(album, space.id)))
          }
        }
      }
    },
    bar = if (space == null) null else SelectionBar { selected, selection ->
      val remote = selected.facts.mapNotNull { it.ref.remote }
      BarButton(CollectionIcons.Add, tr(S.add_to), "bar-add-to") { adding = true }
      val remove = state.access(SpaceOperation.RemoveFromAlbum, shown)
      if (remote.isNotEmpty() && remove != CollectionAccess.Hidden) BarButton(CollectionIcons.Remove, tr(S.remove_from_album), "bar-remove", remove == CollectionAccess.Allowed, danger = true) {
        scope.launch {
          selection.leaves(remote)
          val done = mutations.start(Mutation.RemoveFromAlbum(album, remote)).await()
          selection.settled(done.done)
          say(if (done.isSuccess) strings.get(S.remove_from_album_action_prompt, "count" to done.count) else strings.get(S.scaffold_body_error_occurred))
        }
      }
      if (adding) AddToSheet(
        selected.facts, collections, state.context, hooks.spacePick(), pictures,
        onAdded = { added ->
          adding = false
          if (added.clear) selection.clear() else selection.settled(added.done)
          say(added.text)
        },
        onDismiss = { adding = false },
      )
    },
    empty = {
      val writer = add != CollectionAccess.Hidden
      Note(
        CollectionIcons.AddPhoto, tr(S.space_album_empty_title), tr(if (writer) S.space_album_empty_subtitle else S.space_album_empty_subtitle_viewer), "space-album-empty",
        action = if (space != null && writer) tr(S.space_album_add_photos) else null, actionTag = "empty-add",
        onAction = { space?.let { hooks.open(Route.AddPhotos(album = album, space = it.id)) } }, actionEnabled = add == CollectionAccess.Allowed,
      )
    },
  ) {
    if (shown != null && space != null) Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 14.dp).testTag("space-album-header"), Arrangement.spacedBy(4.dp)) {
      Text(shown.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
      Text(
        tr(S.space_album_photo_count, "count" to shown.photos) + " · " + tr(S.space_album_in_space, "space" to space.name),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      shown.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    }
  }
  if (unlinking) Confirm(tr(S.space_album_unlink_title), tr(S.space_album_unlink_confirmation), tr(S.space_album_unlink_action), {
    unlinking = false
    scope.launch {
      val done = model.change(CollectionChange.UnlinkAlbum(model.space, album)).await()
      if (done.isSuccess) onBack() else say(strings.get(S.spaces_linked_albums_error_unlink))
    }
  }, { unlinking = false }, danger = true)
}
