package de.opennoodle.gallery.feature.notifications

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.NotificationSettings
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.NoticePreferences
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Whether this phone may show notifications at all. */
enum class Permission { Allowed, CanAsk, OnlyInSettings }

/** The caller's own settings of a space. */
data class SpaceRow(val id: RemoteId, val name: String, val on: Boolean, val mutedUntil: Long?)

/** What the server holds of the user's notifications. */
sealed interface ServerPart {
  /** An older Gallery or stock Immich: only backup's own show. */
  data object Unsupported : ServerPart

  data object Loading : ServerPart

  data object Failed : ServerPart

  data class Ready(val preferences: NoticePreferences, val spaces: List<SpaceRow>) : ServerPart
}

/** A channel of backup's, for the link to Android's page of it. */
data class ChannelRow(val id: String, val title: StringKey)

data class NotificationsState(
  val permission: Permission,
  val server: ServerPart,
  val settings: NotificationSettings,
  /** Tell when backup has stopped. */
  val staleNotice: Boolean,
  /** Kinds whose channel was turned off in Android's settings. */
  val channelsOff: Set<NoticeKind> = emptySet(),
  val backupChannels: List<ChannelRow> = emptyList(),
  val now: Long = 0,
  val is24Hour: Boolean = true,
)

interface NotificationsActions {
  /** Asks where Android lets us, else its settings. */
  fun allow()
  fun openChannel(id: String)
  fun openKind(kind: NoticeKind)
  fun setKind(kind: NoticeKind, value: String)
  fun setSpace(space: RemoteId, on: Boolean)
  fun setHours(from: Int, until: Int)
  fun setMemoryAt(minute: Int)
  fun setBackupFailed(on: Boolean)
  fun setBackupCompleted(on: Boolean)
  fun setStaleNotice(on: Boolean)
  fun retry()
  fun back()
}

/** The channel of a kind: one per kind, so that Android's settings turn each off on its own. Never renamed once shipped. */
object NoticeChannels {
  fun of(kind: NoticeKind) = "notify.${kind.wire}"

  const val SUMMARY = "notify.summary"

  fun title(kind: NoticeKind): StringKey = when (kind) {
    NoticeKind.SpaceNewAssets -> S.notify_kind_space_new_assets
    NoticeKind.SpaceInvite -> S.notify_kind_space_invite
    NoticeKind.Memory -> S.notify_kind_memory
    NoticeKind.Cleanup -> S.notify_kind_cleanup
  }
}

/** Null [NotificationsActions.back]: beside the list of settings. */
@Composable
fun NotificationsScreen(state: NotificationsState, actions: NotificationsActions, modifier: Modifier = Modifier, hasBack: Boolean = true) {
  LargePage(tr(S.notifications), if (hasBack) actions::back else null, modifier) {
    Reading {
      val allowed = state.permission == Permission.Allowed
      Group {
        ActionRow(
          StatusIcons.Notifications, tr(S.notify_this_device), "permission",
          sub = tr(if (allowed) S.notification_enabled_list_tile_title else S.notification_permission_list_tile_content),
        ) { actions.allow() }
        if (!allowed) QuietButton(tr(S.backup_allow_notifications), "allow", Modifier.align(Alignment.End).padding(end = 8.dp), onClick = actions::allow)
      }
      when (val server = state.server) {
        is ServerPart.Ready -> Kinds(state, server, allowed, actions)
        ServerPart.Loading -> Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
          CircularProgressIndicator(Modifier.size(32.dp).testTag("loading"), strokeWidth = 3.dp)
        }
        ServerPart.Failed -> Group {
          Text(tr(S.errors_something_went_wrong), Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp), style = MaterialTheme.typography.bodyMedium)
          QuietButton(tr(S.retry), "retry", Modifier.align(Alignment.End).padding(end = 8.dp), onClick = actions::retry)
        }
        ServerPart.Unsupported -> Unit
      }
      GroupHeading(tr(S.notify_section_backup_device))
      Group {
        SwitchRow(StatusIcons.Failed, tr(S.notify_kind_backup_failed), null, state.settings.backupFailed, "backup-failed", enabled = allowed, onChange = actions::setBackupFailed)
        SwitchRow(
          StatusIcons.CloudDone, tr(S.notify_kind_backup_completed), null, state.settings.backupCompleted, "backup-completed", enabled = allowed,
          onChange = actions::setBackupCompleted,
        )
        SwitchRow(
          StatusIcons.NotificationsActive, tr(S.backup_tell_stale), tr(S.backup_tell_stale_sub), state.staleNotice, "stale-notice", enabled = allowed,
          onChange = actions::setStaleNotice,
        )
        for (channel in state.backupChannels) {
          ActionRow(StatusIcons.Notifications, tr(channel.title), "channel:${channel.id}", sub = tr(S.backup_channel_sub), enabled = allowed) { actions.openChannel(channel.id) }
        }
      }
    }
  }
}

@Composable
private fun ColumnScope.Kinds(state: NotificationsState, server: ServerPart.Ready, allowed: Boolean, actions: NotificationsActions) {
  val preferences = server.preferences
  Spacer(Modifier.height(16.dp))
  Group {
    val hours = state.settings
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("hours").alpha(if (allowed) 1f else .5f).padding(start = 18.dp, end = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(StatusIcons.History, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(tr(S.notify_deliver_between), Modifier.weight(1f).padding(start = 18.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      HourChoice(hours.deliverFrom, state.is24Hour, "hours-from", allowed) { actions.setHours(it, hours.deliverUntil) }
      Text("–")
      HourChoice(hours.deliverUntil, state.is24Hour, "hours-until", allowed) { actions.setHours(hours.deliverFrom, it) }
    }
  }
  GroupHeading(tr(S.spaces))
  Group {
    Kind(NoticeKind.SpaceNewAssets, state, preferences, allowed, actions, StatusIcons.PhotoLibrary)
    val master = preferences.isOn(NoticeKind.SpaceNewAssets) && NoticeKind.SpaceNewAssets !in state.channelsOff
    for (space in server.spaces) {
      val until = space.mutedUntil?.takeIf { it > state.now }
      val muted = until != null
      val sub = when {
        !master -> tr(S.notify_turned_off_in_settings)
        until != null -> tr(S.notify_muted_until, "date" to dateOf(until))
        else -> null
      }
      SwitchRow(
        null, space.name, sub, master && space.on && !muted, "space:${space.id}", Modifier.padding(start = 42.dp), enabled = allowed && master,
      ) { actions.setSpace(space.id, it) }
    }
    Kind(NoticeKind.SpaceInvite, state, preferences, allowed, actions, StatusIcons.At)
  }
  GroupHeading(tr(S.memories))
  Group {
    val memoryOff = NoticeKind.Memory in state.channelsOff
    val enabled = allowed && !memoryOff
    Column(Modifier.padding(start = 60.dp, end = 18.dp, top = 12.dp, bottom = 12.dp).alpha(if (enabled) 1f else .5f)) {
      Text(tr(S.notify_kind_memory), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      val haptics = LocalHaptics.current
      FlowRow(Modifier.padding(top = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
        val chosen = if (memoryOff) NoticePreferences.OFF else preferences.value(NoticeKind.Memory)
        for ((value, label) in listOf(NoticePreferences.DAILY to S.notify_frequency_daily, NoticePreferences.WEEKLY to S.notify_frequency_weekly, NoticePreferences.OFF to S.notify_frequency_off)) {
          FilterChip(
            chosen == value,
            {
              haptics.play(Haptic.ToggleOn)
              actions.setKind(NoticeKind.Memory, value)
            },
            { Text(tr(label)) }, Modifier.heightIn(min = 48.dp).testTag("memory:$value").semantics { role = Role.RadioButton }, enabled = enabled,
          )
        }
      }
    }
    if (memoryOff) ChannelLink(NoticeKind.Memory, actions)
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp).alpha(if (enabled) 1f else .5f).padding(start = 60.dp, end = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(tr(S.notify_memory_time), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
      HourChoice(state.settings.memoryAt, state.is24Hour, "memory-at", enabled, actions::setMemoryAt)
    }
  }
  GroupHeading(tr(S.cleanup))
  Group { Kind(NoticeKind.Cleanup, state, preferences, allowed, actions, StatusIcons.Trash) }
}

/** A kind's switch. Turned off in Android's settings, it shows off, with the way there. */
@Composable
private fun Kind(kind: NoticeKind, state: NotificationsState, preferences: NoticePreferences, allowed: Boolean, actions: NotificationsActions, icon: ImageVector) {
  val channelOff = kind in state.channelsOff
  SwitchRow(
    icon, tr(NoticeChannels.title(kind)), null, preferences.isOn(kind) && !channelOff, "kind:${kind.wire}", enabled = allowed && !channelOff,
  ) { actions.setKind(kind, if (it) NoticePreferences.ON else NoticePreferences.OFF) }
  if (channelOff) ChannelLink(kind, actions)
}

@Composable
private fun ChannelLink(kind: NoticeKind, actions: NotificationsActions) {
  ActionRow(null, tr(S.notification_enabled_list_tile_open_button), "kind-channel:${kind.wire}", Modifier.padding(start = 42.dp), sub = tr(S.backup_channel_sub)) {
    actions.openKind(kind)
  }
}

/** A whole hour of the day, chosen from a list. */
@Composable
private fun HourChoice(minute: Int, is24Hour: Boolean, tag: String, enabled: Boolean, onChoose: (Int) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    QuietButton(timeOf(minute, is24Hour), tag, enabled = enabled) { open = true }
    DropdownMenu(open, { open = false }) {
      for (hour in 0 until 24) {
        DropdownMenuItem({ Text(timeOf(hour * 60, is24Hour)) }, {
          open = false
          onChoose(hour * 60)
        }, Modifier.testTag("hour:$hour"))
      }
    }
  }
}

internal fun timeOf(minute: Int, is24Hour: Boolean): String =
  LocalTime.of(minute / 60 % 24, minute % 60).format(DateTimeFormatter.ofPattern(if (is24Hour) "HH:mm" else "h:mm a"))

internal fun dateOf(at: Long): String =
  Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

/** Content that is read, not browsed, stays a readable width on a tablet. */
@Composable
private fun Reading(content: @Composable ColumnScope.() -> Unit) {
  Box(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
      .padding(start = 14.dp, end = 14.dp, top = largePageTop(), bottom = largePageBottom()),
    Alignment.TopCenter,
  ) { Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), content = content) }
}
