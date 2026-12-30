package de.opennoodle.gallery.app

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.feature.collections.PagePhotos
import de.opennoodle.gallery.feature.collections.ScopePhotos
import de.opennoodle.gallery.ui.design.shell.LocalBarAboveField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.feature.actions.ActionHandler
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.Strings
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
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.albums.AlbumPage
import de.opennoodle.gallery.feature.collections.albums.CollectionHooks
import de.opennoodle.gallery.feature.collections.pick.AddPhotosModel
import de.opennoodle.gallery.feature.collections.pick.AddPhotosPage
import de.opennoodle.gallery.feature.collections.spaces.MembersPage
import de.opennoodle.gallery.feature.collections.spaces.PreferencesPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceAlbumPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceAlbumsPage
import de.opennoodle.gallery.feature.collections.spaces.SpaceModel
import de.opennoodle.gallery.feature.collections.spaces.SpacePage
import de.opennoodle.gallery.feature.collections.spaces.spaceAlbumPhotos
import de.opennoodle.gallery.feature.viewer.TagPicker

/** A photo of an album's page, or of the page of an album [within] a space, which may be no album of the viewer's. */
internal fun photoRoute(id: RemoteId, album: RemoteId?, within: Route.SpaceAlbum?) =
  if (within == null) Route.Asset(id, album) else Route.Asset(id, within.album, within.space)

/** What the pages of albums and spaces may lead to. A photo opens where the viewer is there, on the page of [spaceAlbum] among its photos. */
fun collectionHooks(core: AppCore, scope: CoroutineScope, spaceAlbum: Route.SpaceAlbum?, navigate: ((Navigation) -> Navigation) -> Unit) = CollectionHooks(
  open = { route -> navigate { it.push(route) } },
  openPhoto = { id: RemoteId, album: RemoteId? -> navigate { it.push(photoRoute(id, album, spaceAlbum)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) },
  spacePick = { core.appSettings.state.value.spacePick },
  canOpen = Registry::canOpen,
  linkPhotos = { facts: List<AssetFacts>, space: RemoteId? ->
    val viewer = core.accountKey()?.userId
    launchLink(scope) {
      val route = core.linkPhotos.routeOf(LinkDraft.of(facts, viewer, space))
      navigate { it.push(route) }
    }
  },
  // Over everything, from where the page is.
  slideshow = { photos: TimelineScope -> core.viewer?.play(photos) },
  // There is no tag page: an album's tag leads to the albums that have it, as a photo's leads to the photos.
  openTag = { tag ->
    core.albumsModel.show(tag.id)
    navigate { it.select(Tab.Albums, Policy(readOnly = core.appSettings.state.value.readOnly)).copy(pages = emptyList()) }
  },
  tagPicker = { all, on, onSave, onDismiss -> TagPicker({ all }, on, onSave, onDismiss) },
  openSpacePhoto = { id: RemoteId, space: RemoteId -> navigate { it.push(Route.Asset(id, space = space)) } }.takeIf { Registry.canOpen(Route.Asset(RemoteId(0, 0))) },
)

private fun launchLink(scope: CoroutineScope, block: suspend () -> Unit) {
  scope.launch { block() }
}

/** The pages of albums and spaces. */
@Composable
fun CollectionsDestination(route: Route, id: Int, core: AppCore, model: MainViewModel, activity: Activity, leave: () -> Unit) {
  val known by core.collectionContext.collectAsStateWithLifecycle(null as CollectionContext?)
  val context = known ?: return
  val scope = rememberCoroutineScope()
  // The dock's Search searches these pages: they have no search button of their own.
  val spaceAlbum = route as? Route.SpaceAlbum
  val hooks = remember(core, model, scope, spaceAlbum) { collectionHooks(core, scope, spaceAlbum, model::navigate) }
  val port = pagePort(core)
  val pictures = core.collectionPictures
  @Composable
  fun space(space: RemoteId) = remember(core, space) {
    // Its cover stands at once with what the list had.
    SpaceModel(scope, core.collections, port, core.collectionContext, core.sync.status, space, core.accountKey, core.selections, known = core.spacesModel.known(space, core.accountKey()?.userId))
  }
  when (route) {
    is Route.Album -> {
      val album = remember(core, route) {
        // One that was just made, or a link to one, may not have been synced yet: a sync is asked for, and only after it is it gone.
        val opened = System.currentTimeMillis()
        core.sync.request()
        val synced = core.sync.status.map { (it.completedAt ?: 0) >= opened }
        AlbumModel(
          scope, core.collections, core.mutations, port, core.collectionContext, route.id, core.accountKey, core.selections, synced,
          // Its cover stands at once with what the list had.
          known = core.albumsModel.known(route.id, core.accountKey()?.userId),
        )
      }
      val state by album.state.collectAsStateWithLifecycle()
      SearchedSelection(
        core, hooks.open, album.photos, Surface.Album(state.isOwner),
        { strings, say, changed -> albumPageActions(album, hooks.slideshow, scope, strings, say, changed) },
      ) { AlbumPage(album, core.collections, core.photoGrid, pictures, hooks, leave) }
    }
    is Route.Space -> {
      val shown = space(route.id)
      val state by shown.state.collectAsStateWithLifecycle()
      SearchedSelection(
        core, hooks.open, shown.photos, Surface.Space(state.space?.role),
        { strings, say, changed -> spacePageActions(shown, hooks.linkPhotos, scope, strings, say, changed) }, addExcept = shown.space,
      ) { SpacePage(shown, core.collections, core.photoGrid, pictures, hooks, leave) }
    }
    is Route.SpaceMembers -> MembersPage(space(route.space), pictures, leave) {
      // Leaving a space closes its page too, without reading it again.
      model.navigate { nav -> nav.leave(nav.pages.lastOrNull { it.route == Route.Space(route.space) }?.id ?: id) }
    }
    is Route.SpacePreferences -> PreferencesPage(space(route.space), leave)
    is Route.SpaceAlbums -> SpaceAlbumsPage(space(route.space), route.folder, core.collections, core.appSettings, pictures, hooks, core.listSearch, leave)
    is Route.SpaceAlbum -> {
      val photos = remember(core, route) { spaceAlbumPhotos(scope, port, route.space, route.album, core.accountKey, core.selections) }
      val shown = space(route.space)
      val state by shown.state.collectAsStateWithLifecycle()
      SearchedSelection(
        core, hooks.open, photos, Surface.SpaceAlbum(state.space?.role),
        { strings, say, changed -> spaceAlbumPageActions(route.album, core.mutations, scope, strings, say, changed) },
      ) {
        SpaceAlbumPage(shown, route.album, photos, core.collections, core.mutations, core.photoGrid, pictures, hooks, leave)
      }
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

/**
 * A page of an album or a space with its own selection bar: its selection is lent to the search as every
 * page's is ([PhotoActions], whose bar stands only above the search's field), so typing offers and runs the selection's actions, and
 * while the page is searched its own bar gives way to that one ([LocalBarAboveField]), with the page's own actions ([actions]: what
 * the page's bar runs, given its words, how to say what came of it, and what to tell when photos went), so nothing is lost by searching.
 */
@Composable
private fun SearchedSelection(
  core: AppCore, open: (Route) -> Unit, photos: ScopePhotos, surface: Surface,
  actions: (strings: () -> Strings, say: (String) -> Unit, changed: () -> Unit) -> Map<AssetAction, ActionHandler>,
  addExcept: RemoteId? = null,
  page: @Composable () -> Unit,
) {
  val selection by photos.selection.collectAsStateWithLifecycle()
  val number = LocalPageNumber.current
  val strings by rememberUpdatedState(LocalStrings.current)
  // What the search shows on the page is read again once photos went from it.
  val pageActions = remember(core, number, photos) {
    { say: (String) -> Unit -> actions({ strings }, say) { number?.let(core.pageTimelines::shownOn)?.refresh() } }
  }
  val held = number != null && core.pageSelections.searched == number && core.pageSelections[number] != null
  Box(Modifier.fillMaxSize()) {
    CompositionLocalProvider(LocalBarAboveField provides held, content = page)
    selection?.let { chosen ->
      // The page's photos as its grid reads them.
      val details: suspend (List<RowKey>) -> List<de.opennoodle.gallery.core.api.AssetDetails> = remember(photos) {
        { rows -> (photos.state.value as? PagePhotos.Shown)?.source?.details(rows).orEmpty() }
      }
      PhotoActions(
        core, chosen, surface, details, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(), open, ownBar = true,
        pageActions = pageActions, addExcept = addExcept,
      )
    }
  }
}
