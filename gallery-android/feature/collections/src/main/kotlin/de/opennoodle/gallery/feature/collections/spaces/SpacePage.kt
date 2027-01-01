package de.opennoodle.gallery.feature.collections.spaces

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.api.SpaceRemovalMessage
import de.opennoodle.gallery.core.api.message
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.collections.BarButton
import de.opennoodle.gallery.feature.collections.BarIcon
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPage
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.DangerEntry
import de.opennoodle.gallery.feature.collections.MenuEntry
import de.opennoodle.gallery.feature.collections.Note
import de.opennoodle.gallery.feature.collections.CoverFaces
import de.opennoodle.gallery.feature.collections.CoverLine
import de.opennoodle.gallery.feature.collections.CoverName
import de.opennoodle.gallery.feature.collections.CoverPicker
import de.opennoodle.gallery.feature.collections.PageCover
import de.opennoodle.gallery.feature.collections.PagePhotos
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.collections.coverRing
import de.opennoodle.gallery.feature.collections.coverShade
import de.opennoodle.gallery.feature.collections.shadeOf
import de.opennoodle.gallery.ui.design.components.avatarColor
import de.opennoodle.gallery.feature.collections.PhotosPage
import de.opennoodle.gallery.feature.collections.shownCount
import de.opennoodle.gallery.feature.collections.ResourceIds
import de.opennoodle.gallery.feature.collections.SelectionBar
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.pick.AddToSheet
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlinx.coroutines.launch

/** What a removal from a space has to say (`space_removal.dart`). */
fun removalText(message: SpaceRemovalMessage, strings: Strings): String = when (message) {
  is SpaceRemovalMessage.Removed -> strings.get(S.assets_removed_count, "count" to message.count)
  is SpaceRemovalMessage.KeptByAlbums -> strings.get(S.remove_from_space_album_blocked, "count" to message.count, "albums" to message.albums.joinToString())
  is SpaceRemovalMessage.KeptByLibrary -> strings.get(S.remove_from_space_library_blocked, "count" to message.count)
  SpaceRemovalMessage.Kept -> strings.get(S.no_assets_removed_from_space)
}

/** A space: its photos, who is in it, its albums, and what each role may do. Opens without the server. */
@Composable
fun SpacePage(model: SpaceModel, collections: CollectionsPort, grid: PhotoGrid, pictures: CollectionPictures, hooks: CollectionHooks, onBack: () -> Unit) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  var menu by rememberSaveable { mutableStateOf(false) }
  var dialog by rememberSaveable { mutableStateOf<SpaceDialog?>(null) }
  var adding by rememberSaveable { mutableStateOf(false) }
  var choosingCover by rememberSaveable { mutableStateOf(false) }
  var editingRule by remember(model, state.context.viewer) { mutableStateOf(false) }
  val rules = hooks.personRules?.takeIf { Capability.SpacePersonAutoAdd in state.context.capabilities }
  LaunchedEffect(model) { model.visit() }
  fun say(text: String) {
    scope.launch { messages.showSnackbar(text) }
  }
  val space = state.space
  if (state.isRead && space == null) {
    CollectionPage(tr(S.spaces_space), onBack) { Note(CollectionIcons.Group, tr(S.spaces_space_gone), null, "space-gone") }
    return
  }
  fun access(operation: SpaceOperation) = state.access(operation)
  val photos by model.photos.state.collectAsStateWithLifecycle()
  if (choosingCover && space != null) {
    CoverPicker(model.photos, grid, { choosingCover = false }) { asset ->
      choosingCover = false
      scope.launch { say(strings.get(if (model.cover(asset).await().isSuccess) S.space_cover_updated else S.errors_unable_to_update_space_cover)) }
    }
    return
  }
  // The cover stands at once with what the list had, and counts the space's own photos once they came.
  val shownSpace = space ?: model.known
  val count = shownCount(photos, shownSpace?.photos)
  PhotosPage(
    shownSpace?.name.orEmpty(), model.photos, grid, onBack, messages,
    docked = true,
    canSelect = space != null && !state.context.policy.readOnly,
    onOpen = space?.let { shown -> hooks.openSpacePhoto?.let { open -> { id: RemoteId -> open(id, shown.id) } } } ?: hooks.openPhoto?.let { open -> { id: RemoteId -> open(id, null) } },
    actions = { headerShown ->
      if (space == null) return@PhotosPage
      // The space's people: on the bar while the header is on screen, in the menu otherwise, never in both.
      val people = if (hooks.canOpen(Route.SpacePeople(space.id))) access(SpaceOperation.ViewPeople) else CollectionAccess.Hidden
      val openPeople = { hooks.open(Route.SpacePeople(space.id)) }
      // It fades where it stands, as long as the cover's own fade, and the name takes its room meanwhile: the buttons after it stay put.
      val policy = LocalMotionPolicy.current
      AnimatedVisibility(
        headerShown && people != CollectionAccess.Hidden,
        enter = fadeIn(policy.fade(Duration.Base)) + expandHorizontally(policy.movement(Duration.Base), Alignment.End, clip = false),
        exit = fadeOut(policy.fade(Duration.Base)) + shrinkHorizontally(policy.movement(Duration.Base), Alignment.End, clip = false),
      ) { BarIcon(Icons.Person, tr(S.people), "space-view-people", people == CollectionAccess.Allowed, openPeople) }
      if (state.context.isOnline) hooks.search?.let { search -> BarIcon(Icons.Search, tr(S.search), "space-search") { search(null, space.id, space.name) } }
      val add = access(SpaceOperation.AddPhotos)
      if (add != CollectionAccess.Hidden) BarIcon(CollectionIcons.AddPhoto, tr(S.add_photos), "space-add", add == CollectionAccess.Allowed) {
        hooks.open(Route.AddPhotos(space = space.id))
      }
      Box {
        BarIcon(CollectionIcons.More, tr(S.options), "space-menu") { menu = true }
        DropdownMenu(menu, { menu = false }, ResourceIds) {
          fun pick(then: () -> Unit) = { menu = false; then() }
          MenuEntry(tr(S.spaces_your_preferences), Icons.Tune, "menu-preferences", access(SpaceOperation.SetPreferences), pick { hooks.open(Route.SpacePreferences(space.id)) })
          if (rules != null) MenuEntry(tr(S.space_auto_add), Icons.Person, "menu-person-rule", add, pick { editingRule = true })
          MenuEntry(tr(S.members), CollectionIcons.Group, "menu-members", access(SpaceOperation.ViewMembers), pick { hooks.open(Route.SpaceMembers(space.id)) })
          if (!headerShown) MenuEntry(tr(S.people), Icons.Person, "menu-people", people, pick(openPeople))
          MenuEntry(tr(S.space_albums_page_title), CollectionIcons.Folder, "menu-albums", access(SpaceOperation.ViewAlbums), pick { hooks.open(Route.SpaceAlbums(space.id)) })
          MenuEntry(tr(S.spaces_edit), CollectionIcons.Edit, "menu-edit", access(SpaceOperation.Edit), pick { dialog = SpaceDialog.Edit })
          // One of its photos: there are some to choose from.
          if (photos is PagePhotos.Shown) MenuEntry(tr(S.change_cover_photo), CollectionIcons.Cover, "menu-cover", access(SpaceOperation.SetCover), pick { choosingCover = true })
          // What removes comes last, in red.
          if (access(SpaceOperation.Leave) != CollectionAccess.Hidden || access(SpaceOperation.Delete) != CollectionAccess.Hidden) HorizontalDivider()
          DangerEntry(tr(S.spaces_leave), CollectionIcons.Leave, "menu-leave", access(SpaceOperation.Leave), pick { dialog = SpaceDialog.Leave })
          DangerEntry(tr(S.spaces_delete), CollectionIcons.Delete, "menu-delete", access(SpaceOperation.Delete), pick { dialog = SpaceDialog.Delete })
        }
      }
    },
    bar = if (space == null) null else SelectionBar { selected, selection ->
      val remote = selected.facts.mapNotNull { it.ref.remote }
      BarButton(CollectionIcons.Add, tr(S.add_to), "bar-add-to") { adding = true }
      val link = access(SpaceOperation.ShareLink)
      if (hooks.linkPhotos != null && remote.isNotEmpty() && link != CollectionAccess.Hidden) {
        BarButton(CollectionIcons.Link, tr(S.share_link), "bar-link", link == CollectionAccess.Allowed) { hooks.linkPhotos.invoke(selected.facts, space.id) }
      }
      val remove = access(SpaceOperation.RemovePhotos)
      if (remote.isNotEmpty() && remove != CollectionAccess.Hidden) BarButton(CollectionIcons.Remove, tr(S.remove_from_space), "bar-remove", remove == CollectionAccess.Allowed, danger = true) {
        scope.launch {
          selection.leaves(remote)
          model.remove(remote).fold(
            { done ->
              selection.settled(done.removed)
              say(removalText(done.message, strings))
            },
            {
              selection.settled(emptyList())
              say(strings.get(S.errors_error_removing_assets_from_space))
            },
          )
        }
      }
      if (adding) AddToSheet(
        selected.facts, collections, state.context, hooks.spacePick(), pictures,
        onAdded = { added ->
          adding = false
          if (added.clear) selection.clear() else selection.settled(added.done)
          say(added.text)
          added.opened?.let { hooks.open(Route.Album(it)) }
        },
        onDismiss = { adding = false },
        except = space.id,
      )
    },
    empty = {
      if (space != null) {
        if (state.isFirstSync) SyncBanner()
        else {
          val add = access(SpaceOperation.AddPhotos)
          Note(
            CollectionIcons.AddPhoto, tr(S.space_album_empty_title), null, "space-empty", action = if (add != CollectionAccess.Hidden) tr(S.add_photos) else null,
            actionTag = "empty-add", onAction = { hooks.open(Route.AddPhotos(space = space.id)) }, actionEnabled = add == CollectionAccess.Allowed,
          )
        }
      }
    },
    cover = shownSpace?.takeIf { count > 0 }?.let { shown ->
      val ground = shown.color?.let(::avatarColor) ?: MaterialTheme.colorScheme.primaryContainer
      // The chosen one, or else the newest photo, which the Spaces list shows first (iOS `Space.cover`).
      val photo = shown.cover ?: shown.recent.firstOrNull { it.ref.remote != null }
      PageCover(
        photo?.ref?.remote, if (photo != null) coverShade(photo) else shadeOf(ground), ground, pictures,
        lane = { Under(shown, state, pictures, hooks) },
      ) { Words(shown, count, state, pictures, hooks) }
    },
  ) {
    if (space != null) Header(space, state, pictures, hooks)
  }

  if (space != null && editingRule && rules != null && access(SpaceOperation.AddPhotos) == CollectionAccess.Allowed) {
    PersonRuleSheet(space, rules, pictures, Capability.FacialRecognition in state.context.capabilities, hooks.onPersonRuleChanged) {
      editingRule = false
    }
  }
  if (space != null) when (dialog) {
    SpaceDialog.Edit -> SpaceEditDialog(space, { name, description, color ->
      val done = model.edit(name, description, color).await()
      if (done.isSuccess) {
        dialog = null
        say(strings.get(S.spaces_edit_success))
        null
      } else strings.get(S.errors_unable_to_update_space)
    }) { dialog = null }
    SpaceDialog.Delete -> Confirm(tr(S.spaces_delete), tr(S.spaces_delete_confirmation, "name" to space.name), tr(S.delete), {
      dialog = null
      scope.launch {
        if (model.delete().await().isSuccess) onBack() else say(strings.get(S.spaces_delete_failed))
      }
    }, { dialog = null }, danger = true)
    SpaceDialog.Leave -> Confirm(tr(S.spaces_leave), tr(S.spaces_leave_this_space_confirmation), tr(S.leave), {
      dialog = null
      scope.launch { if (model.leave().await().isSuccess) onBack() else say(strings.get(S.scaffold_body_error_occurred)) }
    }, { dialog = null }, danger = true)
    null -> Unit
  }
}

enum class SpaceDialog { Edit, Delete, Leave }

/** The first sync of a space can take a while; until then it is not empty (`sync_status_banner.dart`). */
@Composable
internal fun SyncBanner() {
  Row(
    Modifier.fillMaxWidth().padding(16.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.secondaryContainer)
      .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp).testTag("sync-banner").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
  ) {
    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    Text(tr(S.space_sync_banner_first_load), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
  }
}

/** What the space is, in white on its cover (`SpacePage.swift` `words`). */
@Composable
private fun Words(space: Space, count: Int, state: SpaceState, pictures: CollectionPictures, hooks: CollectionHooks) {
  Column(Modifier.testTag("space-header"), Arrangement.spacedBy(3.dp)) {
    CoverName(space.name)
    CoverLine(tr(S.space_album_photo_count, "count" to count) + " · " + tr(S.group_member_count, "count" to space.members.size))
    space.description?.takeIf { it.isNotBlank() }?.let { CoverLine(it, Modifier.testTag("space-description"), strength = .75f, lines = 2) }
    if (!space.showsInTimeline) CoverLine(tr(S.space_albums_hidden_from_timeline), strength = .8f)
    val members = state.access(SpaceOperation.ViewMembers) != CollectionAccess.Hidden
    CoverFaces(
      {
        for (member in space.members.take(6)) {
          UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 30.dp, Modifier.clip(CircleShape).coverRing())
        }
        if (space.members.size > 6) Text("+${space.members.size - 6}", Modifier.padding(start = 14.dp), style = MaterialTheme.typography.labelLarge)
      },
      Modifier.padding(top = 8.dp).clip(CircleShape).heightIn(min = 48.dp).testTag("space-people")
        .then(if (members) Modifier.clickable(role = Role.Button, onClickLabel = tr(S.members)) { hooks.open(Route.SpaceMembers(space.id)) } else Modifier)
        .semantics(mergeDescendants = true) { contentDescription = space.members.joinToString { it.user.name } },
    )
  }
}

/** Under the cover, above the photos: the first sync, and the albums. */
@Composable
private fun Under(space: Space, state: SpaceState, pictures: CollectionPictures, hooks: CollectionHooks) {
  Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp), Arrangement.spacedBy(6.dp)) {
    if (state.isFirstSync) SyncBanner()
    if (state.access(SpaceOperation.ViewAlbums) != CollectionAccess.Hidden) AlbumsShelf(space, state, pictures, hooks)
  }
}

@Composable
private fun Header(space: Space, state: SpaceState, pictures: CollectionPictures, hooks: CollectionHooks) {
  Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp).testTag("space-header"), Arrangement.spacedBy(6.dp)) {
    Column(Modifier.padding(horizontal = 18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(space.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
      val line = tr(S.space_album_photo_count, "count" to space.photos) + " · " + tr(S.group_member_count, "count" to space.members.size)
      Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      space.description?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.padding(top = 2.dp).testTag("space-description"), style = MaterialTheme.typography.bodyLarge) }
      if (!space.showsInTimeline) Text(tr(S.space_albums_hidden_from_timeline), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      val members = state.access(SpaceOperation.ViewMembers) != CollectionAccess.Hidden
      Row(
        Modifier.padding(top = 6.dp).clip(CircleShape).heightIn(min = 48.dp).testTag("space-people")
          .then(if (members) Modifier.clickable(role = Role.Button, onClickLabel = tr(S.members)) { hooks.open(Route.SpaceMembers(space.id)) } else Modifier)
          .semantics(mergeDescendants = true) { },
        Arrangement.spacedBy((-8).dp), Alignment.CenterVertically,
      ) {
        for (member in space.members.take(6)) {
          UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 36.dp, Modifier.clip(CircleShape))
        }
        Text(space.members.joinToString { it.user.name }, Modifier.padding(start = 18.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    if (state.access(SpaceOperation.ViewAlbums) != CollectionAccess.Hidden) AlbumsShelf(space, state, pictures, hooks)
  }
}

/** The albums of a space, a few of them, and the way to all (`space_albums_shelf.widget.dart`). A viewer of a space without any sees none. */
@Composable
private fun AlbumsShelf(space: Space, state: SpaceState, pictures: CollectionPictures, hooks: CollectionHooks) {
  val albums = state.albums.albums.sortedByDescending { it.linkedAt }
  val canLink = state.access(SpaceOperation.LinkAlbum) != CollectionAccess.Hidden
  if (albums.isEmpty() && !canLink) return
  Column(Modifier.fillMaxWidth().testTag("albums-shelf")) {
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(tr(S.space_albums_shelf_title, "count" to albums.size), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
      QuietButton(tr(S.space_albums_see_all), "albums-see-all") { hooks.open(Route.SpaceAlbums(space.id)) }
    }
    if (albums.isEmpty()) {
      SecondButton(tr(S.space_albums_empty_editor_cta), { hooks.open(Route.SpaceAlbums(space.id)) }, Modifier.padding(horizontal = 18.dp).testTag("albums-cta"), fill = false)
    } else LazyRow(contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      items(albums.take(SHELF), { it.id.toString() }) { album -> ShelfTile(album, pictures) { hooks.open(Route.SpaceAlbum(space.id, album.id)) } }
    }
  }
}

@Composable
private fun ShelfTile(album: SpaceAlbum, pictures: CollectionPictures, onOpen: () -> Unit) {
  Column(
    Modifier.width(120.dp).clip(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onOpen).testTag("shelf-album:${album.id}").semantics(mergeDescendants = true) { },
  ) {
    Box {
      Thumbnail(album.cover?.ref?.remote, pictures, MaterialTheme.shapes.medium, Modifier.size(120.dp))
      if (album.isHiddenFromMyTimeline || !album.showsInSpace) {
        Icon(Icons.Hide, tr(S.space_albums_hidden), Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp), tint = OnPhoto.content)
      }
    }
    Text(album.name, Modifier.padding(start = 4.dp, top = 6.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

private const val SHELF = 12
