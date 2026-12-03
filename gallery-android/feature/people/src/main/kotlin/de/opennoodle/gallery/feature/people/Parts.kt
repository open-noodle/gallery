package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr

/** The one quiet mark that says why things are as they were (4.12). */
@Composable
internal fun OfflineMark() {
  Icon(Icons.CloudOff, tr(S.offline), Modifier.padding(horizontal = 8.dp).size(20.dp).testTag("offline"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Instead of a list: nothing to show, and Retry when it failed. */
@Composable
internal fun Note(icon: ImageVector, title: String, modifier: Modifier = Modifier, text: String? = null, tag: String = "note", onRetry: (() -> Unit)? = null) =
  EmptyState(
    icon, title, text, modifier.testTag(tag).semantics { liveRegion = LiveRegionMode.Polite },
    action = onRetry?.let { tr(S.retry) }, actionTag = "retry", onAction = { onRetry?.invoke() },
  )

/** Why it was not done. The server's own words say no more than that: it has the same for everything it refuses. */
@Composable
internal fun failure(error: AppError, what: StringKey): String = when {
  isAway(error) -> tr(S.people_server_unreachable)
  error == AppError.Gone || error == AppError.Forbidden || error == AppError.Unsupported -> tr(S.person_unavailable_description)
  else -> tr(what)
}

internal fun isAway(error: AppError?) =
  error == AppError.Offline || error == AppError.Unreachable || error == AppError.LocalNetworkNotAllowed || error == AppError.UnverifiedNetwork
