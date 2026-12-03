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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.Place
import de.opennoodle.gallery.core.api.placesLike
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.map.MapEngine

@Composable
fun PlacesPage(model: PlacesModel, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  PlacesScreen(state, engine, pictures, onOpen, onMap, onBack, modifier)
}

/** The cities of the viewer's photos. All of it is on the phone: the server is not needed. */
@Composable
fun PlacesScreen(state: PlacesState, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  // Null: not searching.
  var search by rememberSaveable { mutableStateOf<String?>(null) }
  OnBack(BackLayer.Search, search != null) { search = null }
  LargePage(
    tr(S.places), { if (search != null) search = null else onBack() }, modifier,
    actions = {
      if (search == null) RoundButton(Icons.Search, tr(S.filter_places), "places-search") { search = "" }
      else RoundButton(Icons.Close, tr(S.close), "places-search") { search = null }
    },
  ) {
    Column(Modifier.padding(top = largePageTop()).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      search?.let { text -> SearchField(text) { search = it } }
      List(state, search, engine, pictures, onOpen, onMap)
    }
  }
}

@Composable
private fun List(state: PlacesState, search: String?, engine: MapEngine, pictures: PlacePictures, onOpen: (String) -> Unit, onMap: () -> Unit) {
  val places = state.places
  val found = remember(places, search) { placesLike(places.orEmpty(), search.orEmpty()) }
  val bottom = WindowInsets.safeDrawing.union(WindowInsets.ime).only(WindowInsetsSides.Bottom).asPaddingValues()
  val hasMap = search == null && !state.server.isOff && (state.home != null || places?.isNotEmpty() == true)
  when {
    places == null -> Skeleton()
    places.isEmpty() && !hasMap -> Note(PlacesIcons.Place, tr(S.no_places), "places-empty", text = tr(S.places_empty_description))
    found.isEmpty() && search != null -> Note(Icons.Search, tr(S.search_mode_places_none), "places-none")
    else -> LazyVerticalGrid(
      GridCells.Adaptive(300.dp), Modifier.fillMaxSize().testTag("places"), rememberLazyGridState(),
      PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 24.dp + bottom.calculateBottomPadding()), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (hasMap) item("map", { GridItemSpan(maxLineSpan) }) { MapCard(state.home, state.server, engine, tr(S.map), onMap, Modifier.padding(bottom = 12.dp)) }
      items(found, { it.city }, contentType = { "place" }) { Row(it, pictures) { onOpen(it.city) } }
    }
  }
}

@Composable
private fun Row(place: Place, pictures: PlacePictures, onOpen: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  Row(
    Modifier.fillMaxWidth().testTag("place:${place.city}").clickable(source, null, role = Role.Button, onClick = onOpen).semantics(mergeDescendants = true) { }
      .focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Card).padding(vertical = 6.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Photo(place.cover, 0, pictures, Modifier.size(80.dp).clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerHigh))
    Column(Modifier.weight(1f)) {
      Text(place.city, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(tr(S.items_count, "count" to place.photos), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit) {
  val focus = remember { FocusRequester() }
  // Not again when the window turns: the keyboard may have been put away.
  var wasAsked by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (!wasAsked) focus.requestFocus()
    wasAsked = true
  }
  OutlinedTextField(
    text, onChange, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp).fillMaxWidth().focusRequester(focus).testTag("places-query"), singleLine = true, placeholder = { Text(tr(S.filter_places)) },
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
  )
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
