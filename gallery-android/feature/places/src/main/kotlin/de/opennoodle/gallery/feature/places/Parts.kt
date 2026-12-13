package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** Over a map, of which nobody knows what it looks like: a [RoundButton] on a ground of its own. */
@Composable
internal fun FloatingButton(icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Box(modifier.shadow(6.dp, CircleShape).background(colors.surfaceContainerHigh, CircleShape)) {
    RoundButton(icon, label, tag, tint = colors.onSurface, enabled = enabled, onClick = onClick)
  }
}

/** Instead of content: nothing to show, and why; [onRetry] where asking again may help. */
@Composable
internal fun Note(icon: ImageVector, title: String, tag: String, modifier: Modifier = Modifier, text: String? = null, onRetry: (() -> Unit)? = null) {
  EmptyState(
    icon, title, text, modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    action = onRetry?.let { tr(S.retry) }, actionTag = "$tag-retry", onAction = { onRetry?.invoke() },
  )
}
