package de.opennoodle.gallery.ui.design.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route

/**
 * One row of Library's quiet group (5.3). [leading] is 40 dp at most; [line] says more under the label, where a slice has more to say.
 * [detail] is a count or a name, after the label. [needsServer]: offline it is shown faded and opens nothing.
 */
class LibraryRow(
  val tag: String,
  val route: Route,
  val label: String,
  val line: String? = null,
  val detail: String? = null,
  val needsServer: Boolean = false,
  val leading: @Composable () -> Unit,
)

/**
 * What a slice adds to Library, registered with the app and drawn by whoever draws Library. Its rows come and go with what is known;
 * those of features a server lacks are not among them.
 */
fun interface LibraryRows {
  @Composable
  fun rows(): List<LibraryRow>
}

/** [isOnline]: whether a row that needs the server can open. */
@Composable
fun LibraryRowItem(row: LibraryRow, onOpen: (Route) -> Unit, modifier: Modifier = Modifier, isOnline: Boolean = true) {
  val source = remember { MutableInteractionSource() }
  val enabled = isOnline || !row.needsServer
  Row(
    modifier.fillMaxWidth().focusRing(source, MaterialTheme.shapes.large).heightIn(min = 60.dp).testTag(row.tag)
      .clickable(source, ripple(), enabled = enabled, role = Role.Button) { onOpen(row.route) }.alpha(if (enabled) 1f else .45f)
      .padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
  ) {
    Box(Modifier.size(40.dp), Alignment.Center) { row.leading() }
    Column(Modifier.weight(1f)) {
      Text(row.label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
      row.line?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
    }
    if (row.detail != null) {
      Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
    Icon(Icons.Forward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
