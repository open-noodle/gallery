package de.opennoodle.gallery.feature.locked

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.locked.PIN_LENGTH
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/**
 * Asks for a PIN with keys of its own: a keyboard is another app, in a window of its own that is not secure, and may remember.
 * Two columns where there is little height.
 */
@Composable
internal fun PinPad(
  icon: ImageVector,
  title: String,
  text: String?,
  digits: Int,
  problem: String?,
  busy: Boolean,
  onDigit: (Char) -> Unit,
  onErase: () -> Unit,
  modifier: Modifier = Modifier,
  others: @Composable ColumnScope.() -> Unit,
) {
  val focus = remember { FocusRequester() }
  val haptics = LocalHaptics.current
  LaunchedEffect(problem) { if (problem != null) haptics.play(Haptic.Reject) }
  LaunchedEffect(Unit) { focus.requestFocus() }
  BoxWithConstraints(
    modifier.fillMaxSize().testTag("pin").focusRequester(focus).onPreviewKeyEvent { event ->
      val digit = event.utf16CodePoint.toChar().takeIf { it in '0'..'9' }
      when {
        event.type != KeyEventType.KeyDown -> false
        digit != null -> true.also { if (!busy) onDigit(digit) }
        event.key == Key.Backspace -> true.also { if (!busy) onErase() }
        else -> false
      }
    }.focusable(),
  ) {
    val lying = maxHeight < 560.dp && maxWidth > 560.dp
    val key = if (lying) minOf(64.dp, (maxHeight - 60.dp) / 4) else 72.dp
    if (lying) {
      Row(Modifier.fillMaxSize(), Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        Column(Modifier.weight(1f, fill = false).widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
          Question(icon, title, text, digits, problem)
          others()
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) { Keys(key.coerceAtLeast(48.dp), digits, busy, onDigit, onErase) }
      }
    } else {
      Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
      ) {
        Question(icon, title, text, digits, problem)
        Spacer(Modifier.size(20.dp))
        Keys(key, digits, busy, onDigit, onErase)
        Spacer(Modifier.size(8.dp))
        others()
      }
    }
  }
}

@Composable
private fun Question(icon: ImageVector, title: String, text: String?, digits: Int, problem: String?) {
  Box(Modifier.size(72.dp).clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
    Icon(icon, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
  }
  Text(
    title, Modifier.widthIn(max = 380.dp).padding(top = 18.dp).testTag("pin-title").semantics {
      heading()
      // The next question takes the place of this one.
      liveRegion = LiveRegionMode.Polite
    },
    style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
  )
  if (text != null) Text(text, Modifier.widthIn(max = 380.dp).padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
  Dots(digits, problem != null)
  // Its place is kept, so that the keys stay where the finger is.
  Box(Modifier.heightIn(min = 28.dp).padding(top = 4.dp), Alignment.Center) { if (problem != null) Problem(problem) }
}

@Composable
private fun Dots(digits: Int, failed: Boolean) {
  val said = tr(S.pin_code_digits_entered, "count" to digits, "total" to PIN_LENGTH)
  val label = tr(S.user_pin_code_settings)
  val color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
  Row(
    Modifier.padding(top = 22.dp).testTag("digits").semantics {
      contentDescription = label
      stateDescription = said
      liveRegion = LiveRegionMode.Polite
    },
    Arrangement.spacedBy(14.dp),
  ) {
    repeat(PIN_LENGTH) { i ->
      Box(Modifier.size(16.dp).clip(CircleShape).then(if (i < digits) Modifier.background(color) else Modifier.border(2.dp, MaterialTheme.colorScheme.outline, CircleShape)))
    }
  }
}

/** As on a telephone, whichever way the text runs. */
@Composable
private fun Keys(size: Dp, digits: Int, busy: Boolean, onDigit: (Char) -> Unit, onErase: () -> Unit) {
  val haptics = LocalHaptics.current
  CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Column(Modifier.testTag("keys"), Arrangement.spacedBy(10.dp)) {
      for (row in listOf("123", "456", "789")) Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        for (digit in row) KeyButton(size, "key:$digit", !busy, { haptics.play(Haptic.Tick); onDigit(digit) }) { Digit(digit) }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Spacer(Modifier.size(size))
        KeyButton(size, "key:0", !busy, { haptics.play(Haptic.Tick); onDigit('0') }) { Digit('0') }
        val erase = tr(S.delete)
        KeyButton(size, "erase", !busy && digits > 0, onErase, filled = false) {
          Icon(LockedIcons.Erase, erase, tint = if (digits > 0 && !busy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = .38f))
        }
      }
    }
  }
}

@Composable
private fun Digit(digit: Char) = Text("$digit", style = MaterialTheme.typography.headlineSmall)

@Composable
private fun KeyButton(size: Dp, tag: String, enabled: Boolean, onClick: () -> Unit, filled: Boolean = true, content: @Composable () -> Unit) {
  val source = remember { MutableInteractionSource() }
  Box(
    Modifier.size(size).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control).clip(CircleShape)
      .then(if (filled) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier)
      .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick),
    Alignment.Center,
  ) { content() }
}
