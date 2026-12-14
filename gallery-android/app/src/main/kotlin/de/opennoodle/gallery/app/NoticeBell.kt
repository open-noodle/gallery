package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.notifications.LiveNotificationServer
import de.opennoodle.gallery.core.rest.notifications.NoticeKind
import de.opennoodle.gallery.core.rest.notifications.SpaceChange
import de.opennoodle.gallery.feature.notifications.BellState
import de.opennoodle.gallery.feature.notifications.SpaceBell
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A space's bell: shown once the server has said how the space is set, and only where it has notifications. */
@Composable
fun NoticeBell(core: AppCore, space: RemoteId) {
  val facts by core.facts.state.collectAsStateWithLifecycle()
  val session = (core.sessions.state.collectAsStateWithLifecycle().value as? SessionState.Active)?.session ?: return
  if (Capability.Notifications !in facts.capabilities()) return
  val server = remember(session) { LiveNotificationServer { core.connection.transport(session) } }
  var bell by remember(space) { mutableStateOf<BellState?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(server, space) {
    bell = try {
      val own = server.spaces().firstOrNull { it.space == space } ?: return@LaunchedEffect
      BellState(own.on, own.mutedUntil, server.preferences().isOn(NoticeKind.SpaceNewAssets), System.currentTimeMillis())
    } catch (_: AppException) {
      null
    }
  }
  val shown = bell ?: return
  SpaceBell(shown, { at -> Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) }) { on ->
    bell = shown.copy(on = on, mutedUntil = null)
    scope.launch {
      try {
        server.setSpace(space, if (on) SpaceChange.On else SpaceChange.Off)
      } catch (_: AppException) {
        bell = shown
      }
    }
  }
}
