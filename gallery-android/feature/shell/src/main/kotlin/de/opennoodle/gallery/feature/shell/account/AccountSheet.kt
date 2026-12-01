package de.opennoodle.gallery.feature.shell.account

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.account.Usage
import de.opennoodle.gallery.core.rest.connect.VersionNotice
import de.opennoodle.gallery.feature.shell.BackupBadge
import de.opennoodle.gallery.feature.shell.BackupSlot
import de.opennoodle.gallery.ui.design.components.Avatar
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

data class AccountState(
  val name: String,
  val email: String,
  val color: String,
  val picture: ImageBitmap?,
  val policy: Policy,
  val link: ServerLink?,
  /** Null until the server has ever said. */
  val usage: Usage?,
  val appVersion: String,
  val serverVersion: String?,
  val latestVersion: String?,
  val notice: VersionNotice?,
  /** Null until slice 10. */
  val backup: BackupSlot? = null,
  /** Of later slices: free up space, what's new. */
  val rows: List<AccountRow> = emptyList(),
  val pictureBusy: Boolean = false,
  val pictureFailed: Boolean = false,
  val approving: Boolean = false,
  val signingOut: Boolean = false,
  /** The token could not be removed from this device. */
  val signOutFailed: Boolean = false,
)

/** A row another slice adds. [sub] may change while it shows. */
class AccountRow(val icon: ImageVector, val label: String, val tag: String, val sub: String? = null, val onOpen: () -> Unit)

interface AccountActions {
  fun setPicture(photo: Uri)
  fun toggleReadOnly()
  fun approveNetwork()
  fun open(route: Route)
  fun view(link: AccountLink)
  fun signOut()
}

enum class AccountLink { Documentation, GitHub, Releases }

/** Over whatever is shown: who is signed in and where, and what belongs to neither a photo nor a place. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSheet(state: AccountState, actions: AccountActions, onClose: () -> Unit) {
  ModalBottomSheet(
    onClose, Modifier.semantics { testTagsAsResourceId = true }, rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
  ) { AccountContent(state, actions, onClose) }
}

@Composable
fun AccountContent(state: AccountState, actions: AccountActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
  var asking by rememberSaveable { mutableStateOf(false) }
  fun leaving(then: () -> Unit) {
    onClose()
    then()
  }
  Column(
    modifier.testTag("account-sheet").verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Person(state, actions)
    if (state.pictureFailed) Problem(tr(S.errors_unable_to_set_profile_picture))
    if (state.policy.readOnly) Notice(tr(S.profile_drawer_readonly_mode), Modifier.testTag("read-only-notice"), warning = false)
    state.link?.let { Trouble(it, state.approving, actions::approveNetwork) }
    state.notice?.let { VersionCard(it) { actions.view(AccountLink.Releases) } }
    state.usage?.let { Storage(it) }
    val rows = listOfNotNull(state.backup?.let { AccountRow(it.icon, tr(S.backup), "backup", it.sentence, it.onOpen) }) + state.rows
    if (rows.isNotEmpty()) Group { for (row in rows) SheetRow(row.icon, row.label, row.tag, row.sub) { leaving(row.onOpen) } }
    Server(state)
    Group {
      SheetRow(Icons.Settings, tr(S.settings), "settings") { leaving { actions.open(Route.Settings) } }
      SheetRow(Icons.Logs, tr(S.profile_drawer_app_logs), "logs") { leaving { actions.open(Route.Logs) } }
    }
    if (state.signOutFailed) Problem(tr(S.connect_sign_out_failed))
    Group {
      SheetRow(Icons.SignOut, tr(S.sign_out), "sign-out", enabled = !state.signingOut, busy = state.signingOut) { asking = true }
    }
    FlowRow(Modifier.fillMaxWidth(), Arrangement.Center, Arrangement.Center) {
      TextButton({ leaving { actions.view(AccountLink.Documentation) } }, Modifier.heightIn(min = 48.dp).testTag("documentation")) { Text(tr(S.documentation)) }
      TextButton({ leaving { actions.view(AccountLink.GitHub) } }, Modifier.heightIn(min = 48.dp).testTag("github")) { Text(tr(S.profile_drawer_github)) }
      TextButton({ leaving { actions.open(Route.Licenses) } }, Modifier.heightIn(min = 48.dp).testTag("licenses")) { Text(tr(S.licenses)) }
    }
  }
  if (asking) {
    Confirm(
      tr(S.app_bar_signout_dialog_title), tr(S.app_bar_signout_dialog_content), tr(S.sign_out),
      onConfirm = {
        asking = false
        actions.signOut()
      },
      onDismiss = { asking = false },
    )
  }
}

/** A tap changes the picture, holding it toggles read-only mode, as on the header's. */
@Composable
private fun Person(state: AccountState, actions: AccountActions) {
  val haptics = LocalHaptics.current
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(actions::setPicture) }
  val source = remember { MutableInteractionSource() }
  val label = tr(S.set_profile_picture)
  val canChange = state.policy.canAct && !state.pictureBusy
  Row(verticalAlignment = Alignment.CenterVertically) {
    Box(
      Modifier.size(72.dp).testTag("picture").combinedClickable(
        source, null, role = Role.Button, onLongClickLabel = tr(S.advanced_settings_readonly_mode_title),
        onLongClick = {
          haptics.play(Haptic.LongPress)
          actions.toggleReadOnly()
        },
        onClickLabel = if (canChange) label else null,
      ) { if (canChange) pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        .semantics { contentDescription = if (canChange) label else state.name }
        .focusRing(source, CircleShape).pressed(source, Press.Control),
      Alignment.Center,
    ) {
      Avatar(state.name, state.color, state.picture, 64.dp)
      if (state.pictureBusy) {
        Box(Modifier.size(64.dp).background(Color.Black.copy(alpha = .4f), CircleShape), Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), Color.White, 3.dp) }
      } else if (state.policy.canAct) {
        Box(
          Modifier.align(Alignment.BottomEnd).size(26.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape).padding(2.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
          Alignment.Center,
        ) { Icon(Icons.Camera, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer) }
      }
    }
    Column(Modifier.padding(start = 16.dp).weight(1f).semantics(mergeDescendants = true) { heading() }) {
      Text(state.name, style = MaterialTheme.typography.headlineSmall)
      if (state.email.isNotEmpty()) Text(state.email, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

/** What only the user can settle about the connection. Being offline is nothing to settle. */
@Composable
private fun Trouble(link: ServerLink, approving: Boolean, onApprove: () -> Unit) {
  if (link.notThisServer) Problem(tr(S.connect_other_server))
  if (link.unverifiedNetwork != null && link.state != ServerState.Unreachable) {
    Notice(tr(S.connect_unverified_network, "server" to link.address))
    MainButton(tr(S.connect_approve_network), onApprove, Modifier.testTag("approve"), busy = approving)
  }
}

@Composable
private fun VersionCard(notice: VersionNotice, onView: () -> Unit) {
  val bad = notice == VersionNotice.Unknown
  Surface(
    Modifier.fillMaxWidth().testTag("notice:$notice").semantics { liveRegion = LiveRegionMode.Polite }, RoundedCornerShape(24.dp),
    if (bad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
  ) {
    Row(Modifier.padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(
        when (notice) {
          VersionNotice.AppOutOfDate -> tr(S.app_update_available)
          VersionNotice.ServerOutOfDate -> tr(S.server_update_available)
          VersionNotice.Unknown -> tr(S.unable_to_check_version)
        },
        Modifier.weight(1f).padding(vertical = 10.dp), style = MaterialTheme.typography.bodyLarge,
      )
      if (!bad) TextButton(onView, Modifier.heightIn(min = 48.dp).testTag("view-release")) { Text(tr(if (notice == VersionNotice.AppOutOfDate) S.action_common_update else S.view)) }
    }
  }
}

@Composable
private fun Storage(usage: Usage) {
  Group {
    Column(Modifier.padding(18.dp).testTag("storage").semantics(mergeDescendants = true) { }, Arrangement.spacedBy(10.dp)) {
      Text(tr(S.backup_controller_page_server_storage), style = MaterialTheme.typography.titleSmall)
      LinearProgressIndicator({ usage.fraction }, Modifier.fillMaxWidth().height(8.dp), drawStopIndicator = { }, gapSize = 0.dp)
      Text(
        tr(S.backup_controller_page_storage_format, "used" to usage.used, "total" to usage.total),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
}

@Composable
private fun Server(state: AccountState) {
  Group {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).testTag("link:${state.link?.state}")) {
      Fact(tr(S.server_info_box_app_version), state.appVersion)
      Fact(tr(S.server_version), state.serverVersion ?: "–")
      state.link?.let { Fact(tr(S.server_info_box_server_url), it.address) }
      state.latestVersion?.let { Fact(tr(S.latest_version), it) }
      val status = state.link?.let {
        when {
          it.notThisServer || it.unverifiedNetwork != null -> null
          it.state == ServerState.Reachable -> tr(S.server_online)
          it.state == ServerState.Unknown -> null
          it.offline -> tr(S.offline)
          else -> tr(S.server_offline)
        }
      }
      status?.let { Text(it, Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
    }
  }
}

/** Addresses and versions read from left to right everywhere. */
@Composable
private fun Fact(label: String, value: String) {
  FlowRow(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) { }, Arrangement.SpaceBetween) {
    Text(label, Modifier.padding(end = 16.dp), style = MaterialTheme.typography.bodyMedium)
    Text(
      value, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End,
      style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr),
    )
  }
}

private val BackupSlot.icon: ImageVector
  get() = when (badge) {
    BackupBadge.Off -> Icons.CloudOff
    BackupBadge.Waiting -> Icons.Clock
    BackupBadge.Attention, BackupBadge.Failing -> Icons.Important
    is BackupBadge.Working -> StatusIcons.CloudUpload
    BackupBadge.Done -> Icons.Check
  }

@Composable
private fun Group(content: @Composable ColumnScope.() -> Unit) {
  Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), content = content)
}

@Composable
private fun SheetRow(icon: ImageVector, label: String, tag: String, sub: String? = null, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f).padding(start = 18.dp)) {
      Text(label, style = MaterialTheme.typography.bodyLarge)
      if (sub != null) Text(sub, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
  }
}
