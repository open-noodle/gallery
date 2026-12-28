package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.MediaReadException
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.RowQuery
import de.opennoodle.gallery.core.model.DeviceKey

/**
 * Which photos were taken with a camera app, and not received, downloaded or captured by another app: the store knows who saved a
 * file. Where it does not say (a file that was copied here, an app this one may not see), the camera's folders decide.
 */
class CameraPhotos(private val media: MediaSource, private val onProblem: (String, Throwable?) -> Unit = { _, _ -> }, private val cameraApps: () -> Set<String>) {
  /** False as well for a file that is gone or cannot be looked at: nothing goes into a shared album on a guess. */
  suspend fun has(key: DeviceKey): Boolean {
    val row = try {
      // In a store that was rebuilt the id is another file's.
      if (media.head(key.volume).version != key.storeVersion) return false
      media.rows(key.volume, RowQuery.Ids(listOf(key.id))).singleOrNull() ?: return false
    } catch (e: MediaReadException) {
      onProblem("who saved a photo", e)
      return false
    }
    return row.owner?.let { it in cameraApps() } ?: isCameraFolder(row.relativePath)
  }
}
