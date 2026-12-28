package de.opennoodle.gallery.feature.create

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.Creations
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** What the creations need of the app. */
interface CreationPorts {
  /** Outlives the pages: a creation that is being saved is saved, also when its page is left. */
  val scope: CoroutineScope
  val creations: Creations
  val saved: SavedCreations

  suspend fun picture(photo: CreationPhoto, size: CreatePictureSize): Bitmap

  /** A [file] of the user's from now on, with its [name]. Throws when it is neither uploaded nor waiting. */
  suspend fun save(file: ByteArray, name: String): CollageOutcome

  /** The [original] stays on top, so the timeline does not change. A stack it is already in is kept whole. */
  suspend fun stack(original: RemoteId, copy: RemoteId)

  /** Without memories nothing is suggested. */
  val hasMemories: Flow<Boolean>

  /** The user's own people and pets, for a rule about one of them: a space's are its members', and the server refuses them. */
  suspend fun people(): List<Person>

  @Composable
  fun Face(person: Person, size: Dp)
}

/** A creation as it is seen: one picture, or those of a flipbook. */
class DrawnCreation(val frames: List<Bitmap>) {
  val first: Bitmap get() = frames[0]
}

private suspend fun CreationPorts.drawing(recipe: CreationPicture): Pair<CreationDrawing, List<Bitmap>> = coroutineScope {
  val images = recipe.photos.map { async { picture(it, CreatePictureSize.Page) } }.awaitAll()
  val sizes = images.map { CollageSize(it.width.toDouble(), it.height.toDouble()) }
  checkNotNull(CreationDrawing.of(recipe, sizes)) { "nothing to draw" } to images
}

/** As it is seen on a card, or as the preview of a rule. Null when it cannot be drawn now. */
internal suspend fun CreationPorts.imageOrNull(recipe: CreationPicture, width: Int): DrawnCreation? = orNull {
  val (drawing, images) = drawing(recipe)
  withContext(Dispatchers.Default) {
    DrawnCreation(
      if (recipe.make == CreationMake.Flipbook) drawing.frames { photo, _ -> images[photo] } else listOf(drawing.draw(width) { photo, _ -> images[photo] }),
    )
  }
}

/** In full size, with the ending of its name. A large picture that cannot be had is no reason to lose the creation. */
internal suspend fun CreationPorts.file(recipe: CreationPicture): Pair<ByteArray, String> {
  val (drawing, images) = drawing(recipe)
  return withContext(Dispatchers.Default) {
    // The pictures of a page have more pixels than a flipbook needs.
    if (recipe.make == CreationMake.Flipbook) CreationDrawing.gif(drawing.frames { photo, _ -> images[photo] }) to "gif"
    else drawing.jpeg { photo, side -> orNull { picture(recipe.photos[photo], CreatePictureSize.Saved(side)) } ?: images[photo] } to "jpg"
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
