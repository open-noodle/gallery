package de.opennoodle.gallery.feature.notifications

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** Once, to whom notifications are allowed already: what Gallery now tells of, and the way to choose. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsCard(onManage: () -> Unit, onClose: () -> Unit) {
  val title = tr(S.notify_card_title)
  Sheet(title, onClose, Modifier.semantics { paneTitle = title }.testTag("notify-card"), rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Text(tr(S.notify_card_body), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Column {
        MainButton(tr(S.notify_card_manage), onManage, Modifier.testTag("notify-manage"))
        QuietButton(tr(S.ok), "notify-ok", Modifier.fillMaxWidth(), onClick = onClose)
      }
    }
  }
}
