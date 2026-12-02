package de.opennoodle.gallery.feature.memories

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Memories
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** The way to the list in Library, where the user wants memories at all. [MemoryRow] is its shelf (slice 20). */
fun memoryRows(memories: Memories): LibraryRows = LibraryRows {
  val isOn by memories.isOn.collectAsStateWithLifecycle(false)
  if (!isOn) emptyList() else listOf(LibraryRow("library:memories", Route.Memories, tr(S.memories)) { Icon(MemoryIcons.Memories, null, tint = MaterialTheme.colorScheme.primary) })
}
