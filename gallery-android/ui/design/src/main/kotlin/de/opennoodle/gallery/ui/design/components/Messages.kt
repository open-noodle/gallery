package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.theme.OnPhoto

/** An empty or failed page: icon, title, one line, at most one button (Retry when it failed), [actionEnabled] while it can be done. */
@Composable
fun EmptyState(
  icon: ImageVector, title: String, text: String?, modifier: Modifier = Modifier, action: String? = null, actionTag: String = "empty-action", onAction: () -> Unit = {},
  actionEnabled: Boolean = true,
) {
  val colors = MaterialTheme.colorScheme
  Box(modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
    Column(Modifier.widthIn(max = 440.dp).testTag("empty"), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
      Icon(icon, null, Modifier.padding(bottom = 8.dp).size(48.dp), tint = colors.onSurfaceVariant)
      Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
      if (text != null) Text(text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
      if (action != null) SecondButton(action, onAction, Modifier.padding(top = 8.dp).testTag(actionTag), actionEnabled, fill = false)
    }
  }
}

/** Loading where the shape of what comes is not known. */
@Composable
fun LoadingSpinner(modifier: Modifier = Modifier) {
  Box(modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(Modifier.size(32.dp).testTag("loading")) }
}

/** The one place toasts show; [onPhoto] over photos. */
@Composable
fun ToastHost(state: SnackbarHostState, modifier: Modifier = Modifier, onPhoto: Boolean = false) {
  SnackbarHost(state, modifier) { Toast(it, onPhoto) }
}

/** What just happened, with its action (Undo) when there is one. */
@Composable
fun Toast(data: SnackbarData, onPhoto: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  val surface = if (onPhoto) OnPhoto.toastSurface else colors.inverseSurface
  val content = if (onPhoto) OnPhoto.toastContent else colors.inverseOnSurface
  val accent = if (onPhoto) OnPhoto.toastContent else colors.inversePrimary
  // A row of its own: Material's Snackbar drew the action over the start of the message here (seen on a phone, and in ToastTest).
  Surface(
    Modifier.padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 560.dp).fillMaxWidth().testTag("toast"),
    shape = MaterialTheme.shapes.medium,
    color = surface,
    contentColor = content,
    shadowElevation = 6.dp,
  ) {
    Row(Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(data.visuals.message, Modifier.weight(1f).padding(vertical = 14.dp), style = MaterialTheme.typography.bodyMedium)
      data.visuals.actionLabel?.let { label ->
        TextButton(data::performAction, Modifier.padding(start = 8.dp).testTag("toast-action")) { Text(label, color = accent) }
      }
    }
  }
}
