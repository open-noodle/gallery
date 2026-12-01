package de.opennoodle.gallery.ui.timeline.overview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.DisplayGroup
import de.opennoodle.gallery.ui.design.shell.DisplayOption
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.TabTitle
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.core.api.LibraryView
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
