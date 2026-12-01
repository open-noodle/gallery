package de.opennoodle.gallery.feature.backup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.design.theme.caution
import de.opennoodle.gallery.ui.design.theme.good
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

@Composable
fun color(tone: Tone): Color = with(MaterialTheme.colorScheme) {
  when (tone) {
    Tone.Good -> good
    Tone.Warn -> caution
    Tone.Bad -> error
    Tone.Busy -> primary
    Tone.Quiet -> onSurfaceVariant
  }
}

/** Without motion a fade is still seen: AnimatedContent takes its clock from the composition, which `fading` cannot change. */
private fun MotionPolicy.swap() = ContentTransform(fadeIn(fade()), fadeOut(fade()), sizeTransform = SizeTransform(false) { _, _ -> movement(Spring.ChromeOut) })

/** A number whose digits roll, each on its own. What it says aloud is somebody else's. */
@Composable
fun Rolling(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  // Numbers read from left to right everywhere.
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Row(modifier) {
      text.forEachIndexed { k, char ->
        // Keyed from the end, so the units stay the units when a number gets shorter.
        key(text.length - k) {
          AnimatedContent(
            char,
            transitionSpec = {
              if (policy.reduced) return@AnimatedContent policy.swap()
              val up = targetState > initialState
              val enter = slideInVertically(policy.movement<IntOffset>(Spring.Snappy)) { if (up) it / 2 else -it / 2 } + fadeIn(policy.fade(Duration.Instant))
              val exit = slideOutVertically(policy.movement<IntOffset>(Spring.Snappy)) { if (up) -it / 2 else it / 2 } + fadeOut(policy.fade(Duration.Instant))
              enter togetherWith exit using SizeTransform(false)
            },
            label = "digit",
          ) { Text("$it", color = color, style = style.copy(fontFeatureSettings = "tnum")) }
        }
      }
    }
  }
}

/** That of its first letter. */
internal fun directionOf(text: String, otherwise: LayoutDirection): LayoutDirection {
  for (char in text) when (Character.getDirectionality(char)) {
    Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return LayoutDirection.Ltr
    Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return LayoutDirection.Rtl
  }
  return otherwise
}

private fun String.isNumber() = any { it.isDigit() } && all { it.isDigit() || !it.isLetter() }

/**
 * The one sentence. Another [case] fades in, within one only the number rolls. Its lines are of about the same length, so no
 * word is left alone on the last one.
 */
@Composable
fun Sentence(text: String, case: Any, modifier: Modifier = Modifier, center: Boolean = true, color: Color = MaterialTheme.colorScheme.onSurface) {
  val policy = LocalMotionPolicy.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val measurer = rememberTextMeasurer()
  val style = MaterialTheme.typography.headlineSmall.copy(
    fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.4).sp, fontFeatureSettings = "tnum",
  )
  AnimatedContent(
    case,
    modifier.clearAndSetSemantics {
      contentDescription = text
      liveRegion = LiveRegionMode.Polite
      heading()
    },
    transitionSpec = {
      if (policy.reduced) return@AnimatedContent policy.swap()
      val enter = fadeIn(policy.fade(Duration.Base)) + slideInVertically(policy.movement<IntOffset>(Spring.ChromeOut)) { 10 }
      enter togetherWith fadeOut(policy.fade(Duration.Quick)) using SizeTransform(false) { _, _ -> policy.movement(Spring.ChromeOut) }
    },
    contentAlignment = if (center) Alignment.TopCenter else Alignment.TopStart,
    label = "sentence",
  ) { shown ->
    val kept = remember(shown) { mutableStateOf(text) }
    if (shown == case) kept.value = text
    // Words that are not translated go their own way, also where the page goes the other.
    CompositionLocalProvider(LocalLayoutDirection provides directionOf(kept.value, LocalLayoutDirection.current)) { FlowRow(
      Modifier.layout { measurable, constraints ->
        // As it is laid out below: word by word, and digit by digit.
        val words = kept.value.split(' ')
        fun wide(text: String) = measurer.measure(text, style).size.width
        val widths = words.mapIndexed { k, word ->
          val space = if (k < words.lastIndex) " " else ""
          if (word.isNumber()) word.sumOf { wide("$it") } + (if (space.isEmpty()) 0 else wide(space)) else wide(word + space)
        }
        fun lines(width: Int): Int {
          var lines = 1
          var used = 0
          for (w in widths) {
            if (used > 0 && used + w > width) {
              lines++
              used = 0
            }
            used += w
          }
          return lines
        }
        val needed = lines(constraints.maxWidth)
        var width = constraints.maxWidth
        if (needed > 1) {
          var low = constraints.maxWidth / 2
          while (width - low > 8) {
            val middle = (low + width) / 2
            if (lines(middle) > needed) low = middle else width = middle
          }
        }
        val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
        layout(constraints.maxWidth, placeable.height) { placeable.place(if (center) (constraints.maxWidth - width) / 2 else if (rtl) constraints.maxWidth - width else 0, 0) }
      },
      horizontalArrangement = if (center) Arrangement.Center else if (rtl) Arrangement.Absolute.Right else Arrangement.Absolute.Left,
    ) {
      val words = kept.value.split(' ')
      words.forEachIndexed { k, word ->
        val space = if (k < words.lastIndex) " " else ""
        if (word.isNumber()) Row {
          Rolling(word, style, color)
          Text(space, style = style)
        } else Text(word + space, color = color, style = style)
      }
    } }
  }
}

/** How far, in the color of how things are, with one sign in the middle. [celebrate] counts runs that really came to their end. */
@Composable
fun StatusRing(tone: Tone, progress: Float?, sign: ImageVector, size: Dp, celebrate: Int, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val color by animateColorAsState(color(tone), policy.fade(Duration.Base), label = "tone")
  val track = MaterialTheme.colorScheme.surfaceContainerHighest
  // Round ends would close a gap as small as that of one photo in a thousand.
  val wanted = if (tone == Tone.Good) 1f else progress?.let { if (it < 1f) it.coerceAtMost(.93f) else it } ?: 0f
  val part by animateFloatAsState(wanted, policy.movement(Spring.Gentle), label = "progress")
  val tick = remember { Animatable(if (tone == Tone.Good) 1f else 0f) }
  val pulse = remember { Animatable(1f) }
  LaunchedEffect(tone == Tone.Good) { if (tone == Tone.Good) tick.animateTo(1f, policy.movement(Duration.Slow)) else tick.snapTo(0f) }
  LaunchedEffect(celebrate) {
    if (celebrate > 0 && !policy.reduced) {
      pulse.snapTo(0f)
      pulse.animateTo(1f, policy.movement(Duration.Burst))
    }
  }
  Box(modifier.size(size).clearAndSetSemantics { }, Alignment.Center) {
    val check = remember { Path() }
    val drawn = remember { Path() }
    val measure = remember { PathMeasure() }
    Canvas(Modifier.fillMaxSize()) {
      val width = this.size.width * .075f
      val radius = (this.size.width - width) / 2
      if (pulse.value < 1f) drawCircle(color, radius * (1 + .34f * pulse.value), alpha = .28f * (1 - pulse.value), style = Stroke(width * (1.4f - pulse.value)))
      drawCircle(track, radius, style = Stroke(width))
      if (part > .004f) {
        drawArc(
          color, -90f, 360 * part.coerceAtMost(1f), false, Offset(width / 2, width / 2), Size(radius * 2, radius * 2), style = Stroke(width, cap = StrokeCap.Round),
        )
      }
      if (tick.value > 0f) {
        val s = this.size.width
        check.rewind()
        check.moveTo(s * .33f, s * .515f)
        check.lineTo(s * .45f, s * .63f)
        check.lineTo(s * .675f, s * .385f)
        measure.setPath(check, false)
        drawn.rewind()
        measure.getSegment(0f, measure.length * tick.value, drawn, true)
        drawPath(drawn, color, style = Stroke(width * 1.08f, cap = StrokeCap.Round, join = StrokeJoin.Round))
      }
    }
    AnimatedContent(
      if (tone == Tone.Good) null else sign,
      transitionSpec = {
        if (policy.reduced) policy.swap()
        else (fadeIn(policy.fade()) + scaleIn(policy.movement(Spring.Snappy), .6f)) togetherWith
          (fadeOut(policy.fade(Duration.Instant)) + scaleOut(policy.movement(Spring.ChromeOut), .8f))
      },
      label = "sign",
    ) { if (it != null) Icon(it, null, Modifier.size(size * .34f), tint = color) else Spacer(Modifier.size(size * .34f)) }
  }
}

/** The ring on a picture that is on its way. */
@Composable
internal fun SendingRing(progress: () -> Float, radius: Dp, modifier: Modifier = Modifier) {
  Canvas(modifier) {
    val sent = progress().coerceIn(0f, 1f)
    drawRect(Color.Black, alpha = .34f * (1 - sent))
    val width = 4.dp.toPx()
    val r = radius.toPx()
    drawCircle(Color.Black, r + width, alpha = .28f)
    drawCircle(Color.White, r, style = Stroke(width), alpha = .35f)
    drawArc(Color.White, -90f, 360 * sent, false, Offset(center.x - r, center.y - r), Size(r * 2, r * 2), style = Stroke(width, cap = StrokeCap.Round))
  }
}
