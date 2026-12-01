package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** A plain page of text and controls, readable on any window: one column, scrolling, clear of bars and keyboard. */
@Composable
fun FormPage(modifier: Modifier = Modifier, title: String? = null, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.safeDrawingPadding()) {
      if (title != null || onBack != null) PageBar(title.orEmpty(), onBack)
      Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
        Column(
          Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
          content = content,
        )
      }
    }
  }
}

@Composable
fun PageBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    if (onBack != null) {
      IconButton(onBack, Modifier.testTag("back")) { Icon(Icons.Back, tr(S.back)) }
    }
    Text(title, Modifier.padding(start = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
  }
}

/** Says what went wrong, aloud too. */
@Composable
fun Problem(text: String, modifier: Modifier = Modifier) {
  Text(
    text,
    modifier.testTag("problem").semantics {
      liveRegion = LiveRegionMode.Polite
      error(text)
    },
    color = MaterialTheme.colorScheme.error,
    style = MaterialTheme.typography.bodyMedium,
  )
}

/** Something to know before going on. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, warning: Boolean = true) {
  Surface(
    modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    shape = MaterialTheme.shapes.medium,
  ) {
    Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
      if (warning) Icon(Icons.Warning, null)
      Text(text, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false) {
  Button({ if (!busy) onClick() }, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled || busy) {
    if (busy) {
      CircularProgressIndicator(Modifier.padding(end = 12.dp).heightIn(max = 20.dp).widthIn(max = 20.dp), LocalContentColor.current, 2.dp)
    }
    Text(text)
  }
}

@Composable
fun Confirm(
  title: String?,
  text: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  other: String = tr(S.cancel),
  onOther: () -> Unit = onDismiss,
) {
  AlertDialog(
    onDismissRequest = onDismiss,
    // A dialog is a window of its own and does not inherit it.
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = title?.let { { Text(it) } },
    text = { Text(text) },
    confirmButton = { TextButton(onConfirm, Modifier.testTag("confirm")) { Text(confirm) } },
    dismissButton = { TextButton(onOther, Modifier.testTag("other")) { Text(other) } },
  )
}
