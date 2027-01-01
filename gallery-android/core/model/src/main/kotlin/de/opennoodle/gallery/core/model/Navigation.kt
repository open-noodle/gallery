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
 * The search open on a page (iOS `SearchSession`): one at a time, saved with the rest of the navigation. It is on
 * [tab]'s page [page], which had [depth] pages under it when it started; [scope] and [state] are the search's own, as JSON, which
 * only search reads. [anchor] is where the page's grid stood before, where ✕ brings it back. [trail]: the pages the search moved on
 * from, the last one first back.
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

  /**
   * Where ending the search goes, on the page it started on with no way back in its own tab: the page of another tab (or deeper in
   * this one) it left for the Library, whose stack was kept with it. Null: it ends where it is.
   */
  val returnStop: SearchStopAt? get() = if (backStop != null) null else trail.lastOrNull()?.takeIf {
    (it.tab != tab || it.depth > depth) && it.pages.size == it.depth
  }
}

/**
 * A page the search moved on from (iOS `SearchStop`): where it is, what it searched, where its grid stood before the search, and the
 * filters moving on dropped ([dropped], as JSON), which come back when the search returns there. [pages]: the stack of a tab the
 * search left for the Library, kept for "Back to …", since Android keeps one stack, the shown tab's.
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

/**
 * A list searched where it is (iOS `ListSearchOpen`): the list on [tab]'s page [page], which had [depth]
 * pages under it. Not a session: what is typed is the list's, and only App holds it. Kept while the app runs and when the window
 * turns, never after the process ended.
 */
@Serializable
data class ListSearchAt(val tab: Tab, val depth: Int, val page: Int)

/** A page as it is shown. [section]: the part of the settings beside their list, which is then one page with it. */
data class ShownPage(val page: Page, val section: Page? = null)

/**
 * Where the user is: a tab, perhaps searching, and the pages above it. Only what is saved; what lies within a page (a photo
 * zoomed, a selection) belongs to it and is closed before any of this.
 */
@Serializable
data class Navigation(
  val tab: Tab = Tab.Photos,
  val search: SearchAt? = null,
  val pages: List<Page> = emptyList(),
  val nextPage: Int = 0,
  /** Where a list is searched, as said, though its page may have gone: [listSearch] is what holds. */
  val list: ListSearchAt? = null,
) {
  /** The list searched, while its page is still where it was in the tab shown. Pages opened over it only cover it. */
  val listSearch: ListSearchAt? get() = list?.takeIf { at ->
    at.tab == tab && pages.size >= at.depth && (if (at.depth == 0) at.page == Page.rootOf(tab) else pages[at.depth - 1].id == at.page)
  }

  /** The list searched is on top: its field shows, and the dock gives way to it. */
  val listShown: Boolean get() = listSearch?.let { pages.size == it.depth } == true

  /** A list's search on the page on top, the list it shows; nothing in read-only mode. */
  fun searchList(policy: Policy): Navigation =
    if (!policy.canSearch) this else copy(list = ListSearchAt(tab, pages.size, topPage))

  /** ✕ on a list's search: the list is as it was. */
  fun endList(): Navigation = if (list == null) this else copy(list = null)

  /** A search is open. */
  val searching: Boolean get() = search != null

  /** The page on top: the tab's first page when there is none above it. */
  val topPage: Int get() = pages.lastOrNull()?.id ?: Page.rootOf(tab)

  /** Another place of the bar, which also ends the search. */
  fun select(tab: Tab, policy: Policy): Navigation = if (policy.canOpen(tab)) copy(tab = tab, search = null, list = null) else this

  /** Opens [at], or closes the search with null. Nothing opens in read-only mode. */
  fun search(at: SearchAt?, policy: Policy): Navigation = if (at != null && !policy.canSearch) this else copy(search = at)

  /**
   * ✕ or Back on the search: it ends on its page, or, for a search another tab's page started in the Library ([SearchAt.returnStop]),
   * on that page, its tab's pages as they were.
   */
  fun endSearch(): Navigation {
    val stop = search?.returnStop ?: return copy(search = null)
    return copy(tab = stop.tab, pages = stop.pages, search = null, list = null)
  }

  /** The open search with [change] made to it. */
  fun searched(change: (SearchAt) -> SearchAt): Navigation = search?.let { copy(search = change(it)) } ?: this

  /**
   * A page pushed over the search's page ends the search, but a photo opened from it. A page with a scope of its own takes the search
   * along instead: search does that after this, as it alone reads scopes.
   */
  fun push(route: Route): Navigation {
    if (pages.lastOrNull()?.route == route) return this
    val ends = search != null && route !is Route.Asset && pages.size <= search.depth
    return copy(pages = pages + Page(nextPage, route), nextPage = nextPage + 1, search = if (ends) null else search)
  }

  /**
   * What [old] was about is [new] now: every page of it becomes that one, so that no way back leads to what is gone. One that then
   * lies on itself is one page. A search that was on such a page ends.
   */
  fun replace(old: Route, new: Route): Navigation {
    fun List<Page>.has() = any { it.route == old }
    if (!pages.has() && search?.trail?.any { it.pages.has() } != true) return this
    val now = pages.map { if (it.route == old) it.copy(route = new) else it }.let { all -> all.filterIndexed { i, page -> i == 0 || page.route != new || all[i - 1].route != new } }
    return copy(pages = now, search = search?.takeUnless { pages.take(it.depth).has() || it.trail.any { stop -> stop.pages.has() } }).followList()
  }

  /** The page with [id] and what lies above it. Nothing when it has already gone. The search goes with its page. */
  fun leave(id: Int): Navigation = pages.indexOfFirst { it.id == id }.let {
    if (it < 0) this else copy(pages = pages.take(it), search = search?.takeIf { at -> at.depth <= it }).followList()
  }

  /** A list's search that lost its page ends. */
  private fun followList(): Navigation = if (list != null && listSearch == null) copy(list = null) else this

  /** One step back, or null to leave the app. [beside]: settings show a section next to their list. */
  fun back(beside: Boolean = false): Navigation? = when {
    // On the page it started on, back ends the search first, which stays on the page. On a page the search moved
    // to, the page leaves, and search walks the search back with it.
    search != null && pages.size <= search.depth && search.backStop == null -> endSearch()
    // A list's search the same: it ends first, and the list stays.
    listShown -> copy(list = null)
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
  fun withoutLocked(): Navigation = pages.indexOfFirst { it.route == Route.LockedFolder }.let { if (it < 0) this else copy(pages = pages.take(it)).followList() }

  /** The locked folder is what is seen. */
  val isInLocked: Boolean get() = pages.lastOrNull()?.route == Route.LockedFolder

  /** Read-only mode shows photos and nothing else. */
  fun readOnly(): Navigation = Navigation(nextPage = nextPage)

  /**
   * As restored after the process ended: a search comes back only on the page it was open on, its tab's top page at the same
   * depth, and not in read-only mode.
   */
  fun restored(policy: Policy): Navigation {
    // A list's search is not kept for a relaunch.
    if (list != null) return copy(list = null).restored(policy)
    val at = search ?: return this
    val kept = policy.canSearch && at.tab == tab && at.depth == pages.size && at.page == topPage
    return if (kept) this else copy(search = null)
  }
}
