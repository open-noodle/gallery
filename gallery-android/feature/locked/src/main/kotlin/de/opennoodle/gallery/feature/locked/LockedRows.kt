package de.opennoodle.gallery.feature.locked

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/** Where the server has a locked folder. Says nothing of what is in it. */
fun lockedRows(capabilities: Flow<Capabilities>): LibraryRows = LibraryRows {
  val known by capabilities.collectAsStateWithLifecycle(Capabilities.Unknown)
  if (Capability.LockedFolder !in known) emptyList()
  else listOf(LibraryRow("library:locked", Route.LockedFolder, tr(S.locked_folder)) { Icon(LockedIcons.Lock, null, tint = MaterialTheme.colorScheme.primary) })
}
