package de.opennoodle.gallery.feature.backup

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** A picture of one of this phone's files. */
data class Picture(val key: DeviceKey, val isVideo: Boolean)

/** Small pictures of this phone's files. Null for what cannot be shown. */
fun interface DevicePictures {
  suspend fun load(picture: Picture, side: Int): ImageBitmap?
}

val LocalDevicePictures = staticCompositionLocalOf { DevicePictures { _, _ -> null } }

/** A color until the picture is there. Says nothing aloud: what it is of stands beside it. */
@Composable
internal fun Thumb(picture: Picture?, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val pictures = LocalDevicePictures.current
  BoxWithConstraints(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest).clearAndSetSemantics { }) {
    val side = minOf(constraints.maxWidth, constraints.maxHeight)
    var image by remember(picture) { mutableStateOf<ImageBitmap?>(null) }
    val shown = remember(picture) { Animatable(0f) }
    LaunchedEffect(picture, side, pictures) {
      if (picture == null || image != null) return@LaunchedEffect
      image = pictures.load(picture, side)
      policy.fading { shown.animateTo(1f, policy.fade(Duration.Quick)) }
    }
    image?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = shown.value }, contentScale = ContentScale.Crop) } ?: Box(Modifier.fillMaxSize())
  }
}
