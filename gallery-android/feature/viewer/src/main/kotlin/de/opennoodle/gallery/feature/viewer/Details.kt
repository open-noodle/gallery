package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The page of a picture whose details are open or on their way: room for the picture, through which it is seen, and [content] below it. Over
 * the picture, so that every touch scrolls the page; a tap beside the details is [onPicture].
 */
@Composable
internal fun DetailsScroller(details: PageDetails, fling: FlingBehavior, onPicture: () -> Unit, content: @Composable () -> Unit) {
  val density = LocalDensity.current
  val shape = details.shape
  val large = MaterialTheme.shapes.large
  val corners = remember(large) { large.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) }
  val picked by rememberUpdatedState(onPicture)
  val title = tr(S.details)
  LaunchedEffect(details) { details.arrive() }
  val rows = remember { RowKeepsItsSwipe() }
  val isReduced = LocalMotionPolicy.current.reduced
  Column(
    // Shorter while the keyboard is up, so that the field that is written in is scrolled above it. No stretch at its ends: the picture
    // beneath would not stretch along.
    Modifier.fillMaxSize().imePadding().testTag("viewer-details-page").verticalScroll(details.scroll, overscrollEffect = null, flingBehavior = fling),
  ) {
    Spacer(
      Modifier.fillMaxWidth().height(with(density) { shape.begin.toDp() }).testTag("viewer-details-picture")
        .pointerInput(details) { detectTapGestures { picked() } },
    )
    Column(
      Modifier.fillMaxWidth().heightIn(min = with(density) { shape.least.toDp() })
        // They rise from below and fade in, both by how far the page is, so that a finger can hold them anywhere. What is drawn fades by itself: a
        // layer that fades as a whole needs a buffer in its size, made in the very frame in which the finger sets the page going.
        .graphicsLayer {
          val at = details.scroll.value.toFloat()
          compositingStrategy = CompositingStrategy.ModulateAlpha
          translationY = if (isReduced) 0f else shape.lag(at)
          alpha = shape.shown(at)
        }
        .background(MaterialTheme.colorScheme.surface, corners).semantics { paneTitle = title }.testTag("viewer-details").nestedScroll(rows)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
      Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 28.dp)) { content() }
    }
  }
}

/**
 * A row in the details that a swipe has moved keeps the whole of it: the page turns only with one that begins at the row's end. The pager
 * would take what the row leaves over, in the same swipe.
 */
private class RowKeepsItsSwipe : NestedScrollConnection {
  private var hasMoved = false
  private var hadMoved = false

  override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
    // Not of a fling: the pager ends that at the row's end. Kept from it, it would go on there unseen, and take the next touch for itself.
    if (source != NestedScrollSource.UserInput) return Offset.Zero
    if (consumed.x != 0f) hasMoved = true
    return if (hasMoved) Offset(available.x, 0f) else Offset.Zero
  }

  /** Every swipe ends with this one, also without speed. The end of its fling is not told if another touch stops it. */
  override suspend fun onPreFling(available: Velocity): Velocity {
    hadMoved = hasMoved
    hasMoved = false
    return Velocity.Zero
  }

  override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity = if (hadMoved) Velocity(available.x, 0f) else Velocity.Zero
}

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
