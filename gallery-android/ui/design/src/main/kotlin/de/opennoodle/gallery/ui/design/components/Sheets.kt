package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Every bottom sheet: drag handle, title, 24 dp sides, clear of the navigation bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(
  title: String?, onDismiss: () -> Unit, modifier: Modifier = Modifier, state: SheetState = rememberModalBottomSheetState(),
  content: @Composable ColumnScope.() -> Unit,
) {
  // It stops under the status bar. Material's own way, a padding in the sheet that shrinks as it is pulled down, makes a sheet that only
  // just fits lower with every pixel, and a sheet that changes its height goes back to where it was: it hopped under the finger (#1711).
  // A sheet is a window of its own: it does not inherit testTagsAsResourceId, and `composed` reads the insets there, not in the screen's.
  ModalBottomSheet(
    onDismiss, modifier.semantics { testTagsAsResourceId = true }.composed { windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)) },
    state, contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom) },
  ) {
    TextStays(LocalTextStays.current) {
      Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 16.dp), Arrangement.spacedBy(16.dp)) {
        if (title != null) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        content()
      }
    }
  }
}

/** Picks one of [items]; [selected] is marked. Each row is tagged `choice:<tag>`. [more] comes under them, such as the size of cards. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> ChoiceSheet(
  title: String, items: List<T>, label: (T) -> String, onPick: (T) -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier,
  selected: T? = null, tag: (T) -> String = label, icon: ((T) -> ImageVector?)? = null, more: (@Composable ColumnScope.() -> Unit)? = null,
) {
  Sheet(title, onDismiss, modifier) {
    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
      items(items) { item -> ChoiceRow(label(item), tag(item), icon?.invoke(item), item == selected) { onPick(item) } }
    }
    more?.invoke(this)
  }
}

@Composable
private fun ChoiceRow(label: String, tag: String, icon: ImageVector?, selected: Boolean, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("choice:$tag").selectable(selected, role = Role.RadioButton, onClick = onClick)
      .padding(start = 18.dp, end = 14.dp, top = 12.dp, bottom = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (icon != null) Icon(icon, null, Modifier.padding(end = 18.dp).size(24.dp), tint = colors.onSurfaceVariant)
    Text(
      label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
    )
    if (selected) Icon(Icons.Check, null, Modifier.padding(start = 12.dp).size(24.dp), tint = colors.primary)
  }
}
