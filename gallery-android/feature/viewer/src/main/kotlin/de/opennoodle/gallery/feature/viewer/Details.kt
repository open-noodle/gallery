package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.plus
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import kotlin.math.min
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The sheet that dragging up brings, 1:1 with the finger; the photo goes up above it. On a wide window (landscape, a tablet) it lies
 * beside the photo at the end. A drag down from the top of its list takes it away, as its handle does.
 *
 * [scope] is the viewer's, not the panel's own: the panel goes as soon as [ViewerMotion.info] reaches 0, while its spring still swings
 * past it, and an animation that ended there would leave it just below 0.
 */
@Composable
internal fun DetailsPanel(m: ViewerMotion, scope: CoroutineScope, w: Float, h: Float, photo: AssetDetails, content: @Composable (AssetDetails) -> Unit) {
  val policy = LocalMotionPolicy.current
  val density = LocalDensity.current
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val side = isSide(w, h)
  val panel = if (side) sideWidth(w, density.density) else h * PANEL_SHARE
  fun settle(speed: Float) {
    scope.launch { m.info.animateTo(if (speed > 600 * density.density || m.info.value < .65f) 0f else 1f, policy.movement(Spring.Photo), -speed / panel) }
  }
  // Away from the photo: down for the sheet, towards the edge beside it.
  val pulling = remember(side, rtl) {
    object : NestedScrollConnection {
      var isPulling = false

      override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (isPulling && available.y < 0f && m.info.value < 1f) {
          scope.launch { m.info.snapTo((m.info.value + (-available.y) / panel).coerceIn(0f, 1f)) }
          return Offset(0f, available.y)
        }
        return Offset.Zero
      }

      override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (side || available.y <= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
        isPulling = true
        scope.launch { m.info.snapTo((m.info.value - available.y / panel).coerceIn(0f, 1f)) }
        return Offset(0f, available.y)
      }

      override suspend fun onPreFling(available: Velocity): Velocity {
        if (!isPulling) return Velocity.Zero
        isPulling = false
        settle(available.y)
        return available
      }
    }
  }
  val tracker = remember { VelocityTracker() }
  val large = MaterialTheme.shapes.large
  val none = CornerSize(0.dp)
  val shape = when {
    !side -> large.copy(bottomStart = none, bottomEnd = none)
    else -> large.copy(topEnd = none, bottomEnd = none)
  }
  Box(Modifier.fillMaxSize(), if (side) Alignment.CenterEnd else Alignment.BottomCenter) {
    Column(
      (if (side) Modifier.width(with(density) { panel.toDp() }).fillMaxHeight() else Modifier.fillMaxWidth().height(with(density) { panel.toDp() }))
        .graphicsLayer {
          val away = (1 - m.info.value) * panel * 1.05f
          if (side) translationX = if (rtl) -away else away else translationY = away
        }
        .background(MaterialTheme.colorScheme.surface, shape)
        .pointerInput(side, rtl) {
          if (side) {
            detectHorizontalDragGestures(onDragEnd = {
              settle(tracker.calculateVelocity().x.let { if (rtl) -it else it })
              tracker.resetTracking()
            }) { change, by ->
              tracker.addPosition(change.uptimeMillis, change.position)
              change.consume()
              scope.launch { m.info.snapTo((m.info.value - (if (rtl) -by else by) / panel).coerceIn(0f, 1f)) }
            }
          } else {
            detectVerticalDragGestures(onDragEnd = {
              settle(tracker.calculateVelocity().y)
              tracker.resetTracking()
            }) { change, by ->
              tracker.addPosition(change.uptimeMillis, change.position)
              change.consume()
              scope.launch { m.info.snapTo((m.info.value - by / panel).coerceIn(0f, 1f)) }
            }
          }
        }
        .windowInsetsPadding(WindowInsets.navigationBars.only(if (side) WindowInsetsSides.End + WindowInsetsSides.Bottom else WindowInsetsSides.Bottom))
        .testTag("viewer-details"),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      if (!side) Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
      Column(
        Modifier.fillMaxWidth().nestedScroll(pulling).verticalScroll(rememberScrollState()).imePadding()
          .padding(start = 20.dp, end = 20.dp, top = if (side) 24.dp else 16.dp, bottom = 28.dp),
      ) { content(photo) }
    }
  }
}

/** Landscape and wide windows have the details beside the photo. */
internal fun isSide(w: Float, h: Float) = w > h

/** Pixels, of a window [w] pixels wide with [dp] pixels per dp. */
internal fun sideWidth(w: Float, dp: Float) = min(SIDE_WIDTH * dp, w * SIDE_SHARE)

/** When, which file and how large: what is known without asking the server. The details sheet adds the rest. */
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
private const val SIDE_WIDTH = 420f
private const val SIDE_SHARE = .45f
