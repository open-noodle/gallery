package de.opennoodle.gallery.feature.collections.pick

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.MAX_SPACE_ASSETS
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.SpacePickProblem
import de.opennoodle.gallery.core.api.SpaceTargets
import de.opennoodle.gallery.core.api.albumsToAddTo
import de.opennoodle.gallery.core.api.pinnedFirst
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.api.spaceTargets
import de.opennoodle.gallery.core.api.spacesToAddTo
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.PickRow
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.albums.NameDialog
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Where a selection can go, as the picker lists it (`collection_picker.widget.dart`, `selection_targets.dart`). */
@Immutable
class AddToChoices(
  /** Null: no spaces here (no server that has them, or offline). */
  val spaces: List<Space>?,
  /** Why spaces cannot be picked, if they cannot. */
  val blocked: SpacePickProblem?,
  /** Photos of others that would stay out of a space. */
  val leftOut: Int,
  val albums: List<Album>,
  val canCreate: Boolean,
) {
  companion object {
    /** [except]: the space the picker was opened from. */
    fun of(
      selection: List<AssetFacts>, albums: List<Album>, spaces: List<Space>, context: CollectionContext, pick: SpacePick, query: String = "",
      except: RemoteId? = null,
    ): AddToChoices {
      val offered = Capability.SharedSpaces in context.capabilities && context.isOnline && !context.policy.readOnly
      val targets = spaceTargets(selection, context.viewer, pick)
      return AddToChoices(
        // The fuzzy matcher, as typing's, in the picker's order.
        if (offered) ListMatch.kept(spacesToAddTo(spaces, context, except = except), query) { listOf(it.name) } else null,
        (targets as? SpaceTargets.Blocked)?.problem,
        (targets as? SpaceTargets.Open)?.leftOut ?: 0,
        // The pinned first, as the albums list and upstream's picker put them; no badge here.
        if (context.policy.readOnly) emptyList() else ListMatch.kept(pinnedFirst(albumsToAddTo(albums)), query) { listOf(it.name) },
        !context.policy.readOnly && context.viewer != null,
      )
    }
  }
}

/** What adding said, for whoever picked. [clear]: all of it went, so nothing stays selected. */
class AddedMessage(val text: String, val clear: Boolean, val done: List<RemoteId>, val opened: RemoteId? = null)

/**
 * Says what came of adding to an album (`gallery_action.notifier.dart`, `remote_album.page.dart`; the iOS app's `AddMessage`). The
 * server answers photo by photo: some may go while it refuses others (another's photo a space shares: `no_permission`), and then it
 * says how many of how many. [album]: null where the page is the album, which then counts.
 */
fun albumMessage(result: AddResult, album: String?, strings: Strings): String {
  val there = result.added.size + result.already.size
  val named = album ?: strings.get(S.album)
  return when {
    there == 0 && result.uploading.isEmpty() -> when {
      result.failed.isEmpty() && result.left.isEmpty() -> strings.get(S.add_to_album_bottom_sheet_already_exists, "album" to named)
      result.failed.isEmpty() -> strings.get(S.add_to_album_bottom_sheet_some_local_assets)
      result.failed.values.all(::isAnswer) -> strings.get(S.assets_cannot_be_added_to_album_count, "count" to result.failed.size)
      else -> strings.get(S.errors_error_adding_assets_to_album)
    }
    result.failed.isNotEmpty() ->
      strings.get(S.assets_added_to_album_partial_count, "successCount" to there, "totalCount" to there + result.failed.size)
    result.left.isNotEmpty() && result.uploading.isEmpty() -> strings.get(S.add_to_album_bottom_sheet_some_local_assets)
    result.added.isEmpty() && result.uploading.isEmpty() -> strings.get(S.add_to_album_bottom_sheet_already_exists, "album" to named)
    album != null -> strings.get(S.add_to_album_bottom_sheet_added, "album" to album)
    else -> strings.get(S.assets_added_to_album_count, "count" to result.added.size + result.uploading.size)
  }
}

/** The server looked at the photo and said no (rather than not answering). */
private fun isAnswer(error: AppError): Boolean = error == AppError.Forbidden || error == AppError.Gone || error is AppError.Validation

/** The same for a space, or an album of one. Counts what was asked for, as the Flutter app does. */
fun spaceMessage(result: AddResult, asked: Int, inAlbum: Boolean, strings: Strings): String = when {
  result.isSuccess -> strings.get(if (inAlbum) S.space_album_add_photos_success else S.added_to_space_count, "count" to asked)
  else -> strings.get(if (inAlbum) S.space_album_add_photos_failed else S.errors_error_adding_assets_to_space)
}

/**
 * The picker of albums and spaces for what is selected: spaces first, each with its albums, then albums, and a new one. Only what
 * the viewer may add to is offered; a space only where the selection may go there.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToSheet(
  selection: List<AssetFacts>,
  collections: CollectionsPort,
  context: CollectionContext,
  pick: SpacePick,
  pictures: CollectionPictures,
  onAdded: (AddedMessage) -> Unit,
  onDismiss: () -> Unit,
  except: RemoteId? = null,
) {
  Sheet(tr(S.add_to_album_or_space), onDismiss, state = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    AddToContent(selection, collections, context, pick, pictures, onAdded, except)
  }
}

@Composable
fun AddToContent(
  selection: List<AssetFacts>,
  collections: CollectionsPort,
  context: CollectionContext,
  pick: SpacePick,
  pictures: CollectionPictures,
  onAdded: (AddedMessage) -> Unit,
  except: RemoteId? = null,
) {
  val albums by produceState(emptyList<Album>(), collections) { collections.albums.collect { value = it } }
  val spaces by produceState(emptyList<Space>(), collections) { collections.spaces.collect { value = it } }
  var query by rememberSaveable { mutableStateOf("") }
  var open by rememberSaveable { mutableStateOf<String?>(null) }
  var naming by rememberSaveable { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  val choices = remember(selection, albums, spaces, context, pick, query, except) { AddToChoices.of(selection, albums, spaces, context, pick, query, except) }
  val photos = remember(selection) { selection.map { it.ref } }

  fun add(target: CollectionTarget, message: (AddResult) -> String) {
    if (busy) return
    busy = true
    scope.launch {
      val going = if (target is CollectionTarget.Album) photos else (spaceTargets(selection, context.viewer, pick) as? SpaceTargets.Open)?.assets?.map { it.ref }.orEmpty()
      val result = collections.add(target, going).await()
      haptics.play(if (result.isSuccess || result.hasAdded) Haptic.Confirm else Haptic.Reject)
      onAdded(AddedMessage(message(result), result.isSuccess, result.added + result.already))
      busy = false
    }
  }

  // As high as the sheet may be, whatever the lists hold: a short list, or one still being read, opened it low (#1607).
  LazyColumn(Modifier.fillMaxSize().testTag("add-to"), contentPadding = PaddingValues(bottom = 16.dp)) {
    item("query") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("add-to-query"), singleLine = true,
        placeholder = { Text(tr(S.search_albums_and_spaces)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    // A heading only over something: without spaces to add to (none, or none matching the search) it stood alone.
    choices.spaces?.takeIf { it.isNotEmpty() || choices.blocked != null || choices.leftOut > 0 }?.let { offered ->
      item("spaces") { GroupHeading(tr(S.spaces)) }
      val problem = choices.blocked
      if (problem != null) item("blocked") {
        Notice(
          when (problem) {
            SpacePickProblem.TooMany -> tr(S.spaces_hidden_too_many_assets, "count" to MAX_SPACE_ASSETS)
            SpacePickProblem.NotYours, SpacePickProblem.Locked -> tr(S.spaces_hidden_non_owned_selection)
          },
          Modifier.testTag("spaces-blocked").padding(vertical = 4.dp),
        )
      } else {
        if (choices.leftOut > 0) item("left-out") {
          Text(tr(S.spaces_others_left_out, "count" to choices.leftOut), Modifier.padding(4.dp).testTag("left-out"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(offered, { "space:${it.id}" }) { space ->
          val asked = selection.size - choices.leftOut
          val hasAlbums = space.albums > 0 && spaceAccess(SpaceOperation.AddToAlbum, space.role, context) == CollectionAccess.Allowed
          Target(space.name, space.cover?.ref?.remote ?: space.recent.firstOrNull()?.ref?.remote, pictures, "add-to-space:${space.id}", !busy, CollectionIcons.Group) {
            if (hasAlbums) open = if (open == space.id.toString()) null else space.id.toString()
            else add(CollectionTarget.Space(space.id)) { spaceMessage(it, asked, false, strings) }
          }
          if (open == space.id.toString()) SpaceAlbums(space, collections, pictures, !busy, { add(CollectionTarget.Space(space.id)) { r -> spaceMessage(r, asked, false, strings) } }) { album ->
            add(CollectionTarget.SpaceAlbum(space.id, album.id)) { r -> spaceMessage(r, asked, true, strings) }
          }
        }
      }
    }
    item("albums") { GroupHeading(tr(S.albums)) }
    if (choices.canCreate) item("new") {
      Target(tr(S.common_create_new_album), null, pictures, "add-to-new", !busy && context.isOnline, CollectionIcons.Add) { naming = true }
    }
    items(choices.albums, { "album:${it.id}" }) { album ->
      Target(album.name, album.cover?.ref?.remote, pictures, "add-to-album:${album.id}", !busy && context.isOnline, CollectionIcons.AddPhoto, tr(S.items_count, "count" to album.photos)) {
        add(CollectionTarget.Album(album.id)) { albumMessage(it, album.name, strings) }
      }
    }
  }
  if (naming) NameDialog(
    tr(S.create_album), tr(S.create),
    onSave = { name, description ->
      val made = collections.start(
        CollectionChange.CreateAlbum(name, description, selection.mapNotNull { it.ref.remote }, selection.filter { it.ref.remote == null }.mapNotNull { it.ref.device }),
      ).await()
      if (made.created == null) strings.get(S.errors_failed_to_create_album)
      else {
        naming = false
        onAdded(AddedMessage(strings.get(S.add_to_album_bottom_sheet_added, "album" to name), made.isSuccess, selection.mapNotNull { it.ref.remote }, made.created))
        null
      }
    },
    onDismiss = { naming = false },
  )
}

@Composable
private fun SpaceAlbums(space: Space, collections: CollectionsPort, pictures: CollectionPictures, enabled: Boolean, onSpace: () -> Unit, onAlbum: (SpaceAlbum) -> Unit) {
  val albums by produceState<List<SpaceAlbum>?>(null, space.id) { value = collections.spaceAlbums(space.id).first().albums.sortedBy { it.name.lowercase() } }
  Column(Modifier.padding(start = 24.dp).testTag("space-albums:${space.id}")) {
    Target(tr(S.add_to_space), null, pictures, "add-to-space-itself:${space.id}", enabled, CollectionIcons.Group, onClick = onSpace)
    val list = albums
    when {
      list == null -> Unit
      list.isEmpty() -> Text(tr(S.no_albums_in_space_yet), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
      else -> list.forEach { album ->
        Target(album.name, album.cover?.ref?.remote, pictures, "add-to-space-album:${album.id}", enabled, CollectionIcons.AddPhoto) { onAlbum(album) }
      }
    }
  }
}

@Composable
private fun Target(
  name: String, cover: RemoteId?, pictures: CollectionPictures, tag: String, enabled: Boolean, icon: ImageVector, line: String? = null, onClick: () -> Unit,
) = PickRow(name, tag, onClick, sub = line, enabled = enabled) {
  if (cover != null) Thumbnail(cover, pictures, MaterialTheme.shapes.small, Modifier.size(48.dp))
  else Box(Modifier.size(48.dp), Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}
