package de.opennoodle.gallery.app.platform

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import de.opennoodle.gallery.app.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * A photo of the device's as a profile picture: upright, at most [LARGEST] on a side as in the Flutter app, and with nothing
 * of the file but its pixels. Null for what cannot be read.
 */
fun profilePhoto(context: Context, photo: Uri): ByteArray? {
  // Whoever picked it, it must not be one of our own files (4.8).
  if (photo.scheme != ContentResolver.SCHEME_CONTENT || photo.authority.orEmpty().startsWith(BuildConfig.APPLICATION_ID)) return null
  return try {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, photo)) { decoder, info, _ ->
      val scale = LARGEST.toFloat() / maxOf(info.size.width, info.size.height)
      if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
  } catch (_: IOException) {
    null
  } catch (_: SecurityException) {
    null
  }
}

private const val LARGEST = 1024
private const val QUALITY = 92
