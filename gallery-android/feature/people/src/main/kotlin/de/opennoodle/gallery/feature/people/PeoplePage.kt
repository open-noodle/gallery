package de.opennoodle.gallery.feature.people

import androidx.compose.foundation.layout.ColumnScope
import de.opennoodle.gallery.core.api.Age
import de.opennoodle.gallery.core.api.ageAt
import de.opennoodle.gallery.ui.design.components.CardSizeChoice
import de.opennoodle.gallery.ui.design.components.aboveDock
import de.opennoodle.gallery.ui.design.components.pinchesCards
import java.time.LocalDate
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.api.PeopleList
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.largePageTop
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
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.peopleMatching
import de.opennoodle.gallery.ui.design.components.KeepsPlaceWhileSearched
import de.opennoodle.gallery.ui.design.components.dockedListRoom
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Everybody, or the people of one space. */
@Composable
fun PeoplePage(
  model: PeopleModel, faces: FacePictures, onOpen: (PersonRef) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
  search: ListSearch? = null, groups: PeopleGroupsModel? = null,
) {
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
        override fun density(to: CardDensity) = model.density(to)
      }
    },
    ofSpace = model.space != null, modifier,
    searched = search?.open?.collectAsStateWithLifecycle()?.value?.takeIf { it.list == SearchedList.People(model.space?.toString()) }?.query?.text,
    everybody = if (groups != null && state.query.filter != PeopleFilter.All) model.everybody else null,
    groups = groups,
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

  /** Pinched, or chosen in the sort sheet. */
  fun density(to: CardDensity) {}
}

@Composable
/**
 * [searched]: what the list's search holds while it is open, else null. Its field is the dock's Search, at
 * the bottom; while it is open the page has the filter row of people and pets, where the server tells them apart.
 */
fun PeopleScreen(
  state: PeopleState, faces: FacePictures, actions: PeopleActions, ofSpace: Boolean, modifier: Modifier = Modifier, searched: String? = null,
  everybody: Flow<PeopleList>? = null, groups: PeopleGroupsModel? = null,
) {
  var naming by rememberSaveable(stateSaver = PersonRefSaver) { mutableStateOf<PersonRef?>(null) }
  var creating by rememberSaveable { mutableStateOf(false) }
  val global = groups.takeUnless { ofSpace }
  val online = state.rules.isOnline
  LaunchedEffect(global, online) { if (online) global?.refresh() }
  val canAdd = online && global?.readError == null && global?.items?.let { it.size < PeopleGroup.LIMIT } == true
  val scope = rememberCoroutineScope()
  val grid = rememberLazyGridState()
  KeepsPlaceWhileSearched(searched != null, grid)
  val bar = dockedListRoom(searched != null)
  LargePage(
    tr(S.people), actions::back, modifier,
    actions = {
      if (state.isStale || state.list.isMissing) OfflineMark()
      if (online && global?.readError != null) {
        RoundButton(Icons.RestartAlt, tr(S.retry), "people-group-retry") { scope.launch { global.refresh() } }
      }
      if (canAdd) RoundButton(Icons.Add, tr(S.people_collection_create), "people-group-add") { creating = true }
      if (state.canFilter) FilterButton(state.query.filter, actions::filter)
      SortButton(state.query.sort, actions::sort) { CardSizeChoice(state.density, actions::density) }
    },
  ) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
      val top = largePageTop()
      if (searched != null && state.canFilter) {
        Spacer(Modifier.height(top))
        FilterRow(state.query.filter, actions::filter)
      }
      People(state, searched, faces, grid, actions, ofSpace, if (searched != null && state.canFilter) 8.dp else top, bar, global) { naming = it }
    }
  }
  naming?.let { ref ->
    val person = state.list.people.firstOrNull { it.ref == ref }
    NameDialog(person?.name.orEmpty(), { actions.name(ref, it) }) { naming = null }
  }
  if (creating && global != null && global.items != null) {
    val list = everybody?.collectAsStateWithLifecycle(initialValue = PeopleList())?.value ?: state.list
    CreatePeopleGroup(global, list, faces, online, actions::retry) { creating = false }
  }
}

/** People, pets or both, while the list is searched, as the Albums list's row looks; kept after the search. */
@Composable
private fun FilterRow(selected: PeopleFilter, onChoose: (PeopleFilter) -> Unit) {
  val haptics = LocalHaptics.current
  val words = mapOf(PeopleFilter.All to tr(S.all), PeopleFilter.People to tr(S.people), PeopleFilter.Pets to tr(S.pets))
  SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("people-filter-row")) {
    PeopleFilter.entries.forEachIndexed { i, one ->
      SegmentedButton(
        one == selected,
        {
          if (one != selected) haptics.play(Haptic.Tick)
          onChoose(one)
        },
        SegmentedButtonDefaults.itemShape(i, PeopleFilter.entries.size), Modifier.heightIn(min = 48.dp).testTag("people-filter-row:${one.name}"), icon = {},
      ) { Text(words.getValue(one), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
  }
}

@Composable
private fun People(
  state: PeopleState, searched: String?, faces: FacePictures, grid: LazyGridState, actions: PeopleActions, ofSpace: Boolean, top: Dp, bar: Dp,
  groups: PeopleGroupsModel?, onName: (PersonRef) -> Unit,
) {
  val room = Modifier.padding(top = top)
  val list = state.list
  val search = searched.orEmpty()
  // In the page's own order: matching never re-sorts it.
  val found = remember(list.people, search) { peopleMatching(list.people, search) }
  val showGroups = searched == null && !groups?.items.isNullOrEmpty()
  when {
    list.isMissing && !showGroups -> Note(
      Icons.Person, tr(S.spaces_error_loading_people),
      room, text = if (isAway(list.error)) tr(S.people_need_server) else null, tag = "people-missing", onRetry = actions::retry,
    )
    list.origin == PeopleOrigin.Nowhere && !showGroups -> Skeleton(top)
    list.people.isEmpty() && !showGroups -> when {
      ofSpace && state.query.filter != PeopleFilter.Pets -> Note(Icons.Person, tr(S.spaces_no_people), room, text = tr(S.spaces_no_people_description), tag = "people-empty")
      state.query.filter == PeopleFilter.Pets -> Note(Icons.Pets, tr(S.search_no_pets), room, tag = "people-empty")
      else -> Note(Icons.Person, tr(S.search_no_people), room, tag = "people-empty")
    }
    found.isEmpty() && !showGroups -> Note(Icons.Search, tr(S.search_no_people_named, "name" to search.trim()), room.aboveDock(bar), tag = "people-none")
    else -> {
      val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom).asPaddingValues()
      val density = state.density
      LazyVerticalGrid(
        GridCells.Adaptive(cell(density)), Modifier.fillMaxSize().testTag("people").pinchesCards(density, actions::density, grid) { it != "stale" }, grid,
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = top, bottom = 24.dp + bottom.calculateBottomPadding() + bar),
        horizontalArrangement = Arrangement.spacedBy(if (density == CardDensity.Large) 12.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (density == CardDensity.Small) 12.dp else 18.dp),
      ) {
        if (state.isStale) item("stale", { GridItemSpan(maxLineSpan) }) { Stale(state) }
        if (showGroups) {
          item("groups", { GridItemSpan(maxLineSpan) }) { PeopleGroupShelf(groups, state) }
          item("people-heading", { GridItemSpan(maxLineSpan) }) { PeopleHeading(tr(S.people)) }
          if (list.isMissing) item("missing", { GridItemSpan(maxLineSpan) }) {
            Note(Icons.Person, tr(S.spaces_error_loading_people), tag = "people-missing", onRetry = actions::retry)
          } else if (list.people.isEmpty() && list.origin != PeopleOrigin.Nowhere) item("empty", { GridItemSpan(maxLineSpan) }) {
            Note(Icons.Person, tr(if (state.query.filter == PeopleFilter.Pets) S.search_no_pets else S.search_no_people), tag = "people-empty")
          }
        }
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
    // A space's synced people are that space's own.
    state.list.origin == PeopleOrigin.Device && state.rules.space != null -> tr(S.offline)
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
    ) { Face(person, face(state.density), faces, isOnline = state.rules.isOnline) }
    val text = if (person.hasName) person.name else if (access == CollectionAccess.Hidden) "" else naming
    // The minimum height keeps the rows even where nobody has a name.
    Box(
      // Said above, and done by the action there.
      Modifier.clearAndSetSemantics { if (mayName) testTag = "person-name:${person.ref.id}" }.fillMaxWidth().heightIn(min = 48.dp)
        .then(if (mayName) Modifier.clip(MaterialTheme.shapes.medium).clickable { onName(person.ref) } else Modifier),
      Alignment.TopCenter,
    ) {
      val colors = MaterialTheme.colorScheme
      val small = state.density == CardDensity.Small
      val large = state.density == CardDensity.Large
      Text(
        text, Modifier.padding(top = if (small) 4.dp else 7.dp, bottom = 4.dp),
        color = when {
          person.hasName -> colors.onSurface
          mayName -> colors.primary
          else -> colors.onSurfaceVariant
        },
        style = when {
          small -> MaterialTheme.typography.labelMedium
          large -> MaterialTheme.typography.titleMedium
          else -> MaterialTheme.typography.bodyMedium
        },
        fontWeight = if (large) FontWeight.SemiBold else FontWeight.Medium, textAlign = TextAlign.Center, maxLines = if (small) 1 else 2, overflow = TextOverflow.Ellipsis,
      )
    }
    // Fewer to a row: what the list already knows of them, never a question to the server.
    if (state.density == CardDensity.Large) for (fact in facts(person)) {
      Text(
        fact, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

/** How many photos, and how old they are: of the largest size. */
@Composable
private fun facts(person: Person): List<String> {
  val age = person.birthDate?.let { ageAt(it, LocalDate.now()) }?.let { age ->
    when (age) {
      is Age.Months -> tr(S.person_age_months, "months" to age.months)
      is Age.YearAndMonths -> tr(S.person_age_year_months, "months" to age.months)
      is Age.Years -> tr(S.person_age_years, "years" to age.years)
    }
  }
  return listOfNotNull(person.photos?.let { tr(S.items_count, "count" to it) }, age)
}

/** What somebody is called where they have to be called something. */
@Composable
internal fun nameOf(person: Person): String = when {
  person.hasName -> person.name
  person.isPet -> tr(S.pet)
  else -> tr(S.cmdk_unnamed_person)
}

@Composable
private fun Skeleton(top: Dp) {
  val color = MaterialTheme.colorScheme.surfaceContainerHigh
  LazyVerticalGrid(
    GridCells.Adaptive(cell(CardDensity.Medium)), Modifier.fillMaxSize().testTag("people-loading").clearAndSetSemantics { },
    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = top), userScrollEnabled = false,
    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
  ) {
    items(24) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(face(CardDensity.Medium)).background(color, CircleShape))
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
private fun SortButton(selected: PeopleSort, onChoose: (PeopleSort) -> Unit, more: @Composable ColumnScope.() -> Unit) {
  val words = mapOf(PeopleSort.PhotoCount to tr(S.sort_people_most_photos), PeopleSort.Name to tr(S.name))
  ChoiceButton(PeopleIcons.Sort, tr(S.sort_people_by), "people-sort", selected, PeopleSort.entries, words::getValue, isChanged = false, onChoose, more)
}

/** A sort or filter: a round button that says what is chosen, and a sheet to choose another. */
@Composable
private fun <T : Enum<T>> ChoiceButton(
  icon: ImageVector, label: String, tag: String, selected: T, all: List<T>, words: (T) -> String, isChanged: Boolean, onChoose: (T) -> Unit,
  more: (@Composable ColumnScope.() -> Unit)? = null,
) {
  var isOpen by rememberSaveable { mutableStateOf(false) }
  val haptics = LocalHaptics.current
  val now = words(selected)
  RoundButton(
    icon, label, tag, Modifier.semantics { stateDescription = now }, tint = if (isChanged) MaterialTheme.colorScheme.primary else Color.Unspecified,
  ) { isOpen = true }
  if (isOpen) ChoiceSheet(
    label, all, words,
    { one ->
      isOpen = false
      if (one != selected) {
        haptics.play(Haptic.Tick)
        onChoose(one)
      }
    },
    { isOpen = false }, selected = selected, tag = { "$tag:${it.name}" }, more = more,
  )
}

/** Larger words need more room, or "Add a name" ends in dots. A face and some room around it. */
@Composable
private fun cell(density: CardDensity) = when (density) {
  CardDensity.Large -> 144.dp
  CardDensity.Medium -> 104.dp
  CardDensity.Small -> 76.dp
} * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

/** The circle of the size the page is pinched to. */
private fun face(density: CardDensity) = when (density) {
  CardDensity.Large -> 128.dp
  CardDensity.Medium -> 92.dp
  CardDensity.Small -> 60.dp
}

internal fun key(ref: PersonRef) = "${ref.id} ${ref.space ?: ""}"
