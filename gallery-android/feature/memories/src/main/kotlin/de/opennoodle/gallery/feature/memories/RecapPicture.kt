package de.opennoodle.gallery.feature.memories

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import de.opennoodle.gallery.core.api.RecapPhoto
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** A photo that fills the place it is given. [isLarge]: as large as the page. */
@Composable
internal fun RecapPicture(photo: RecapPhoto, pictures: MemoryPictures, modifier: Modifier = Modifier, isLarge: Boolean = false) {
  val details = photo.details
  val policy = LocalMotionPolicy.current
  BoxWithConstraints(modifier.background(Color(pictures.color(details)))) {
    // Cut to its place, either side may be the one that has to reach.
    val side = maxOf(constraints.maxWidth, constraints.maxHeight).coerceIn(1, LARGEST)
    var shown by remember(photo) { mutableStateOf<Bitmap?>((if (isLarge) pictures.full(details) else null) ?: pictures.card(details)) }
    val seen = remember(photo) { Animatable(if (shown == null) 0f else 1f) }
    LaunchedEffect(photo, side) {
      (if (isLarge) pictures.loadFull(details, side) else pictures.loadCard(details, side))?.let { shown = it }
      if (shown != null && seen.value < 1f) policy.fading { seen.animateTo(1f, policy.fade()) }
    }
    shown?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize().graphicsLayer { alpha = seen.value }, contentScale = ContentScale.Crop) }
  }
}

private const val LARGEST = 1440
