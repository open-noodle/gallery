package de.opennoodle.gallery.core.image

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Pictures of the phone's own files, from the media store's thumbnails where they are large enough. An id belongs to a version
 * of the store: after that was rebuilt the same id may be another photo, which is never shown for this one.
 */
internal class AndroidDeviceImages(private val context: Context, private val dispatcher: CoroutineDispatcher, loads: Int) : DeviceImages<Bitmap> {
  private val resolver: ContentResolver = context.contentResolver
  private val loading = Semaphore(loads)
  private val versions = ConcurrentHashMap<String, Pair<Long, String>>()

  override suspend fun load(location: ImageLocation.Device, side: Int, isSquare: Boolean): Bitmap = loading.withPermit {
    suspendCancellableCoroutine { continuation ->
      val signal = CancellationSignal()
      continuation.invokeOnCancellation { signal.cancel() }
      dispatcher.asExecutor().execute {
        val result = runCatching { blocking(location, side, isSquare, signal) }
        result.onSuccess { bitmap -> if (continuation.isActive) continuation.resume(bitmap) { _, late, _ -> late.recycle() } else bitmap.recycle() }
        result.onFailure { continuation.resumeWithException(it) }
      }
    }
  }

  private fun blocking(location: ImageLocation.Device, side: Int, isSquare: Boolean, signal: CancellationSignal): Bitmap = try {
    signal.throwIfCanceled()
    val key = location.key
    if (version(key.volume) != key.storeVersion) throw ImageError.Missing()
    val uri = ContentUris.withAppendedId(collection(location), key.id)
    val wide = side * 4 / 3
    val bitmap = when {
      location.isVideo -> resolver.loadThumbnail(uri, Size(wide, wide), signal)
      wide <= THUMBNAILS_REACH -> thumbnail(uri, wide, side, isSquare, signal)
      isJxl(uri) -> decodeBytes(uri, side, isSquare)
      else -> AndroidDecode.decode(ImageDecoder.createSource(resolver, uri), side, isSquare)
    }
    if (location.isRaw) AndroidDecode.upright(bitmap) { resolver.openInputStream(uri) } else bitmap
  } catch (e: OperationCanceledException) {
    throw CancellationException("cancelled", e)
  } catch (e: ImageError) {
    throw e
  } catch (e: FileNotFoundException) {
    // A file that was there but has no thumbnail says the same as one that is gone.
    throw if (isThere(location)) ImageError.Undecodable(null, e) else ImageError.Missing(e)
  } catch (e: SecurityException) {
    // Access may be given back.
    throw ImageError.Unavailable(e)
  } catch (e: IllegalArgumentException) {
    // The volume is not mounted.
    throw ImageError.Unavailable(e)
  } catch (e: IOException) {
    throw if (isThere(location)) ImageError.Undecodable(null, e) else ImageError.Missing(e)
  }

  /** The size is that of the longer side: most photos are four by three. */
  private fun thumbnail(uri: Uri, wide: Int, side: Int, isSquare: Boolean, signal: CancellationSignal): Bitmap =
    try {
      resolver.loadThumbnail(uri, Size(wide, wide), signal)
    } catch (e: OperationCanceledException) {
      throw e
    } catch (e: Exception) {
      if (isJxl(uri)) decodeBytes(uri, side, isSquare) else throw e
    }

  private fun decodeBytes(uri: Uri, side: Int, isSquare: Boolean): Bitmap =
    resolver.openInputStream(uri)?.use { AndroidDecode.decode(it.readBytes(), side, isSquare) }
      ?: throw ImageError.Missing()

  private fun isJxl(uri: Uri): Boolean = try {
    resolver.openInputStream(uri)?.use { formatOf(it) == "image/jxl" } ?: false
  } catch (_: IOException) {
    false
  }

  private fun isThere(location: ImageLocation.Device) = try {
    resolver.openFileDescriptor(ContentUris.withAppendedId(collection(location), location.key.id), "r")?.use { true } ?: false
  } catch (_: Exception) {
    false
  }

  private fun collection(location: ImageLocation.Device): Uri =
    if (location.isVideo) MediaStore.Video.Media.getContentUri(location.key.volume) else MediaStore.Images.Media.getContentUri(location.key.volume)

  /** Asking costs a call to another process, and a screen full of photos asks for each. */
  private fun version(volume: String): String {
    val now = SystemClock.elapsedRealtime()
    versions[volume]?.let { (at, version) -> if (now - at < VERSION_HOLDS) return version }
    return MediaStore.getVersion(context, volume).also { versions[volume] = now to it }
  }

  private companion object {
    const val THUMBNAILS_REACH = 768
    const val VERSION_HOLDS = 2_000L
  }
}
