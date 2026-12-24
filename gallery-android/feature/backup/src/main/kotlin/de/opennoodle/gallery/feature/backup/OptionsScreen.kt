package de.opennoodle.gallery.feature.backup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.StatusIcons
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.components.largePageBottom
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** What background backup can be told. Null where there is no background backup to tell. */
data class BackgroundRules(val chargingOnly: Boolean, val delaySeconds: Int, val delays: List<Int> = listOf(5, 30, 120, 600))

data class BackupOptions(
  val enabled: Boolean,
  val photosOnMobileData: Boolean,
  val videosOnMobileData: Boolean,
  val background: BackgroundRules?,
  val albums: String,
  /** Tell when backup has stopped. */
  val staleNotice: Boolean,
  val notifications: Boolean,
  /** Each chosen device album into a server album of its name. */
  val syncAlbums: Boolean = false,
  val organizing: Organizing = Organizing.Idle,
  /** Photos that a partner or a space already shows the user are not backed up. */
  val skipShared: Boolean = false,
)

/** "Organize into albums", as far as it came. */
sealed interface Organizing {
  data object Idle : Organizing

  data object Running : Organizing

  data class Done(val added: Int) : Organizing

  /** [away]: the server could not be reached. */
  data class Failed(val away: Boolean) : Organizing
}

interface OptionsActions {
  fun setEnabled(on: Boolean)
  fun setPhotosOnMobileData(on: Boolean)
  fun setVideosOnMobileData(on: Boolean)
  fun setChargingOnly(on: Boolean)
  fun setDelay(seconds: Int)
  fun setStaleNotice(on: Boolean)
  fun openAlbums()
  fun setSyncAlbums(on: Boolean)
  fun organizeNow()
  fun setSkipShared(on: Boolean)

  /** Asks where Android lets us, else its settings. */
  fun allowNotifications()
  fun openChannel(channel: NoticeChannel)
  fun back()
}

/** Null [onBack]: beside the list of settings. */
@Composable
fun OptionsScreen(state: BackupOptions?, actions: OptionsActions, modifier: Modifier = Modifier, hasBack: Boolean = true) {
  LargePage(tr(S.backup_options), if (hasBack) actions::back else null, modifier) {
    if (state == null) return@LargePage
    Reading {
      Group {
        SwitchRow(
          StatusIcons.CloudUpload, tr(S.backup_this_phone), tr(if (state.enabled) S.backup_this_phone_on else S.backup_this_phone_off), state.enabled, "enabled",
          onChange = actions::setEnabled,
        )
      }
      GroupHeading(tr(S.backup_when))
      Group {
        SwitchRow(StatusIcons.SignalCellular, tr(S.backup_mobile_photos), tr(S.backup_mobile_photos_sub), state.photosOnMobileData, "mobile-photos", enabled = state.enabled, onChange = actions::setPhotosOnMobileData)
        SwitchRow(StatusIcons.Videocam, tr(S.backup_mobile_videos), tr(S.backup_mobile_videos_sub), state.videosOnMobileData, "mobile-videos", enabled = state.enabled, onChange = actions::setVideosOnMobileData)
        state.background?.let { rules ->
          SwitchRow(StatusIcons.BatteryCharging, tr(S.backup_charging), tr(S.backup_charging_sub), rules.chargingOnly, "charging", enabled = state.enabled, onChange = actions::setChargingOnly)
          Delay(rules, state.enabled, actions::setDelay)
        }
      }
      GroupHeading(tr(S.albums))
      Group {
        ActionRow(StatusIcons.PhotoAlbum, tr(S.backup_what), "albums", sub = state.albums, onClick = actions::openAlbums)
        SwitchRow(Icons.Spaces, tr(S.backup_skip_shared), tr(S.backup_skip_shared_sub), state.skipShared, "skip-shared", onChange = actions::setSkipShared)
        SwitchRow(StatusIcons.Sync, tr(S.sync_albums), tr(S.sync_upload_album_setting_subtitle), state.syncAlbums, "sync-albums", onChange = actions::setSyncAlbums)
        if (state.syncAlbums) Organize(state.organizing, actions::organizeNow)
      }
      GroupHeading(tr(S.notifications))
      Notices(state.staleNotice, state.notifications, state.enabled, actions)
    }
  }
}

/** Of the settings: what the app may say, and where Android lets one choose how. */
@Composable
fun NotificationsScreen(staleNotice: Boolean, notifications: Boolean, actions: OptionsActions, modifier: Modifier = Modifier, hasBack: Boolean = true) {
  LargePage(tr(S.notifications), if (hasBack) actions::back else null, modifier) { Reading { Notices(staleNotice, notifications, true, actions) } }
}

@Composable
private fun Notices(staleNotice: Boolean, notifications: Boolean, enabled: Boolean, actions: OptionsActions) {
  Group {
    if (!notifications) {
      Text(tr(S.backup_problem_notifications_text), Modifier.padding(start = 18.dp, end = 18.dp, top = 14.dp), style = MaterialTheme.typography.bodyMedium)
      QuietButton(tr(S.backup_allow_notifications), "allow-notifications", Modifier.align(Alignment.End).padding(end = 8.dp), onClick = actions::allowNotifications)
    }
    SwitchRow(
      StatusIcons.NotificationsActive, tr(S.backup_tell_stale), tr(S.backup_tell_stale_sub), staleNotice, "stale-notice", enabled = enabled && notifications, onChange = actions::setStaleNotice,
    )
    for (channel in NoticeChannel.entries) {
      ActionRow(StatusIcons.Notifications, tr(channel.title), "channel:$channel", sub = tr(S.backup_channel_sub), enabled = notifications) { actions.openChannel(channel) }
    }
  }
}

@Composable
private fun Organize(organizing: Organizing, onClick: () -> Unit) {
  val sub = when (organizing) {
    Organizing.Idle, Organizing.Running -> tr(S.organize_into_albums_description)
    is Organizing.Done -> tr(S.organize_into_albums_done, "count" to organizing.added)
    is Organizing.Failed -> tr(if (organizing.away) S.backup_verify_offline else S.errors_something_went_wrong)
  }
  ActionRow(
    StatusIcons.PhotoAlbum, tr(S.organize_into_albums), "organize", Modifier.padding(start = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }, sub = sub,
    enabled = organizing != Organizing.Running,
    trailing = if (organizing == Organizing.Running) {
      { CircularProgressIndicator(Modifier.size(24.dp).testTag("organizing"), strokeWidth = 2.5.dp) }
    } else {
      null
    },
    onClick = onClick,
  )
}

@Composable
private fun Delay(rules: BackgroundRules, enabled: Boolean, onDelay: (Int) -> Unit) {
  val haptics = LocalHaptics.current
  Column(Modifier.padding(start = 60.dp, end = 18.dp, top = 6.dp, bottom = 16.dp).alpha(if (enabled) 1f else .5f)) {
    Text(tr(S.backup_delay), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    Text(tr(S.backup_delay_sub), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    FlowRow(Modifier.padding(top = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
      for (seconds in rules.delays) {
        FilterChip(
          rules.delaySeconds == seconds,
          {
            haptics.play(Haptic.ToggleOn)
            onDelay(seconds)
          },
          { Text(if (seconds < 60) tr(S.backup_seconds, "count" to seconds) else tr(S.backup_minutes, "count" to seconds / 60)) },
          Modifier.heightIn(min = 48.dp).testTag("delay:$seconds").semantics { role = Role.RadioButton }, enabled = enabled,
        )
      }
    }
  }
}

/** Content that is read, not browsed, stays a readable width on a tablet. */
@Composable
internal fun Reading(content: @Composable ColumnScope.() -> Unit) {
  Box(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
      .padding(start = 14.dp, end = 14.dp, top = largePageTop(), bottom = largePageBottom()),
    Alignment.TopCenter,
  ) { Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), content = content) }
}
