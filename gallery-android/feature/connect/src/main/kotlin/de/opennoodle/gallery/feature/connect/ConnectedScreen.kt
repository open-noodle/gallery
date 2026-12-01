package de.opennoodle.gallery.feature.connect

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.Problem
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

data class ConnectedState(
  val appName: String,
  val user: SignedInUser?,
  val link: ServerLink?,
  val facts: ServerFacts,
  val approving: Boolean = false,
  /** The token could not be removed from this device. */
  val signOutFailed: Boolean = false,
)

/** Stands in for the timeline until slice 13: who is signed in, where, and whether the server answers. */
@Composable
fun ConnectedScreen(
  state: ConnectedState,
  onSettings: () -> Unit,
  onApproveNetwork: () -> Unit,
  onSignOut: () -> Unit,
  modifier: Modifier = Modifier,
) {
  var asking by rememberSaveable { mutableStateOf(false) }
  FormPage(modifier.testTag("signed-in")) {
    Text(state.appName, Modifier.padding(top = 32.dp).semantics { heading() }, style = MaterialTheme.typography.displaySmall)
    Text(state.user?.name.orEmpty(), style = MaterialTheme.typography.titleLarge)
    Fact(tr(S.email), state.user?.email.orEmpty())
    state.link?.let { link ->
      Fact(tr(S.server_info_box_server_url), link.address)
      val status = when {
        link.notThisServer -> tr(S.connect_other_server)
        link.unverifiedNetwork != null -> null
        link.state == ServerState.Reachable -> tr(S.server_online)
        link.state == ServerState.Unknown -> null
        link.offline -> tr(S.offline)
        else -> tr(S.server_offline)
      }
      status?.let { Text(it, Modifier.testTag("link:${link.state}"), style = MaterialTheme.typography.bodyLarge) }
    }
    if (state.link?.unverifiedNetwork != null && state.link.state != ServerState.Unreachable) {
      Notice(tr(S.connect_unverified_network, "server" to state.link.address))
      MainButton(tr(S.connect_approve_network), onApproveNetwork, Modifier.testTag("approve"), busy = state.approving)
    }
    if (state.signOutFailed) Problem(tr(S.connect_sign_out_failed))
    Fact(tr(S.server_version), state.facts.version?.toString() ?: "–")
    TextButton(onSettings, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings")) { Text(tr(S.settings)) }
    OutlinedButton({ asking = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("sign-out")) { Text(tr(S.sign_out)) }
  }
  if (asking) {
    Confirm(
      tr(S.app_bar_signout_dialog_title), tr(S.app_bar_signout_dialog_content), tr(S.sign_out),
      onConfirm = {
        asking = false
        onSignOut()
      },
      onDismiss = { asking = false },
    )
  }
}

@Composable
private fun Fact(label: String, value: String) {
  Column(Modifier.semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyLarge)
  }
}
