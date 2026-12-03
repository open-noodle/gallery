package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

// What sign-in and the first run are made of: one thing at a time, in large words.

/** [order] says which way a step goes: forward from the end, back to it. */
@Composable
fun <T> StepSlide(step: T, order: (T) -> Int, modifier: Modifier = Modifier, key: (T) -> Any? = { it }, content: @Composable (T) -> Unit) {
  val policy = LocalMotionPolicy.current
  val side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
  AnimatedContent(
    step, modifier, contentKey = key,
    transitionSpec = {
      val way = side * if (order(targetState) >= order(initialState)) 1 else -1
      if (policy.reduced) fadeIn(policy.fade()) togetherWith fadeOut(policy.fade())
      else (slideInHorizontally(policy.movement<IntOffset>(Spring.ChromeOut)) { way * it / 6 } + fadeIn(policy.fade(Duration.Base))) togetherWith
        (slideOutHorizontally(policy.movement<IntOffset>(Spring.ChromeOut)) { -way * it / 6 } + fadeOut(policy.fade(Duration.Quick)))
    },
    label = "step",
  ) { content(it) }
}

/** One step: a column of readable width, clear of bars and keyboard. [above] is free for a picture. */
@Composable
fun StepColumn(above: Dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom + if (above < 60.dp) WindowInsetsSides.Top else WindowInsetsSides.Bottom)
  Column(
    modifier.fillMaxSize().padding(top = above).imePadding().verticalScroll(rememberScrollState()).windowInsetsPadding(sides)
      .padding(horizontal = 24.dp).padding(top = if (above < 60.dp) 64.dp else 14.dp, bottom = 30.dp),
    if (above == 0.dp) Arrangement.Center else Arrangement.Top, Alignment.CenterHorizontally,
  ) { Column(Modifier.widthIn(max = 440.dp).fillMaxWidth(), content = content) }
}

@Composable
fun StepTitle(title: String, text: String?) {
  Text(
    title, Modifier.semantics { heading() },
    style = MaterialTheme.typography.headlineLarge.copy(fontSize = 32.sp, lineHeight = 37.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.7).sp, lineBreak = LineBreak.Heading),
  )
  if (text != null) Text(text, Modifier.padding(top = 6.dp, bottom = 22.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
}

/** What a step asks for, as a picture that pops once. */
@Composable
fun StepArt(icon: ImageVector) {
  val colors = MaterialTheme.colorScheme
  val policy = LocalMotionPolicy.current
  val pop = remember { Animatable(if (policy.reduced) 1f else .8f) }
  LaunchedEffect(Unit) { pop.animateTo(1f, policy.movement(Spring.Bouncy)) }
  Box(
    Modifier.padding(bottom = 26.dp).graphicsLayer {
      scaleX = pop.value
      scaleY = pop.value
    }.size(104.dp).background(colors.primaryContainer, RoundedCornerShape(36.dp)),
    Alignment.Center,
  ) { Icon(icon, null, Modifier.size(50.dp), tint = colors.onPrimaryContainer) }
}

/** The button turns into its own progress, without changing size. */
@Composable
fun BigButton(
  text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, tonal: Boolean = false, icon: ImageVector? = null,
) {
  val policy = LocalMotionPolicy.current
  val press = { if (!busy) onClick() }
  val label: @Composable () -> Unit = {
    AnimatedContent(
      busy, transitionSpec = { fadeIn(policy.fade()) togetherWith fadeOut(policy.fade(Duration.Instant)) }, contentAlignment = Alignment.Center, label = "busy",
    ) { waits ->
      if (waits) {
        CircularProgressIndicator(Modifier.size(24.dp), LocalContentColor.current, 2.5.dp)
      } else {
        Row(verticalAlignment = Alignment.CenterVertically) {
          if (icon != null) Icon(icon, null, Modifier.padding(end = 10.dp).size(20.dp))
          Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
      }
    }
  }
  val shape = modifier.fillMaxWidth().heightIn(min = 56.dp)
  if (tonal) FilledTonalButton(press, shape, enabled || busy, contentPadding = ButtonDefaults.ContentPadding) { label() }
  else Button(press, shape, enabled || busy, contentPadding = ButtonDefaults.ContentPadding) { label() }
}

@Composable
fun QuietButton(text: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  TextButton(onClick, modifier.heightIn(min = 48.dp).testTag(tag), enabled) { Text(text, fontWeight = FontWeight.SemiBold) }
}

/** An answer to what was just done, in the place where it was done. [tint] says how it went. */
@Composable
fun AnswerCard(
  icon: ImageVector, tint: Color, title: String, text: String?, modifier: Modifier = Modifier, buttons: (@Composable () -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(colors.surfaceContainerHigh).padding(16.dp)
      .semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
  ) {
    Row(Modifier.semantics(mergeDescendants = true) { }) {
      Box(Modifier.size(40.dp).background(tint.copy(alpha = .15f), RoundedCornerShape(14.dp)), Alignment.Center) { Icon(icon, null, Modifier.size(22.dp), tint = tint) }
      Column(Modifier.padding(start = 14.dp).weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.2).sp))
        if (text != null) Text(text, Modifier.padding(top = 4.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
      }
    }
    if (buttons != null) FlowRow(Modifier.padding(top = 10.dp).align(Alignment.End), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(4.dp)) { buttons() }
  }
}

/** Comes and goes in its place. What it last showed stays until it has gone. */
@Composable
fun <T : Any> Appearing(value: T?, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
  val policy = LocalMotionPolicy.current
  var kept by remember { mutableStateOf(value) }
  if (value != null) kept = value
  AnimatedVisibility(
    value != null, modifier, fadeIn(policy.fade(Duration.Base)) + expandVertically(policy.movement(Spring.ChromeOut)),
    fadeOut(policy.fade(Duration.Instant)) + shrinkVertically(policy.movement(Spring.ChromeOut)),
  ) { kept?.let { content(it) } }
}
