package de.opennoodle.gallery.feature.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import de.opennoodle.gallery.core.model.Page
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.ShownPage
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.icon
import de.opennoodle.gallery.ui.design.shell.iconOff
import de.opennoodle.gallery.ui.design.shell.label
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr

/** One place of the bar or the rail. [tab] null: search. */
internal class Place(val tab: Tab?, val label: String, val on: ImageVector, val off: ImageVector, val enabled: Boolean)

@Composable
internal fun Tab.place(enabled: Boolean): Place = Place(this, tr(label), icon, iconOff, enabled)

@Composable
internal fun searchPlace(enabled: Boolean) = Place(null, tr(S.search), Icons.Search, Icons.Search, enabled)

/** What the dock and the rail show, and what they are told. */
internal class BarState(
  val places: List<Place>,
  /** The tab that is shown. */
  val tab: Tab,
  val searching: Boolean,
) {
  val hasSearch get() = places.any { it.tab == null }

  /** Where the highlight stands; search has none of its own on a phone. */
  fun at(searchHasPlace: Boolean): Int =
    places.indexOfFirst { if (searching && searchHasPlace) it.tab == null else it.tab == tab }.coerceAtLeast(0)
}

/**
 * The places of the bar that are pages of the stack, such as People (spec 6): each is a tab whose first page is its route, drawn
 * by [page] as the stack draws it, with the shell's header for its bar. Tapped again, it starts anew.
 */
fun placeTabs(page: DrawPage): List<TabPage> = Tab.entries.mapNotNull { tab -> tab.route?.let { route -> TabPage(tab) { host -> PlaceTab(host, route, page) } } }

@Composable
private fun PlaceTab(host: TabHost, route: Route, page: DrawPage) {
  var generation by rememberSaveable { mutableIntStateOf(0) }
  LaunchedEffect(host) { host.taps.collect { if (it.again) generation++ } }
  Box(Modifier.fillMaxSize().testTag("page:${host.tab}")) {
    CompositionLocalProvider(LocalTabRoot provides host) {
      // An id no page of the stack has: what the page does to leave itself leaves nothing.
      key(generation) { page(ShownPage(Page(TAB_PAGE - host.tab.ordinal, route)), false) }
    }
  }
}

/** Below every id of the stack's pages, which count up from 0. */
private const val TAB_PAGE = -1
