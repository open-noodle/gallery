package de.opennoodle.gallery.feature.people

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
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

/** Somebody's face in a circle, or their initial. Says nothing by itself. [isOnline]: what failed is tried again when it changes. */
@Composable
fun Face(person: Person, size: Dp, faces: FacePictures, modifier: Modifier = Modifier, isOnline: Boolean = true) {
  val side = with(LocalDensity.current) { size.roundToPx() }
  val key = FaceKey(person.ref, person.updatedAt, side)
  var picture by remember(key) { mutableStateOf(faces.peek(key)) }
  val policy = LocalMotionPolicy.current
  // What was in memory is simply there.
  val shown = remember(key) { Animatable(if (picture == null) 0f else 1f) }
  LaunchedEffect(key, isOnline, faces) {
    if (picture == null) picture = faces.load(key)
    if (picture != null && shown.value < 1f) policy.fading { shown.animateTo(1f, policy.fade()) }
  }
  Box(modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clearAndSetSemantics { }, Alignment.Center) {
    if (picture == null || shown.value < 1f) Nobody(person, size)
    picture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop) }
  }
}

@Composable
private fun Nobody(person: Person, size: Dp) {
  val ink = MaterialTheme.colorScheme.onSurfaceVariant
  when {
    person.isPet -> Icon(PeopleIcons.Pet, null, Modifier.size(size * .45f), tint = ink)
    person.hasName -> {
      // Part of a picture, so it does not follow the font size.
      val letter = with(LocalDensity.current) { (size * .4f).toSp() }
      // design: the letter is part of the face's picture and scales with it
      Text(initial(person.name), color = ink, fontSize = letter, lineHeight = letter, fontWeight = FontWeight.Bold)
    }
    else -> Icon(Icons.Person, null, Modifier.size(size * .5f), tint = ink)
  }
}

/** A letter beyond the first 65,536 is two characters. */
internal fun initial(name: String): String = name.trim().let { if (it.isEmpty()) "" else it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }
