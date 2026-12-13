package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.DeviceFile
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.MediaRow

// What a row of the media store means. From the Flutter app's MessagesImplBase.kt.

/** Null for a row without a usable name, folder or path. */
fun MediaRow.settle(): DeviceFile? {
  val name = name?.ifBlank { null } ?: return null
  val bucketId = bucketId?.ifBlank { null } ?: return null
  val path = path?.ifBlank { null } ?: return null
  val added = dateAdded ?: 0
  val modified = dateModified ?: 0
  // A copied file keeps its time of change, a downloaded one gets a new one: the earlier is nearer to when it was taken.
  val fileDate = if (modified <= 0) added else if (added <= 0) modified else minOf(modified, added)
  val turned = orientation == 90 || orientation == 270
  return DeviceFile(
    id = id,
    bucketId = bucketId,
    bucketName = bucketName?.ifBlank { null },
    isCamera = isCameraFolder(relativePath),
    name = name,
    extension = extension(name).ifEmpty { extension(path.substringAfterLast('/')) },
    type = if (isVideo) DeviceFileType.Video else DeviceFileType.Image,
    style = style,
    version = FileVersion(size ?: 0, modified * 1000, generation),
    createdAt = dateTaken?.takeIf { it > 0 } ?: (fileDate * 1000),
    width = (if (turned) height else width)?.takeIf { it > 0 },
    height = (if (turned) width else height)?.takeIf { it > 0 },
    durationMs = durationMs?.takeIf { isVideo && it > 0 },
    orientation = orientation ?: 0,
    isFavorite = isFavorite,
    isPresent = exists,
  )
}

/** Lower case, with the dot. A leading dot does not start one. */
internal fun extension(name: String): String = name.lastIndexOf('.').let { if (it > 0 && it < name.length - 1) name.substring(it).lowercase() else "" }

private val camera = Regex("DCIM/(Camera|[1-9]\\d{2}[A-Z0-9_]{5})/", RegexOption.IGNORE_CASE)

/** `DCIM/Camera`, or a folder named as cameras name theirs (DCF: `100ANDRO`, `101MEDIA`). */
internal fun isCameraFolder(relativePath: String?): Boolean = relativePath != null && camera.matches(relativePath)
