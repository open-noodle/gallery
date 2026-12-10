package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.DisplayGroup
import de.opennoodle.gallery.ui.design.shell.DisplayOption
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate

/**
 * The header of Years ("Years", how many photos since when) and Months (the year that is read). Null in All, which says the time on
 * screen itself. It changes at most eight times a second.
 */
@Composable
fun rememberOverviewTitle(state: OverviewState, index: OverviewIndex?): TabTitle? {
  val strings = LocalStrings.current
  val words = remember(strings) { AppOverviewWords(strings) }
  var year by remember { mutableStateOf<Int?>(null) }
  LaunchedEffect(state, index) {
    snapshotFlow { state.month }.conflate().collect { position ->
      year = index?.let { list -> list.yearAt(position.coerceIn(0, maxOf(0, list.snapshot.size - 1))).takeIf { it >= 0 }?.let { list.years[it].year } }
      delay(TITLE_MS)
    }
  }
  return overviewTitle(state.current, index, year, strings, words)
}

internal fun overviewTitle(grouping: Grouping, index: OverviewIndex?, year: Int?, strings: Strings, words: OverviewWords): TabTitle? {
  val years = index?.years.orEmpty()
  return when (grouping) {
    Grouping.All -> null
    Grouping.Years -> TabTitle(
      strings.get(S.timeline_grouping_years),
      if (years.isEmpty()) null else strings.get(S.timeline_photos_since, "count" to index!!.snapshot.size, "year" to words.year(years.minOf { it.year })),
      kind = KIND_YEARS,
    )
    Grouping.Months -> when {
      years.isEmpty() -> TabTitle(strings.get(S.timeline_grouping_months), kind = KIND_MONTHS)
      else -> (year ?: years.first().year).let { TabTitle(words.year(it), strings.get(S.timeline_grouping_months), it.toLong(), KIND_MONTHS) }
    }
  }
}

/**
 * Years and Months in a tab: its Years, Months, All, a tap on its place that goes to the top, and back, where [OverviewFlags.backSteps]
 * says so; [onAgain] answers the tab tapped again instead. Returns the header of Years and Months; in All, and while the page selects, the page has its own.
 */
@Composable
fun rememberOverviewInTab(
  host: TabHost,
  state: OverviewState,
  index: OverviewIndex?,
  flags: OverviewFlags = OverviewFlags(),
  onAgain: (() -> Unit)? = null,
): TabTitle? {
  SideEffect { host.grouping = state }
  DisposableEffect(host, state) { onDispose { if (host.grouping === state) host.grouping = null } }
  val again by rememberUpdatedState(onAgain)
  LaunchedEffect(host, state) {
    host.taps.collect {
      if (!it.again) return@collect
      // A tab with its own answer gives it alone: Years and Months are not also sent to their top.
      again?.invoke() ?: state.scrollToTop()
    }
  }
  OnBack(BackLayer.Page, flags.backSteps && host.isShown && state.current != Grouping.All) { state.stepBack() }
  return rememberOverviewTitle(state, index)
}

/** Larger and smaller cards, for who cannot or will not use two fingers. Null in All. */
fun cardSizeGroup(strings: Strings, state: OverviewState): DisplayGroup? = if (state.current == Grouping.All) null else DisplayGroup(
  null,
  listOfNotNull(
    if (state.canStepColumns(-1)) DisplayOption(strings.get(S.timeline_cards_larger), Icons.Tune, on = false, exclusive = false) { state.stepColumns(-1) } else null,
    if (state.canStepColumns(1)) DisplayOption(strings.get(S.timeline_cards_smaller), Icons.Tune, on = false, exclusive = false) { state.stepColumns(1) } else null,
  ),
)

/** Whether days have headings in All. */
fun dayHeadingsOption(strings: Strings, on: Boolean, toggle: () -> Unit) =
  DisplayOption(strings.get(S.timeline_day_headings), Icons.Tune, on, exclusive = false, choose = toggle)

/** Which photos the Photos tab shows. Only where one of the viewer's spaces is on their timeline; without one the three are the same. */
fun libraryViewGroup(strings: Strings, shown: LibraryView, choose: (LibraryView) -> Unit): DisplayGroup = DisplayGroup(
  strings.get(S.library_view),
  listOf(
    Triple(S.library_view_both, Icons.Photos, LibraryView.Both),
    Triple(S.library_view_personal, Icons.Person, LibraryView.Personal),
    Triple(S.library_view_spaces, Icons.Spaces, LibraryView.Spaces),
  ).map { (label, icon, view) -> DisplayOption(strings.get(label), icon, shown == view, exclusive = true) { choose(view) } },
)

/** What a timeline or a search of the Photos tab shows. [hasSpace] null: not known yet, which counts as one, so that nothing loads twice. */
fun shownLibraryView(chosen: LibraryView, hasSpace: Boolean?, isTextSearch: Boolean = false): LibraryView =
  // A text or similar-photo search spans every photo.
  if (hasSpace == false || isTextSearch) LibraryView.Both else chosen

private const val TITLE_MS = 125L
private const val KIND_YEARS = 10
private const val KIND_MONTHS = 11
