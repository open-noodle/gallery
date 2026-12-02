package de.opennoodle.gallery.feature.places

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/** The way to places and the map until the Library has its shelf of them (slice 20). */
fun placesRows(server: Flow<MapServer>): LibraryRows = LibraryRows {
  val known by server.collectAsStateWithLifecycle(MapServer())
  listOfNotNull(
    LibraryRow("library:places", Route.Places, tr(S.places)) { Icon(PlacesIcons.Place, null, tint = MaterialTheme.colorScheme.primary) },
    if (known.isOff) null else LibraryRow("library:map", Route.Map(), tr(S.map)) { Icon(PlacesIcons.Map, null, tint = MaterialTheme.colorScheme.primary) },
  )
}
