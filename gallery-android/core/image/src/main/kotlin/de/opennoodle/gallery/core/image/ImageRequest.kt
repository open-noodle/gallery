package de.opennoodle.gallery.core.image

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey

/** What a picture is of. Screens name it and never an address. */
sealed interface ImageSubject {
  /**
   * A photo, or the poster of a video. [version] is its content's: with the row it names one picture, wherever the bytes come from.
   */
  data class Photo(
    val ref: AssetRef,
    val version: Long,
    val thumbHash: String? = null,
    val isVideo: Boolean = false,
    val isEdited: Boolean = false,
    val isAnimated: Boolean = false,
    /** Kept nowhere: not on disk, and not in memory past the screen that shows it. */
    val isLocked: Boolean = false,
    val deviceVersion: Long? = null,
    /** A camera's raw file, whose preview the system hands out as it lies. */
    val isRaw: Boolean = false,
  ) : ImageSubject {
    val key get() = PictureKey(ref.row, version)

    // The ref alone is equal across an upload; the picture is the same then, but comes from elsewhere.
    override fun equals(other: Any?) = other is Photo && other.ref == ref && other.version == version && other.ref.remote == ref.remote &&
      other.ref.device == ref.device && other.isEdited == isEdited && other.isLocked == isLocked

    override fun hashCode() = ref.hashCode() * 31 + version.hashCode()

    companion object {
      fun of(details: AssetDetails) = Photo(
        details.ref, details.contentVersion, details.thumbHash?.let(Base64Text::encode), details.kind == AssetKind.Video,
        details.isEdited, details.isAnimated, details.visibility == AssetVisibility.Locked, details.deviceVersion,
        details.name.substringAfterLast('.', "").lowercase() in RAW_EXTENSIONS,
      )
    }
  }

  /**
   * The face of a person. Those of a space ([space]) have an endpoint of their own, which asks for membership; on the owner's
   * they do not exist. [updatedAt] changes with the picture.
   */
  data class Face(val person: RemoteId, val space: RemoteId? = null, val updatedAt: Long? = null) : ImageSubject

  /** One of somebody's faces, cut out as their picture would be. It never changes. */
  data class FaceCrop(val face: RemoteId, val person: RemoteId, val space: RemoteId? = null) : ImageSubject

  /** The depth map of a photo (Spatial Scene). [version] says when it was made; [thumbHash] is the photo's. */
  data class Depth(val asset: RemoteId, val version: String?, val thumbHash: String?) : ImageSubject

  /** A face where it was seen at [time] seconds into its video. */
  data class Moment(val face: RemoteId, val time: Double) : ImageSubject
}

data class PictureKey(val row: RowKey, val version: Long)

/** [side] of the [ImageRequest] is the shorter side in pixels of what is drawn, and what a decoded picture is at least, if it has that many. */
enum class ImagePurpose {
  /** A cell among many. */
  Cell,

  /** A cell at the photo's own shape: as large as [Cell] asks for, from the same bytes, but the whole picture. */
  Whole,

  /** As large as the screen. */
  Preview,

  /** Every pixel. */
  Original,
}

/** [space] is where the photo is seen, for an endpoint that will want to know. */
data class ImageRequest(val subject: ImageSubject, val purpose: ImagePurpose, val side: Int, val space: RemoteId? = null)

/** Where the bytes of a picture may be. */
sealed interface ImageLocation {
  data class Device(val key: DeviceKey, val isVideo: Boolean, val version: Long?, val isRaw: Boolean = false) : ImageLocation

  data class Server(
    val path: List<String>,
    val query: List<Pair<String, String>>,
    val size: ServerSize,
    /** Null: kept nowhere. */
    val cacheKey: String?,
  ) : ImageLocation
}

enum class ServerSize { Thumbnail, Preview, Original }

/**
 * Where to look, in order. Pure.
 *
 * The phone's copy comes first, unless the server's version is an edited one (the copy is not) or the user prefers remote
 * pictures. Then it is still better than nothing, except for an edited photo, where it would be another picture.
 */
fun locations(request: ImageRequest, preferRemote: Boolean): List<ImageLocation> = when (val subject = request.subject) {
  is ImageSubject.Face -> listOf(faceLocation(subject))
  is ImageSubject.FaceCrop -> listOf(cropLocation(subject))
  is ImageSubject.Depth -> listOf(depthLocation(subject))
  is ImageSubject.Moment -> listOf(momentLocation(subject))
  is ImageSubject.Photo -> {
    val device = subject.ref.device?.let { ImageLocation.Device(it, subject.isVideo, subject.deviceVersion, subject.isRaw) }
    val server = subject.ref.remote?.let { serverLocation(it, subject, sizeFor(request)) }
    when {
      server == null -> listOfNotNull(device)
      subject.isEdited || device == null -> listOf(server)
      preferRemote -> listOf(server, device)
      else -> listOf(device, server)
    }
  }
}

/** What else of the photo may lie in the cache when the server cannot be asked. */
internal fun otherSizes(photo: ImageSubject.Photo, location: ImageLocation.Server): List<ImageLocation.Server> {
  val remote = photo.ref.remote ?: return emptyList()
  val order = if (location.size == ServerSize.Thumbnail) listOf(ServerSize.Preview) else listOf(ServerSize.Preview, ServerSize.Thumbnail)
  return order.filter { it != location.size }.map { serverLocation(remote, photo, it) }
}

/** Every name [photo] may lie in the cache under, also from before it was locked, and where only its id was known. */
internal fun keptAs(photo: ImageSubject.Photo): List<ImageLocation.Server> {
  val remote = photo.ref.remote ?: return emptyList()
  return listOf(ServerSize.Thumbnail, ServerSize.Preview).flatMap { size ->
    listOf(photo.thumbHash, null).distinct().flatMap { hash ->
      listOf(false, true).map { serverLocation(remote, photo.copy(thumbHash = hash, isEdited = it, isLocked = false), size) }
    }
  }
}

/** The server's thumbnail is 250 pixels on its shorter side; drawn larger than this it is visibly soft. */
internal const val THUMBNAIL_REACHES = 375

/** A photo on a card: the server's thumbnail where that reaches, and the whole of the preview where it does not. */
internal fun coverPurpose(side: Int) = if (side <= THUMBNAIL_REACHES) ImagePurpose.Cell else ImagePurpose.Preview

private fun sizeFor(request: ImageRequest) = when (request.purpose) {
  ImagePurpose.Cell, ImagePurpose.Whole -> if (request.side <= THUMBNAIL_REACHES) ServerSize.Thumbnail else ServerSize.Preview
  ImagePurpose.Preview -> ServerSize.Preview
  // The original of a video is no picture.
  ImagePurpose.Original -> if ((request.subject as? ImageSubject.Photo)?.isVideo == true) ServerSize.Preview else ServerSize.Original
}

private fun serverLocation(id: RemoteId, photo: ImageSubject.Photo, size: ServerSize): ImageLocation.Server {
  val edited = "edited" to "true"
  // The hash is the version, for whatever caches on the way.
  val version = listOfNotNull(photo.thumbHash?.let { "c" to it })
  val key = if (photo.isLocked || size == ServerSize.Original) null else "$id ${size.name} ${photo.thumbHash.orEmpty()} ${photo.isEdited}"
  return when (size) {
    ServerSize.Thumbnail -> ImageLocation.Server(listOf("assets", "$id", "thumbnail"), listOf("size" to "thumbnail", edited) + version, size, key)
    ServerSize.Preview -> ImageLocation.Server(listOf("assets", "$id", "thumbnail"), listOf("size" to "preview", edited) + version, size, key)
    ServerSize.Original -> ImageLocation.Server(listOf("assets", "$id", "original"), listOf(edited), size, key)
  }
}

private fun pathOf(person: RemoteId, space: RemoteId?) =
  if (space == null) listOf("people", "$person") else listOf("shared-spaces", "$space", "people", "$person")

private fun cropLocation(crop: ImageSubject.FaceCrop) =
  ImageLocation.Server(pathOf(crop.person, crop.space) + listOf("faces", "${crop.face}", "thumbnail"), emptyList(), ServerSize.Thumbnail, "crop ${crop.space ?: "mine"} ${crop.person} ${crop.face}")

private fun faceLocation(face: ImageSubject.Face): ImageLocation.Server {
  val path = pathOf(face.person, face.space) + "thumbnail"
  val version = listOfNotNull(face.updatedAt?.let { "c" to "$it" })
  return ImageLocation.Server(path, version, ServerSize.Thumbnail, "face ${face.space ?: "mine"} ${face.person} ${face.updatedAt ?: ""}")
}

/** Kept with previews, which it is drawn with: a scene that was seen once opens again without the server. */
private fun depthLocation(depth: ImageSubject.Depth): ImageLocation.Server {
  val query = listOfNotNull(depth.thumbHash?.let { "c" to it }, depth.version?.let { "v" to it })
  return ImageLocation.Server(
    listOf("assets", "${depth.asset}", "depth"), query, ServerSize.Preview, "depth ${depth.asset} ${depth.thumbHash.orEmpty()} ${depth.version.orEmpty()}",
  )
}

private fun momentLocation(moment: ImageSubject.Moment): ImageLocation.Server {
  // As the server listed it, which is how it finds the moment again.
  val time = "${moment.time}"
  return ImageLocation.Server(listOf("faces", "${moment.face}", "sightings", "thumbnail"), listOf("time" to time), ServerSize.Thumbnail, "moment ${moment.face} $time")
}

/**
 * A person as filters store one: `person:<id>` or `space-person:<id>`, or the plain id, with the space beside it. Null when it is
 * none of these.
 */
fun faceOf(filterId: String, space: RemoteId?): ImageSubject.Face? =
  RemoteId.parse(filterId.removePrefix("space-").removePrefix("person:"))?.let { ImageSubject.Face(it, space) }

/** `server/src/utils/mime-types.ts`. */
internal val RAW_EXTENSIONS = setOf(
  "3fr", "ari", "arw", "cap", "cin", "cr2", "cr3", "crw", "dcr", "dng", "erf", "fff", "iiq", "k25", "kdc", "mrw", "nef", "nrw", "orf", "ori",
  "pef", "psd", "raf", "raw", "rw2", "rwl", "sr2", "srf", "srw", "x3f",
)

internal object Base64Text {
  fun encode(bytes: ByteArray): String = java.util.Base64.getEncoder().encodeToString(bytes)
  fun decode(text: String): ByteArray? = runCatching { java.util.Base64.getDecoder().decode(text) }.getOrNull()
}
