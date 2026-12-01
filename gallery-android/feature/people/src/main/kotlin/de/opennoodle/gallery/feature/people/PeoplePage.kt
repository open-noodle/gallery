package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.namedLike
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Everybody, or the people of one space. */
@Composable
fun PeoplePage(model: PeopleModel, faces: FacePictures, onOpen: (PersonRef) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
  val state by model.state.collectAsStateWithLifecycle()
  PeopleScreen(
    state, faces,
    remember(model, onOpen, onBack) {
      object : PeopleActions {
        override fun open(person: PersonRef) = onOpen(person)
        override fun sort(by: PeopleSort) = model.sort(by)
        override fun filter(by: PeopleFilter) = model.filter(by)
        override fun retry() = model.retry()
        override suspend fun name(person: PersonRef, name: String) = model.edits.name(person, name)
        override fun back() = onBack()
      }
    },
    ofSpace = model.space != null, modifier,
  )
}

interface PeopleActions {
  fun open(person: PersonRef)
  fun sort(by: PeopleSort)
  fun filter(by: PeopleFilter)
  fun retry()

  /** Null when it was done. */
  suspend fun name(person: PersonRef, name: String): AppError?
  fun back()
}

@Composable
fun PeopleScreen(state: PeopleState, faces: FacePictures, actions: PeopleActions, ofSpace: Boolean, modifier: Modifier = Modifier) {
  // Null: not searching.
  var search by rememberSaveable { mutableStateOf<String?>(null) }
  var naming by rememberSaveable(stateSaver = PersonRefSaver) { mutableStateOf<PersonRef?>(null) }
  val grid = rememberLazyGridState()
  OnBack(BackLayer.Search, search != null) { search = null }
  Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
      Bar(
        { if (search != null) search = null else actions.back() },
        actions = {
          if (state.isStale || state.list.isMissing) OfflineMark()
          if (state.canFilter) FilterButton(state.query.filter, actions::filter)
          SortButton(state.query.sort, actions::sort)
          IconButton({ search = if (search == null) "" else null }, Modifier.testTag("people-search")) {
            if (search == null) Icon(Icons.Search, tr(S.filter_people)) else Icon(Icons.Close, tr(S.close))
          }
        },
      ) { search?.let { text -> SearchField(text) { search = it } } ?: BarTitle(tr(S.people)) }
      People(state, search.orEmpty(), faces, grid, actions, ofSpace) { naming = it }
    }
  }
  naming?.let { ref ->
    val person = state.list.people.firstOrNull { it.ref == ref }
    NameDialog(person?.name.orEmpty(), { actions.name(ref, it) }) { naming = null }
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
  TextField(
    text, onChange, Modifier.fillMaxWidth().focusRequester(focus).testTag("people-query"), singleLine = true, placeholder = { Text(tr(S.filter_people)) },
    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
  )
}

@Composable
private fun People(
  state: PeopleState, search: String, faces: FacePictures, grid: LazyGridState, actions: PeopleActions, ofSpace: Boolean, onName: (PersonRef) -> Unit,
) {
  val list = state.list
  val found = remember(list.people, search) { namedLike(list.people, search) }
  when {
    list.isMissing -> Note(
      Icons.Person, tr(S.spaces_error_loading_people),
      text = if (isAway(list.error)) tr(S.people_need_server) else null, tag = "people-missing", onRetry = actions::retry,
    )
    list.origin == PeopleOrigin.Nowhere -> Skeleton()
    list.people.isEmpty() -> when {
      ofSpace && state.query.filter != PeopleFilter.Pets -> Note(Icons.Person, tr(S.spaces_no_people), text = tr(S.spaces_no_people_description), tag = "people-empty")
      state.query.filter == PeopleFilter.Pets -> Note(PeopleIcons.Pet, tr(S.search_no_pets), tag = "people-empty")
      else -> Note(Icons.Person, tr(S.search_no_people), tag = "people-empty")
    }
    found.isEmpty() -> Note(Icons.Search, tr(S.search_no_people_named, "name" to search.trim()), tag = "people-none")
    else -> {
      val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues()
      LazyVerticalGrid(
        GridCells.Adaptive(cell()), Modifier.fillMaxSize().testTag("people"), grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 24.dp + bottom.calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
      ) {
        if (state.isStale) item("stale", { GridItemSpan(maxLineSpan) }) { Stale(state) }
        items(found, { key(it.ref) }, contentType = { "person" }) { person -> PersonCell(person, state, faces, actions, onName) }
      }
    }
  }
}

/** Whose the list is, where it is not the server's of now. */
@Composable
private fun Stale(state: PeopleState) {
  val locale = LocalStrings.current.locale.locale
  val text = when {
    state.list.origin == PeopleOrigin.Device -> if (state.query.filter == PeopleFilter.All) tr(S.people_offline_own) else tr(S.people_offline_unfiltered)
    else -> {
      val at = Instant.ofEpochMilli(state.list.readAt ?: 0).atZone(ZoneId.systemDefault())
      tr(S.people_offline_since, "date" to DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(at))
    }
  }
  Text(text, Modifier.fillMaxWidth().padding(horizontal = 6.dp).testTag("people-stale"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

/** A tap on the face opens them, one on the name changes it: where that may be, and with one thing to say to whoever listens. */
@Composable
private fun PersonCell(person: Person, state: PeopleState, faces: FacePictures, actions: PeopleActions, onName: (PersonRef) -> Unit) {
  val access = state.rules.access(PersonOperation.EditName, person.ref)
  val mayName = access == CollectionAccess.Allowed
  val naming = if (person.hasName) tr(S.edit_name) else tr(S.add_a_name)
  val label = nameOf(person)
  val source = remember { MutableInteractionSource() }
  Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(
      Modifier.testTag("person:${person.ref.id}").clip(CircleShape)
        .clickable(source, null, role = Role.Button, onClickLabel = tr(S.view_person)) { actions.open(person.ref) }
        .semantics {
          contentDescription = label
          if (mayName) customActions = listOf(CustomAccessibilityAction(naming) { onName(person.ref); true })
        }
        .focusRing(source, CircleShape).pressed(source, Press.Card),
    ) { Face(person, FACE, faces, isOnline = state.rules.isOnline) }
    val text = if (person.hasName) person.name else if (access == CollectionAccess.Hidden) "" else naming
    // The minimum height keeps the rows even where nobody has a name.
    Box(
      // Said above, and done by the action there.
      Modifier.clearAndSetSemantics { if (mayName) testTag = "person-name:${person.ref.id}" }.fillMaxWidth().heightIn(min = 48.dp)
        .then(if (mayName) Modifier.clip(RoundedCornerShape(16.dp)).clickable { onName(person.ref) } else Modifier),
      Alignment.TopCenter,
    ) {
      val colors = MaterialTheme.colorScheme
      Text(
        text, Modifier.padding(top = 7.dp, bottom = 4.dp),
        color = when {
          person.hasName -> colors.onSurface
          mayName -> colors.primary
          else -> colors.onSurfaceVariant
        },
        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/** What somebody is called where they have to be called something. */
@Composable
internal fun nameOf(person: Person): String = when {
  person.hasName -> person.name
  person.isPet -> tr(S.pet)
  else -> tr(S.cmdk_unnamed_person)
}

@Composable
private fun Skeleton() {
  val color = MaterialTheme.colorScheme.surfaceContainerHigh
  LazyVerticalGrid(
    GridCells.Adaptive(cell()), Modifier.fillMaxSize().testTag("people-loading").clearAndSetSemantics { },
    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp), userScrollEnabled = false,
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
  ) {
    items(24) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(FACE).background(color, CircleShape))
        Spacer(Modifier.height(48.dp))
      }
    }
  }
}

@Composable
private fun FilterButton(selected: PeopleFilter, onChoose: (PeopleFilter) -> Unit) {
  val words = mapOf(PeopleFilter.All to tr(S.all), PeopleFilter.People to tr(S.people), PeopleFilter.Pets to tr(S.pets))
  ChoiceButton(
    PeopleIcons.Filter, tr(S.filter_people_by), "people-filter", selected, PeopleFilter.entries, words::getValue, isChanged = selected != PeopleFilter.All, onChoose,
  )
}

@Composable
private fun SortButton(selected: PeopleSort, onChoose: (PeopleSort) -> Unit) {
  val words = mapOf(PeopleSort.PhotoCount to tr(S.sort_people_most_photos), PeopleSort.Name to tr(S.name))
  ChoiceButton(PeopleIcons.Sort, tr(S.sort_people_by), "people-sort", selected, PeopleSort.entries, words::getValue, isChanged = false, onChoose)
}

@Composable
private fun <T : Enum<T>> ChoiceButton(
  icon: ImageVector, label: String, tag: String, selected: T, all: List<T>, words: (T) -> String, isChanged: Boolean, onChoose: (T) -> Unit,
) {
  var isOpen by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  Box {
    val now = words(selected)
    IconButton({ isOpen = true }, Modifier.testTag(tag).semantics { stateDescription = now }) {
      Icon(icon, label, tint = if (isChanged) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    DropdownMenu(isOpen, { isOpen = false }) {
      for (one in all) DropdownMenuItem(
        { Text(words(one)) },
        {
          isOpen = false
          if (one != selected) {
            haptics.play(Haptic.Tick)
            onChoose(one)
          }
        },
        Modifier.testTag("$tag:${one.name}").semantics {
          this.selected = one == selected
          role = Role.RadioButton
        },
        leadingIcon = { if (one == selected) Icon(Icons.Check, null) else Spacer(Modifier.size(24.dp)) },
      )
    }
  }
}

/** Larger words need more room, or "Add a name" ends in dots. */
@Composable
private fun cell() = 104.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

private val FACE = 92.dp

internal fun key(ref: PersonRef) = "${ref.id} ${ref.space ?: ""}"
