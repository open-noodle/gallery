package de.opennoodle.gallery.app

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.platform.IncomingReader
import de.opennoodle.gallery.app.platform.Received
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.TaskId
import de.opennoodle.gallery.core.api.TaskKind
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.api.albumsToAddTo
import de.opennoodle.gallery.core.api.spacesToAddTo
import de.opennoodle.gallery.core.backup.BackupEngine
import de.opennoodle.gallery.core.backup.Destination
import de.opennoodle.gallery.core.backup.SharedFile
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.feature.incoming.BatchStore
import de.opennoodle.gallery.feature.incoming.IncomingActions
import de.opennoodle.gallery.feature.incoming.IncomingKeeper
import de.opennoodle.gallery.feature.incoming.IncomingModel
import de.opennoodle.gallery.feature.incoming.IncomingPage
import de.opennoodle.gallery.feature.incoming.IncomingUploads
import de.opennoodle.gallery.feature.incoming.OpenedFilePage
import de.opennoodle.gallery.feature.incoming.Purpose
import de.opennoodle.gallery.feature.incoming.SharedUpload
import de.opennoodle.gallery.feature.incoming.Target
import de.opennoodle.gallery.feature.incoming.UploadState
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What other apps hand over (slice 31): kept where nothing is backed up, uploaded by the one uploader as files that were shared, and
 * gone when their page is left and nothing of them is on its way, or a day later.
 */
class AppIncoming(app: Application, private val scope: CoroutineScope, backup: BackupEngine, tasks: TaskProgressStore, strings: () -> Strings) {
  val store = BatchStore(app.noBackupFilesDir.resolve("incoming"))
  val uploads: IncomingUploads = EngineUploads(backup, tasks, strings)
  private val keeper = IncomingKeeper(scope, store, uploads)
  private val reader = IncomingReader(app, store)
  private val seen = HashSet<String>()

  init {
    scope.launch(Dispatchers.IO) {
      store.sweep()
      keeper.start()
    }
  }

  /** Copies what [received] names, and says which page shows it; it is shown at once, being copied. */
  suspend fun receive(received: Received, open: (Route) -> Unit) {
    val batch = withContext(Dispatchers.IO) { store.create(received.purpose) }
    open(if (received.purpose == Purpose.View) Route.OpenedFile(batch.id) else Route.Incoming(batch.id))
    withContext(Dispatchers.IO) { reader.copy(batch, received) }
  }

  fun read(intent: android.content.Intent): Received? = reader.received(intent)

  /** Whatever took a page of a batch away, back, another page or the end of a session, leaves it. */
  fun follow(navigation: Navigation) {
    val shown = navigation.pages.mapNotNull { batchOf(it.route) }.toSet()
    for (gone in seen - shown) keeper.left(gone)
    seen.retainAll(shown)
    seen += shown
  }

  private fun batchOf(route: Route) = (route as? Route.Incoming)?.batch ?: (route as? Route.OpenedFile)?.batch
}

/** The uploader, as these pages see it: a request is a task of its own, and after a restart the journal says which are not over. */
private class EngineUploads(private val backup: BackupEngine, private val tasks: TaskProgressStore, private val strings: () -> Strings) : IncomingUploads {
  override suspend fun request(files: List<SharedUpload>, target: Target?): List<String> {
    val to = listOfNotNull(target?.let { t -> RemoteId.parse(t.id)?.let { if (t.kind == Target.Kind.Space) Destination.Space(it) else Destination.Album(it) } })
    val shared = files.map { SharedFile(it.path, it.name, if (it.isVideo) DeviceFileType.Video else DeviceFileType.Image, it.createdAt) }
    return backup.requestShared(shared, to).map { it.id }
  }

  override suspend fun cancel(tasks: List<String>) = backup.cancel(tasks.map { TaskId(TaskKind.Upload, it) })

  override val states: Flow<Map<String, UploadState>> = flow {
    val before = backup.requested()
    emitAll(
      tasks.tasks.map { now ->
        (before + now.mapValues { it.value.state }).filterKeys { it.kind == TaskKind.Upload }.mapNotNull { (id, state) -> stateOf(state)?.let { id.id to it } }.toMap()
      },
    )
  }

  private fun stateOf(state: TaskState): UploadState? = when (state) {
    TaskState.Waiting -> UploadState.Waiting
    is TaskState.Running -> UploadState.Running(state.total?.takeIf { it > 0 }?.let { state.done.toFloat() / it })
    is TaskState.Done -> UploadState.Uploaded
    is TaskState.Failed -> UploadState.Failed(reasonOf(state.error))
    TaskState.Cancelled -> null
  }

  private fun reasonOf(error: AppError): String? = when (error) {
    is AppError.Validation -> ServerText.lines(error.message)?.takeIf { it.isNotBlank() }
    AppError.Gone -> strings().get(S.incoming_unreadable)
    else -> null
  }
}

/** Shared files to upload, or one file to show with Upload. Somebody else may have the phone: then nothing of it is shown. */
@Composable
fun IncomingDestination(route: Route, core: AppCore, settings: AppSettings, leave: () -> Unit) {
  val scope = rememberCoroutineScope()
  val batch = (route as? Route.Incoming)?.batch ?: (route as Route.OpenedFile).batch
  val model = remember(core, batch) {
    val online = core.connection.link.map { it?.isAvailable == true }.stateIn(scope, SharingStarted.Eagerly, core.connection.link.value?.isAvailable == true)
    val may = combine(core.sessions.state, core.appSettings.state) { session, now -> session is SessionState.Active && !now.readOnly }
      .stateIn(scope, SharingStarted.Eagerly, false)
    IncomingModel(scope, core.incoming.store, core.incoming.uploads, batch, online, may)
  }
  val state by model.state.collectAsStateWithLifecycle()
  val actions = remember(model) {
    object : IncomingActions {
      override fun upload() = model.upload()
      override fun retry() = model.retry()
      override fun choose(target: Target?) = model.choose(target)
      override fun leave() = leave()
    }
  }
  if (settings.readOnly) return androidx.compose.runtime.LaunchedEffect(batch) { leave() }
  if (route is Route.OpenedFile) {
    OpenedFilePage(state, state?.rows?.firstOrNull()?.let { core.incoming.store.fileOf(batch, it.file.index) }, actions)
  } else {
    val targets by remember(core) { targetsOf(core) }.collectAsStateWithLifecycle(null)
    IncomingPage(state, targets, { core.incoming.store.fileOf(batch, it.index) }, actions)
  }
}

/** What uploads may go into: the albums the viewer may add to, and the spaces where they may add photos of their own. */
private fun targetsOf(core: AppCore): Flow<List<Target>> = combine(core.collections.albums, core.collections.spaces, core.collectionContext) { albums, spaces, context ->
  if (context.policy.readOnly || context.viewer == null) emptyList()
  else spacesToAddTo(spaces, context).map { Target(Target.Kind.Space, "${it.id}", ServerText.line(it.name)) } +
    albumsToAddTo(albums).sortedBy { it.name.lowercase() }.map { Target(Target.Kind.Album, "${it.id}", ServerText.line(it.name)) }
}
