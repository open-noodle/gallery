package de.opennoodle.gallery.app

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.Selection
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.rest.links.LinkDraft
import de.opennoodle.gallery.core.rest.transfer.Downloads
import de.opennoodle.gallery.core.rest.transfer.OutgoingShares
import de.opennoodle.gallery.feature.actions.ActionHandler
import de.opennoodle.gallery.feature.actions.ActionPorts
import de.opennoodle.gallery.feature.actions.ActionTransfers
import de.opennoodle.gallery.feature.actions.Downloaded
import de.opennoodle.gallery.feature.actions.SelectionActions
import de.opennoodle.gallery.feature.actions.SelectionActionsLayer
import de.opennoodle.gallery.feature.actions.Shared
import de.opennoodle.gallery.feature.collections.pick.AddToSheet
import de.opennoodle.gallery.feature.create.tooFew
import de.opennoodle.gallery.feature.locked.rememberLockPhotos
import de.opennoodle.gallery.feature.viewer.TagPicker
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The bar of a selection on any page: [surface] says what it offers. The actions of other slices that are there join it here:
 * the locked folder (30), locations (24), links (26), albums and spaces, dates and tags (23), turns (34) and
 * troubleshooting. [ownBar]: the page draws a bar of its own (an album, a space, a space's album); this one stands only above the
 * search's field while the page is searched, and runs what typing offers. [pageActions]: what that page's own bar
 * runs beyond these, given how to say what came of it ([albumPageActions] and the like). [addExcept]: the space the page shows, which
 * its add-to picker leaves out.
 */
@Composable
fun BoxScope.PhotoActions(
  core: AppCore, selection: Selection, surface: Surface, details: suspend (List<RowKey>) -> List<AssetDetails>, bottom: Dp, open: (Route) -> Unit,
  ownBar: Boolean = false,
  pageActions: ((say: (String) -> Unit) -> Map<AssetAction, ActionHandler>)? = null,
  addExcept: RemoteId? = null,
) {
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  val lock = rememberLockPhotos(core.mutations, messages)
  var placing by remember { mutableStateOf<List<RemoteId>?>(null) }
  var adding by remember { mutableStateOf<List<AssetFacts>?>(null) }
  // Kept across process death, as their dialogs are.
  var rotating by rememberSaveable { mutableStateOf<List<String>?>(null) }
  var dating by rememberSaveable { mutableStateOf<List<String>?>(null) }
  var tagging by rememberSaveable { mutableStateOf<List<String>?>(null) }
  val strings = LocalStrings.current
  val handlers = remember(core, lock, open, pageActions) {
    val say: (String) -> Unit = { text -> scope.launch { messages.showSnackbar(text) } }
    mapOf(
      AssetAction.Lock to ActionHandler { eligible, selected ->
        lock.start(eligible, onBegin = { selected.leaves(it.mutation.assets) }, onEnd = { if (it.isSuccess) selected.clear() else selected.settled(it.done) })
      },
      AssetAction.EditLocation to ActionHandler { eligible, _ -> placing = eligible.targets.mapNotNull { it.ref.remote } },
      AssetAction.Rotate to ActionHandler { eligible, _ -> rotating = eligible.targets.mapNotNull { it.ref.remote?.toString() } },
      AssetAction.EditDateTime to ActionHandler { eligible, _ -> dating = eligible.targets.mapNotNull { it.ref.remote?.toString() } },
      AssetAction.Tag to ActionHandler { eligible, _ -> tagging = eligible.targets.mapNotNull { it.ref.remote?.toString() } },
      AssetAction.AddTo to ActionHandler { eligible, _ -> adding = eligible.targets },
      AssetAction.ShareLink to ActionHandler { eligible, selected ->
        scope.launch {
          open(core.linkPhotos.routeOf(LinkDraft.of(eligible.targets, core.viewer())))
          selected.clear()
        }
      },
      AssetAction.CreateCollage to ActionHandler { eligible, selected ->
        scope.launch {
          val collage = collageOf(details(eligible.targets.take(CollageMaker.MAX_CANDIDATES).map { it.ref.row }))
          if (collage == null) return@launch say(strings.get(S.collage_too_few))
          open(collage)
          selected.clear()
        }
      },
      AssetAction.CreateFilm to ActionHandler { eligible, selected ->
        scope.launch {
          val takesVideos = core.films.value?.takesVideos?.value == true
          val film = filmOf(details(eligible.targets.take(Film.MAX_PHOTOS).map { it.ref.row }), takesVideos)
          if (film == null) return@launch say(strings.get(tooFew(takesVideos)))
          open(film)
          selected.clear()
        }
      },
      AssetAction.Troubleshoot to ActionHandler { eligible, _ -> open(Route.Troubleshoot(eligible.targets.single().ref.row)) },
    ) + pageActions?.invoke(say).orEmpty()
  }
  val actions = remember(selection, surface, handlers) {
    SelectionActions(
      scope, selection, surface, core.actionContext, ActionPorts(core.mutations, core.actionTransfers, details) { core.appSettings.state.value.shareQuality },
      handlers,
    )
  }
  // The search on this page acts on its selection, and draws its bar above the field.
  val page = LocalPageNumber.current
  if (page != null) DisposableEffect(core, page, actions) {
    core.pageSelections.put(page, actions)
    onDispose { core.pageSelections.remove(page, actions) }
  }
  SelectionActionsLayer(actions, bottom, messages = messages, showBar = !ownBar && (page == null || core.pageSelections.searched != page))
  dating?.mapNotNull(RemoteId::parse)?.let { assets ->
    EditDateTimeOf(assets, core, onDismiss = { dating = null }) { at ->
      dating = null
      scope.launch {
        val result = core.mutations.start(Mutation.SetDateTime(assets, at)).await()
        if (result.isSuccess) selection.clear() else selection.settled(result.done)
        messages.showSnackbar(if (result.isSuccess) strings.get(S.edit_date_and_time_action_prompt, "count" to result.done.size) else strings.get(S.details_change_failed))
      }
    }
  }
  tagging?.mapNotNull(RemoteId::parse)?.let { assets ->
    TagPicker(core.collections.tags::all, emptySet(), onSave = { picked, made ->
      tagging = null
      scope.launch {
        val result = core.mutations.start(Mutation.AddTags(assets, picked, made)).await()
        if (result.isSuccess) selection.clear() else selection.settled(result.done)
        messages.showSnackbar(if (result.isSuccess) strings.get(S.tagged_assets, "count" to result.count) else strings.get(S.details_change_failed))
      }
    }) { tagging = null }
  }
  placing?.let { assets ->
    EditLocationOf(assets, core, onEdited = { if (it.isSuccess) selection.clear() }) { placing = null }
  }
  rotating?.mapNotNull(RemoteId::parse)?.let { photos ->
    val strings = LocalStrings.current
    RotateChoice(
      onDismiss = { rotating = null },
      onChoose = { degrees ->
        rotating = null
        scope.launch {
          val turned = core.rotate(photos, degrees)?.await() ?: return@launch
          if (turned.failed.isEmpty()) selection.clear() else selection.settled(turned.turned)
          val failed = turned.failed.size.takeIf { it > 0 }?.let { " · " + strings.get(S.rotated_count_failed, "count" to it) }.orEmpty()
          messages.showSnackbar(strings.get(S.rotated_count, "count" to turned.turned.size) + failed)
        }
      },
    )
  }
  adding?.let { photos ->
    val context by core.collectionContext.collectAsStateWithLifecycle(null)
    val settings by core.appSettings.state.collectAsStateWithLifecycle()
    // The picker of albums and spaces.
    context?.let {
      AddToSheet(
        photos, core.collections, it, settings.spacePick, core.collectionPictures,
        onAdded = { added ->
          adding = null
          if (added.clear) selection.clear() else selection.settled(added.done)
          scope.launch { messages.showSnackbar(added.text) }
          added.opened?.let { album -> open(Route.Album(album)) }
        },
        onDismiss = { adding = null },
        except = addExcept,
      )
    }
  }
}

/** A quarter turn either way or a half turn, for the photos of a selection (web `RotateAction`). */
@Composable
private fun RotateChoice(onDismiss: () -> Unit, onChoose: (Int) -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = { Text(tr(S.rotate)) },
    text = {
      Column {
        for ((degrees, label) in listOf(90 to S.rotate_right, 270 to S.rotate_left, 180 to S.rotate_180)) {
          TextButton({ onChoose(degrees) }, Modifier.fillMaxWidth().testTag("rotate-$degrees")) { Text(tr(label), Modifier.fillMaxWidth()) }
        }
      }
    },
    confirmButton = {},
    dismissButton = { TextButton(onDismiss) { Text(tr(S.cancel)) } },
  )
}

/** The core's transfers, as the bar asks for them; the list of apps is the system's. */
class AppActionTransfers(
  private val app: Application,
  private val scope: CoroutineScope,
  private val shares: OutgoingShares,
  private val downloads: Downloads,
  private val backup: BackupEngine,
  private val tasks: TaskProgressStore,
) : ActionTransfers {
  override suspend fun share(photos: List<AssetDetails>, quality: ShareQuality, onProgress: (Float?) -> Unit): Shared {
    val id = MutableStateFlow<TaskId?>(null)
    val preparing = shares.prepare(photos, quality) { id.value = it }
    val following = scope.launch {
      val task = id.first { it != null }!!
      tasks.tasks.collect { all ->
        val running = all[task]?.state as? TaskState.Running ?: return@collect
        onProgress(running.total?.takeIf { it > 0 }?.let { running.done.toFloat() / it })
      }
    }
    val prepared = try {
      preparing.await()
    } catch (e: CancellationException) {
      preparing.cancel()
      throw e
    } finally {
      following.cancel()
    }
    if (prepared.files.isEmpty()) return Shared(0, prepared.failed, prepared.error)
    app.startActivity(Intent.createChooser(shareIntent(app, prepared.files), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    // Who reads them says nothing: copies go at the next start, or after a day (OutgoingShares).
    return Shared(prepared.files.size, prepared.failed, prepared.error)
  }

  override fun download(photos: List<AssetDetails>): Deferred<Downloaded> {
    val started = downloads.start(photos)
    return scope.async {
      val result = started.await()
      Downloaded(result.done.size, result.failed.size, result.cancelled.size, result.alreadyHere, result.failed.values.firstOrNull())
    }
  }

  override suspend fun upload(files: List<DeviceKey>): Int = backup.request(files).size
}
