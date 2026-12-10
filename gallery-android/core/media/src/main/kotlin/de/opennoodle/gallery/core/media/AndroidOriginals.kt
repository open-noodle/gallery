package de.opennoodle.gallery.core.media

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.DeviceOriginals
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.OriginalFile
import de.opennoodle.gallery.core.api.OriginalsNotAllowedException
import de.opennoodle.gallery.core.model.DeviceKey
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

class AndroidOriginals(private val context: Context) : DeviceOriginals {
  override fun open(key: DeviceKey, type: DeviceFileType): OriginalFile {
    val collection = when (type) {
      DeviceFileType.Image -> MediaStore.Images.Media.getContentUri(key.volume)
      DeviceFileType.Video -> MediaStore.Video.Media.getContentUri(key.volume)
    }
    // Without it, location is cut out of photos; without the option below, an app that does not declare HEVC gets another video.
    val uri = MediaStore.setRequireOriginal(ContentUris.withAppendedId(collection, key.id))
    val file = try {
      val resolver = context.contentResolver
      if (Build.VERSION.SDK_INT >= 31) {
        val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
        resolver.openTypedAssetFileDescriptor(uri, "*/*", options)?.parcelFileDescriptor
      } else {
        resolver.openFileDescriptor(uri, "r")
      }
    } catch (e: UnsupportedOperationException) {
      // "Caller must hold ACCESS_MEDIA_LOCATION permission to access original"
      throw OriginalsNotAllowedException(e)
    } catch (e: SecurityException) {
      throw OriginalsNotAllowedException(e)
    } catch (e: IllegalArgumentException) {
      throw FileNotFoundException("the volume is gone").initCause(e)
    }
    val open = Open(file ?: throw FileNotFoundException("no answer for a file"))
    // After it was opened: in a store that was rebuilt the id is another file's.
    try {
      if (MediaStore.getVersion(context, key.volume) != key.storeVersion) throw FileNotFoundException("the store was rebuilt")
    } catch (e: Throwable) {
      // Also where asking for the version fails: nobody else will close it.
      open.close()
      throw e
    }
    return open
  }

  private class Open(private val file: ParcelFileDescriptor) : OriginalFile {
    override val input: InputStream = ParcelFileDescriptor.AutoCloseInputStream(file)

    override fun stat(): FileStat = try {
      val stat = Os.fstat(file.fileDescriptor)
      FileStat(stat.st_size, stat.st_mtim.tv_sec * NANOS + stat.st_mtim.tv_nsec, stat.st_ctim.tv_sec * NANOS + stat.st_ctim.tv_nsec)
    } catch (e: ErrnoException) {
      throw IOException(e)
    }

    override fun close() = input.close()
  }

  private companion object {
    const val NANOS = 1_000_000_000L
  }
}
