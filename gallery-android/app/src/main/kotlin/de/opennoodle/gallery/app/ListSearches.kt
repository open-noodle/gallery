package de.opennoodle.gallery.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.ListPerson
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.albumOwners
import de.opennoodle.gallery.core.rest.search.spaceMembers
import de.opennoodle.gallery.feature.search.ListSearchBar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Slice 21j: a list's field and ✕ (search spec 4.7, table 2), and the people `@` offers on it. */
@Composable
fun ListSearchChrome(core: AppCore, close: () -> Unit) =
  ListSearchChrome(core.listSearch, core.collections.albums, core.collections.spaces, core.session?.account?.userId, close)

/**
 * [search]'s field, with whom `@` offers on its list: an album's owners, a space's members but the [viewer]; nobody on People and
 * Places, which have no `@`.
 */
@Composable
fun ListSearchChrome(search: ListSearch, albums: Flow<List<Album>>, spaces: Flow<List<Space>>, viewer: RemoteId?, close: () -> Unit) {
  val open by search.open.collectAsStateWithLifecycle()
  val list = open?.list
  val source = remember(list, albums, spaces) {
    when (list) {
      SearchedList.Albums -> albums
      SearchedList.Spaces -> spaces
      else -> flowOf(null)
    }
  }
  val items by source.collectAsStateWithLifecycle(null)
  val people: List<ListPerson>? = remember(items, list, viewer) {
    @Suppress("UNCHECKED_CAST")
    when (list) {
      SearchedList.Albums -> albumOwners((items as List<Album>?).orEmpty())
      SearchedList.Spaces -> spaceMembers((items as List<Space>?).orEmpty(), viewer)
      else -> null
    }
  }
  ListSearchBar(search, people, close)
}
