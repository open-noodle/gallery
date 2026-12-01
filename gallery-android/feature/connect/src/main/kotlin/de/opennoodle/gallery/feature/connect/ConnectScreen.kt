package de.opennoodle.gallery.feature.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** [pending] is where a link wanted to go before there was a session. */
data class ConnectState(val appName: String, val version: String, val server: String? = null, val pending: Route? = null)

/** Stands in for the sign-in screen. */
@Composable
fun ConnectScreen(state: ConnectState, modifier: Modifier = Modifier) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(
      Modifier.verticalScroll(rememberScrollState()).safeDrawingPadding().padding(24.dp).widthIn(max = 560.dp),
      verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
      Text(state.appName, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmall)
      Fact(tr(S.server_info_box_app_version), state.version)
      Fact(tr(S.server_endpoint), state.server ?: tr(S.not_set))
      state.pending?.let { route ->
        Spacer(Modifier.height(12.dp))
        Text(tr(S.to_login), Modifier.testTag("pending:$route"), style = MaterialTheme.typography.titleMedium)
      }
    }
  }
}

@Composable
private fun Fact(label: String, value: String) {
  Column(Modifier.padding(top = 16.dp).semantics(mergeDescendants = true) {}) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, style = MaterialTheme.typography.bodyLarge)
  }
}
