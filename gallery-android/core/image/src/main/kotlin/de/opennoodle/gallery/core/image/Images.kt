package de.opennoodle.gallery.core.image

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Process
import android.os.SystemClock
import de.opennoodle.gallery.core.api.AccountData
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.withoutDevice
import de.opennoodle.gallery.core.api.ImageSettings
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionEndHook
import de.opennoodle.gallery.core.api.clears
import de.opennoodle.gallery.core.model.RowKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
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
  private val server: ServerImages,
  link: Flow<ServerLink?>,
) {
  val budgets = ImageBudgets.of(context)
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
  private val disk = Dispatchers.IO.limitedParallelism(1)
  private val store = SquareStore(File(folder, "squares"), Squares.BYTES, SQUARES)
  val squares = Squares(BitmapGraphics, budgets.squares, store) { work -> scope.launch(disk) { work() } }
  private val device = AndroidDeviceImages(context, threads, decodes)
  val loader = ImageLoader(
    scope, server, device, AndroidDecode, thumbnails, previews, { settings.preferRemote.value },
    io = Dispatchers.IO.limitedParallelism(4), cpu = threads, decodes = decodes,
  )

  private val open = ArrayList<Open>()

  private interface Open {
    fun recovered()
    fun release()

    /** Half of what can be made anew. */
    fun trim()
  }

  init {
    // The first photos do not wait for the list of what is on the disk; making room later does not either.
    scope.launch(disk) {
      delay(SETTLED)
      thumbnails.prepare()
      previews.prepare()
    }
    scope.launch { settings.thumbnailBytes.collect { thumbnails.limit = it } }
    scope.launch { settings.previewBytes.collect { previews.limit = it } }
    scope.launch(Dispatchers.Main) {
      link.map { it?.isAvailable == true }.distinctUntilChanged().collectLatest { available ->
        if (available) synchronized(open) { open.toList() }.forEach { it.recovered() }
      }
    }
  }

  /**
   * The file of a photo that moves by itself, from wherever it can be had. Null when that does not move, as an edited one may not.
   * Kept nowhere, like every original. Fails with an [ImageError].
   */
  suspend fun animation(photo: ImageSubject.Photo, side: Int): AnimatedImageDrawable? {
    var error: ImageError? = null
    for (location in locations(ImageRequest(photo, ImagePurpose.Original, side), settings.preferRemote.value)) {
      try {
        val bytes = (location as? ImageLocation.Server)?.let { server.fetch(it) }
        return withContext(threads) {
          val source = if (location is ImageLocation.Device) device.source(location) else ImageDecoder.createSource(ByteBuffer.wrap(bytes!!))
          AndroidDecode.animation(source, side)
        }
      } catch (e: Exception) {
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        error = ImageError.of(e)
      }
    }
    throw error ?: ImageError.Missing()
  }

  /** Main thread. [onReady] may come on any. */
  fun pages(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Pages<Bitmap> {
    val pages = Pages(scope, BitmapGraphics, photosOf(details), ::cell, squares, threads, SystemClock::uptimeMillis, WORKERS, near = ::nearCell, onReady = onReady)
    register(object : Open {
      override fun recovered() = pages.recovered()
      override fun release() = pages.clear()
      override fun trim() = Unit
    }, pages::onClose)
    return pages
  }

  /** Main thread. [onReady] may come on any. */
  fun tiles(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Tiles<Bitmap> {
    val tiles = Tiles(scope, BitmapGraphics, photosOf(details), ::cell, { BitmapGraphics.toScreen(BitmapGraphics.hash(it)) }, squares, threads, SystemClock::uptimeMillis, WORKERS, near = ::nearCell, onReady = onReady)
    tiles.budget = budgets.tiles
    register(object : Open {
      override fun recovered() = tiles.recovered()
      override fun release() = tiles.clear()
      override fun trim() = tiles.trim(tiles.bytes / 2)
    }, tiles::onClose)
    return tiles
  }

  /** Photos large on cards: not cut to a square, as [tiles] of cells are. Main thread; [onReady] may come on any. */
  fun covers(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Tiles<Bitmap> {
    val tiles = Tiles(scope, BitmapGraphics, photosOf(details), ::cover, BitmapGraphics::hash, squares, threads, SystemClock::uptimeMillis, WORKERS / 2, near = ::nearCover, onReady = onReady)
    register(object : Open {
      override fun recovered() = tiles.recovered()
      override fun release() = tiles.clear()
      override fun trim() = tiles.trim(tiles.bytes / 2)
    }, tiles::onClose)
    return tiles
  }

  /**
   * Photos at their own shape, where the nearest level of a timeline shows each one whole: [tiles] of cells are cut to a square.
   * Only those asked for are held, at most [ImageBudgets.tiles] of them, and the grid lets them go at its other levels. Main thread;
   * [onReady] may come on any.
   */
  fun wholes(details: suspend (List<RowKey>) -> List<AssetDetails>, onReady: () -> Unit): Tiles<Bitmap> {
    val tiles = Tiles(scope, BitmapGraphics, photosOf(details), ::whole, { BitmapGraphics.toScreen(BitmapGraphics.hash(it)) }, squares, threads, SystemClock::uptimeMillis, WORKERS / 2, near = ::nearWhole, onReady = onReady)
    tiles.budget = budgets.tiles
    register(object : Open {
      override fun recovered() = tiles.recovered()
      override fun release() = tiles.clear()
      override fun trim() = tiles.trim(tiles.bytes / 2)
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
      synchronized(open) { open.toList() }.forEach { it.trim() }
    }
  }

  /** "Clear image cache". Main thread, for what is in memory. */
  suspend fun clear() {
    loader.clear()
    synchronized(open) { open.toList() }.forEach { it.release() }
    squares.clear()
    withContext(disk) { squares.wipe() }
  }

  /** They were locked: neither on the disk nor in memory. */
  suspend fun forget(photos: Collection<AssetDetails>) {
    if (photos.isEmpty()) return
    // Small copies were made with the phone's copy there or not: each is another version.
    val all = photos.flatMap { listOf(ImageSubject.Photo.of(it), ImageSubject.Photo.of(it.withoutDevice())) }
    loader.forget(all)
    withContext(disk) { squares.forget(all) }
  }

  /** Bytes on the disk. Blocking. */
  fun diskBytes(): Long = thumbnails.size + previews.size + store.size

  /** What belongs to an account goes with it. */
  val sessionEnd = SessionEndHook { _, reason ->
    if (AccountData.Caches in reason.clears) withContext(Dispatchers.Main) { clear() }
  }

  private fun photosOf(details: suspend (List<RowKey>) -> List<AssetDetails>): suspend (List<RowKey>) -> List<ImageSubject.Photo> =
    { rows -> details(rows).map(ImageSubject.Photo::of) }

  private suspend fun cell(photo: ImageSubject.Photo, side: Int, isLater: () -> Boolean) = loader.load(ImageRequest(photo, ImagePurpose.Cell, side), isLater)

  private suspend fun nearCell(photo: ImageSubject.Photo, side: Int) = loader.near(ImageRequest(photo, ImagePurpose.Cell, side))

  private suspend fun whole(photo: ImageSubject.Photo, side: Int, isLater: () -> Boolean) = loader.load(ImageRequest(photo, ImagePurpose.Whole, side), isLater)

  private suspend fun nearWhole(photo: ImageSubject.Photo, side: Int) = loader.near(ImageRequest(photo, ImagePurpose.Whole, side))

  private suspend fun cover(photo: ImageSubject.Photo, side: Int, isLater: () -> Boolean) = loader.load(ImageRequest(photo, coverPurpose(side), side), isLater)

  private suspend fun nearCover(photo: ImageSubject.Photo, side: Int) = loader.near(ImageRequest(photo, coverPurpose(side), side))

  private fun register(entry: Open, onClose: (() -> Unit) -> Unit) {
    synchronized(open) { open += entry }
    onClose { synchronized(open) { open -= entry } }
  }

  companion object {
    private const val WORKERS = 8

    /** On the disk, 8 KB each: a score of screens of the densest level. */
    private const val SQUARES = 16_384
    private const val SETTLED = 8_000L

    private fun folder(context: Context) = File(context.cacheDir, "pictures")

    /** What [sessionEnd] does, before there are any. */
    suspend fun wipe(context: Context, reason: SessionEnd) {
      if (AccountData.Caches in reason.clears) withContext(Dispatchers.IO) { folder(context).deleteRecursively() }
    }
  }
}
