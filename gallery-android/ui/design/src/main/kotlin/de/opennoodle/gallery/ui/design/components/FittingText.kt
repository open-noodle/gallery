package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints

/**
 * One line, drawn smaller where it does not fit, never cut. The words are laid out once, so its place may change its size
 * every frame, as in the dock, where `TextAutoSize` would lay them out over and over.
 */
@Composable
fun FittingText(text: String, style: TextStyle, color: ColorProducer, modifier: Modifier = Modifier) {
  BasicText(
    text,
    modifier.layout { measurable, constraints ->
      val words = measurable.measure(Constraints())
      val width = if (constraints.hasBoundedWidth) minOf(words.width, constraints.maxWidth) else words.width
      val height = if (constraints.hasBoundedHeight) minOf(words.height, constraints.maxHeight) else words.height
      val scale = minOf(1f, width / words.width.coerceAtLeast(1).toFloat(), height / words.height.coerceAtLeast(1).toFloat())
      layout(width, height) {
        words.placeWithLayer((width - words.width) / 2, (height - words.height) / 2) {
          scaleX = scale
          scaleY = scale
        }
      }
    },
    style = style, color = color, maxLines = 1, softWrap = false,
  )
}
