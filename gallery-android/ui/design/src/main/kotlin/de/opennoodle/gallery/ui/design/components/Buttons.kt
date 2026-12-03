package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/** The one main action of a screen. While [busy] it shows its progress, keeps its size and takes no taps. */
@Composable
fun MainButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null, fill: Boolean = true,
) = LargeButton(text, onClick, modifier, enabled, busy, icon, fill, ButtonDefaults.buttonColors())

/** The second choice beside a [MainButton]. */
@Composable
fun SecondButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null, fill: Boolean = true,
) = LargeButton(text, onClick, modifier, enabled, busy, icon, fill, ButtonDefaults.filledTonalButtonColors())

/** The final step of an action that removes something. */
@Composable
fun DangerButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null, fill: Boolean = true,
) {
  val colors = MaterialTheme.colorScheme
  LargeButton(text, onClick, modifier, enabled, busy, icon, fill, ButtonDefaults.buttonColors(containerColor = colors.errorContainer, contentColor = colors.onErrorContainer))
}

/** Cancel, skip, and quiet links. */
@Composable
fun QuietButton(text: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  TextButton(onClick, modifier.heightIn(min = 48.dp).testTag(tag), enabled) { Text(text, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun LargeButton(
  text: String, onClick: () -> Unit, modifier: Modifier, enabled: Boolean, busy: Boolean, icon: ImageVector?, fill: Boolean, colors: ButtonColors,
) {
  val shown by animateFloatAsState(if (busy) 0f else 1f, LocalMotionPolicy.current.fade(), label = "busy")
  Button({ if (!busy) onClick() }, (if (fill) modifier.fillMaxWidth() else modifier).heightIn(min = 52.dp), enabled || busy, colors = colors) {
    // The label stays laid out under the progress, so the button keeps its size and its name.
    Box(contentAlignment = Alignment.Center) {
      Row(Modifier.graphicsLayer { alpha = shown }, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 10.dp).size(20.dp))
        Text(text, style = MaterialTheme.typography.titleMedium)
      }
      if (busy) CircularProgressIndicator(Modifier.size(24.dp), LocalContentColor.current, 2.5.dp)
    }
  }
}
