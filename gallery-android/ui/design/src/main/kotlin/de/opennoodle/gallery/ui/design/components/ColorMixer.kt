package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr

/** A color as it is mixed: [hue] in degrees, the others from 0 to 1. */
data class MixedColor(val hue: Float, val saturation: Float, val brightness: Float) {
  /** `0xRRGGBB`. */
  val rgb: Int get() = android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, brightness)) and 0xFFFFFF

  /** Something that can be seen to change with the hue: a gray does not. */
  fun start(): MixedColor = if (saturation < .05f) MixedColor(210f, .6f, maxOf(brightness, .7f)) else this

  companion object {
    /** Around the circle and back, for a picture of all of them. */
    val hues: List<Color> = List(7) { Color.hsv(it * 60f, 1f, 1f) }

    fun of(rgb: Int): MixedColor =
      FloatArray(3).also { android.graphics.Color.colorToHSV(rgb or (255 shl 24), it) }.let { (hue, saturation, brightness) -> MixedColor(hue, saturation, brightness) }
  }
}

/** Any color, by three sliders: Android has no picker of its own. [rgb] is `0xRRGGBB`; [onSettle] once a finger lets go. */
@Composable
fun ColorMixer(rgb: Int, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onSettle: () -> Unit = {}, onMove: (Int) -> Unit) {
  // Black has no hue, and a stored color not all of one: what the sliders say is kept as long as it is this color.
  var last by remember { mutableStateOf(MixedColor.of(rgb)) }
  val now = last.takeIf { it.rgb == rgb } ?: MixedColor.of(rgb)
  fun mix(next: MixedColor) {
    last = next
    onMove(next.rgb)
  }
  Column(modifier.fillMaxWidth()) {
    Shade(S.color_hue, now.hue, 360f, "$tag-hue", MixedColor.hues, enabled, onSettle) { mix(now.copy(hue = it)) }
    Shade(S.editor_adjust_saturation, now.saturation, 1f, "$tag-saturation", listOf(0f, 1f).map { Color.hsv(now.hue, it, now.brightness) }, enabled, onSettle) {
      mix(now.copy(saturation = it))
    }
    Shade(S.color_brightness, now.brightness, 1f, "$tag-brightness", listOf(0f, 1f).map { Color.hsv(now.hue, now.saturation, it) }, enabled, onSettle) {
      mix(now.copy(brightness = it))
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shade(name: StringKey, value: Float, most: Float, tag: String, shades: List<Color>, enabled: Boolean, onSettle: () -> Unit, onMove: (Float) -> Unit) = Column {
  val label = tr(name)
  // A slider turns around with the language, a gradient does not.
  val inOrder = if (LocalLayoutDirection.current == LayoutDirection.Rtl) shades.reversed() else shades
  Text(label, style = MaterialTheme.typography.bodyMedium)
  Slider(
    value, onMove, Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label }, enabled, valueRange = 0f..most, onValueChangeFinished = onSettle,
    track = {
      Box(Modifier.fillMaxWidth().height(14.dp).background(Brush.horizontalGradient(inOrder), CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
    },
  )
}
