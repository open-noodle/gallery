package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.SpacePick
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.eligibility
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.pick.AddToSheet
import de.opennoodle.gallery.feature.locked.lockedTexts
import de.opennoodle.gallery.feature.locked.rememberLockPhotos
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * What the viewer's Add and Upload do with the photo it shows, the selection's own ways for one photo: the picker of albums and spaces
 * (`add_action_button.widget.dart`), the locked folder with its question, and the upload the selection bar asks for. Each answers the
 * viewer with what to say, once the sheet or the question is done with.
 */
@Stable
class ViewerAdds(
  private val upload: suspend (List<DeviceKey>) -> Int,
  private val actionContext: () -> ActionContext?,
  private val strings: () -> Strings,
) {
  /** [photos] wait for the picker; [said] gets what it said, null when it was closed. */
  class Adding internal constructor(val photos: List<AssetFacts>, internal val said: CompletableDeferred<String?>)

  /** [eligible] waits for the locked folder's question. */
  class Locking internal constructor(val eligible: Eligibility.Enabled, internal val said: CompletableDeferred<String?>)

  var adding by mutableStateOf<Adding?>(null)
    private set

  var locking by mutableStateOf<Locking?>(null)
    private set

  fun handles(action: ViewerAction) = action in ACTIONS

  fun handles(button: ViewerButton) = button in BUTTONS

  /** What [act] comes to, or null where it is not one of these. */
  suspend fun act(act: ViewerAct, photo: AssetDetails): ActOutcome? = when (act) {
    ViewerAct.Menu(ViewerAction.AddTo) -> told(Adding(listOf(photo.facts()), CompletableDeferred()).also { adding = it }.said) { adding = null }
    ViewerAct.Menu(ViewerAction.MoveToLockedFolder) -> lock(photo)
    ViewerAct.Bar(ViewerButton.Upload) -> {
      val asked = upload(listOfNotNull(photo.ref.device?.takeIf { photo.ref.remote == null }))
      if (asked == 0) ActOutcome.Done else ActOutcome.Told(strings().get(S.actions_uploading, "count" to asked))
    }
    else -> null
  }

  private suspend fun lock(photo: AssetDetails): ActOutcome {
    val context = actionContext() ?: return ActOutcome.Done
    val eligible = (eligibility(AssetAction.Lock, listOf(photo.facts()), Surface.Photos(Surface.Origin.Other), context) as? Eligibility.Enabled)
      ?.takeIf { it.verb == ActionVerb.Lock } ?: return ActOutcome.Done
    return told(Locking(eligible, CompletableDeferred()).also { locking = it }.said) { locking = null }
  }

  /** Waits for [said]; the viewer closing in the meantime takes the sheet or the question with it. */
  private suspend fun told(said: CompletableDeferred<String?>, done: () -> Unit): ActOutcome = try {
    said.await()?.let { ActOutcome.Told(it) } ?: ActOutcome.Done
  } finally {
    done()
  }

  private companion object {
    val ACTIONS = setOf(ViewerAction.AddTo, ViewerAction.MoveToLockedFolder)
    val BUTTONS = setOf(ViewerButton.Upload)
  }
}

/** The picker and the question of [adds], over the viewer. */
@Composable
fun ViewerAddsLayer(
  adds: ViewerAdds,
  collections: CollectionsPort,
  context: Flow<CollectionContext?>,
  spacePick: Flow<SpacePick>,
  pictures: CollectionPictures,
  mutations: AssetMutationsPort,
) {
  val strings = LocalStrings.current
  // What came of it is said by the viewer.
  val lock = rememberLockPhotos(mutations, SAID_BY_VIEWER)
  adds.locking?.let { asked ->
    LaunchedEffect(asked) {
      lock.start(asked.eligible, onEnd = { asked.said.complete(lockedTexts(it, strings).joinToString(" ")) }, onDeclined = { asked.said.complete(null) })
    }
  }
  val adding = adds.adding ?: return
  val known by context.collectAsStateWithLifecycle(null)
  val pick by spacePick.collectAsStateWithLifecycle(SpacePick.Default)
  known?.let {
    AddToSheet(
      adding.photos, collections, it, pick, pictures,
      onAdded = { added -> adding.said.complete(added.text) },
      onDismiss = { adding.said.complete(null) },
    )
  }
}

private val SAID_BY_VIEWER: suspend (de.opennoodle.gallery.core.api.MutationResult, Strings) -> Unit = { _, _ -> }

/** [base], and what [adds] does beyond it: the viewer's Add and Upload. */
internal class AddingViewerActions(private val base: ViewerActions, private val adds: ViewerAdds) : ViewerActions by base {
  override fun handles(action: ViewerAction) = adds.handles(action) || base.handles(action)

  override fun handles(button: ViewerButton) = adds.handles(button) || base.handles(button)

  // Asks this one's handles, not the base's.
  override fun addEntries(context: de.opennoodle.gallery.core.api.ViewerContext) = super.addEntries(context)

  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin, scope: TimelineScope?): ActOutcome =
    adds.act(act, photo) ?: base.act(act, photo, origin, scope)

  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = adds.act(act, photo) ?: base.act(act, photo, origin)
}

/** The viewer's Add and Upload for this session's photos. */
@Composable
fun rememberViewerAdds(core: AppCore): ViewerAdds {
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val strings by androidx.compose.runtime.rememberUpdatedState(LocalStrings.current)
  return androidx.compose.runtime.remember(core) {
    val context = core.actionContext.stateIn(scope, SharingStarted.Eagerly, null)
    ViewerAdds(core.actionTransfers::upload, { context.value }) { strings }
  }
}

/** Its picker and question, with this session's albums, spaces and mutations. */
@Composable
fun ViewerAddsLayer(adds: ViewerAdds, core: AppCore) {
  val pick = androidx.compose.runtime.remember(core) { core.appSettings.state.map { it.spacePick } }
  ViewerAddsLayer(adds, core.collections, core.collectionContext, pick, core.collectionPictures, core.mutations)
}
