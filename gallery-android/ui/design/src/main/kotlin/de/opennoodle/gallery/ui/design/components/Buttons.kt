package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy

/**
 * The one main action of a screen. While [busy] it shows its progress, keeps its size and takes no taps. [colors] is for a page
 * that is not the theme's, the brand's sign-in ([de.opennoodle.gallery.ui.design.theme.Brand.button]). [small]: 40 dp high, in a
 * card or a row rather than at the foot of a screen (search's top hit).
 */
@Composable
fun MainButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null, fill: Boolean = true,
  colors: MainColors? = null, small: Boolean = false,
) {
  if (colors == null) return LargeButton(text, onClick, modifier, enabled, busy, icon, fill, ButtonDefaults.buttonColors(), small)
  val policy = LocalMotionPolicy.current
  // A light passing across now and then, drawn without recomposing; none with reduced motion.
  var at by remember { mutableFloatStateOf(-1f) }
  if (colors.sheen && !policy.reduced) LaunchedEffect(Unit) {
    val start = withInfiniteAnimationFrameNanos { it }
    while (true) withInfiniteAnimationFrameNanos { now ->
      val phase = ((now - start) / 1_000_000L % SHEEN_EVERY).toFloat() - (SHEEN_EVERY - SHEEN_TAKES)
      at = if (phase < 0f) -1f else SheenCurve.transform(phase / SHEEN_TAKES)
    }
  }
  val look = Modifier.clip(CircleShape).background(colors.container, CircleShape, if (enabled || busy) 1f else .5f).drawWithContent {
    drawContent()
    val p = at
    if (p >= 0f) {
      val x = size.width * (-1.2f + 2.4f * p)
      // 105 degrees, as wide as the button: clear, then light at the middle, then clear.
      val slope = size.height * .27f
      drawRect(Brush.linearGradient(.35f to Color.Transparent, .5f to SheenLight, .65f to Color.Transparent, start = Offset(x - slope, 0f), end = Offset(x + size.width + slope, size.height)))
    }
  }
  val buttonColors = ButtonDefaults.buttonColors(Color.Transparent, colors.content, Color.Transparent, colors.content.copy(alpha = .5f))
  LargeButton(text, onClick, modifier.then(look), enabled, busy, icon, fill, buttonColors, small)
}

/** A [MainButton] that is not the theme's: [container] under [content], and a [sheen] passing every few seconds. */
@Immutable
class MainColors(val container: Brush, val content: Color, val sheen: Boolean = false)

private const val SHEEN_EVERY = 5_000L
private const val SHEEN_TAKES = 900f
private val SheenCurve = CubicBezierEasing(.25f, .1f, .25f, 1f)
// design: the sheen is white light on any container
private val SheenLight = Color(0x66FFFFFF)

/** The second choice beside a [MainButton]. [small] as the [MainButton]'s; a row's "+ N" sets its own 32 dp height. */
@Composable
fun SecondButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, icon: ImageVector? = null, fill: Boolean = true,
  small: Boolean = false,
) = LargeButton(text, onClick, modifier, enabled, busy, icon, fill, ButtonDefaults.filledTonalButtonColors(), small)

/**
 * The smallest form of [SecondButton], a pill of choice (search's scope pill, Android search spec 4.1, 10.4): 32 dp, tonal, its
 * [icon], its [text] when there is one (at most 140 dp), and a drop-down arrow. [label] names it to TalkBack when [text] is hidden.
 */
@Composable
fun PillButton(text: String?, icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
    modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(colors.secondaryContainer)
      .clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = label }.testTag(tag)
      .padding(start = 10.dp, end = 4.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(18.dp), tint = colors.onSecondaryContainer)
    if (text != null) {
      Text(
        text, Modifier.widthIn(max = 140.dp).testTag("$tag-name"), colors.onSecondaryContainer, style = MaterialTheme.typography.labelLarge,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
    }
    Icon(Icons.ArrowDropDown, null, Modifier.size(18.dp), tint = colors.onSecondaryContainer)
  }
}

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
  small: Boolean = false,
) {
  val shown by animateFloatAsState(if (busy) 0f else 1f, LocalMotionPolicy.current.fade(), label = "busy")
  Button(
    { if (!busy) onClick() }, (if (fill) modifier.fillMaxWidth() else modifier).heightIn(min = if (small) 40.dp else 52.dp), enabled || busy, colors = colors,
    contentPadding = if (small) PaddingValues(start = 12.dp, end = 16.dp) else ButtonDefaults.ContentPadding,
  ) {
    // The label stays laid out under the progress, so the button keeps its size and its name.
    Box(contentAlignment = Alignment.Center) {
      Row(Modifier.graphicsLayer { alpha = shown }, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = if (small) 6.dp else 10.dp).size(if (small) 18.dp else 20.dp))
        Text(text, style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium, maxLines = if (small) 1 else Int.MAX_VALUE)
      }
      if (busy) CircularProgressIndicator(Modifier.size(24.dp), LocalContentColor.current, 2.5.dp)
    }
  }
}
