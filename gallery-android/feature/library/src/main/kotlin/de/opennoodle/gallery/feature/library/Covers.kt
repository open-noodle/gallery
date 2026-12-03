package de.opennoodle.gallery.feature.library

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.image.ImageError
import de.opennoodle.gallery.core.image.ImageLoader
import de.opennoodle.gallery.core.image.ImagePurpose
import de.opennoodle.gallery.core.image.ImageRequest
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** The picture of a photo on a card. Null when there is none: the card shows its color. */
fun interface LibraryPictures {
  suspend fun load(photo: AssetDetails, side: Int): ImageBitmap?

  companion object {
    /** Through the app's loader: the disk first, the server where it can. */
    fun of(loader: ImageLoader<Bitmap>) = LibraryPictures { photo, side ->
      val purpose = if (side <= CELL) ImagePurpose.Cell else ImagePurpose.Preview
      try {
        // Sent to the GPU now, off the main thread, and not in the frame that first draws it.
        loader.load(ImageRequest(ImageSubject.Photo.of(photo), purpose, side)).picture.also { it.prepareToDraw() }.asImageBitmap()
      } catch (_: ImageError) {
        null
      }
    }

    /** Larger than this, a cell is too small. */
    private const val CELL = 512
  }
}

/**
 * [photo] filling its place, faded in once when it comes. Until then, and without a photo, the surface's own color: a card keeps
 * its size whatever happens (6.1, 6).
 */
@Composable
internal fun Cover(photo: AssetDetails?, pictures: LibraryPictures, modifier: Modifier = Modifier) {
  // Its size from layout, not from a subcomposition: a page of covers is composed in one pass.
  var side by remember { mutableIntStateOf(0) }
  Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest).onSizeChanged { side = maxOf(it.width, it.height) }) {
    if (photo == null || side == 0) return@Box
    val picture by produceState<ImageBitmap?>(null, photo.ref, photo.contentVersion, side) { value = pictures.load(photo, side) }
    val policy = LocalMotionPolicy.current
    val shown = picture ?: return@Box
    val alpha = remember(photo.ref) { Animatable(0f) }
    LaunchedEffect(shown) { policy.fading { alpha.animateTo(1f, policy.fade(Duration.Quick)) } }
    Image(shown, null, Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }, contentScale = ContentScale.Crop)
  }
}

/** A block where something will be, in its size. */
@Composable
internal fun Placeholder(modifier: Modifier) = Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
