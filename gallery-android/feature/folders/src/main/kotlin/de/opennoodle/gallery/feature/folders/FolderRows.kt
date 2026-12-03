package de.opennoodle.gallery.feature.folders

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/**
 * The way to the folders, in Library's quiet group (5.3). Every server has them, stock Immich and older Gallery too, so the row is
 * always there. Slice 20 draws it where its group is; it needs nothing more than this row.
 */
fun folderRows(): LibraryRows = LibraryRows {
  listOf(LibraryRow("library:folders", Route.Folder(), tr(S.folders)) { Icon(FolderIcons.Folder, null, tint = MaterialTheme.colorScheme.primary) })
}
