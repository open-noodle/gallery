package de.opennoodle.gallery.feature.cleanup

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.cleanup.CleanupHub
import de.opennoodle.gallery.core.rest.cleanup.RewindYear
import de.opennoodle.gallery.core.rest.cleanup.Support
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.StateFlow

/**
 * Cleanup in Library's quiet group (5.3), where the server has it: a stock Immich or a Gallery without it never shows it, and is asked
 * nothing beyond the one probe. Its line fills in after the row with today's photos ("Today: 42 photos from 6 years"), the same years
 * the overview then shows. Opening Library asks again a probe that failed on the network.
 */
fun cleanupRows(hub: StateFlow<CleanupHub?>, today: () -> Int): LibraryRows = LibraryRows {
  val current by hub.collectAsStateWithLifecycle()
  val h = current ?: return@LibraryRows emptyList()
  LaunchedEffect(h) { h.probe() }
  val support by h.support.collectAsStateWithLifecycle()
  if (support !is Support.Supported) return@LibraryRows emptyList()
  val monthDay = today()
  val years by produceState<List<RewindYear>?>(null, h, monthDay) { value = runCatching { h.yearsOf(monthDay).await() }.getOrNull() }
  val line = years?.takeIf { it.isNotEmpty() }?.let { y ->
    tr(S.cleanup_library_today, "summary" to tr(S.cleanup_banner_photos_years, "photos" to y.sumOf { it.count }, "years" to y.size))
  }
  listOf(LibraryRow("library:cleanup", Route.Cleanup, tr(S.cleanup), line) { Icon(CleanupIcons.Broom, null, tint = MaterialTheme.colorScheme.primary) })
}
