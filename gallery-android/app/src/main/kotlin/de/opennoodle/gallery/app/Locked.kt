package de.opennoodle.gallery.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.AndroidUiDispatcher
import de.opennoodle.gallery.app.platform.AndroidBiometrics
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.api.withoutDevice
import de.opennoodle.gallery.core.db.DatabaseLockedPhotos
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.locked.LiveLockedFolder
import de.opennoodle.gallery.core.rest.locked.LockedFolder
import de.opennoodle.gallery.core.rest.locked.OpenMark
import de.opennoodle.gallery.core.rest.transfer.Downloads
import de.opennoodle.gallery.core.rest.transfer.OutgoingShares
import de.opennoodle.gallery.feature.locked.LockedModel
import de.opennoodle.gallery.feature.locked.LockedPhotos
import de.opennoodle.gallery.feature.locked.LockedPictures
import de.opennoodle.gallery.feature.locked.LockedTransfers
import de.opennoodle.gallery.feature.viewer.ActOutcome
import de.opennoodle.gallery.feature.viewer.ViewerAct
import de.opennoodle.gallery.feature.viewer.ViewerActions
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.time.Duration.Companion.minutes

/** A file that is there while the server may take the session for elevated. */
class MarkFile(private val file: File) : OpenMark {
  override suspend fun isSet(): Boolean = withContext(Dispatchers.IO) { file.exists() }

  override suspend fun set(open: Boolean) = withContext(Dispatchers.IO) {
    if (open) {
      file.parentFile?.mkdirs()
      file.createNewFile()
    } else {
      file.delete()
    }
    Unit
  }
}

/** The locked folder and all that closes it. One per process. */
class LockedVault(
  private val scope: CoroutineScope,
  sessions: StateFlow<SessionState>,
  link: StateFlow<ServerLink?>,
  mark: OpenMark,
  transport: (Session) -> HttpTransport,
  log: (String, AppError) -> Unit,
  val biometrics: AndroidBiometrics,
  port: de.opennoodle.gallery.core.api.SessionPort,
) {
  val folder = LiveLockedFolder(scope, port, link, mark, SystemClock::elapsedRealtime, log = log) { session, request -> transport(session).execute(request) }
  private val account = sessions
  private val main = scope + Dispatchers.Main.immediate
  private val online = link.map { it?.isAvailable == true }.stateIn(scope, SharingStarted.Eagerly, link.value?.isAvailable == true)
  private val gone = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

  /** The app went out of sight while it was open: whoever comes back does not find the folder's page. */
  val leaves: Flow<Unit> = gone
  private var page: LockedModel? = null

  /** What shows the folder is covered for the moment it takes to close. */
  var isCovered by mutableStateOf(false)
    private set

  /** Main thread. */
  fun page(timelines: TimelinePort, context: Flow<ActionContext>, mutations: AssetMutationsPort, transfers: LockedTransfers): LockedModel =
    page ?: LockedModel(main, folder, biometrics, online) {
      val source = timelines.open(TimelineScope.Locked) ?: return@LockedModel null
      LockedPhotos(main, source, (account.value as? SessionState.Active)?.session?.account, context, folder, mutations, transfers)
    }.also { page = it }

  /** The page is not what is seen. Main thread. */
  fun left() = page?.leave() ?: folder.close()

  /** [foreground] false: nothing of the app is seen. [isScreenOn]: asked now, where [screenOn] hears of it. */
  fun watch(foreground: Flow<Boolean>, screenOn: Flow<Boolean>, isScreenOn: () -> Boolean) {
    main.launch { closeOutOfSight(folder, foreground) { gone.tryEmit(Unit) } }
    main.launch { closeWithTheScreen(folder, screenOn, isScreenOn, { isCovered = it }, ::frames) }
  }

  /** Something that has just changed is drawn. With the screen dark there may be no frames, and then nothing to see either. */
  private suspend fun frames() {
    withTimeoutOrNull(FRAMES_MS) { withContext(AndroidUiDispatcher.Main) { repeat(2) { withFrameNanos { } } } }
  }

  companion object {
    /** With the session: nobody else's folder opens with what was kept of this one's. */
    fun sessionEnd(biometrics: AndroidBiometrics, mark: OpenMark) = SessionEndHook { _, reason ->
      if (AccountData.Pin in reason.clears) {
        mark.set(false)
        withContext(Dispatchers.IO) { biometrics.wipe() }
      }
    }
  }
}

/** [onLeft]: it was open. Closed all the same when it is not: a PIN may be on its way, and would open it with nobody looking. */
internal suspend fun closeOutOfSight(folder: LockedFolder, foreground: Flow<Boolean>, onLeft: () -> Unit) = foreground.collect { seen ->
  if (seen) return@collect
  val wasOpen = folder.isOpen.value
  folder.close()
  if (wasOpen) onLeft()
}

/**
 * Closes [folder] when the screen goes off. Android says so late, on a busy phone after the screen is on again, but knows it from the
 * moment the key is pressed: so it is asked while the folder is open. Closing takes all of the folder off the screen, which one frame
 * may need long for: what covers it comes in a frame before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun closeWithTheScreen(
  folder: LockedFolder, screenOn: Flow<Boolean>, isScreenOn: () -> Boolean, cover: (Boolean) -> Unit, frames: suspend () -> Unit,
) {
  val asked = folder.isOpen.transformLatest { open ->
    while (open) {
      if (!isScreenOn()) emit(Unit)
      delay(ASKED_MS)
    }
  }
  merge(screenOn.filter { !it }.map { }, asked).collect {
    // A PIN may be on its way, and would open it.
    if (!folder.isOpen.value) return@collect folder.close()
    try {
      cover(true)
      frames()
      folder.close()
      frames()
    } finally {
      cover(false)
    }
  }
}

private const val ASKED_MS = 100L
private const val FRAMES_MS = 200L

/** Whoever locked it: nothing of a locked photo stays in the caches. */
fun CoroutineScope.forgetLocked(locked: DatabaseLockedPhotos, forget: suspend (List<AssetDetails>) -> Unit) = launch {
  val done = HashSet<RowKey>()
  locked.rows.collect { rows ->
    done.retainAll(rows)
    for (some in (rows - done).chunked(CHUNK)) {
      forget(locked.details(some))
      done += some
    }
  }
}

private const val CHUNK = 500

/** Copies for another app are gone after a while, and not after a day. */
class AppLockedTransfers(
  private val app: Application,
  private val scope: CoroutineScope,
  private val shares: OutgoingShares,
  private val downloads: Downloads,
) : LockedTransfers {
  override suspend fun share(photos: List<AssetDetails>): AppError? {
    val preparing = shares.prepare(// The phone's own file would be pictured in the list of apps, which reads it without asking us.
      photos.map { it.withoutDevice() }, ShareQuality.Original)
    val prepared = try {
      preparing.await()
    } catch (e: CancellationException) {
      preparing.cancel()
      throw e
    } catch (_: Exception) {
      // As the viewer has it for any other photo; thrown on, it would end the app.
      return AppError.Unreachable
    }
    if (prepared.files.isEmpty()) return prepared.error ?: AppError.Gone
    scope.launch {
      delay(KEPT)
      prepared.release()
    }
    app.startActivity(Intent.createChooser(shareIntent(app, prepared.files, isLocked = true), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return null
  }

  override fun download(photos: List<AssetDetails>): Deferred<Int> {
    val download = downloads.start(photos)
    return scope.async { download.await().let { it.failed.size + it.cancelled.size } }
  }

  private companion object {
    val KEPT = 10.minutes
  }
}

/** [base], but for a photo of the locked folder, which goes the ways of the folder's own page ([LockedPhotos]) and no others. */
internal class LockedViewerActions(
  private val base: ViewerActions,
  private val folder: LockedFolder,
  private val mutations: AssetMutationsPort,
  private val transfers: LockedTransfers,
  private val strings: () -> Strings,
) : ViewerActions by base {
  override fun handles(action: ViewerAction) = action == ViewerAction.RemoveFromLockedFolder || base.handles(action)

  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin, scope: TimelineScope?): ActOutcome =
    if (origin == ViewerOrigin.Locked) locked(act, photo) else base.act(act, photo, origin, scope)

  override suspend fun act(act: ViewerAct, photo: AssetDetails, origin: ViewerOrigin): ActOutcome = act(act, photo, origin, null)

  private suspend fun locked(act: ViewerAct, photo: AssetDetails): ActOutcome {
    val asset = listOfNotNull(photo.ref.remote)
    return when (act) {
      ViewerAct.Bar(ViewerButton.Share) -> transfers.share(listOf(photo))?.let { ActOutcome.Failed(it) } ?: ActOutcome.Done
      ViewerAct.Menu(ViewerAction.RemoveFromLockedFolder) -> change(Mutation.Unlock(asset), S.remove_from_lock_folder_action_prompt)
      // There is no trash for them.
      ViewerAct.Menu(ViewerAction.Delete) -> change(Mutation.DeleteForever(asset), S.assets_permanently_deleted_count)
      // Whatever is new is not offered there, and does nothing until somebody has looked at it.
      else -> ActOutcome.Done
    }
  }

  private suspend fun change(mutation: Mutation, told: StringKey): ActOutcome {
    val result = mutations.start(mutation).also(folder::during).await()
    result.error?.let {
      // The server may have closed the folder.
      folder.check()
      return ActOutcome.Failed(it)
    }
    return ActOutcome.Told(strings().get(told, "count" to 1), result.undo?.let { back -> { mutations.start(back).await().error } })
  }
}

/** Of the locked folder alone, and kept nowhere. */
fun lockedPictures(loader: ImageLoader<Bitmap>) = LockedPictures { photo, side ->
  try {
    loader.load(ImageRequest(ImageSubject.Photo.of(photo), ImagePurpose.Cell, side)).picture.asImageBitmap()
  } catch (_: ImageError) {
    null
  }
}
