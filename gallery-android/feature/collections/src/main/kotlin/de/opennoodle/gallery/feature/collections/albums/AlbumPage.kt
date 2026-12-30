package de.opennoodle.gallery.feature.collections.albums

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AlbumDetails
import de.opennoodle.gallery.core.api.AlbumMember
import de.opennoodle.gallery.core.api.AlbumOperation
import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.Tag
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.linkAccess
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.collections.BarButton
import de.opennoodle.gallery.feature.collections.BarIcon
import de.opennoodle.gallery.feature.collections.CollectionIcons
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
import de.opennoodle.gallery.feature.collections.PhotosPage
import de.opennoodle.gallery.feature.collections.shownCount
import de.opennoodle.gallery.feature.collections.PickRow
import de.opennoodle.gallery.feature.collections.ResourceIds
import de.opennoodle.gallery.feature.collections.SelectionBar
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.UserAvatar
import de.opennoodle.gallery.feature.collections.pick.AddToSheet
import de.opennoodle.gallery.feature.collections.pick.UserPicker
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.components.TagChip
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/** What pages of albums and spaces hand on to the rest of the app. */
@Stable
class CollectionHooks(
  val open: (Route) -> Unit,
  /** Null while photos do not open. The album is that of the page, for its likes and comments. */
  val openPhoto: ((RemoteId, RemoteId?) -> Unit)? = null,
  val spacePick: () -> SpacePick = { SpacePick.Default },
  /** Whether [Route] leads somewhere yet. */
  val canOpen: (Route) -> Boolean = { true },
  /** A link to the selected photos, of a space where there is one. Null where links cannot be made yet. */
  val linkPhotos: ((List<AssetFacts>, RemoteId?) -> Unit)? = null,
  /** Search among the page's photos: an album, a space, or an album of a space, with its name. */
  val search: ((album: RemoteId?, space: RemoteId?, name: String?) -> Unit)? = null,
  /** Plays the photos of a scope one after another. Null where there is no slideshow. */
  val slideshow: ((TimelineScope) -> Unit)? = null,
  /** A photo of a space's page, among the space's photos. Null where they open alone, through [openPhoto]. */
  val openSpacePhoto: ((RemoteId, space: RemoteId) -> Unit)? = null,
  /** The albums with a tag. */
  val openTag: ((Tag) -> Unit)? = null,
  /** The photos' tag picker: all of the viewer's tags, those that are on already, and what is done with what was picked. */
  val tagPicker: (@Composable (all: List<Tag>, on: Set<RemoteId>, onSave: (Set<RemoteId>, Set<String>) -> Unit, onDismiss: () -> Unit) -> Unit)? = null,
)

/** An album: its photos, and what its owner and members may do with it. */
@Composable
fun AlbumPage(model: AlbumModel, collections: CollectionsPort, grid: PhotoGrid, pictures: CollectionPictures, hooks: CollectionHooks, onBack: () -> Unit) {
  val state by model.state.collectAsStateWithLifecycle()
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  var menu by rememberSaveable { mutableStateOf(false) }
  var dialog by rememberSaveable { mutableStateOf<AlbumDialog?>(null) }
  var options by rememberSaveable { mutableStateOf(false) }
  var adding by rememberSaveable { mutableStateOf(false) }
  var tagging by rememberSaveable { mutableStateOf(false) }
  var choosingCover by rememberSaveable { mutableStateOf(false) }
  val details = state.details
  val album = details?.album
  fun say(text: String) {
    scope.launch { messages.showSnackbar(text) }
  }
  fun after(result: kotlinx.coroutines.Deferred<de.opennoodle.gallery.core.api.CollectionResult>, done: String?, failed: String, then: () -> Unit = {}) {
    scope.launch {
      val made = result.await()
      if (made.isSuccess) {
        done?.let(::say)
        then()
      } else say(failed)
    }
  }

  // Gone while it was looked at: deleted, left, or taken away by its owner; or not synced yet.
  if (state.isRead && details == null) {
    de.opennoodle.gallery.feature.collections.CollectionPage(tr(S.album), onBack) {
      Note(CollectionIcons.AddPhoto, tr(S.activity_album_gone), null, "album-gone")
    }
    return
  }
  val isOwner = state.isOwner
  val photos by model.photos.state.collectAsStateWithLifecycle()
  if (choosingCover && album != null) {
    CoverPicker(model.photos, grid, { choosingCover = false }) { asset ->
      choosingCover = false
      scope.launch { say(strings.get(if (model.cover(asset).await().isSuccess) S.album_cover_updated else S.errors_unable_to_update_album_cover)) }
    }
    return
  }
  // The cover stands at once with what the list had, and counts the album's own photos once they came.
  val shownAlbum = album ?: model.known
  val count = shownCount(photos, shownAlbum?.photos)
  val tagged = state.tags?.on(model.album).orEmpty()
  // The photo details' chips. Without one, "Add tag" in the menu is where they begin.
  val tagRow: @Composable () -> Unit = {
    if (tagged.isNotEmpty()) AlbumTagRow(
      tagged, state.tagAccess, hooks.openTag,
      onRemove = { tag -> after(model.untag(tag.id), null, strings.get(S.details_tags_error)) },
      onAdd = { tagging = true }.takeIf { hooks.tagPicker != null },
    )
  }
  PhotosPage(
    shownAlbum?.name.orEmpty(), model.photos, grid, onBack, messages,
    docked = true,
    canSelect = album != null && !state.context.policy.readOnly,
    onOpen = hooks.openPhoto?.let { open -> { id: RemoteId -> open(id, model.album) } },
    actions = {
      if (album != null && state.context.isOnline) hooks.search?.let { search -> BarIcon(Icons.Search, tr(S.search), "album-search") { search(album.id, null, album.name) } }
      // As Flutter's album bar has it (`remote_album_sliver_app_bar.dart`), also offline: it plays what is here.
      if (album != null && hooks.slideshow != null) {
        BarIcon(Icons.Slideshow, tr(S.slideshow), "album-slideshow") { hooks.slideshow.invoke(TimelineScope.Album(album.id)) }
      }
      if (album != null && state.hasActivity && hooks.canOpen(Route.AlbumActivity(album.id))) {
        BarIcon(CollectionIcons.Chat, tr(S.activity), "album-activity") { hooks.open(Route.AlbumActivity(album.id)) }
      }
      if (album != null) Box {
        BarIcon(CollectionIcons.More, tr(S.album_options), "album-menu") { menu = true }
        DropdownMenu(menu, { menu = false }, ResourceIds) {
          fun pick(then: () -> Unit) = { menu = false; then() }
          MenuEntry(tr(S.edit_album), CollectionIcons.Edit, "menu-edit", state.access(AlbumOperation.Edit), pick { dialog = AlbumDialog.Edit })
          MenuEntry(tr(S.add_photos), CollectionIcons.AddPhoto, "menu-add-photos", state.access(AlbumOperation.AddPhotos), pick { hooks.open(Route.AddPhotos(album = album.id)) })
          MenuEntry(tr(S.album_viewer_page_share_add_users), CollectionIcons.PersonAdd, "menu-add-users", state.access(AlbumOperation.AddUsers), pick { dialog = AlbumDialog.Invite })
          if (photos is PagePhotos.Shown) MenuEntry(tr(S.change_cover_photo), CollectionIcons.Cover, "menu-cover", state.access(AlbumOperation.SetCover), pick { choosingCover = true })
          if (hooks.tagPicker != null) MenuEntry(tr(S.add_tag), CollectionIcons.Tag, "menu-tag", state.tagAccess, pick { tagging = true })
          MenuEntry(tr(S.change_display_order), CollectionIcons.Order, "menu-order", state.access(AlbumOperation.ChangeOrder), pick {
            val next = if (album.order == AlbumOrder.NewestFirst) AlbumOrder.OldestFirst else AlbumOrder.NewestFirst
            after(model.order(next), strings.get(if (next == AlbumOrder.NewestFirst) S.newest_first else S.oldest_first), strings.get(S.errors_unable_to_update_album_info))
          })
          if (hooks.canOpen(Route.NewLink(LinkSource.Album(album.id)))) {
            MenuEntry(tr(S.create_shared_link), CollectionIcons.Link, "menu-link", state.access(AlbumOperation.ShareLink), pick { hooks.open(Route.NewLink(LinkSource.Album(album.id))) })
          }
          // Above Options, where `album_option.widget.dart` has it. Moving to the top is all it says when it worked.
          MenuEntry(
            tr(if (album.isPinned) S.unpin_album else S.pin_album), if (album.isPinned) CollectionIcons.Pinned else CollectionIcons.Pin, "menu-pin",
            state.access(AlbumOperation.Pin), pick { after(model.pin(!album.isPinned), null, strings.get(S.errors_unable_to_update_album_info)) },
          )
          MenuEntry(tr(S.options), Icons.Settings, "menu-options", onClick = pick { options = true })
          MenuEntry(tr(S.link_album_to_space), CollectionIcons.Group, "menu-link-space", state.access(AlbumOperation.LinkToSpace), pick { dialog = AlbumDialog.LinkSpace })
          // What removes comes last, in red.
          if (state.access(AlbumOperation.Leave) != CollectionAccess.Hidden || state.access(AlbumOperation.Delete) != CollectionAccess.Hidden) HorizontalDivider()
          DangerEntry(tr(S.leave_album), CollectionIcons.Leave, "menu-leave", state.access(AlbumOperation.Leave), pick { dialog = AlbumDialog.Leave })
          DangerEntry(tr(S.delete_album), CollectionIcons.Delete, "menu-delete", state.access(AlbumOperation.Delete), pick { dialog = AlbumDialog.Delete })
        }
      }
    },
    bar = if (album == null) null else SelectionBar { selected, selection ->
        val remote = selected.facts.mapNotNull { it.ref.remote }
        BarButton(CollectionIcons.Add, tr(S.add_to), "bar-add-to") { adding = true }
        // Of what is chosen alone, in the album's order.
        if (hooks.slideshow != null && remote.isNotEmpty()) {
          BarButton(Icons.Slideshow, tr(S.slideshow), "bar-slideshow") {
            hooks.slideshow.invoke(TimelineScope.RemoteAssets(remote, oldestFirst = album.order == AlbumOrder.OldestFirst))
          }
        }
        val link = linkAccess(state.context)
        if (hooks.linkPhotos != null && remote.isNotEmpty() && link != CollectionAccess.Hidden) {
          BarButton(CollectionIcons.Link, tr(S.share_link), "bar-link", link == CollectionAccess.Allowed) { hooks.linkPhotos.invoke(selected.facts, null) }
        }
        if (isOwner && remote.isNotEmpty()) {
          val online = state.context.isOnline
          BarButton(CollectionIcons.Remove, tr(S.remove_from_album), "bar-remove", enabled = online, danger = true) {
            scope.launch {
              selection.leaves(remote)
              val done = model.remove(remote).await()
              selection.settled(done.done)
              say(if (done.isSuccess) strings.get(S.remove_from_album_action_prompt, "count" to done.count) else strings.get(S.errors_error_removing_assets_from_album))
            }
          }
          if (remote.size == 1 && selected.size == 1) BarButton(CollectionIcons.Cover, tr(S.set_as_album_cover), "bar-cover", enabled = online) {
            scope.launch {
              val done = model.cover(remote.single()).await()
              if (done.isSuccess) selection.clear()
              say(strings.get(if (done.isSuccess) S.album_cover_updated else S.errors_unable_to_update_album_cover))
            }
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
        )
    },
    empty = {
      if (album != null) {
        val add = state.access(AlbumOperation.AddPhotos)
        Note(
          CollectionIcons.AddPhoto, tr(S.space_album_empty_title), null, "album-empty", action = if (add != CollectionAccess.Hidden) tr(S.add_photos) else null, actionTag = "empty-add",
          onAction = { hooks.open(Route.AddPhotos(album = album.id)) }, actionEnabled = add == CollectionAccess.Allowed,
        )
      }
    },
    cover = shownAlbum?.takeIf { count > 0 }?.let { shown ->
      PageCover(shown.cover?.ref?.remote, coverShade(shown.cover), MaterialTheme.colorScheme.primaryContainer, pictures, lane = tagRow) {
        Words(shown, details?.members.orEmpty(), count, pictures) { options = true }
      }
    },
  ) {
    if (details != null) Column {
      Header(details, pictures) { options = true }
      tagRow()
    }
  }

  if (album != null) when (dialog) {
    AlbumDialog.Edit -> NameDialog(
      tr(S.edit_album), tr(S.save), album.name, album.description,
      onSave = { name, description ->
        val made = model.edit(name, description).await()
        if (made.isSuccess) {
          dialog = null
          say(strings.get(S.album_info_updated))
          null
        } else strings.get(S.errors_unable_to_update_album_info)
      },
      onDismiss = { dialog = null },
    )
    AlbumDialog.Delete -> Confirm(
      tr(S.delete_album), tr(S.album_delete_confirmation, "album" to album.name) + "\n\n" + tr(S.album_delete_confirmation_description), tr(S.delete_album),
      {
        dialog = null
        after(model.delete(), strings.get(S.album_deleted), strings.get(S.album_viewer_appbar_share_err_delete), onBack)
      },
      { dialog = null }, danger = true,
    )
    AlbumDialog.Leave -> Confirm(
      tr(S.leave_album), tr(S.album_leave_confirmation, "album" to album.name), tr(S.leave),
      {
        dialog = null
        after(model.leave(), null, strings.get(S.shared_album_section_people_action_error), onBack)
      },
      { dialog = null }, danger = true,
    )
    AlbumDialog.Invite -> UserPicker(
      tr(S.invite_people), model.users, details.members.mapTo(HashSet()) { it.user.id } + listOfNotNull(state.context.viewer), pictures,
      onAdd = { users ->
        val made = model.addUsers(users).await()
        if (made.isSuccess) {
          dialog = null
          say(strings.get(S.users_added_to_album_count, "count" to users.size))
          null
        } else strings.get(S.errors_unable_to_add_album_users)
      },
      onDismiss = { dialog = null },
    )
    AlbumDialog.LinkSpace -> SpaceChoice(state.spaces, pictures, { dialog = null }) { space ->
      dialog = null
      after(model.link(space.id), strings.get(S.album_linked_to_space, "space" to space.name), strings.get(S.spaces_linked_albums_error_link))
    }
    null -> Unit
  }
  if (tagging && state.tags != null) hooks.tagPicker?.invoke(state.tags!!.tags, tagged.mapTo(HashSet()) { it.id }, { picked, made ->
    tagging = false
    after(model.tag(picked, made), null, strings.get(S.details_tags_error))
  }) { tagging = false }
  if (options && details != null) AlbumOptions(state, model, pictures, { options = false }, ::say, onLeft = onBack)
}

enum class AlbumDialog { Edit, Delete, Leave, Invite, LinkSpace }

/** What the album is, in white on its cover (`AlbumPage.swift` `words`). */
@Composable
private fun Words(album: Album, members: List<AlbumMember>, count: Int, pictures: CollectionPictures, onPeople: () -> Unit) {
  val locale = LocalStrings.current.locale.locale
  val range = remember(album.firstAt, album.lastAt, locale) { dateRange(album.firstAt, album.lastAt, locale) }
  Column(Modifier.testTag("album-header"), Arrangement.spacedBy(3.dp)) {
    CoverName(album.name)
    CoverLine(listOfNotNull(tr(S.items_count, "count" to count), range).joinToString(" · "))
    if (album.description.isNotBlank()) CoverLine(album.description, Modifier.testTag("album-description"), strength = .75f, lines = 2)
    if (members.size > 1) {
      CoverFaces(
        {
          for (member in members.take(MEMBERS)) {
            UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 30.dp, Modifier.clip(CircleShape).coverRing())
          }
          if (members.size > MEMBERS) Text("+${members.size - MEMBERS}", Modifier.padding(start = 14.dp), style = MaterialTheme.typography.labelLarge)
        },
        Modifier.padding(top = 8.dp).clip(CircleShape).heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = tr(S.options), onClick = onPeople)
          .semantics(mergeDescendants = true) { contentDescription = members.joinToString { it.user.name } }.testTag("album-people"),
      )
    }
  }
}

/** The viewer's own tags on the album, in one line. */
@Composable
private fun AlbumTagRow(tags: List<Tag>, access: CollectionAccess, onOpen: ((Tag) -> Unit)?, onRemove: (Tag) -> Unit, onAdd: (() -> Unit)?) {
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 4.dp).testTag("album-tags"),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
  ) {
    for (tag in tags) TagChip(
      tag.value, "tag-${tag.value}", removeLabel = tr(S.remove_tag), removeTag = "untag-${tag.value}", enabled = access == CollectionAccess.Allowed,
      onRemove = if (access != CollectionAccess.Hidden) ({ onRemove(tag) }) else null, onClick = onOpen?.let { open -> { open(tag) } }, clickLabel = tr(S.albums),
    )
    if (onAdd != null && access != CollectionAccess.Hidden) {
      IconButton(onAdd, Modifier.testTag("album-add-tag"), enabled = access == CollectionAccess.Allowed) { Icon(CollectionIcons.Add, tr(S.add_tag)) }
    }
  }
}

/** Under the bar, above the photos: what the album is and who is in it. */
@Composable
private fun Header(details: AlbumDetails, pictures: CollectionPictures, onPeople: () -> Unit) {
  val album = details.album
  val locale = LocalStrings.current.locale.locale
  val range = remember(album.firstAt, album.lastAt, locale) { dateRange(album.firstAt, album.lastAt, locale) }
  Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 14.dp).testTag("album-header"), Arrangement.spacedBy(4.dp)) {
    Text(album.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
    val line = listOfNotNull(range, tr(S.items_count, "count" to album.photos)).joinToString(" · ")
    Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (album.description.isNotBlank()) Text(album.description, Modifier.padding(top = 4.dp).testTag("album-description"), style = MaterialTheme.typography.bodyLarge)
    if (details.members.size > 1) {
      val names = details.members.joinToString { it.user.name }
      Row(
        Modifier.padding(top = 8.dp).clip(CircleShape).clickable(role = Role.Button, onClickLabel = tr(S.options), onClick = onPeople)
          .semantics(mergeDescendants = true) { }.testTag("album-people").heightIn(min = 48.dp),
        Arrangement.spacedBy((-8).dp), Alignment.CenterVertically,
      ) {
        for (member in details.members.take(MEMBERS)) {
          UserAvatar(member.user.id, member.user.name, member.user.avatarColor, member.user.hasPicture, member.user.pictureChangedAt, pictures, 36.dp, Modifier.clip(CircleShape))
        }
        if (details.members.size > MEMBERS) Text("+${details.members.size - MEMBERS}", Modifier.padding(start = 14.dp), style = MaterialTheme.typography.labelLarge)
        Text(names, Modifier.padding(start = 18.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/** The days of the first and the last photo, which are wall clock written as UTC. */
internal fun dateRange(first: Long?, last: Long?, locale: java.util.Locale): String? {
  if (first == null || last == null) return null
  val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
  val from = Instant.ofEpochMilli(minOf(first, last)).atOffset(ZoneOffset.UTC).toLocalDate()
  val to = Instant.ofEpochMilli(maxOf(first, last)).atOffset(ZoneOffset.UTC).toLocalDate()
  return if (from == to) format.format(from) else "${format.format(from)} – ${format.format(to)}"
}

private const val MEMBERS = 6

/** Spaces to link an album to. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SpaceChoice(
  spaces: List<de.opennoodle.gallery.core.api.Space>, pictures: CollectionPictures, onDismiss: () -> Unit, onChoose: (de.opennoodle.gallery.core.api.Space) -> Unit,
) {
  Sheet(tr(S.link_album_to_space), onDismiss) {
    if (spaces.isEmpty()) Text(tr(S.spaces_no_writable_spaces), Modifier.testTag("no-spaces"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    else Group(Modifier.verticalScroll(rememberScrollState()).testTag("space-choice")) {
      for (space in spaces) PickRow(space.name, "choose-space:${space.id}", { onChoose(space) }) {
        Thumbnail(space.cover?.ref?.remote ?: space.recent.firstOrNull()?.ref?.remote, pictures, MaterialTheme.shapes.small, Modifier.size(40.dp))
      }
    }
  }
}
