package de.opennoodle.gallery.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.PageBar
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** The app's own log, newest first, with no token or address in it. Null [lines] while it is read. */
@Composable
fun LogsScreen(lines: List<String>?, onShare: () -> Unit, onClear: () -> Unit, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding()) {
      PageBar(tr(S.logs), onBack)
      Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        TextButton(onShare, Modifier.heightIn(min = 48.dp).testTag("share-logs")) { Text(tr(S.share_logs)) }
        TextButton(onClear, Modifier.heightIn(min = 48.dp).testTag("clear-logs"), enabled = !lines.isNullOrEmpty()) { Text(tr(S.clear)) }
      }
      if (lines != null && lines.isEmpty()) Text(tr(S.settings_logs_empty), Modifier.padding(24.dp))
      SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp).testTag("log")) {
          items(lines.orEmpty().asReversed()) {
            Text(
              it, Modifier.padding(vertical = 2.dp),
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr),
            )
          }
        }
      }
    }
  }
}
