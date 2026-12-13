package de.opennoodle.gallery.ui.design.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Chips, thumbnails and fields; cards and tiles; groups, sheets and dialogs. */
val GalleryShapes = Shapes(
  small = RoundedCornerShape(8.dp),
  medium = RoundedCornerShape(16.dp),
  large = RoundedCornerShape(28.dp),
  extraLarge = RoundedCornerShape(28.dp),
)

/** Chrome over photos: the same in light and dark, the only fixed colours a screen uses. */
object OnPhoto {
  val scrim = Color(0x8C000000)
  val content = Color.White
  val toastSurface = Color(0xF0222222)
  val toastContent = Color.White
}
