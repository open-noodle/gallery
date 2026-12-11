package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** What the camera and the server wrote about a photo, as far as it was synced (`remote_exif`). Text is the server's, cleaned. */
class PhotoExif(
  /** The instant it was taken. Null where the file said nothing. */
  val takenAt: Long? = null,
  /** As the server has it: a zone's name (`Europe/Berlin`) or an offset (`UTC+2`, `UTC+05:30`). */
  val timeZone: String? = null,
  val description: String = "",
  /** 1 to 5, -1 rejected, null none. */
  val rating: Int? = null,
  val make: String? = null,
  val model: String? = null,
  val lens: String? = null,
  val fNumber: Double? = null,
  val focalLength: Double? = null,
  val iso: Int? = null,
  val exposureTime: String? = null,
  val fileSize: Long? = null,
  val at: GeoPoint? = null,
  val city: String? = null,
  val state: String? = null,
  val country: String? = null,
)

/** The details of one of the server's photos that need no server: what the details sheet reads offline. */
class PhotoInfo(
  val asset: RemoteId,
  val owner: RemoteId,
  /** Null where the owner is not synced here. */
  val ownerName: String?,
  /** Null before the server sent it. */
  val exif: PhotoExif?,
  /** The viewer's albums that hold it, by name. */
  val albums: List<Album>,
  /** The viewer's spaces that hold it, by any of the three ways in, by name. */
  val spaces: List<Space>,
)

/**
 * A line of text the server read in a photo (`asset_ocr`): its words, and the four corners of the box around them, each from the
 * photo's top left as a share of its width and height (0 to 1), in the order the server gives them: the first two along the text.
 * A box may be turned, so it is no rectangle on the photo's sides.
 */
data class PhotoText(
  val text: String,
  val x1: Float, val y1: Float, val x2: Float, val y2: Float, val x3: Float, val y3: Float, val x4: Float, val y4: Float,
)

/** A tag, as the server names it: [value] is its whole path (`trip/summer`). */
data class Tag(val id: RemoteId, val value: String)

/** The tags of a photo, or why they are not known. */
sealed interface PhotoTags {
  data class Known(val tags: List<Tag>) : PhotoTags

  /** The server could not be asked, or refused. */
  data class Failed(val error: AppError) : PhotoTags
}

/** Tags live on the server alone: nothing of them is synced (as in the Flutter app, `TagStore`). */
interface TagsCollection {
  /** Those on [asset], by value. */
  suspend fun on(asset: RemoteId): PhotoTags

  /** Every tag of the viewer's, by value; null when the server could not be asked. */
  suspend fun all(): List<Tag>?

  object None : TagsCollection {
    override suspend fun on(asset: RemoteId): PhotoTags = PhotoTags.Known(emptyList())
    override suspend fun all(): List<Tag> = emptyList()
  }
}

/** For a core that keeps no text of photos. */
internal val NoPhotoText: Flow<List<PhotoText>> = flowOf(emptyList())

/** For a core that keeps no details. */
internal val NoPhotoInfo: Flow<PhotoInfo?> = flowOf(null)
