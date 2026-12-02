package de.opennoodle.gallery.feature.sharing

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a page shows of something only the server knows. */
internal sealed interface Content<out T> {
  data object Loading : Content<Nothing>

  /** There is nothing to show instead. */
  data class Missing(val error: AppError) : Content<Nothing>

  /** [staleSince]: when it was read, where it could not be read since, or cannot now. */
  data class Shown<T>(val value: T, val staleSince: Long? = null) : Content<T>
}

internal fun <T> ServerListState<T>.content(isOnline: Boolean = true): Content<T> {
  val value = value
  val error = error
  return when {
    value != null -> Content.Shown(value, readAt?.takeIf { error != null || !isOnline })
    error != null && !isRefreshing -> Content.Missing(error)
    else -> Content.Loading
  }
}

internal val AppError.isServerAway: Boolean
  get() = this == AppError.Offline || this == AppError.Unreachable || this == AppError.LocalNetworkNotAllowed || this == AppError.UnverifiedNetwork

/** A page with a large title, clear of bars and keyboard. */
@Composable
internal fun SharingPage(
  title: String, onBack: () -> Unit, modifier: Modifier = Modifier, line: String? = null, close: Boolean = false, messages: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Box {
      Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))) {
        Row(
          Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 8.dp, bottom = 4.dp).heightIn(min = 56.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
        ) {
          RoundButton(if (close) Icons.Close else Icons.Back, tr(if (close) S.close else S.back), "back", onClick = onBack)
          Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (line != null) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          actions()
        }
        Box(Modifier.weight(1f).fillMaxWidth(), content = content)
      }
      if (messages != null) SnackbarHost(messages, Modifier.align(Alignment.BottomCenter).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
    }
  }
}

/** What a list leaves free below its last row. */
@Composable
internal fun bottomRoom(): Dp = WindowInsets.safeDrawing.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding() + 24.dp

@Composable
internal fun RoundButton(icon: ImageVector, label: String, tag: String, modifier: Modifier = Modifier, enabled: Boolean = true, tint: Color = Color.Unspecified, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  IconButton(onClick, modifier.size(48.dp).testTag(tag).focusRing(source, CircleShape).pressed(source, Press.Control), enabled, interactionSource = source) {
    if (tint == Color.Unspecified) Icon(icon, label) else Icon(icon, label, tint = if (enabled) tint else tint.copy(alpha = .38f))
  }
}

/** Instead of a page's content: nothing there yet, or nothing to be had. Comes up once (6.3). */
@Composable
internal fun Note(icon: ImageVector, title: String, text: String?, tag: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
  val policy = LocalMotionPolicy.current
  val rise = remember { Animatable(0f) }
  val shown = remember { Animatable(0f) }
  LaunchedEffect(Unit) {
    launch { rise.animateTo(1f, policy.movement(Spring.Gentle)) }
    policy.fading { shown.animateTo(1f, policy.fade()) }
  }
  Column(
    modifier.fillMaxSize().testTag(tag).verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 40.dp).graphicsLayer {
      alpha = shown.value
      translationY = 8.dp.toPx() * (1 - rise.value)
    },
    Arrangement.Center, Alignment.CenterHorizontally,
  ) {
    Box(Modifier.size(88.dp).clip(RoundedCornerShape(30.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), Alignment.Center) {
      Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Column(Modifier.widthIn(max = 380.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
      Text(title, Modifier.padding(top = 22.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
      if (text != null) Text(text, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    if (action != null) Box(Modifier.padding(top = 20.dp)) { action() }
  }
}

/** Nothing is known of it, and [error] is why. */
@Composable
internal fun MissingNote(error: AppError, failed: StringKey, onRetry: () -> Unit, modifier: Modifier = Modifier) {
  val away = error.isServerAway
  Note(
    if (away) Icons.CloudOff else Icons.Warning, tr(if (away) S.offline else failed), if (away) tr(S.sharing_needs_server) else null, if (away) "offline" else "failed", modifier,
  ) { OutlinedButton(onRetry, Modifier.heightIn(min = 48.dp).testTag("retry")) { Text(tr(S.retry)) } }
}

/** That what is shown may be old, quietly. */
@Composable
internal fun LastKnown(since: Long, modifier: Modifier = Modifier) {
  Row(
    modifier.fillMaxWidth().testTag("last-known").padding(horizontal = 18.dp, vertical = 8.dp).semantics(mergeDescendants = true) { }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
  ) {
    Icon(Icons.CloudOff, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(tr(S.sharing_last_known, "when" to ago(since)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** The shape of rows to come, at rest. */
@Composable
internal fun SkeletonRows(rowHeight: Dp, modifier: Modifier = Modifier, rows: Int = 6) {
  Column(modifier.fillMaxWidth().testTag("skeleton").padding(horizontal = 14.dp), Arrangement.spacedBy(12.dp)) {
    repeat(rows) { Spacer(Modifier.fillMaxWidth().height(rowHeight).clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).alpha(1f - it * .1f)) }
  }
}

/** Rows that belong together, on one rounded ground. */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
  Column(modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) { content() }
}

@Composable
internal fun GroupHeading(text: String) {
  Text(text, Modifier.padding(start = 6.dp, top = 22.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

/** The time, as often as it shows. */
@Composable
internal fun now(clock: () -> Long = LocalClock.current): Long {
  val now by produceState(clock(), clock) {
    while (true) {
      delay(MINUTE)
      value = clock()
    }
  }
  return now
}

private const val MINUTE = 60_000L
