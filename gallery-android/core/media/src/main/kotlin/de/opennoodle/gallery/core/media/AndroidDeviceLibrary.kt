package de.opennoodle.gallery.core.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.webkit.MimeTypeMap
import de.opennoodle.gallery.core.api.DeviceLibrary
import de.opennoodle.gallery.core.api.NewDeviceFile
import de.opennoodle.gallery.core.model.DeviceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream

/** New files are pending until they are whole, so no gallery shows half a photo; Android removes those a killed app left behind. */
class AndroidDeviceLibrary(private val context: Context) : DeviceLibrary {
  override suspend fun create(name: String, type: String?, isVideo: Boolean): NewDeviceFile = withContext(Dispatchers.IO) {
    val collection = (if (isVideo) MediaStore.Video.Media.getContentUri(VOLUME) else MediaStore.Images.Media.getContentUri(VOLUME))
    val values = ContentValues().apply {
      put(MediaColumns.DISPLAY_NAME, name)
      put(MediaColumns.RELATIVE_PATH, FOLDER)
      put(MediaColumns.MIME_TYPE, typeOf(name, type, isVideo))
      put(MediaColumns.IS_PENDING, 1)
    }
    val uri = context.contentResolver.insert(collection, values) ?: throw IOException("the media store took no new file")
    Pending(uri)
  }

  /** The collection takes only its own kind, and an unknown ending is none. */
  private fun typeOf(name: String, type: String?, isVideo: Boolean): String {
    val kind = if (isVideo) "video/" else "image/"
    val known = type ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    return known?.takeIf { it.startsWith(kind) } ?: if (isVideo) "video/mp4" else "image/jpeg"
  }

  private inner class Pending(private val uri: Uri) : NewDeviceFile {
    override fun open(): OutputStream = context.contentResolver.openOutputStream(uri, "w") ?: throw FileNotFoundException("no answer for a new file")

    override suspend fun publish(): DeviceKey = withContext(Dispatchers.IO) {
      val shown = context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
      if (shown != 1) throw IOException("the media store lost a new file")
      DeviceKey(VOLUME, MediaStore.getVersion(context, VOLUME), ContentUris.parseId(uri))
    }

    override suspend fun discard() = withContext(Dispatchers.IO) {
      try {
        context.contentResolver.delete(uri, null, null)
      } catch (_: RuntimeException) {
        // It goes by itself after a week.
      }
      Unit
    }
  }

  private companion object {
    const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
    const val FOLDER = "DCIM/Immich/"
  }
}
