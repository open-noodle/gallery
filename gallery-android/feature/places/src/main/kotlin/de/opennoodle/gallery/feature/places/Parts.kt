package de.opennoodle.gallery.feature.places

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

/** The bar of a page: what it is called, and what can be done with it. */
@Composable
internal fun Bar(onBack: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, title: @Composable () -> Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    BarButton(Icons.Back, tr(S.back), "back", onBack)
    Box(Modifier.weight(1f).padding(start = 8.dp)) { title() }
    actions()
  }
}

@Composable
internal fun BarTitle(text: String, line: String? = null) {
  Column {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (line != null) Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

@Composable
internal fun BarButton(icon: ImageVector, label: String, tag: String, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  IconButton(onClick, Modifier.testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control), interactionSource = source) { Icon(icon, label) }
}

/** Over a map, of which nobody knows what it looks like. */
@Composable
internal fun FloatingButton(icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val colors = MaterialTheme.colorScheme
  IconButton(
    onClick, modifier.size(48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control).shadow(6.dp, CircleShape), enabled,
    IconButtonDefaults.iconButtonColors(colors.surfaceContainerHigh, colors.onSurface, colors.surfaceContainerHigh, colors.onSurface.copy(alpha = .38f)), source,
  ) { Icon(icon, label) }
}

/** Instead of content: nothing to show, and why. Rises once. */
@Composable
internal fun Note(icon: ImageVector, title: String, tag: String, modifier: Modifier = Modifier, text: String? = null) {
  val policy = LocalMotionPolicy.current
  val shown = remember { Animatable(0f) }
  val risen = remember { Animatable(if (policy.reduced) 1f else 0f) }
  LaunchedEffect(Unit) { policy.fading { shown.animateTo(1f, policy.fade()) } }
  LaunchedEffect(Unit) { risen.animateTo(1f, policy.movement(Spring.Gentle)) }
  Box(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(40.dp), Alignment.Center) {
    Column(
      Modifier.widthIn(max = 340.dp).testTag(tag).graphicsLayer {
        alpha = shown.value
        translationY = (1 - risen.value) * 8.dp.toPx()
      }.semantics { liveRegion = LiveRegionMode.Polite },
      Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
    ) {
      Box(Modifier.padding(bottom = 16.dp).size(88.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(30.dp)), Alignment.Center) {
        Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
      }
      Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
      if (text != null) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
  }
}
