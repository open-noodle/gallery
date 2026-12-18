package de.opennoodle.gallery.app

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.backup.Stop
import de.opennoodle.gallery.feature.notifications.NotificationsCard
import de.opennoodle.gallery.feature.notifications.TurningOn
import kotlinx.coroutines.flow.first

/**
 * Turning notifications on (`specs/2026-12-14-mobile-notifications-design.md`, "Turning it on"): Android's question once, when a backup
 * has gone through or a memory is open; and, once, to whom they are allowed already, what Gallery now tells of.
 */
@Composable
internal fun NoticeTurningOn(core: AppCore, activity: Activity, model: MainViewModel, navigation: Navigation, settings: AppSettings) {
  val health by core.health.state.collectAsStateWithLifecycle()
  val facts by core.facts.state.collectAsStateWithLifecycle()
  val capable = Capability.Notifications in facts.capabilities()
  val permissions = rememberPermissions(core, activity)
  var backedUp by rememberSaveable { mutableStateOf(false) }
  val memory = navigation.pages.any { it.route is Route.Memory }
  LaunchedEffect(core) {
    core.backup.finished.first { it.uploaded > 0 && it.stop != Stop.SessionOver }
    backedUp = true
  }
  val ask = capable && !settings.readOnly && TurningOn.askNow(health.notifications, settings.notifications.askedAtMoment, backedUp, memory)
  LaunchedEffect(ask) {
    if (!ask) return@LaunchedEffect
    // First, so that it is asked once whatever becomes of it; who answers it has no need of the card.
    core.appSettings.change { it.copy(notifications = it.notifications.copy(askedAtMoment = true, cardSeen = true)) }
    permissions.notifications { }
  }
  var card by rememberSaveable { mutableStateOf(false) }
  // Not over the very page it leads to.
  val there = navigation.pages.lastOrNull()?.route == Route.NotificationSettings
  val show = !there && TurningOn.showCard(capable, health.notifications, settings.notifications.cardSeen, settings.readOnly)
  LaunchedEffect(show) {
    if (!show) return@LaunchedEffect
    core.appSettings.change { it.copy(notifications = it.notifications.copy(cardSeen = true)) }
    card = true
  }
  if (card) {
    NotificationsCard(
      onManage = {
        card = false
        model.navigate { it.push(Route.NotificationSettings) }
      },
      onClose = { card = false },
    )
  }
}
