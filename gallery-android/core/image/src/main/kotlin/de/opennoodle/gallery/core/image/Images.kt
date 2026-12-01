package de.opennoodle.gallery.core.image

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.Process
import android.os.SystemClock
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.fetchMedia
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Every picture of the app. One per process; screens take [pages] and [tiles] from it and close them.
 *
 * On the disk are thumbnails and previews, in the cache folder the system may empty. In memory are small [squares] and what the
 * open screens hold; all of it goes when the app leaves the screen ([onTrimMemory]).
 */
class Images(
  context: Context,
  private val scope: CoroutineScope,
  private val settings: ImageSettings,
  server: ServerImages,
  link: Flow<ServerLink?>,
) {
  constructor(context: Context, scope: CoroutineScope, settings: ImageSettings, connection: ServerConnection, session: () -> Session?) : this(
    context, scope, settings,
    ServerImages { location ->
      val current = session() ?: throw AppException(AppError.Unauthorized)
      connection.fetchMedia(current, location.path, location.query)
    },
    connection.link,
  )

  private val folder = folder(context)
  private val thumbnails = DiskCache(File(folder, "thumbnails"), settings.thumbnailBytes.value)
  private val previews = DiskCache(File(folder, "previews"), settings.previewBytes.value)

  // The screen's own threads come first: these wait while it draws.
  private val threads = Executors.newFixedThreadPool(WORKERS, object : java.util.concurrent.ThreadFactory {
    private val number = AtomicInteger()
    override fun newThread(work: Runnable) = Thread({
      Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
      work.run()
    }, "pictures-${number.incrementAndGet()}").apply { isDaemon = true }
  }).asCoroutineDispatcher()

  private val decodes = maxOf(2, Runtime.getRuntime().availableProcessors() / 2)
  val squares = Squares(BitmapGraphics)
  val loader = ImageLoader(
    scope, server, AndroidDeviceImages(context, threads, decodes), AndroidDecode, thumbnails, previews, { settings.preferRemote.value },
    io = Dispatchers.IO.limitedParallelism(4), cpu = threads, decodes = decodes,
  )

  private val open = ArrayList<Open>()

  private interface Open {
    fun recovered()
    fun release()
  }

  init {
    scope.launch { settings.thumbnailBytes.collect { thumbnails.limit = it } }
    scope.launch { settings.previewBytes.collect { previews.limit = it } }
    scope.launch(Dispatchers.Main) {
      link.map { it?.isAvailable == true }.distinctUntilChanged().collectLatest { available ->
        if (available) synchronized(open) { open.toList() }.forEach { it.recovered() }
      }
    }
  }

  /** Main thread. [onReady] may come on any. */
  fun pages(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Pages<Bitmap> {
    val pages = Pages(scope, BitmapGraphics, photosOf(details), ::cell, squares, threads, SystemClock::uptimeMillis, WORKERS, onReady)
    register(object : Open {
      override fun recovered() = pages.recovered()
      override fun release() = pages.clear()
    }, pages::onClose)
    return pages
  }

  /** Main thread. [onReady] may come on any. */
  fun tiles(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Tiles<Bitmap> {
    val tiles = Tiles(scope, BitmapGraphics, photosOf(details), ::cell, BitmapGraphics::hash, squares, threads, SystemClock::uptimeMillis, WORKERS, onReady)
    register(object : Open {
      override fun recovered() = tiles.recovered()
      override fun release() = tiles.clear()
    }, tiles::onClose)
    return tiles
  }

  /** Photos large on cards: not cut to a square, as [tiles] of cells are. Main thread; [onReady] may come on any. */
  fun covers(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Tiles<Bitmap> {
    val tiles = Tiles(scope, BitmapGraphics, photosOf(details), ::cover, BitmapGraphics::hash, squares, threads, SystemClock::uptimeMillis, WORKERS / 2, onReady)
    register(object : Open {
      override fun recovered() = tiles.recovered()
      override fun release() = tiles.clear()
    }, tiles::onClose)
    return tiles
  }

  /** Main thread. Out of sight nothing is held; under pressure in front the squares go. */
  fun onTrimMemory(level: Int) {
    if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
      synchronized(open) { open.toList() }.forEach { it.release() }
      squares.clear()
    } else {
      squares.trim(squares.bytes / 2)
    }
  }

  /** "Clear image cache". Main thread, for what is in memory. */
  suspend fun clear() {
    loader.clear()
    synchronized(open) { open.toList() }.forEach { it.release() }
    squares.clear()
  }

  /** They were locked: neither on the disk nor in memory. Main thread, for what is in memory. */
  suspend fun forget(photos: Collection<AssetDetails>) {
    if (photos.isEmpty()) return
    loader.forget(photos.map(ImageSubject.Photo::of))
    squares.clear()
  }

  /** Bytes on the disk. Blocking. */
  fun diskBytes(): Long = thumbnails.size + previews.size

  /** What belongs to an account goes with it. */
  val sessionEnd = SessionEndHook { _, reason ->
    if (AccountData.Caches in reason.clears) withContext(Dispatchers.Main) { clear() }
  }

  private fun photosOf(details: suspend (List<RowKey>) -> List<AssetDetails>): suspend (List<RowKey>) -> List<ImageSubject.Photo> =
    { rows -> details(rows).map(ImageSubject.Photo::of) }

  private suspend fun cell(photo: ImageSubject.Photo, side: Int) = loader.load(ImageRequest(photo, ImagePurpose.Cell, side))

  private suspend fun cover(photo: ImageSubject.Photo, side: Int) = loader.load(ImageRequest(photo, coverPurpose(side), side))

  private fun register(entry: Open, onClose: (() -> Unit) -> Unit) {
    synchronized(open) { open += entry }
    onClose { synchronized(open) { open -= entry } }
  }

  companion object {
    private const val WORKERS = 8

    private fun folder(context: Context) = File(context.cacheDir, "pictures")

    /** What [sessionEnd] does, before there are any. */
    suspend fun wipe(context: Context, reason: SessionEnd) {
      if (AccountData.Caches in reason.clears) withContext(Dispatchers.IO) { folder(context).deleteRecursively() }
    }
  }
}
