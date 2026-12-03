package de.opennoodle.gallery.feature.collections.pick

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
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
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.api.spaceTargets
import de.opennoodle.gallery.core.api.spacesToAddTo
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.Thumbnail
import de.opennoodle.gallery.feature.collections.albums.NameDialog
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Notice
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
      val words = query.trim().lowercase()
      val offered = Capability.SharedSpaces in context.capabilities && context.isOnline && !context.policy.readOnly
      val targets = spaceTargets(selection, context.viewer, pick)
      return AddToChoices(
        if (offered) spacesToAddTo(spaces, context, query, except) else null,
        (targets as? SpaceTargets.Blocked)?.problem,
        (targets as? SpaceTargets.Open)?.leftOut ?: 0,
        if (context.policy.readOnly) emptyList() else albumsToAddTo(albums).filter { words in it.name.lowercase() },
        !context.policy.readOnly && context.viewer != null,
      )
    }
  }
}

/** What adding said, for whoever picked. [clear]: all of it went, so nothing stays selected. */
class AddedMessage(val text: String, val clear: Boolean, val done: List<RemoteId>, val opened: RemoteId? = null)

/** Says what came of adding to an album (`gallery_action.notifier.dart`). */
fun albumMessage(result: AddResult, album: String, strings: Strings): String = when {
  result.added.isNotEmpty() || result.uploading.isNotEmpty() -> strings.get(S.add_to_album_bottom_sheet_added, "album" to album)
  result.error == null && result.already.isNotEmpty() -> strings.get(S.add_to_album_bottom_sheet_already_exists, "album" to album)
  result.failed.isNotEmpty() && result.added.isEmpty() -> strings.get(S.assets_cannot_be_added_to_album_count, "count" to result.failed.size)
  else -> strings.get(S.scaffold_body_error_occurred)
}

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
  ModalBottomSheet(onDismiss, Modifier.semantics { testTagsAsResourceId = true }, rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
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
      haptics.play(if (result.isSuccess) Haptic.Confirm else Haptic.Reject)
      onAdded(AddedMessage(message(result), result.isSuccess, result.added + result.already))
      busy = false
    }
  }

  LazyColumn(Modifier.fillMaxWidth().testTag("add-to"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
    item("title") {
      Text(tr(S.add_to_album_or_space), Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("add-to-query"), singleLine = true,
        placeholder = { Text(tr(S.search_albums_and_spaces)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = RoundedCornerShape(28.dp),
      )
    }
    choices.spaces?.let { offered ->
      item("spaces") { Heading(tr(S.spaces)) }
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
    item("albums") { Heading(tr(S.albums)) }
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
private fun Heading(text: String) =
  Text(text, Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Target(
  name: String, cover: RemoteId?, pictures: CollectionPictures, tag: String, enabled: Boolean, icon: ImageVector, line: String? = null, onClick: () -> Unit,
) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(16.dp)).testTag(tag)
      .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    if (cover != null) Thumbnail(cover, pictures, RoundedCornerShape(12.dp), Modifier.size(48.dp))
    else Box(Modifier.size(48.dp).clip(CircleShape), Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) }
    Column(Modifier.weight(1f)) {
      Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
      if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}
