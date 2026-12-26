package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * Over open details, in place of the viewer's own bars: a dark strip under the status bar, as the details scroll beneath it, and the way
 * back to the picture where the viewer's back button is. They come once the viewer's own are gone.
 */
@Composable
internal fun DetailsBars(m: ViewerMotion, onBack: () -> Unit) {
  val isShown by remember(m) { derivedStateOf { m.info > .5f } }
  if (!isShown) return
  fun there() = (m.info * 2 - 1).coerceAtLeast(0f)
  Box(Modifier.fillMaxSize()) {
    Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).testTag("viewer-details-strip").drawBehind { drawRect(Color.Black, alpha = STRIP * there()) })
    RoundButton(
      Icons.Back, tr(S.back), "viewer-details-back",
      // Only the button fades as a whole, with room for its shadow: a layer over the window would need a buffer in that size.
      Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).graphicsLayer { alpha = there() }.padding(8.dp)
        .shadow(4.dp, CircleShape).background(MaterialTheme.colorScheme.surface, CircleShape),
      tint = MaterialTheme.colorScheme.onSurface, onClick = onBack,
    )
  }
}

/** `asset_viewer.page.dart`. */
private const val STRIP = .6f
