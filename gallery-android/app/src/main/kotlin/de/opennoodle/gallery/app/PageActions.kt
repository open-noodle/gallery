package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.AlbumOrder
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.message
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.feature.actions.ActionHandler
import de.opennoodle.gallery.feature.collections.albums.AlbumModel
import de.opennoodle.gallery.feature.collections.spaces.SpaceModel
import de.opennoodle.gallery.feature.collections.spaces.removalText
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// The actions an album, a space or a space's album has beyond the standard ones: for the selection bar every page shares, on an album's
// page and above the search's field while the page is searched, and for typing's selection actions. The bars a space and its albums
// still draw themselves run the same, with the same messages, so that nothing is lost by searching. Who may run them is
// `eligibility`'s, as for every bar. [changed] is told when photos went: the search's results are read again.

/** An album's: remove from it and its cover (its owner), and a slideshow of what is chosen in the album's order. */
internal fun albumPageActions(
  model: AlbumModel, slideshow: ((TimelineScope) -> Unit)?, scope: CoroutineScope, strings: () -> Strings, say: (String) -> Unit, changed: () -> Unit,
): Map<AssetAction, ActionHandler> = buildMap {
  put(
    AssetAction.RemoveFromAlbum,
    ActionHandler { eligible, selection ->
      val remote = eligible.remote()
      scope.launch {
        selection.leaves(remote)
        val done = model.remove(remote).await()
        selection.settled(done.done)
        if (done.done.isNotEmpty()) changed()
        val words = strings()
        say(if (done.isSuccess) words.get(S.remove_from_album_action_prompt, "count" to done.count) else words.get(S.errors_error_removing_assets_from_album))
      }
    },
  )
  put(
    AssetAction.SetAlbumCover,
    ActionHandler { eligible, selection ->
      scope.launch {
        val done = model.cover(eligible.remote().single()).await()
        if (done.isSuccess) selection.clear()
        say(strings().get(if (done.isSuccess) S.album_cover_updated else S.errors_unable_to_update_album_cover))
      }
    },
  )
  if (slideshow != null) put(
    AssetAction.Slideshow,
    ActionHandler { eligible, _ ->
      val order = model.state.value.details?.album?.order
      slideshow(TimelineScope.RemoteAssets(eligible.remote(), oldestFirst = order == AlbumOrder.OldestFirst))
    },
  )
}

/** A space's: a link of its photos made in the space, and remove from it (its owners and editors). */
internal fun spacePageActions(
  model: SpaceModel, linkPhotos: ((List<AssetFacts>, RemoteId?) -> Unit)?, scope: CoroutineScope, strings: () -> Strings, say: (String) -> Unit,
  changed: () -> Unit,
): Map<AssetAction, ActionHandler> = buildMap {
  if (linkPhotos != null) put(AssetAction.ShareLink, ActionHandler { eligible, _ -> linkPhotos(eligible.targets, model.space) })
  put(
    AssetAction.RemoveFromSpace,
    ActionHandler { eligible, selection ->
      val remote = eligible.remote()
      scope.launch {
        selection.leaves(remote)
        model.remove(remote).fold(
          { done ->
            selection.settled(done.removed)
            if (done.removed.isNotEmpty()) changed()
            say(removalText(done.message, strings()))
          },
          {
            selection.settled(emptyList())
            say(strings().get(S.errors_error_removing_assets_from_space))
          },
        )
      }
    },
  )
}

/** A space album's: remove from it (the space's owners and editors). */
internal fun spaceAlbumPageActions(
  album: RemoteId, mutations: AssetMutationsPort, scope: CoroutineScope, strings: () -> Strings, say: (String) -> Unit, changed: () -> Unit,
): Map<AssetAction, ActionHandler> = mapOf(
  AssetAction.RemoveFromAlbum to ActionHandler { eligible, selection ->
    val remote = eligible.remote()
    scope.launch {
      selection.leaves(remote)
      val done = mutations.start(Mutation.RemoveFromAlbum(album, remote)).await()
      selection.settled(done.done)
      if (done.done.isNotEmpty()) changed()
      val words = strings()
      say(if (done.isSuccess) words.get(S.remove_from_album_action_prompt, "count" to done.count) else words.get(S.scaffold_body_error_occurred))
    }
  },
)

private fun Eligibility.Enabled.remote(): List<RemoteId> = targets.mapNotNull { it.ref.remote }
