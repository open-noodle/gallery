package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.HashPhase
import de.opennoodle.gallery.core.api.HashStatus
import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.api.IndexStatus
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.SyncedCounts
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** Null counts are not known yet. */
data class SyncPageState(
  val signedIn: Boolean,
  val devicePhotos: Int?,
  val deviceAlbums: Int?,
  val synced: SyncedCounts?,
  val index: IndexStatus,
  val hashing: HashStatus?,
  val sync: SyncStatus,
  /** The counts could not be read. */
  val failed: Boolean = false,
  val resetting: Boolean = false,
  val resetFailed: Boolean = false,
  /** Whether the file cache was cleared, once it was tried. */
  val cleared: Boolean? = null,
)

interface SyncPageActions {
  fun syncLocal()
  fun syncRemote()
  fun hash()
  fun clearFileCache()
  fun reset()
}

internal enum class JobState { Idle, Running, Done, Failed }

internal fun localJob(index: IndexStatus): JobState = when (index.phase) {
  IndexPhase.Unknown -> JobState.Idle
  is IndexPhase.Scanning -> JobState.Running
  IndexPhase.UpToDate -> JobState.Done
  IndexPhase.NoAccess, is IndexPhase.Failed -> JobState.Failed
}

internal fun remoteJob(sync: SyncStatus): JobState = when {
  sync.isRunning -> JobState.Running
  sync.error != null -> JobState.Failed
  sync.completedAt != null -> JobState.Done
  else -> JobState.Idle
}

internal fun hashJob(hashing: HashStatus?): JobState = when (hashing?.phase) {
  null, HashPhase.SignedOut -> JobState.Idle
  HashPhase.Running -> JobState.Running
  HashPhase.NoAccess, HashPhase.NeedsMediaLocation -> JobState.Failed
  HashPhase.UpToDate -> if (hashing.counts.failed.isEmpty()) JobState.Done else JobState.Failed
}

@Composable
fun SyncStatusScreen(state: SyncPageState, actions: SyncPageActions, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  var confirming by rememberSaveable { mutableStateOf(false) }
  FormPage(modifier, tr(S.sync_status), onBack) {
    if (state.sync.held.isNotEmpty()) Notice(tr(S.settings_sync_held))
    if (state.failed) Problem(tr(S.reset_sqlite_error_hint))
    Counts(tr(S.assets), tr(S.local) to state.devicePhotos, tr(S.remote) to state.synced?.photos, SettingsIcons.Phone to SettingsIcons.Cloud)
    Counts(tr(S.albums), tr(S.local) to state.deviceAlbums, tr(S.remote) to state.synced?.albums, SettingsIcons.Phone to SettingsIcons.Cloud)
    Counts(
      tr(S.other), tr(S.memories) to state.synced?.memories, tr(S.hashed_assets) to state.hashing?.counts?.hashed?.takeIf { state.signedIn },
      SettingsIcons.News to SettingsIcons.Tag,
    )
    Column {
      Title(tr(S.jobs))
      Job(tr(S.sync_local), SettingsIcons.Sync, localJob(state.index), "sync-local", at = state.index.completedAt, onClick = actions::syncLocal)
      Job(tr(S.sync_remote), SettingsIcons.Cloud, remoteJob(state.sync), "sync-remote", state.signedIn, state.sync.completedAt, actions::syncRemote)
      Job(tr(S.hash_asset), SettingsIcons.Tag, hashJob(state.hashing), "hash", state.signedIn, onClick = actions::hash)
    }
    Column {
      Title(tr(S.actions))
      Action(tr(S.clear_file_cache), SettingsIcons.Clear, "clear-file-cache", onClick = actions::clearFileCache)
      state.cleared?.let { done ->
        Text(
          tr(if (done) S.clear_file_cache_success else S.clear_file_cache_error),
          Modifier.testTag("cleared").semantics { liveRegion = LiveRegionMode.Polite }.padding(start = 40.dp),
          color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
        )
      }
      Action(tr(S.reset_sqlite), SettingsIcons.Problem, "reset", MaterialTheme.colorScheme.error, enabled = !state.resetting, busy = state.resetting) { confirming = true }
      if (state.resetFailed) Problem(tr(S.errors_something_went_wrong), Modifier.padding(start = 40.dp))
    }
  }
  if (confirming) {
    Confirm(
      tr(S.reset_sqlite), tr(S.reset_sqlite_confirmation) + "\n\n" + tr(S.reset_sqlite_confirmation_note), tr(S.confirm),
      onConfirm = {
        confirming = false
        actions.reset()
      },
      onDismiss = { confirming = false },
    )
  }
}

@Composable
private fun Title(text: String) =
  Text(text, Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Counts(title: String, first: Pair<String, Int?>, second: Pair<String, Int?>, icons: Pair<ImageVector, ImageVector>) {
  Column {
    Title(title)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) {
      Count(first.first, first.second, icons.first, Modifier.weight(1f))
      Count(second.first, second.second, icons.second, Modifier.weight(1f))
    }
  }
}

@Composable
private fun Count(label: String, count: Int?, icon: ImageVector, modifier: Modifier) {
  val locale = LocalConfiguration.current.locales[0]
  Surface(modifier.semantics(mergeDescendants = true) { }, MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainerLow) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
      }
      Text(count?.let { NumberFormat.getIntegerInstance(locale).format(it) } ?: "–", style = MaterialTheme.typography.headlineSmall)
    }
  }
}

@Composable
private fun Job(title: String, icon: ImageVector, job: JobState, tag: String, enabled: Boolean = true, at: Long? = null, onClick: () -> Unit) {
  val said = when (job) {
    JobState.Idle -> null
    JobState.Running -> tr(S.loading)
    JobState.Done -> tr(S.done)
    JobState.Failed -> tr(S.failed)
  }
  Row(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled && job != JobState.Running, role = Role.Button, onClick = onClick).testTag(tag)
      .semantics { said?.let { stateDescription = it } }.padding(vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    val faded = if (enabled) 1f else .5f
    Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = faded))
      Text(
        at?.takeIf { job == JobState.Done }?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, LocalConfiguration.current.locales[0]).format(Date(it)) }
          ?: tr(S.tap_to_run_job),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = faded),
      )
    }
    Box(Modifier.size(24.dp), Alignment.Center) {
      when (job) {
        JobState.Idle -> Unit
        JobState.Running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        JobState.Done -> Icon(SettingsIcons.Good, null, tint = MaterialTheme.colorScheme.primary)
        JobState.Failed -> Icon(SettingsIcons.Problem, null, tint = MaterialTheme.colorScheme.error)
      }
    }
  }
}

@Composable
private fun Action(
  title: String, icon: ImageVector, tag: String, color: Color = MaterialTheme.colorScheme.onSurface, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit,
) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled, role = Role.Button, onClick = onClick).testTag(tag).padding(vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Icon(icon, null, tint = color)
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = color)
    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
  }
}
