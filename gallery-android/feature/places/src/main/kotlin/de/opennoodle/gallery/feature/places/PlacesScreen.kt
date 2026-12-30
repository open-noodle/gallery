package de.opennoodle.gallery.feature.places

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.model.CountryNames
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.MapEngine
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.placesMatching
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.dockedListRoom

@Composable
fun PlacesPage(
  model: PlacesModel, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  search: ListSearch? = null,
) {
  val state by model.state.collectAsStateWithLifecycle()
  val searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.Places }?.query?.text
  PlacesScreen(state, engine, pictures, onOpen, onMap, onBack, modifier, searched)
}

/**
 * The cities of the viewer's photos. All of it is on the phone: the server is not needed. [searched]: what the list's search holds
 * while it is open, else null; its field is the dock's Search, at the bottom.
 */
@Composable
fun PlacesScreen(
  state: PlacesState, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  searched: String? = null,
) {
  val room = dockedListRoom(searched != null)
  LargePage(tr(S.places), onBack, modifier) {
    Column(Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      List(state, searched, engine, pictures, onOpen, onMap, room)
    }
  }
}

@Composable
private fun List(state: PlacesState, search: String?, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit, room: Dp) {
  val places = state.places
  // By the city or its country, in the list's order.
  val locale = LocalStrings.current.locale.locale
  val found = remember(places, search, locale) { placesMatching(places.orEmpty(), search.orEmpty(), locale) }
  val bottom = WindowInsets.safeDrawing.union(WindowInsets.ime).only(WindowInsetsSides.Bottom).asPaddingValues()
  // The map is no place: it gives way while text is typed.
  val hasMap = search.isNullOrEmpty() && !state.server.isOff && (state.home != null || places?.isNotEmpty() == true)
  val grid = rememberLazyGridState()
  KeepsPlaceWhileSearched(search != null, grid)
  when {
    places == null -> Skeleton()
    places.isEmpty() && !hasMap -> Note(PlacesIcons.Place, tr(S.no_places), "places-empty", text = tr(S.places_empty_description))
    found.isEmpty() && search != null -> Note(Icons.Search, tr(S.no_places), "places-none", Modifier.aboveDock(room))
    else -> LazyVerticalGrid(
      GridCells.Adaptive(300.dp), Modifier.fillMaxSize().testTag("places"), grid,
      PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp + bottom.calculateBottomPadding() + room),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (hasMap) item("map", { GridItemSpan(maxLineSpan) }) { MapCard(state.home, state.server, engine, tr(S.map), onMap, Modifier.padding(bottom = 12.dp)) }
      items(found, { it.city }, contentType = { "place" }) { Row(it, pictures, search != null) { onOpen(it.city) } }
    }
  }
}

@Composable
private fun Row(place: Place, pictures: PlacePictures, isSearching: Boolean, onOpen: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  Row(
    Modifier.fillMaxWidth().testTag("place:${place.city}").clickable(source, null, role = Role.Button, onClick = onOpen).semantics(mergeDescendants = true) { }
      .focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Card).padding(vertical = 6.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Photo(place.cover, 0, pictures, Modifier.size(80.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh))
    Column(Modifier.weight(1f)) {
      Text(place.city, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      // While searching, the country a city may have been found by.
      if (isSearching) place.country?.let {
        Text(CountryNames.shown(it, LocalStrings.current.locale.locale), Modifier.testTag("place-country:${place.city}"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, maxLines = 1)
      }
      Text(tr(S.items_count, "count" to place.photos), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

/** The shape of the list to come, at rest. */
@Composable
private fun Skeleton() {
  Column(Modifier.fillMaxSize().testTag("places-loading").padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(12.dp)) {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    Spacer(Modifier.fillMaxWidth().height(180.dp).clip(MaterialTheme.shapes.large).background(color))
    repeat(5) { i ->
      Row(Modifier.alpha(1 - i * .16f), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Box(Modifier.size(80.dp).clip(MaterialTheme.shapes.medium).background(color))
        Spacer(Modifier.fillMaxWidth(.5f).height(18.dp).clip(MaterialTheme.shapes.small).background(color))
      }
    }
  }
}
