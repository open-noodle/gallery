package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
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
import de.opennoodle.gallery.core.model.RemoteId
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

  /** The face that was just chosen as the picture [key] asks for; read while drawing, it draws again once another is. */
  fun chosen(key: FaceKey): RemoteId? = null

  /** One of somebody's faces, for choosing it. */
  suspend fun crop(person: PersonRef, face: RemoteId, side: Int): ImageBitmap? = null

  /**
   * [face] is their picture from now on, wherever it is drawn. The server cuts its own a moment after it was told, so its answer of
   * [version], and what older lists name, is drawn with this; a later version is asked for again.
   */
  suspend fun choose(person: PersonRef, face: RemoteId, version: Long?) = Unit
}

/** [load] gets pictures. A few pages of faces stay in memory until [clear]: out of sight nothing is held. Any thread. */
class LoadedFaces(private val forget: suspend (ImageSubject.Face) -> Unit = { }, private val load: suspend (ImageRequest) -> Bitmap) : FacePictures {
  constructor(loader: ImageLoader<Bitmap>) : this({ loader.forget(it) }, { loader.load(it).picture })

  private val kept = object : LruCache<Pair<ImageSubject, Int>, ImageBitmap>(BYTES) {
    override fun sizeOf(key: Pair<ImageSubject, Int>, value: ImageBitmap) = value.width * value.height * 4
  }

  private class Chosen(val face: RemoteId, val version: Long?)

  private val chosen = mutableStateMapOf<PersonRef, Chosen>()

  override fun chosen(key: FaceKey): RemoteId? {
    val found = chosen[key.person] ?: return null
    return found.face.takeIf { key.updatedAt == null || found.version == null || key.updatedAt <= found.version }
  }

  private fun subject(key: FaceKey): ImageSubject = chosen(key)?.let { ImageSubject.FaceCrop(it, key.person.id, key.person.space) } ?: key.subject

  override fun peek(key: FaceKey): ImageBitmap? = kept[subject(key) to key.side]

  override suspend fun load(key: FaceKey): ImageBitmap? = load(subject(key), key.side, key.person.space)

  override suspend fun crop(person: PersonRef, face: RemoteId, side: Int): ImageBitmap? =
    ImageSubject.FaceCrop(face, person.id, person.space).let { kept[it to side] ?: load(it, side, person.space) }

  override suspend fun choose(person: PersonRef, face: RemoteId, version: Long?) {
    chosen[person] = Chosen(face, version)
    // Search asks for a face without a version, and would have the old one for as long as it is on the disk.
    forget(ImageSubject.Face(person.id, person.space))
  }

  private suspend fun load(subject: ImageSubject, side: Int, space: RemoteId?): ImageBitmap? = try {
    load(ImageRequest(subject, ImagePurpose.Cell, side, space)).asImageBitmap().also { kept.put(subject to side, it) }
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
  val chosen = faces.chosen(key)
  val picture = remember(key, chosen, faces) { FacePicture(key to chosen, { faces.peek(key) }, { faces.load(key) }) }
  DesignFace(person.name, person.isPet, size, picture, modifier, isOnline)
}
