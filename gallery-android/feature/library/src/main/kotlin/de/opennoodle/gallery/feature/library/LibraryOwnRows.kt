package de.opennoodle.gallery.feature.library

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.text.NumberFormat

/**
 * Rows of the quiet group for [lists], each with its count once known. The trash only where the server keeps one. All of them open
 * without the server: they are what was synced.
 */
fun listRows(model: LibraryModel, vararg lists: PhotoList): LibraryRows = LibraryRows {
  val facts by model.facts.collectAsStateWithLifecycle()
  lists.filter { it.isOffered(facts.capabilities) }.map { list ->
    key(list) {
      val summary by model.summary(list).collectAsStateWithLifecycle()
      LibraryRow("library:${list.name}", Route.Photos(list), tr(list.title), detail = summary?.count?.let { count(it) }) { RowIcon(list) }
    }
  }
}

/** On this device: the phone's albums, also of those not backed up, and without an account. */
fun deviceRow(model: LibraryModel): LibraryRows = LibraryRows {
  val albums by model.deviceAlbums.collectAsStateWithLifecycle()
  listOf(
    LibraryRow("library:device", Route.DeviceAlbums, tr(S.on_this_device), detail = albums?.size?.let { count(it) }) {
      Icon(LibraryIcons.Phone, null, tint = MaterialTheme.colorScheme.primary)
    },
  )
}

@Composable
private fun RowIcon(list: PhotoList) = Icon(list.icon, null, tint = MaterialTheme.colorScheme.primary)

@Composable
internal fun count(value: Int): String = NumberFormat.getIntegerInstance(LocalStrings.current.locale.locale).format(value)
