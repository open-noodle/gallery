package de.opennoodle.gallery.app

import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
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
import de.opennoodle.gallery.feature.locked.rememberLockPhotos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The bar of a selection on any page: [surface] says what it offers. The actions of other slices that are there join it here:
 * the locked folder (30), locations (24), links (26), albums and spaces (17 to 19) and troubleshooting. Tags and dates come with 23.
 */
@Composable
fun BoxScope.PhotoActions(
  core: AppCore, selection: Selection, surface: Surface, details: suspend (List<RowKey>) -> List<AssetDetails>, bottom: Dp, open: (Route) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val messages = remember { SnackbarHostState() }
  val lock = rememberLockPhotos(core.mutations, messages)
  var placing by remember { mutableStateOf<List<RemoteId>?>(null) }
  var adding by remember { mutableStateOf<List<AssetFacts>?>(null) }
  val handlers = remember(core, lock, open) {
    mapOf(
      AssetAction.Lock to ActionHandler { eligible, selected ->
        lock.start(eligible, onBegin = { selected.leaves(it.mutation.assets) }, onEnd = { if (it.isSuccess) selected.clear() else selected.settled(it.done) })
      },
      AssetAction.EditLocation to ActionHandler { eligible, _ -> placing = eligible.targets.mapNotNull { it.ref.remote } },
      AssetAction.AddTo to ActionHandler { eligible, _ -> adding = eligible.targets },
      AssetAction.ShareLink to ActionHandler { eligible, selected ->
        scope.launch {
          open(core.linkPhotos.routeOf(LinkDraft.of(eligible.targets, core.viewer())))
          selected.clear()
        }
      },
      AssetAction.Troubleshoot to ActionHandler { eligible, _ -> open(Route.Troubleshoot(eligible.targets.single().ref.row)) },
    )
  }
  val actions = remember(selection, surface, handlers) {
    SelectionActions(
      scope, selection, surface, core.actionContext, ActionPorts(core.mutations, core.actionTransfers, details) { core.appSettings.state.value.shareQuality },
      handlers,
    )
  }
  SelectionActionsLayer(actions, bottom, messages = messages)
  placing?.let { assets ->
    EditLocationOf(assets, core, onEdited = { if (it.isSuccess) selection.clear() }) { placing = null }
  }
  adding?.let { photos ->
    val context by core.collectionContext.collectAsStateWithLifecycle(null)
    val settings by core.appSettings.state.collectAsStateWithLifecycle()
    // Slices 17 to 19: the picker of albums and spaces.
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
      )
    }
  }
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
