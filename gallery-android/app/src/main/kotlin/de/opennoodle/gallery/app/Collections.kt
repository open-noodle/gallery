package de.opennoodle.gallery.app

import android.app.Activity
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.rest.links.LinkDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.albums.AlbumPage
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.pick.AddPhotosModel
import de.opennoodle.gallery.feature.collections.pick.AddPhotosPage
import de.opennoodle.gallery.feature.collections.spaces.MembersPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceAlbumPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceAlbumsPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceModel
import de.opennoodle.gallery.feature.collections.spaces.SpacePage
import de.opennoodle.gallery.feature.collections.spaces.spaceAlbumPhotos

/** What the pages of albums and spaces may lead to. A photo opens where the viewer is there (slice 15). */
fun collectionHooks(core: AppCore, scope: CoroutineScope, navigate: ((Navigation) -> Navigation) -> Unit) = CollectionHooks(
  open = { route -> navigate { it.push(route) } },
  openPhoto = { id: RemoteId, album: RemoteId? -> navigate { it.push(Route.Asset(id, album)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) },
  spacePick = { core.appSettings.state.value.spacePick },
  canOpen = Registry::canOpen,
  linkPhotos = { facts: List<AssetFacts>, space: RemoteId? ->
    val viewer = core.accountKey()?.userId
    launchLink(scope) {
      val route = core.linkPhotos.routeOf(LinkDraft.of(facts, viewer, space))
      navigate { it.push(route) }
    }
  },
  // Over everything, from where the page is (slice 37).
  slideshow = { photos: TimelineScope -> core.viewer?.play(photos) },
  openSpacePhoto = { id: RemoteId, space: RemoteId -> navigate { it.push(Route.Asset(id, space = space)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) },
)

private fun launchLink(scope: CoroutineScope, block: suspend () -> Unit) {
  scope.launch { block() }
}

/** Slices 17 to 19: the pages of albums and spaces. */
@Composable
fun CollectionsDestination(route: Route, id: Int, core: AppCore, model: MainViewModel, activity: Activity, leave: () -> Unit) {
  val known by core.collectionContext.collectAsStateWithLifecycle(null as CollectionContext?)
  val context = known ?: return
  val scope = rememberCoroutineScope()
  val hooks = remember(core, model, scope) {
    collectionHooks(core, scope, model::navigate).withSearch { album, space, name ->
      val scope = when {
        album != null && space != null -> SearchScope.SpaceAlbum("$album", name)
        album != null -> SearchScope.Album("$album", name)
        space != null -> SearchScope.Space("$space", name)
        else -> null
      }
      scope?.let { found -> model.navigate { it.push(searchRoute(found)) } }
    }
  }
  val pictures = core.collectionPictures
  @Composable
  fun space(space: RemoteId) = remember(core, space) {
    // Its cover stands at once with what the list had (owner, 2026-12-06).
    SpaceModel(scope, core.collections, core.timelines, core.collectionContext, core.sync.status, space, core.accountKey, core.selections, known = core.spacesModel.known(space))
  }
  when (route) {
    is Route.Album -> {
      val album = remember(core, route) {
        // One that was just made, or a link to one, may not have been synced yet: a sync is asked for, and only after it is it gone.
        val opened = System.currentTimeMillis()
        core.sync.request()
        val synced = core.sync.status.map { (it.completedAt ?: 0) >= opened }
        AlbumModel(
          scope, core.collections, core.mutations, core.timelines, core.collectionContext, route.id, core.accountKey, core.selections, synced,
          // Its cover stands at once with what the list had (owner, 2026-12-06).
          known = core.albumsModel.known(route.id),
        )
      }
      AlbumPage(album, core.collections, core.photoGrid, pictures, hooks, leave)
    }
    is Route.Space -> SpacePage(space(route.id), core.collections, core.photoGrid, pictures, hooks, leave)
    is Route.SpaceMembers -> MembersPage(space(route.space), pictures, leave) {
      // Leaving a space closes its page too, without reading it again.
      model.navigate { nav -> nav.leave(nav.pages.lastOrNull { it.route == Route.Space(route.space) }?.id ?: id) }
    }
    is Route.SpaceAlbums -> SpaceAlbumsPage(space(route.space), route.folder, core.collections, core.appSettings, pictures, hooks, leave)
    is Route.SpaceAlbum -> {
      val photos = remember(core, route) { spaceAlbumPhotos(scope, core.timelines, route.space, route.album, core.accountKey, core.selections) }
      SpaceAlbumPage(space(route.space), route.album, photos, core.collections, core.mutations, core.photoGrid, pictures, hooks, leave)
    }
    is Route.AddPhotos -> {
      val target = when {
        route.album != null && route.space != null -> CollectionTarget.SpaceAlbum(route.space!!, route.album!!)
        route.album != null -> CollectionTarget.Album(route.album!!)
        route.space != null -> CollectionTarget.Space(route.space!!)
        else -> null
      }
      if (target == null) leave()
      else {
        val picker = remember(core, route) { AddPhotosModel(scope, core.collections, core.timelines, target, core.accountKey, core.selections) }
        val settings by core.appSettings.state.collectAsStateWithLifecycle()
        AddPhotosPage(picker, core.photoGrid, context, settings.spacePick, leave) { text ->
          Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
          leave()
        }
      }
    }
    else -> Unit
  }
}

/** The same hooks, with search (slice 21). */
private fun CollectionHooks.withSearch(search: (RemoteId?, RemoteId?, String?) -> Unit) =
  CollectionHooks(
    open, openPhoto, spacePick, canOpen, linkPhotos, search, slideshow,
    openSpacePhoto = openSpacePhoto,
  )
