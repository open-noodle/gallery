package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.SearchAnchor
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.FiltersMove
import de.opennoodle.gallery.core.rest.search.SearchMoved
import de.opennoodle.gallery.core.rest.search.SearchMoves
import de.opennoodle.gallery.core.rest.search.SearchScope
import de.opennoodle.gallery.core.rest.search.SearchSpaces
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.moved

/**
 * Albums and spaces as where the search looks: the search follows the pages, typing's `/`
 * rows open an album or a space over the search, or go to the Library, or back, and a recent's people are translated to the scope.
 * Every move that drops people says so through the session ([SearchSession.tell]). App wires one per signed-in session.
 */
class SearchMoving(
  private val session: SearchSession,
  /** The app's navigation, which runs [follow] after every change. */
  private val navigate: ((Navigation) -> Navigation) -> Unit,
  /** What a pushed page searches ([PageSearch.scopeOf]); null where it has no scope, and the search ends there. */
  private val scopeOf: (Route) -> SearchScope?,
  /** The Library's scope, in the Photos tab's view, and where its grid stands now. */
  private val library: () -> SearchScope,
  private val libraryAnchor: () -> SearchAnchor?,
  /** The spaces the timeline shows; nothing known while their list is not read. */
  val spaces: () -> SearchSpaces,
) {
  /** After each change of the navigation: [after], with the search taken along or back where the pages say so. */
  fun follow(before: Navigation, after: Navigation): Navigation = SearchMoves.follow(before, after, scopeOf, spaces()).told() ?: after

  private val moveScope: (SearchScope) -> Unit = { scope ->
    when (scope) {
      is SearchScope.Photos -> navigate { now -> SearchMoves.library(now, library(), libraryAnchor(), spaces()).told() ?: now }
      is SearchScope.Album -> RemoteId.parse(scope.album)?.let { id -> navigate { it.push(Route.Album(id)) } }
      is SearchScope.Space -> RemoteId.parse(scope.space)?.let { id -> navigate { it.push(Route.Space(id)) } }
      else -> Unit
    }
  }
  private val back: () -> Unit = { navigate { now -> SearchMoves.back(now, scopeOf, spaces()).told() ?: now } }
  // A recent keeps no scope: its people are taken as a move would take them, and those this scope can't take are said.
  private val translate: (Filters, SearchScope, Boolean) -> FiltersMove = { filters, into, isQuery -> filters.moved(null, into, isQuery, spaces(), keepsFixed = true) }

  /** Typing's moves: an album or a space is pushed as any page is, without a cover growing out of a card, and the search follows. */
  fun wire(typing: TypingModel) {
    typing.moveScope = moveScope
    typing.back = back
    typing.translate = translate
    typing.dropped = session::tell
  }

  /**
   * The window that drew it is gone: typing, which the session keeps, lets go of its moves and with them of the window's
   * navigation (#1474). Moves another window wired since stay.
   */
  fun unwire(typing: TypingModel) {
    if (typing.moveScope === moveScope) typing.moveScope = null
    if (typing.back === back) typing.back = null
    if (typing.translate === translate) typing.translate = { filters, _, _ -> FiltersMove(filters) }
  }

  private fun SearchMoved?.told(): Navigation? = this?.also { session.tell(it.dropped, it.into) }?.navigation
}
