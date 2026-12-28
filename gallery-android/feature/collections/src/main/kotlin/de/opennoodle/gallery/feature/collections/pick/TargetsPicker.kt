package de.opennoodle.gallery.feature.collections.pick

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceAlbum
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.albumsToAddTo
import de.opennoodle.gallery.core.api.pinnedFirst
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.api.spacesToAddTo
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.first

/** What can be chosen for photos still to be taken: no selection, so every space and album the viewer may add to. */
@Immutable
class TargetChoices(val spaces: List<Space>, val albums: List<Album>) {
  companion object {
    fun of(albums: List<Album>, spaces: List<Space>, context: CollectionContext, query: String = ""): TargetChoices {
      val offered = Capability.SharedSpaces in context.capabilities && !context.policy.readOnly
      return TargetChoices(
        if (offered) ListMatch.kept(spacesToAddTo(spaces, context), query) { listOf(it.name) } else emptyList(),
        if (context.policy.readOnly) emptyList() else ListMatch.kept(pinnedFirst(albumsToAddTo(albums)), query) { listOf(it.name) },
      )
    }
  }
}

/** A chosen album or space as the camera bubble shows it. [cover]: null where it has none, or it is not known (any more). */
@Immutable
data class TargetLabel(val target: CollectionTarget, val name: String, val cover: RemoteId?)

/**
 * Names and covers of [targets], in their order. One that is gone, or not known yet, keeps an empty name: the bubble then shows
 * its own picture for it.
 */
suspend fun targetLabels(targets: List<CollectionTarget>, collections: CollectionsPort): List<TargetLabel> {
  if (targets.isEmpty()) return emptyList()
  val albums = if (targets.any { it is CollectionTarget.Album }) collections.albums.first().associateBy { it.id } else emptyMap()
  val spaces = if (targets.any { it !is CollectionTarget.Album }) collections.spaces.first().associateBy { it.id } else emptyMap()
  val inSpaces = HashMap<RemoteId, Map<RemoteId, SpaceAlbum>>()
  return targets.map { target ->
    when (target) {
      is CollectionTarget.Album -> albums[target.album].let { TargetLabel(target, it?.name.orEmpty(), it?.cover?.ref?.remote) }
      is CollectionTarget.Space -> spaces[target.space].let { TargetLabel(target, it?.name.orEmpty(), it?.cover?.ref?.remote ?: it?.recent?.firstOrNull()?.ref?.remote) }
      is CollectionTarget.SpaceAlbum -> {
        val album = inSpaces.getOrPut(target.space) { collections.spaceAlbums(target.space).first().albums.associateBy { it.id } }[target.album]
        TargetLabel(target, album?.name.orEmpty(), album?.cover?.ref?.remote)
      }
    }
  }
}

/**
 * Albums and spaces, any number of them, that photos still to be taken go into: spaces first, each with its albums, then albums.
 * A tap chooses or unchooses at once; [onChange] gets the whole choice. What was chosen and is not offered any more stays chosen
 * until the choice is cleared.
 */
@Composable
fun TargetsPicker(
  chosen: List<CollectionTarget>,
  collections: CollectionsPort,
  context: CollectionContext,
  pictures: CollectionPictures,
  onChange: (List<CollectionTarget>) -> Unit,
  modifier: Modifier = Modifier,
) {
  val albums by produceState(emptyList<Album>(), collections) { collections.albums.collect { value = it } }
  val spaces by produceState(emptyList<Space>(), collections) { collections.spaces.collect { value = it } }
  var query by rememberSaveable { mutableStateOf("") }
  // Open where something is chosen, so what is chosen shows.
  var open by rememberSaveable { mutableStateOf(chosen.firstNotNullOfOrNull { (it as? CollectionTarget.SpaceAlbum)?.space?.toString() }) }
  val choices = remember(albums, spaces, context, query) { TargetChoices.of(albums, spaces, context, query) }

  fun toggle(target: CollectionTarget) = onChange(if (target in chosen) chosen - target else chosen + target)

  LazyColumn(modifier.fillMaxWidth().testTag("targets"), contentPadding = PaddingValues(bottom = 16.dp)) {
    item("query") {
      OutlinedTextField(
        query, { query = it }, Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("targets-query"), singleLine = true,
        placeholder = { Text(tr(S.search_albums_and_spaces)) }, leadingIcon = { Icon(Icons.Search, null) }, shape = CircleShape,
      )
    }
    if (chosen.isEmpty()) item("nothing") {
      Text(tr(S.camera_bubble_nothing_selected), Modifier.padding(horizontal = 18.dp, vertical = 8.dp).testTag("targets-nothing"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (choices.spaces.isNotEmpty()) {
      item("spaces") { GroupHeading(tr(S.spaces)) }
      items(choices.spaces, { "space:${it.id}" }) { space ->
        val hasAlbums = space.albums > 0 && spaceAccess(SpaceOperation.AddToAlbum, space.role, context) == CollectionAccess.Allowed
        val itself = CollectionTarget.Space(space.id)
        val cover = space.cover?.ref?.remote ?: space.recent.firstOrNull()?.ref?.remote
        if (hasAlbums) {
          Target(space.name, cover, pictures, "target-space:${space.id}", true, CollectionIcons.Group) {
            open = if (open == space.id.toString()) null else space.id.toString()
          }
          if (open == space.id.toString()) SpaceAlbumTargets(space, collections, pictures, chosen, ::toggle)
        } else {
          Target(space.name, cover, pictures, "target-space:${space.id}", true, CollectionIcons.Group, checked = itself in chosen) { toggle(itself) }
        }
      }
    }
    if (choices.albums.isNotEmpty()) {
      item("albums") { GroupHeading(tr(S.albums)) }
      items(choices.albums, { "album:${it.id}" }) { album ->
        val target = CollectionTarget.Album(album.id)
        Target(album.name, album.cover?.ref?.remote, pictures, "target-album:${album.id}", true, CollectionIcons.AddPhoto, tr(S.items_count, "count" to album.photos), checked = target in chosen) {
          toggle(target)
        }
      }
    }
  }
}

@Composable
private fun SpaceAlbumTargets(space: Space, collections: CollectionsPort, pictures: CollectionPictures, chosen: List<CollectionTarget>, toggle: (CollectionTarget) -> Unit) {
  val albums by produceState<List<SpaceAlbum>?>(null, space.id) { value = collections.spaceAlbums(space.id).first().albums.sortedBy { it.name.lowercase() } }
  Column(Modifier.padding(start = 24.dp).testTag("target-space-albums:${space.id}")) {
    val itself = CollectionTarget.Space(space.id)
    Target(tr(S.add_to_space), null, pictures, "target-space-itself:${space.id}", true, CollectionIcons.Group, checked = itself in chosen) { toggle(itself) }
    albums?.forEach { album ->
      val target = CollectionTarget.SpaceAlbum(space.id, album.id)
      Target(album.name, album.cover?.ref?.remote, pictures, "target-space-album:${album.id}", true, CollectionIcons.AddPhoto, checked = target in chosen) { toggle(target) }
    }
  }
}
