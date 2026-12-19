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
internal fun rememberLocalNetworkRequest(activity: Activity, onAnswer: (Boolean?) -> Unit): () -> Unit {
  val answered by rememberUpdatedState(onAnswer)
  // Null while nothing is asked. A second request would be refused at once, which looks like a question that is not put any more.
  var began by remember { mutableStateOf<Long?>(null) }
  val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    val since = began ?: 0
    began = null
    if (!granted && answeredByItself(since, activity, AndroidHealth.LOCAL_NETWORK)) {
      activity.openSettings(SettingsLinks.app(activity.packageName))
      answered(null)
    } else {
      answered(granted)
    }
  }
  return remember(ask) {
    {
      if (began == null) {
        began = SystemClock.elapsedRealtime()
        ask.launch(AndroidHealth.LOCAL_NETWORK)
      }
    }
  }
}

/**
 * For whoever signed in without being asked: with a version that did not ask, with the Flutter app, before Android 17, or at an address
 * that is not the one for home. Once, and again for a new address for home.
 */
@Composable
internal fun LocalNetworkQuestion(core: AppCore, activity: Activity) {
  val needed by core.usesLocalNetwork.collectAsStateWithLifecycle(false)
  val asked by core.health.localNetworkAsked.collectAsStateWithLifecycle()
  val request = rememberLocalNetworkRequest(activity) { core.localNetworkAnswered() }
  if (!needed || asked || AndroidHealth.mayReachLocalNetwork(activity)) return
  Confirm(
    tr(S.connect_local_network_title), tr(S.connect_local_network_ask), tr(S.`continue`),
    onConfirm = {
      core.health.localNetworkAsked(true)
      request()
    },
    onDismiss = { core.health.localNetworkAsked(true) },
  )
}
