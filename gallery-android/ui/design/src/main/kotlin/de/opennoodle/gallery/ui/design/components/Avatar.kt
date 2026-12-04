package de.opennoodle.gallery.ui.design.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The server's colors for people without a picture (`user.model.dart`). Null: the theme's own. */
fun avatarColor(name: String): Color? = when (name) {
  "pink" -> Color(0xFFF472B6)
  "red" -> Color(0xFFEF4444)
  "yellow" -> Color(0xFFEAB308)
  "blue" -> Color(0xFF3B82F6)
  "green" -> Color(0xFF16A34A)
  "purple" -> Color(0xFF9333EA)
  "orange" -> Color(0xFFEA580C)
  "gray" -> Color(0xFF4B5563)
  "amber" -> Color(0xFFD97706)
  else -> null
}

/** Decoded away from the main thread and no larger than needed. Null until then, and for what is no picture. */
@Composable
fun rememberAvatar(file: ByteArray?): ImageBitmap? {
  val picture by produceState<ImageBitmap?>(null, file) {
    value = file?.let { withContext(Dispatchers.Default) { decodeAvatar(it) } }
  }
  return picture
}

internal fun decodeAvatar(file: ByteArray): ImageBitmap? {
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(file, 0, file.size, bounds)
  val (width, height) = bounds.outWidth to bounds.outHeight
  if (width <= 0 || height <= 0 || width.toLong() * height > MOST_PIXELS) return null
  var sample = 1
  while (minOf(width, height) / (sample * 2) >= AVATAR_PIXELS || (width / sample).toLong() * (height / sample) > MOST_AVATAR_PIXELS) sample *= 2
  return BitmapFactory.decodeByteArray(file, 0, file.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
}

/** Says nothing by itself; what it stands on does. */
@Composable
fun Avatar(name: String, color: String, picture: ImageBitmap?, size: Dp, modifier: Modifier = Modifier, muted: Boolean = false) {
  // Muted, as in view-only mode: grey, the picture without its colours.
  val back = if (muted) MaterialTheme.colorScheme.outline else avatarColor(color) ?: MaterialTheme.colorScheme.primary
  if (picture != null) {
    val grey = if (muted) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    Image(picture, null, modifier.size(size).clip(CircleShape), contentScale = ContentScale.Crop, colorFilter = grey)
  } else {
    Box(modifier.size(size).background(back, CircleShape).clearAndSetSemantics { }, Alignment.Center) {
      val ink = if (muted) MaterialTheme.colorScheme.surface else if (avatarColor(color) == null) MaterialTheme.colorScheme.onPrimary else if (back.luminance() > .5f) Color.Black else Color.White
      val letter = name.firstOrNull()?.toString()?.uppercase().orEmpty()
      // Part of a picture, so it does not follow the font size.
      val fontSize = with(LocalDensity.current) { (size * .42f).toSp() }
      Text(letter, color = ink, fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Bold)
    }
  }
}

/** Enough for the largest circle it is shown in. */
private const val AVATAR_PIXELS = 256

/** Of one that is long and narrow, which a circle shows a piece of. */
private const val MOST_AVATAR_PIXELS = 1 shl 20

/** The server makes them smaller by far. The time one takes goes with its pixels, and a small file may claim any number. */
private const val MOST_PIXELS = 100_000_000L
