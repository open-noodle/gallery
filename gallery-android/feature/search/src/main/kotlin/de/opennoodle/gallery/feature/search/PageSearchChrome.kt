package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.PageTimelines
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth

/**
 * What a page's search draws over the page (slices 21b, 21d, 21i): the messages over its photos while it asks something, and the
 * quick bar, field, typing panel, pickers, Filters page and toasts of [SearchControls]. The app's shell and the benchmark both draw
 * this; what only the app has (faces, covers, the page's selection) comes in through the search's composition locals and
 * [selectionBar]. Nothing is drawn while no search is open.
 */
@Composable
fun PageSearchChrome(
  search: SearchSession,
  close: () -> Unit,
  modifier: Modifier = Modifier,
  /** Photos selected on the searched page (4.5). */
  selected: Int = 0,
  /** The searched page's selection bar, above the field while photos are selected; null: none. */
  selectionBar: (@Composable () -> Unit)? = null,
  /** The Filters page open at first, and in edit mode: for pictures and the benchmark. */
  filtersOpened: Boolean = false,
  filtersEditing: Boolean = false,
) {
  val model by search.model.collectAsStateWithLifecycle()
  val at by search.at.collectAsStateWithLifecycle()
  val open = model ?: return
  CompositionLocalProvider(LocalBackDepth provides (at?.depth ?: 0)) {
    Box(modifier.fillMaxSize()) {
      // Under the page's title, which keeps the count; above the field.
      val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 72.dp
      // Asking nothing, the page shows its own photos, with its own empty state (A11).
      val showsPage by search.showsPage.collectAsStateWithLifecycle()
      if (!showsPage) SearchMessages(open, Modifier.padding(top = top, bottom = 88.dp))
      val asking by search.asking.collectAsStateWithLifecycle()
      SearchControls(
        open, close, selected = selected, filtersOpened = filtersOpened, filtersEditing = filtersEditing, typing = search.typing,
        dropped = search.dropped, said = search.said, asking = asking, selectionBar = selectionBar,
      )
    }
  }
}

/**
 * The count in the searched page's title (search spec O1): the search's, or the page's own while it asks nothing and shows them
 * (A11). [selectedOn] counts the photos selected on a page.
 */
@Composable
fun PageSearchCount(search: SearchSession, pages: PageTimelines, grouping: GroupingControl?, selectedOn: @Composable (Int?) -> Int = { 0 }) {
  val at by search.at.collectAsStateWithLifecycle()
  val own = ownCount(search, pages, at?.page)
  val model by search.model.collectAsStateWithLifecycle()
  model?.let { SearchCount(it, grouping, selected = selectedOn(at?.page), ownCount = own) }
}

/** How many photos [page] has of its own while the search on it asks nothing and shows them (A11); null otherwise. */
@Composable
private fun ownCount(search: SearchSession, pages: PageTimelines, page: Int?): Int? {
  val shows by search.showsPage.collectAsStateWithLifecycle()
  val own = remember(pages, page, shows) { if (shows && page != null) pages.ownOn(page) else null } ?: return null
  val state by own.state.collectAsStateWithLifecycle()
  return (state as? TimelineState.Ready)?.snapshot?.size
}
