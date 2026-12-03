package de.opennoodle.gallery.feature.sharing

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.delay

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

/** A page under the large title, clear of bars and keyboard; [line] says more under it, toasts show at the foot. */
@Composable
internal fun SharingPage(
  title: String, onBack: () -> Unit, modifier: Modifier = Modifier, line: String? = null, messages: SnackbarHostState? = null,
  actions: @Composable RowScope.() -> Unit = {}, content: @Composable BoxScope.() -> Unit,
) {
  LargePage(title, onBack, modifier, actions) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(top = largePageTop())) {
      if (line != null) {
        Text(
          line, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
          overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
        )
      }
      Box(Modifier.weight(1f).fillMaxWidth(), content = content)
    }
    if (messages != null) ToastHost(messages, Modifier.align(Alignment.BottomCenter).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)))
  }
}

/** What a list leaves free below its last row. */
@Composable
internal fun bottomRoom(): Dp = WindowInsets.safeDrawing.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding() + 24.dp

/** Instead of a page's content: nothing there yet, or nothing to be had, with at most one button. */
@Composable
internal fun Note(
  icon: ImageVector, title: String, text: String?, tag: String, modifier: Modifier = Modifier, action: String? = null, actionTag: String = "empty-action",
  onAction: () -> Unit = {}, actionEnabled: Boolean = true,
) = EmptyState(
  // EmptyState tags itself "empty".
  icon, title, text, (if (tag == "empty") modifier else modifier.testTag(tag)).semantics { liveRegion = LiveRegionMode.Polite }, action, actionTag, onAction, actionEnabled,
)

/** Nothing is known of it, and [error] is why. */
@Composable
internal fun MissingNote(error: AppError, failed: StringKey, onRetry: () -> Unit, modifier: Modifier = Modifier) {
  val away = error.isServerAway
  Note(
    if (away) Icons.CloudOff else Icons.Warning, tr(if (away) S.offline else failed), if (away) tr(S.sharing_needs_server) else null, if (away) "offline" else "failed", modifier,
    tr(S.retry), "retry", onRetry,
  )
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
    repeat(rows) { Spacer(Modifier.fillMaxWidth().height(rowHeight).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh).alpha(1f - it * .1f)) }
  }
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
