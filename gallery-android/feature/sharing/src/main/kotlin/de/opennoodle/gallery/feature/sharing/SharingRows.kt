package de.opennoodle.gallery.feature.sharing

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import de.opennoodle.gallery.core.api.Partners
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.feature.sharing.partners.UserPicture
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LibraryRow
import de.opennoodle.gallery.ui.design.components.LibraryRows
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import kotlinx.coroutines.flow.Flow

/** Links, partners, and each partner whose photos the viewer may see (`library.page.dart`). */
fun sharingRows(partners: Flow<Partners>, pictures: SharingPictures): LibraryRows = LibraryRows {
  val known by partners.collectAsStateWithLifecycle(Partners.None)
  listOf(
    LibraryRow("library:links", Route.SharedLinks, tr(S.shared_links)) { Icon(SharingIcons.Link, null, tint = MaterialTheme.colorScheme.primary) },
    LibraryRow("library:partners", Route.Partners, tr(S.partners)) { Icon(Icons.SpacesOutline, null, tint = MaterialTheme.colorScheme.primary) },
  ) + known.sharedBy.map { partner ->
    LibraryRow("library:partner:${partner.user.id}", Route.Partner(partner.user.id), tr(S.partner_list_user_photos, "user" to partner.user.name)) { UserPicture(partner.user, pictures) }
  }
}
