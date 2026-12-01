package de.opennoodle.gallery.app

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.graphics.asImageBitmap
import de.opennoodle.gallery.app.platform.AndroidBiometrics
import de.opennoodle.gallery.app.platform.shareIntent
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.ShareQuality
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.db.DatabaseLockedPhotos
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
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

  /** Main thread. */
  fun page(timelines: TimelinePort, context: Flow<ActionContext>, mutations: AssetMutationsPort, transfers: LockedTransfers): LockedModel =
    page ?: LockedModel(main, folder, biometrics, online) {
      val source = timelines.open(TimelineScope.Locked) ?: return@LockedModel null
      LockedPhotos(main, source, (account.value as? SessionState.Active)?.session?.account, context, folder, mutations, transfers)
    }.also { page = it }

  /** The page is not what is seen. Main thread. */
  fun left() = page?.leave() ?: folder.close()

  /** [foreground] false: nothing of the app is seen. */
  fun watch(foreground: Flow<Boolean>, screenOn: Flow<Boolean>) {
    main.launch { closeOutOfSight(folder, foreground) { gone.tryEmit(Unit) } }
    main.launch { screenOn.collect { if (!it) folder.close() } }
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
    val preparing = shares.prepare(photos.map { it.onServerOnly() }, ShareQuality.Original)
    val prepared = try {
      preparing.await()
    } catch (e: Throwable) {
      preparing.cancel()
      throw e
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

  /** The phone's own file would be pictured in the list of apps, which reads it without asking us. */
  private fun AssetDetails.onServerOnly() = AssetDetails(
    AssetRef(ref.row, ref.remote), owner, kind, name, createdAt, localDateTime, width, height, durationMs, isFavorite, isEdited, motionVideo, isMotion, isAnimated, visibility, deletedAt,
    uploadedAt, stack, library, thumbHash, null, orientation,
  )

  private companion object {
    val KEPT = 10.minutes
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
