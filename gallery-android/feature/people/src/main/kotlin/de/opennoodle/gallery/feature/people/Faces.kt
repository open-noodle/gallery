package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.components.Face as DesignFace
import kotlinx.coroutines.CancellationException

/** What is drawn of somebody. Their own picture or the space's, never one for the other: each has only its own. */
data class FaceKey(val person: PersonRef, val updatedAt: Long?, val side: Int) {
  val subject get() = ImageSubject.Face(person.id, person.space, updatedAt)
}

/** Pictures of faces. A screen holds no address and no bitmap of its own. */
interface FacePictures {
  /** One that is in memory. */
  fun peek(key: FaceKey): ImageBitmap?

  /** Null where there is none now. */
  suspend fun load(key: FaceKey): ImageBitmap?
}

/** [load] gets pictures. A few pages of faces stay in memory until [clear]: out of sight nothing is held. Any thread. */
class LoadedFaces(private val load: suspend (ImageRequest) -> Bitmap) : FacePictures {
  constructor(loader: ImageLoader<Bitmap>) : this({ loader.load(it).picture })

  private val kept = object : LruCache<FaceKey, ImageBitmap>(BYTES) {
    override fun sizeOf(key: FaceKey, value: ImageBitmap) = value.width * value.height * 4
  }

  override fun peek(key: FaceKey): ImageBitmap? = kept[key]

  override suspend fun load(key: FaceKey): ImageBitmap? = try {
    load(ImageRequest(key.subject, ImagePurpose.Cell, key.side, key.person.space)).asImageBitmap().also { kept.put(key, it) }
  } catch (e: CancellationException) {
    throw e
  } catch (_: ImageError) {
    null
  }

  fun clear() = kept.evictAll()

  private companion object {
    const val BYTES = 12_000_000
  }
}

/** Somebody's face in a circle, or their initial (`ui/design`'s [de.opennoodle.gallery.ui.design.components.Face]). [isOnline]: what failed is tried again when it changes. */
@Composable
fun Face(person: Person, size: Dp, faces: FacePictures, modifier: Modifier = Modifier, isOnline: Boolean = true) {
  val side = with(LocalDensity.current) { size.roundToPx() }
  val key = FaceKey(person.ref, person.updatedAt, side)
  val picture = remember(key, faces) { FacePicture(key, { faces.peek(key) }, { faces.load(key) }) }
  DesignFace(person.name, person.isPet, size, picture, modifier, isOnline)
}
