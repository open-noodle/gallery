package de.opennoodle.gallery.feature.collections.pick

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import de.opennoodle.gallery.core.api.AddResult
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.MAX_SPACE_ASSETS
import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.SpacePickProblem
import de.opennoodle.gallery.core.api.SpaceTargets
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.spaceTargets
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.feature.collections.CollectionIcons
import de.opennoodle.gallery.feature.collections.PhotoGrid
import de.opennoodle.gallery.feature.collections.PhotosPage
import de.opennoodle.gallery.feature.collections.ScopePhotos
import de.opennoodle.gallery.feature.collections.SelectionBar
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The viewer's photos, to put into [target]. Those of an album that are in it already are selected and cannot be taken out
 * (`drift_asset_selection_timeline`, appendix A).
 */
class AddPhotosModel(
  scope: CoroutineScope,
  private val collections: CollectionsPort,
  timelines: TimelinePort,
  val target: CollectionTarget,
  account: () -> AccountKey? = { null },
  files: SelectionFiles? = null,
) {
  val photos = ScopePhotos(scope, timelines, TimelineScope.Main(LibraryView.Both), account, files) {
    if (target is CollectionTarget.Album) collections.rowsOf(target.album) else emptySet()
  }

  /**
   * What of [selected] goes: for a space the viewer's own, and why none where none can. What is in the album already is never among
   * [selected]: the selection does not take it.
   */
  fun going(selected: List<AssetFacts>, context: CollectionContext, pick: SpacePick): Pair<List<AssetFacts>, SpacePickProblem?> {
    if (target is CollectionTarget.Album) return selected to null
    return when (val targets = spaceTargets(selected, context.viewer, pick)) {
      is SpaceTargets.Blocked -> emptyList<AssetFacts>() to targets.problem
      is SpaceTargets.Open -> targets.assets to null
    }
  }

  suspend fun add(photos: List<AssetFacts>): AddResult = collections.add(target, photos.map { it.ref }).await()
}

/** Says what came of it, in the words of the page it was opened from. */
internal fun addedText(target: CollectionTarget, result: AddResult, asked: Int, strings: Strings): String = when (target) {
  is CollectionTarget.Album -> albumMessage(result, null, strings)
  is CollectionTarget.Space -> spaceMessage(result, asked, false, strings)
  is CollectionTarget.SpaceAlbum -> spaceMessage(result, asked, true, strings)
}

@Composable
fun AddPhotosPage(model: AddPhotosModel, grid: PhotoGrid, context: CollectionContext, pick: SpacePick, onBack: () -> Unit, onDone: (String) -> Unit) {
  val messages = remember { SnackbarHostState() }
  val scope = rememberCoroutineScope()
  val strings = LocalStrings.current
  val haptics = LocalHaptics.current
  var busy by remember { mutableStateOf(false) }
  // A picking flow, not a page of the library: no search from its bar (search spec 4.7, table 4).
  androidx.compose.runtime.CompositionLocalProvider(de.opennoodle.gallery.ui.design.shell.LocalSelectionSearch provides null) {
    PhotosPage(
      tr(S.select_photos), model.photos, grid, onBack, messages, tapSelects = true,
      bar = SelectionBar { selected, selection ->
        val (going, problem) = model.going(selected.facts, context, pick)
        // The one main action of the page.
        MainButton(
          tr(S.add) + if (going.isEmpty()) "" else " (${going.size})",
          {
            busy = true
            scope.launch {
              val result = model.add(going)
              busy = false
              // Back to the album once anything went: what the server refused is said, not kept selected (Flutter closes first).
              val went = result.isSuccess || result.hasAdded
              haptics.play(if (went) Haptic.Confirm else Haptic.Reject)
              val text = addedText(model.target, result, going.size, strings)
              if (went) {
                selection.clear()
                onDone(text)
              } else {
                selection.settled(result.added + result.already)
                messages.showSnackbar(text)
              }
            }
          },
          Modifier.testTag("add-photos-done"), going.isNotEmpty() && context.isOnline, busy, CollectionIcons.Add, fill = false,
        )
        LaunchedEffect(problem) {
          if (problem != null) messages.showSnackbar(strings.get(if (problem == SpacePickProblem.TooMany) S.spaces_hidden_too_many_assets else S.spaces_hidden_non_owned_selection, "count" to MAX_SPACE_ASSETS))
        }
      },
    ) { }
  }
}
