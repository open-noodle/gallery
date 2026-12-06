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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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

/** A plain page of text and controls under the large title: one readable column, scrolling, clear of bars and keyboard. */
@Composable
fun FormPage(modifier: Modifier = Modifier, title: String? = null, onBack: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
  LargePage(title.orEmpty(), onBack, modifier) {
    Box(
      Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
      Alignment.TopCenter,
    ) {
      Column(
        Modifier.widthIn(max = 528.dp).fillMaxWidth().padding(top = largePageTop(), bottom = 24.dp).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
      )
    }
  }
}

@Deprecated("Every page has the large title: LargePage, or FormPage for a form.")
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

/**
 * Asks before doing [confirm]: Cancel at the start, the verb at the end, in red when it removes something ([danger]). [discard], a third
 * choice that throws work away (its words and what it does), goes first, in red.
 */
@Composable
fun Confirm(
  title: String,
  text: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  other: String = tr(S.cancel),
  onOther: () -> Unit = onDismiss,
  danger: Boolean = false,
  discard: Pair<String, () -> Unit>? = null,
) = ConfirmDialog(title, text, confirm, onConfirm, onDismiss, other, onOther, danger, discard)

@Deprecated("A confirmation always has a title.")
@JvmName("ConfirmUntitled")
@Composable
fun Confirm(
  title: String?,
  text: String,
  confirm: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  other: String = tr(S.cancel),
  onOther: () -> Unit = onDismiss,
) = ConfirmDialog(title, text, confirm, onConfirm, onDismiss, other, onOther, danger = false, discard = null)

@Composable
private fun ConfirmDialog(
  title: String?, text: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, other: String, onOther: () -> Unit, danger: Boolean,
  discard: Pair<String, () -> Unit>?,
) {
  val red = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
  val verb = if (danger) red else ButtonDefaults.textButtonColors()
  AlertDialog(
    onDismissRequest = onDismiss,
    // A dialog is a window of its own and does not inherit it.
    modifier = Modifier.semantics { testTagsAsResourceId = true },
    title = title?.let { { Text(it) } },
    // A question that says it all in its title has no text.
    text = text.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
    confirmButton = { TextButton(onConfirm, Modifier.testTag("confirm"), colors = verb) { Text(confirm) } },
    dismissButton = {
      Row {
        if (discard != null) TextButton(discard.second, Modifier.testTag("discard"), colors = red) { Text(discard.first) }
        TextButton(onOther, Modifier.testTag("other")) { Text(other) }
      }
    },
  )
}
