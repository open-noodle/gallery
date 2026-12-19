package de.opennoodle.gallery.app

import android.app.Activity
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.app.background.AndroidHealth
import de.opennoodle.gallery.feature.backup.SettingsLinks
import de.opennoodle.gallery.feature.backup.openSettings
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * Has Android 17 ask for the local network. Whoever calls it has said what for. [onAnswer] gets null where Android does not ask any
 * more and its settings were opened instead.
 */
@Composable
internal fun rememberLocalNetworkRequest(core: AppCore, activity: Activity, onAnswer: (Boolean?) -> Unit): () -> Unit {
  val answered by rememberUpdatedState(onAnswer)
  var began by remember { mutableStateOf(0L) }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    core.localNetworkAnswered()
    if (!granted && answeredByItself(began, activity, AndroidHealth.LOCAL_NETWORK)) {
      activity.openSettings(SettingsLinks.app(activity.packageName))
      answered(null)
    } else {
      answered(granted)
    }
  }
  return remember(ask) {
    {
      began = SystemClock.elapsedRealtime()
      ask.launch(AndroidHealth.LOCAL_NETWORK)
    }
  }
}

/**
 * For whoever signed in without being asked: with a version that did not ask, with the Flutter app, before Android 17, or at an address
 * that is not the one for home. Once; after a no the backup page says what is missing.
 */
@Composable
internal fun LocalNetworkQuestion(core: AppCore, activity: Activity) {
  val needed by core.usesLocalNetwork.collectAsStateWithLifecycle(false)
  var asked by remember(core) { mutableStateOf(core.health.localNetworkAsked) }
  val request = rememberLocalNetworkRequest(core, activity) { }
  if (!needed || asked || AndroidHealth.mayReachLocalNetwork(activity)) return
  val done = {
    core.health.localNetworkAsked = true
    asked = true
  }
  Confirm(
    tr(S.connect_local_network_title), tr(S.connect_local_network_ask), tr(S.`continue`),
    onConfirm = {
      done()
      request()
    },
    onDismiss = done,
  )
}
