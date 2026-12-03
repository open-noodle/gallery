package de.opennoodle.gallery.core.model

import kotlinx.serialization.Serializable

/** One visit to a [route]. [id] tells two visits to one route apart. */
@Serializable
data class Page(val id: Int, val route: Route)

/** A page as it is shown. [section]: the part of the settings beside their list, which is then one page with it. */
data class ShownPage(val page: Page, val section: Page? = null)

/**
 * Where the user is: a tab, perhaps searching, and the pages above it. Only what is saved; what lies within a page (a photo
 * zoomed, a selection) belongs to it and is closed before any of this (4.8).
 */
@Serializable
data class Navigation(
  val tab: Tab = Tab.Photos,
  val searching: Boolean = false,
  val pages: List<Page> = emptyList(),
  val nextPage: Int = 0,
) {
  /** Another place of the bar, which also ends the search. */
  fun select(tab: Tab, policy: Policy): Navigation = if (policy.canOpen(tab)) copy(tab = tab, searching = false) else this

  fun search(on: Boolean, policy: Policy): Navigation = if (on && !policy.canSearch) this else copy(searching = on)

  fun push(route: Route): Navigation =
    if (pages.lastOrNull()?.route == route) this else copy(pages = pages + Page(nextPage, route), nextPage = nextPage + 1)

  /** The page with [id] and what lies above it. Nothing when it has already gone. */
  fun leave(id: Int): Navigation = pages.indexOfFirst { it.id == id }.let { if (it < 0) this else copy(pages = pages.take(it)) }

  /** One step back, or null to leave the app. [beside]: settings show a section next to their list. */
  fun back(beside: Boolean = false): Navigation? = when {
    pages.isNotEmpty() -> leave((if (beside) sectionsList() else null)?.id ?: pages.last().id)
    searching -> copy(searching = false)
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
}
