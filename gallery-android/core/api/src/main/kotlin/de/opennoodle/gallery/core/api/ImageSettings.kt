package de.opennoodle.gallery.core.api

import kotlinx.coroutines.flow.StateFlow

/** What the user chose about pictures. Belongs to the device. */
interface ImageSettings {
  /** The server's pictures, also where the phone has the photo. */
  val preferRemote: StateFlow<Boolean>

  /** How much of the disk thumbnails may take. */
  val thumbnailBytes: StateFlow<Long>

  val previewBytes: StateFlow<Long>

  suspend fun setPreferRemote(value: Boolean)

  suspend fun setCacheBytes(thumbnails: Long, previews: Long)

  companion object {
    const val CACHE_BYTES = 1L shl 30
  }
}
