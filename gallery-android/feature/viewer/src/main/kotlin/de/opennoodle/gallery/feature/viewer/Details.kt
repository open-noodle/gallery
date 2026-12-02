package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** The sheet that dragging up brings, 1:1 with the finger; the photo shrinks above it. */
@Composable
internal fun DetailsPanel(m: ViewerMotion, h: Float, photo: AssetDetails, content: @Composable (AssetDetails) -> Unit) {
  val scope = rememberCoroutineScope()
  val policy = LocalMotionPolicy.current
  val density = LocalDensity.current
  val panel = h * PANEL_SHARE
  Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
    Column(
      Modifier.fillMaxWidth().height(with(density) { panel.toDp() })
        .graphicsLayer { translationY = (1 - m.info.value) * panel * 1.05f }
        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
        .pointerInput(Unit) {
          val tracker = VelocityTracker()
          detectVerticalDragGestures(
            onDragEnd = {
              val speed = tracker.calculateVelocity().y
              scope.launch { m.info.animateTo(if (speed > 600 * density.density || m.info.value < .65f) 0f else 1f, policy.movement(Spring.Photo), -speed / panel) }
              tracker.resetTracking()
            },
          ) { change, by ->
            tracker.addPosition(change.uptimeMillis, change.position)
            change.consume()
            scope.launch { m.info.snapTo((m.info.value - by / panel).coerceIn(0f, 1f)) }
          }
        }
        .windowInsetsPadding(WindowInsets.navigationBars).testTag("viewer-details"),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).background(MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(2.dp)))
      Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)) { content(photo) }
    }
  }
}

/** When, which file and how large: what is known without asking the server. Slice 23 adds the rest. */
@Composable
fun BasicDetails(photo: AssetDetails) {
  val locale = LocalStrings.current.locale.locale
  val at = photo.localDateTime?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC) } ?: Instant.ofEpochMilli(photo.createdAt).atZone(ZoneId.systemDefault())
  Text(tr(S.date_and_time), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
  Text(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.FULL, FormatStyle.SHORT).withLocale(locale).format(at), Modifier.padding(top = 4.dp, bottom = 16.dp))
  Text(tr(S.file_name_text), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
  Text(photo.name, Modifier.padding(top = 4.dp))
  val w = photo.shownWidth()
  val h = photo.shownHeight()
  if (w != null && h != null) Text("$w × $h · %.1f MP".format(locale, w * h / 1_000_000f), Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private const val PANEL_SHARE = .56f
