package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.Creations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Where a saved creation went. */
sealed interface CreationOutcome {
  data class Uploaded(val photo: RemoteId) : CreationOutcome

  /** It is safe on this phone and goes up once the server can be had. */
  data object Waiting : CreationOutcome
}

/** What the creations need of the app. */
interface CreationPorts {
  /** Outlives the pages: a creation that is being saved is saved, also when its page is left. */
  val scope: CoroutineScope
  val creations: Creations

  suspend fun picture(photo: CreationPhoto, size: CreatePictureSize): Bitmap

  /** A JPEG file of the user's from now on, with its [name]. Throws when it is neither uploaded nor waiting. */
  suspend fun save(jpeg: ByteArray, name: String): CreationOutcome

  /** The [original] stays on top, so the timeline does not change. A stack it is already in is kept whole. */
  suspend fun stack(original: RemoteId, copy: RemoteId)
}

private suspend fun CreationPorts.drawing(recipe: CreationPicture): Pair<CreationDrawing, List<Bitmap>> = coroutineScope {
  val images = recipe.photos.map { async { picture(it, CreatePictureSize.Page) } }.awaitAll()
  val sizes = images.map { CollageSize(it.width.toDouble(), it.height.toDouble()) }
  checkNotNull(CreationDrawing.of(recipe, sizes)) { "nothing to draw" } to images
}

/** As it is seen on a card, or as the preview of a rule. Null when it cannot be drawn now. */
internal suspend fun CreationPorts.imageOrNull(recipe: CreationPicture, width: Int): Bitmap? = orNull {
  val (drawing, images) = drawing(recipe)
  withContext(Dispatchers.Default) { drawing.draw(width) { photo, _ -> images[photo] } }
}

/** In full size. A large picture that cannot be had is no reason to lose the creation. */
internal suspend fun CreationPorts.jpeg(recipe: CreationPicture): ByteArray {
  val (drawing, images) = drawing(recipe)
  return withContext(Dispatchers.Default) {
    drawing.jpeg { photo, side -> orNull { picture(recipe.photos[photo], CreatePictureSize.Saved(side)) } ?: images[photo] }
  }
}

/** Null when it cannot be had now. */
internal suspend fun <T> orNull(work: suspend () -> T): T? = try {
  work()
} catch (e: CancellationException) {
  throw e
} catch (_: Exception) {
  null
} catch (_: OutOfMemoryError) {
  null
}
