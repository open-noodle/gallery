package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.ui.music.RecapMusic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import java.util.Base64

/** How large a picture is wanted. */
sealed interface CreatePictureSize {
  /** Among others in a strip. */
  data object Small : CreatePictureSize

  /** On the page while it is made. */
  data object Page : CreatePictureSize

  /** For the photo that is saved: at least [side] pixels on the shorter side, if it has them. */
  data class Saved(val side: Int) : CreatePictureSize
}

/** Where a collage went. */
enum class CollageOutcome {
  Uploaded,

  /** It is safe on this phone and goes up once the server can be had. */
  Waiting,
}

/** What Create needs of the app. */
interface CreatePorts {
  /** Outlives the pages: a collage that is being saved is saved, also when its page is left. */
  val scope: CoroutineScope
  val memories: Memories

  /** The title a memory has elsewhere in the app. */
  fun title(memory: Memory): String

  /** [language] is the one [text] is written in. */
  suspend fun describe(text: String, language: String?): Described

  suspend fun picture(photo: CreatePhoto, size: CreatePictureSize): Bitmap

  /** A JPEG file of the user's from now on, with its [name]. Throws when it is neither uploaded nor waiting. */
  suspend fun save(jpeg: ByteArray, name: String): CollageOutcome

  /** To play in the preview of a film. Null when there is nothing to play now. */
  fun video(photo: CreatePhoto): FilmPlayer?

  /** The films of who is signed in. */
  val films: StateFlow<FilmShelf?>

  /** The film of this [suggestion] was sent. */
  fun filmed(suggestion: RemoteId)

  /** For one page, which closes it. */
  fun music(): RecapMusic
}

/** Null for videos unless [orVideo], for what is locked or in the trash, and for what is not on the server. */
fun createPhotoOf(details: AssetDetails, orVideo: Boolean = false): CreatePhoto? {
  val id = details.ref.remote ?: return null
  val isVideo = details.kind == AssetKind.Video
  if (details.owner == null || details.kind != AssetKind.Image && !(isVideo && orVideo) || details.visibility == AssetVisibility.Locked || details.deletedAt != null) return null
  return CreatePhoto(id, details.width, details.height, details.thumbHash?.let { Base64.getEncoder().encodeToString(it) }, if (isVideo) (details.durationMs ?: 0) / 1000.0 else null)
}
