package de.opennoodle.gallery.app.bubble

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.createBitmap
import de.opennoodle.gallery.app.R
import de.opennoodle.gallery.feature.collections.CollectionPictures
import de.opennoodle.gallery.feature.collections.pick.TargetLabel
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import java.text.BreakIterator

// Over a viewfinder, whatever the app's theme: dark glass and the brand's light accent.
private val Accent = Color(0xFFACCBFA)
private val OnAccent = Color(0xFF0B1B3A)
private val Glass = Color(0xAD16171E)
private val Hairline = Color(0x24FFFFFF)
private val OnGlass = Color.White
private val Rim = Color(0xFF16171E)

internal const val BUBBLE_DP = 52

/** Around the disc, so the count badge that overhangs it is not cut off by the window. */
internal const val BUBBLE_PAD_DP = 8

/** Past the pill's width on the side it grows to: its spring overshoots by up to this much before it settles. */
internal const val PILL_OVERSHOOT_DP = 16

private const val PILL_PAD_DP = 6
private const val LABEL_START_DP = 2
private const val LABEL_END_DP = 10
private const val LABEL_MAX_DP = 180
private val LabelStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium)

/** The first grapheme, not the first char: a flag is four UTF-16 units, and half of one draws as a box. */
private fun String.firstGrapheme(): String {
  val text = trim()
  if (text.isEmpty()) return ""
  val breaks = BreakIterator.getCharacterInstance().apply { setText(text) }
  val end = breaks.next()
  return if (end == BreakIterator.DONE) text else text.substring(0, end)
}

/** Its cover, or its first letter on a disc where it has none. [flare] runs from 1 to 0 once per photo taken. */
@Composable
private fun TargetAvatar(target: TargetLabel, pictures: CollectionPictures, size: Dp, flare: Float) {
  val side = with(LocalDensity.current) { size.roundToPx() }
  val cover by produceState<ImageBitmap?>(null, target.cover, side) { value = target.cover?.let { pictures.photo(it, side) } }
  val ring = Modifier.border((2 + 3 * flare).dp, Accent.copy(alpha = 0.55f + 0.45f * (1f - flare)), CircleShape)
  Box(Modifier.size(size).clip(CircleShape).background(Color(0xFF3A4A66)).then(ring), Alignment.Center) {
    val picture = cover
    if (picture != null) Image(picture, null, Modifier.size(size), contentScale = ContentScale.Crop)
    else Text(target.name.firstGrapheme().uppercase(), color = OnGlass, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Medium)
  }
}

/**
 * The bubble: what is chosen, and a flare when a photo is saved. [peeking]: a moment as a pill that names what is chosen.
 * [mirrored]: docked on the right, so the pill grows to the left. [pulses] moves once per photo taken.
 */
@Composable
internal fun Bubble(
  chosen: List<TargetLabel>, pictures: CollectionPictures, idle: Boolean, peeking: Boolean, pulses: Int, mirrored: Boolean,
  onPillWidth: (Int) -> Unit, onResized: () -> Unit,
) {
  val motion = LocalMotionPolicy.current
  val label = chosen.map { it.name }.filter { it.isNotBlank() }.joinToString(", ")
  // Measured before it opens, so its window is wide enough from the first frame: a window that grows with it lags a frame behind,
  // and the name shows cut off while it catches up.
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val pillWidth = remember(label, density) {
    with(density) {
      val text = measurer.measure(label, LabelStyle, maxLines = 1).size.width.coerceAtMost(LABEL_MAX_DP.dp.roundToPx())
      text + (BUBBLE_DP + PILL_PAD_DP * 2 + LABEL_START_DP + LABEL_END_DP + BUBBLE_PAD_DP * 2).dp.roundToPx()
    }
  }
  LaunchedEffect(pillWidth) { onPillWidth(pillWidth) }
  val alpha by animateFloatAsState(if (idle && !peeking) 0.62f else 1f, motion.fade(), label = "alpha")
  val pulse = remember { Animatable(0f) }
  LaunchedEffect(pulses) {
    if (pulses == 0) return@LaunchedEffect
    pulse.snapTo(1f)
    pulse.animateTo(0f, motion.movement(Spring.Depth))
  }
  val flare = pulse.value.coerceIn(0f, 1f)
  val pill = peeking && chosen.isNotEmpty()
  Box(Modifier.padding(BUBBLE_PAD_DP.dp)) {
    CompositionLocalProvider(LocalLayoutDirection provides if (mirrored) LayoutDirection.Rtl else LayoutDirection.Ltr) {
      Row(
        Modifier.alpha(alpha).height(BUBBLE_DP.dp)
          // A background of that shape, not a clip: the badge lies outside the circle.
          .background(Glass, CircleShape).border(1.dp, Hairline, CircleShape)
          .animateContentSize(motion.movement(Spring.Gentle)) { _, _ -> onResized() }
          .padding(horizontal = if (pill) PILL_PAD_DP.dp else 0.dp)
          .width(if (pill) Dp.Unspecified else BUBBLE_DP.dp),
        if (pill) Arrangement.Start else Arrangement.Center, Alignment.CenterVertically,
      ) {
        Box(Modifier.size(BUBBLE_DP.dp), Alignment.Center) {
          when (chosen.size) {
            0 -> AppMark()
            1 -> TargetAvatar(chosen[0], pictures, 34.dp, flare)
            // 26 dp each, 9 of them overlapping: 43 dp inside the 52 dp disc.
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
              TargetAvatar(chosen[1], pictures, 26.dp, flare)
              Box(Modifier.offset(x = (-9).dp).size(31.dp).background(Rim, CircleShape), Alignment.Center) {
                TargetAvatar(chosen[0], pictures, 26.dp, flare)
              }
            }
          }
        }
        if (pill) Text(
          label, Modifier.padding(start = LABEL_START_DP.dp, end = LABEL_END_DP.dp).widthIn(max = LABEL_MAX_DP.dp),
          color = OnGlass, style = LabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
      }
    }
    // Beside the disc rather than in it, so it sits on the rim.
    if (chosen.size > 1 && !peeking) Box(
      Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(18.dp).background(Accent, CircleShape).border(2.dp, Rim, CircleShape),
      Alignment.Center,
    ) { Text("${chosen.size}", color = OnAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
  }
}

/**
 * The app's icon, when nothing is chosen. Drawn by hand: the launcher icon is an adaptive one, which `painterResource` cannot draw.
 */
@Composable
private fun AppMark() {
  val resources = LocalResources.current
  val side = with(LocalDensity.current) { 30.dp.roundToPx() }.coerceAtLeast(1)
  val icon = remember(resources, side) {
    runCatching {
      val drawable = ResourcesCompat.getDrawable(resources, R.mipmap.ic_launcher, null) ?: return@runCatching null
      createBitmap(side, side).also { bitmap ->
        drawable.setBounds(0, 0, side, side)
        drawable.draw(android.graphics.Canvas(bitmap))
      }.asImageBitmap()
    }.getOrNull()
  }
  if (icon == null) Box(Modifier.size(26.dp).clip(CircleShape).background(Accent.copy(alpha = 0.35f)))
  else Image(icon, null, Modifier.size(30.dp).clip(CircleShape))
}
