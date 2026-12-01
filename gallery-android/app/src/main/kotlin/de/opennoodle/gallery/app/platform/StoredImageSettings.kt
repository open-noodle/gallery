package de.opennoodle.gallery.app.platform

import android.content.Context
import androidx.core.content.edit
import de.opennoodle.gallery.core.api.ImageSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Made off the main thread: the first read opens the file. */
class StoredImageSettings(context: Context) : ImageSettings {
  private val preferences = context.getSharedPreferences("pictures", Context.MODE_PRIVATE)
  private val remote = MutableStateFlow(preferences.getBoolean(REMOTE, false))
  private val thumbnails = MutableStateFlow(preferences.getLong(THUMBNAILS, ImageSettings.CACHE_BYTES))
  private val previews = MutableStateFlow(preferences.getLong(PREVIEWS, ImageSettings.CACHE_BYTES))

  override val preferRemote: StateFlow<Boolean> = remote.asStateFlow()
  override val thumbnailBytes: StateFlow<Long> = thumbnails.asStateFlow()
  override val previewBytes: StateFlow<Long> = previews.asStateFlow()

  override suspend fun setPreferRemote(value: Boolean) {
    withContext(Dispatchers.IO) { preferences.edit(commit = true) { putBoolean(REMOTE, value) } }
    remote.value = value
  }

  override suspend fun setCacheBytes(thumbnails: Long, previews: Long) {
    withContext(Dispatchers.IO) {
      preferences.edit(commit = true) {
        putLong(THUMBNAILS, thumbnails)
        putLong(PREVIEWS, previews)
      }
    }
    this.thumbnails.value = thumbnails
    this.previews.value = previews
  }

  private companion object {
    const val REMOTE = "prefer_remote"
    const val THUMBNAILS = "thumbnail_bytes"
    const val PREVIEWS = "preview_bytes"
  }
}
