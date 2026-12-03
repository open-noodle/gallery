package de.opennoodle.gallery.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.backup.BackgroundHealth
import de.opennoodle.gallery.core.backup.BackgroundReport
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.ui.design.components.PageBar
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.time.Instant

data class DeviceIndexState(
  val index: IndexStatus, val hashing: HashStatus, val albums: List<DeviceAlbum>, val background: BackgroundReport? = null, val health: BackgroundHealth? = null,
)

/** Plain facts for whoever looks into a problem, in English like the log. Null [state] while the database is opened. */
internal fun facts(state: DeviceIndexState): List<String> = buildList {
  val (index, hashing, albums) = state
  add("access: ${index.access.media}")
  add("originals: ${index.access.originals}")
  add(
    "index: " + when (val phase = index.phase) {
      is IndexPhase.Scanning -> "Scanning ${phase.volume} ${phase.seen}"
      is IndexPhase.Failed -> "Failed " + phase.volumes.entries.joinToString { (volume, why) -> "$volume: $why" }
      else -> phase.toString()
    },
  )
  add("completed: ${index.completedAt?.let(Instant::ofEpochMilli) ?: "never"}")
  add("files: ${albums.sumOf { it.count }}")
  if (index.skipped > 0) add("skipped: ${index.skipped}")
  index.missingVolumes.forEach { add("not mounted: $it") }
  add("hashing: ${hashing.phase}")
  hashing.counts.run {
    add("hashed: $hashed")
    add("waiting: $waiting")
    if (rechecking > 0) add("rechecking: $rechecking")
    failed.forEach { (reason, count) -> add("failed: $reason $count") }
  }
  for (album in albums) {
    val marks = listOfNotNull("camera".takeIf { album.isCamera }, "shown".takeIf { album.isShown }, "not mounted".takeIf { !album.mounted })
    add("album: ${album.name ?: "/"} ${album.count} ${album.selection} ${marks.joinToString(" ")}".trim())
  }
  state.health?.let(::health)
  state.background?.let(::background)
}

/** What Android's settings allow, and what runs without a screen. */
private fun MutableList<String>.health(health: BackgroundHealth) {
  add("notifications: ${health.notifications}")
  add("standby bucket: ${health.bucket}")
  add("battery optimization: ${if (health.batteryExempt) "exempt" else "applies"}")
  if (health.restricted) add("restricted by the user")
  if (health.hibernates) add("hibernates when unused")
  if (health.dataSaver) add("data saver")
  if (!health.localNetworkAllowed) add("local network not allowed")
}

private fun MutableList<String>.background(report: BackgroundReport) {
  add("all backed up: ${report.goodAt?.let(Instant::ofEpochMilli) ?: "never"}")
  report.interruption?.let { add("could not run since ${Instant.ofEpochMilli(it.at)}: ${it.by}") }
  for (job in report.scheduled.sortedBy { it.kind }) {
    val at = if (job.at > 0) " from ${Instant.ofEpochMilli(job.at)}" else ""
    add("job: ${job.kind}$at${if (job.kind in report.running) " running" else ""}")
  }
  for (run in report.runs.take(RUNS)) {
    val end = run.end
    add("run: ${run.kind} ${Instant.ofEpochMilli(run.beganAt)} ${run.conditions}")
    add("  ${if (end == null) "runs" else "${end.why} ${end.detail ?: ""}".trim()}, ${run.uploaded} uploaded, ${run.failed} failed")
  }
}

private const val RUNS = 30

@Composable
fun DeviceIndexScreen(
  state: DeviceIndexState?,
  permissions: List<String>,
  onRefresh: () -> Unit,
  onRetry: () -> Unit,
  onBackUpNow: () -> Unit,
  onNotifications: () -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  // Also where photos are picked again under partial access.
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onRefresh() }
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding()) {
      @Suppress("DEPRECATION") PageBar(tr(S.on_this_device), onBack)
      FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        TextButton({ ask.launch(permissions.toTypedArray()) }, Modifier.heightIn(min = 48.dp).testTag("grant")) { Text(tr(S.grant_permission)) }
        TextButton(onRefresh, Modifier.heightIn(min = 48.dp).testTag("refresh")) { Text(tr(S.refresh)) }
        TextButton(onRetry, Modifier.heightIn(min = 48.dp).testTag("retry")) { Text(tr(S.retry)) }
        TextButton(onBackUpNow, Modifier.heightIn(min = 48.dp).testTag("now")) { Text(tr(S.backup)) }
        if (state?.health?.notifications.let { it != null && it != NotificationAccess.Granted }) {
          TextButton(onNotifications, Modifier.heightIn(min = 48.dp).testTag("notifications")) { Text(tr(S.notification_permission_list_tile_enable_button)) }
        }
      }
      SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp).testTag("facts")) {
          items(state?.let(::facts).orEmpty()) {
            Text(
              it, Modifier.padding(vertical = 2.dp),
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
            )
          }
        }
      }
    }
  }
}
