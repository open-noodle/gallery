package de.opennoodle.gallery.feature.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * The server's preview without the edits, as [EditorPorts.picture] hands it on: decoded off the main thread, halved while its longer side
 * stays at least [longest]. Fails with [AppException] where the bytes are no picture.
 */
suspend fun editorPicture(bytes: ByteArray, longest: Int): Bitmap = withContext(Dispatchers.Default) {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
  var sample = 1
  while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longest) sample *= 2
  val options = BitmapFactory.Options().apply {
    inSampleSize = sample
    inPreferredConfig = Bitmap.Config.ARGB_8888
    inMutable = false
  }
  BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: throw AppException(AppError.Validation(null))
}
