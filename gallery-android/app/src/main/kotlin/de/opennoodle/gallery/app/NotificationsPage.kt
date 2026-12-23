package de.opennoodle.gallery.app

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.backup.NotificationAccess
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.notifications.LiveNotificationServer
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.NotificationServer
import de.opennoodle.gallery.core.rest.notifications.SpaceChange
import de.opennoodle.gallery.feature.backup.NoticeChannel
import de.opennoodle.gallery.feature.backup.SettingsLinks
import de.opennoodle.gallery.feature.backup.openSettings
import de.opennoodle.gallery.feature.notifications.ChannelRow
import de.opennoodle.gallery.feature.notifications.NoticeChannels
import de.opennoodle.gallery.feature.notifications.NotificationsActions
import de.opennoodle.gallery.feature.notifications.NotificationsScreen
import de.opennoodle.gallery.feature.notifications.NotificationsState
import de.opennoodle.gallery.feature.notifications.Permission
import de.opennoodle.gallery.feature.notifications.ServerPart
import de.opennoodle.gallery.feature.notifications.SpaceRow
import kotlinx.coroutines.launch

/** The Notifications screen of the settings, with what the server holds where it has them. */
@Composable
fun NotificationsPage(onBack: (() -> Unit)?, core: AppCore, activity: Activity, settings: AppSettings) {
  val scope = rememberCoroutineScope()
  val health by core.health.state.collectAsStateWithLifecycle()
  val facts by core.facts.state.collectAsStateWithLifecycle()
  val session = (core.sessions.state.collectAsStateWithLifecycle().value as? SessionState.Active)?.session
  val capable = Capability.Notifications in facts.capabilities()
  val server: NotificationServer? = remember(session, capable) { session?.takeIf { capable }?.let { s -> LiveNotificationServer { core.connection.transport(s) } } }
  var part by remember(server) { mutableStateOf<ServerPart>(if (server == null) ServerPart.Unsupported else ServerPart.Loading) }
  var asked by remember { mutableIntStateOf(0) }
  var channelsOff by remember { mutableStateOf(core.noticePoster.channelsOff()) }
  val permissions = rememberPermissions(core, activity)
  LaunchedEffect(server, asked) {
    if (server == null) return@LaunchedEffect
    part = try {
      ServerPart.Ready(server.preferences(), server.spaces().map { SpaceRow(it.space, it.name, it.on, it.mutedUntil) })
    } catch (_: AppException) {
      ServerPart.Failed
    }
  }
  // Back from Android's settings: what was turned off there.
  LaunchedEffect(health) { channelsOff = core.noticePoster.channelsOff() }
  val permission = when (health.notifications) {
    NotificationAccess.Granted -> Permission.Allowed
    NotificationAccess.CanAsk -> Permission.CanAsk
    NotificationAccess.OnlyInSettings -> Permission.OnlyInSettings
  }
  val actions = object : NotificationsActions {
    override fun allow() = permissions.notifications { }

    override fun openChannel(id: String) {
      val channel = NoticeChannel.entries.firstOrNull { it.id == id } ?: return
      activity.openSettings(SettingsLinks.channel(activity.packageName, channel))
    }

    override fun openKind(kind: NoticeKind) {
      core.noticePoster.channels()
      activity.openSettings(
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
          .putExtra(Settings.EXTRA_CHANNEL_ID, NoticeChannels.of(kind)),
      )
    }

    override fun setKind(kind: NoticeKind, value: String) {
      val ready = part as? ServerPart.Ready ?: return
      part = ready.copy(preferences = ready.preferences.with(kind, value))
      scope.launch {
        part = try {
          ready.copy(preferences = server?.setPreference(kind, value) ?: return@launch)
        } catch (_: AppException) {
          ready
        }
      }
    }

    override fun setSpace(space: RemoteId, on: Boolean) {
      val ready = part as? ServerPart.Ready ?: return
      part = ready.copy(spaces = ready.spaces.map { if (it.id == space) it.copy(on = on, mutedUntil = null) else it })
      scope.launch {
        try {
          server?.setSpace(space, if (on) SpaceChange.On else SpaceChange.Off)
        } catch (_: AppException) {
          part = ready
        }
      }
    }

    override fun setHours(from: Int, until: Int) = core.appSettings.change { it.copy(notifications = it.notifications.copy(deliverFrom = from, deliverUntil = until)) }
    override fun setMemoryAt(minute: Int) = core.appSettings.change { it.copy(notifications = it.notifications.copy(memoryAt = minute)) }
    override fun setBackupFailed(on: Boolean) = core.appSettings.change { it.copy(notifications = it.notifications.copy(backupFailed = on)) }
    override fun setBackupCompleted(on: Boolean) = core.appSettings.change { it.copy(notifications = it.notifications.copy(backupCompleted = on)) }
    override fun setStaleNotice(on: Boolean) = core.appSettings.change { it.copy(staleNotice = on) }
    override fun retry() {
      part = ServerPart.Loading
      asked++
    }

    override fun back() {
      onBack?.invoke()
    }
  }
  NotificationsScreen(
    NotificationsState(
      permission, part, settings.notifications, settings.staleNotice, channelsOff,
      NoticeChannel.entries.map { ChannelRow(it.id, it.title) }, System.currentTimeMillis(), android.text.format.DateFormat.is24HourFormat(activity),
    ),
    actions, hasBack = onBack != null,
  )
}
