package de.opennoodle.gallery.core.model

import kotlinx.serialization.Serializable

/** One visit to a [route]. [id] tells two visits to one route apart. */
@Serializable
data class Page(val id: Int, val route: Route) {
  companion object {
    /** The id of [tab]'s first page, below every id of the stack's pages, which count up from 0. */
    fun rootOf(tab: Tab): Int = -1 - tab.ordinal
  }
}

/** Where a grid stood: a photo's row, its day, and how far down the screen it was. */
@Serializable
data class SearchAnchor(val high: Long, val low: Long, val day: Int, val offset: Int)

/**
 * The search open on a page (search spec 4.7, iOS `SearchSession`): one at a time, saved with the rest of the navigation. It is on
 * [tab]'s page [page], which had [depth] pages under it when it started; [scope] and [state] are the search's own, as JSON, which
 * only search reads. [anchor] is where the page's grid stood before, where ✕ brings it back. [trail]: the pages the search moved on
 * from, the last one first back (slice 21h, search spec 4.5).
 */
@Serializable
data class SearchAt(
  val tab: Tab,
  val depth: Int,
  val page: Int,
  val scope: String,
  val state: String = "",
  val anchor: SearchAnchor? = null,
  val trail: List<SearchStopAt> = emptyList(),
) {
  /** The stop Back returns to: the page under this one in its tab. Null: Back ends the search (iOS `backStop`). */
  val backStop: SearchStopAt? get() = trail.lastOrNull()?.takeIf { it.tab == tab && it.depth < depth }
}

/**
 * A page the search moved on from (iOS `SearchStop`): where it is, what it searched, where its grid stood before the search, and the
 * filters moving on dropped ([dropped], as JSON), which come back when the search returns there. [pages]: the stack of a tab the
 * search left for the Library, kept for "Back to …", since Android keeps one stack, the shown tab's (search spec 4.5).
 */
@Serializable
data class SearchStopAt(
  val tab: Tab,
  val depth: Int,
  val page: Int,
  val scope: String,
  val anchor: SearchAnchor? = null,
  val dropped: String = "",
  val pages: List<Page> = emptyList(),
)

/** A page as it is shown. [section]: the part of the settings beside their list, which is then one page with it. */
data class ShownPage(val page: Page, val section: Page? = null)

/**
 * Where the user is: a tab, perhaps searching, and the pages above it. Only what is saved; what lies within a page (a photo
 * zoomed, a selection) belongs to it and is closed before any of this (4.8).
 */
@Serializable
data class Navigation(
  val tab: Tab = Tab.Photos,
  val search: SearchAt? = null,
  val pages: List<Page> = emptyList(),
  val nextPage: Int = 0,
) {
  /** A search is open. */
  val searching: Boolean get() = search != null

  /** The page on top: the tab's first page when there is none above it. */
  val topPage: Int get() = pages.lastOrNull()?.id ?: Page.rootOf(tab)

  /** Another place of the bar, which also ends the search. */
  fun select(tab: Tab, policy: Policy): Navigation = if (policy.canOpen(tab)) copy(tab = tab, search = null) else this

  /** Opens [at], or closes the search with null. Nothing opens in read-only mode. */
  fun search(at: SearchAt?, policy: Policy): Navigation = if (at != null && !policy.canSearch) this else copy(search = at)

  /** The open search with [change] made to it. */
  fun searched(change: (SearchAt) -> SearchAt): Navigation = search?.let { copy(search = change(it)) } ?: this

  /**
   * A page pushed over the search's page ends the search, but a photo opened from it. A page with a scope of its own takes the search
   * along instead: search does that after this, as it alone reads scopes (slice 21h).
   */
  fun push(route: Route): Navigation {
    if (pages.lastOrNull()?.route == route) return this
    val ends = search != null && route !is Route.Asset && pages.size <= search.depth
    return copy(pages = pages + Page(nextPage, route), nextPage = nextPage + 1, search = if (ends) null else search)
  }

  /** The page with [id] and what lies above it. Nothing when it has already gone. The search goes with its page. */
  fun leave(id: Int): Navigation = pages.indexOfFirst { it.id == id }.let {
    if (it < 0) this else copy(pages = pages.take(it), search = search?.takeIf { at -> at.depth <= it })
  }

  /** One step back, or null to leave the app. [beside]: settings show a section next to their list. */
  fun back(beside: Boolean = false): Navigation? = when {
    // On the page it started on, back ends the search first, which stays on the page (search spec 5.1). On a page the search moved
    // to, the page leaves, and search walks the search back with it (item 7).
    search != null && pages.size <= search.depth && search.backStop == null -> copy(search = null)
    pages.isNotEmpty() -> leave((if (beside) sectionsList() else null)?.id ?: pages.last().id)
    search != null -> copy(search = null)
    tab != Tab.Photos -> copy(tab = Tab.Photos)
    else -> null
  }

  fun openSection(route: Route, beside: Boolean): Navigation =
    (if (beside && sectionsList() != null) copy(pages = pages.dropLast(1)) else this).push(route)

  /** The list of settings, when the page on top is a section of it. */
  private fun sectionsList(): Page? = pages.getOrNull(pages.size - 2)?.takeIf { it.route == Route.Settings && pages.last().route in Route.sections }

  fun shown(beside: Boolean): List<ShownPage> = buildList {
    for (page in pages) {
      val below = lastOrNull()
      if (beside && below != null && below.section == null && below.page.route == Route.Settings && page.route in Route.sections) {
        this[lastIndex] = below.copy(section = page)
      } else {
        add(ShownPage(page))
      }
    }
  }

  /** Without the locked folder, and what lies on top of it. */
  fun withoutLocked(): Navigation = pages.indexOfFirst { it.route == Route.LockedFolder }.let { if (it < 0) this else copy(pages = pages.take(it)) }

  /** The locked folder is what is seen. */
  val isInLocked: Boolean get() = pages.lastOrNull()?.route == Route.LockedFolder

  /** Read-only mode shows photos and nothing else. */
  fun readOnly(): Navigation = Navigation(nextPage = nextPage)

  /**
   * As restored after the process ended: a search comes back only on the page it was open on, its tab's top page at the same
   * depth, and not in read-only mode (search spec 5.4).
   */
  fun restored(policy: Policy): Navigation {
    val at = search ?: return this
    val kept = policy.canSearch && at.tab == tab && at.depth == pages.size && at.page == topPage
    return if (kept) this else copy(search = null)
  }
}
