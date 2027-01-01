package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.PersonFace
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.QuickRange
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchWidget
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.TextFilters
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.FacePicture
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.PullUpSheet
import de.opennoodle.gallery.ui.design.components.PullUpSheetState
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.SheetSearchField
import de.opennoodle.gallery.ui.design.components.SheetStop
import de.opennoodle.gallery.ui.design.components.Skeleton
import de.opennoodle.gallery.ui.design.components.SkeletonRows
import de.opennoodle.gallery.ui.design.components.rememberPullUpSheetState
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** The faces of people, as the app draws them: [PersonFace] at a side in pixels. Null: a face without its picture. */
val LocalSearchFaces = staticCompositionLocalOf<(PersonFace, Int) -> FacePicture?> { { _, _ -> null } }

/**
 * The profile ids of the people the app knows, the most recently updated first, for People's Recent row. It is
 * read only while the People picker is open.
 */
val LocalRecentPeople = staticCompositionLocalOf<@Composable () -> List<String>> { { emptyList() } }

/** How the pickers match what is typed in them: the fuzzy matcher typing uses. */
val LocalPickerMatcher = staticCompositionLocalOf<PickerMatcher> { FuzzyMatcher }

/** What a picker draws from. */
private class PickerContext(val model: SearchModel, val widget: SearchWidget, val state: SearchState, val options: Options, val words: Words, val typed: String, val sheet: PullUpSheetState, val matcher: PickerMatcher) {
  val chosen: Set<String> get() = widget.selected(state.filters)

  fun select(option: WidgetOption) = model.select(widget.id, option)
}

/**
 * A widget's picker in a [PullUpSheet]: its name and the total, Clear while the filter is set, a search field for
 * lists that grow with the library. What is chosen applies at once; the photos above stay live. Nothing here asks the server: the
 * lists are the options loaded.
 */
@Composable
fun SearchPicker(
  model: SearchModel, widget: SearchWidgetId, onClose: () -> Unit, modifier: Modifier = Modifier,
  /** It starts to close. */
  onLeave: () -> Unit = {},
) {
  val words = Words(LocalStrings.current)
  val state by model.state.collectAsStateWithLifecycle()
  val options by model.options.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val answer by model.answer.collectAsStateWithLifecycle()
  val sheet = rememberPullUpSheetState()
  val haptics = LocalHaptics.current
  val matcher = LocalPickerMatcher.current
  val states by model.widgetStates.collectAsStateWithLifecycle()
  val descriptor = states[widget]?.descriptor ?: widget.descriptor
  var typed by rememberSaveable(widget) { mutableStateOf("") }
  val prompt = PROMPTS[widget]
  val hasSearch = descriptor.searchable && widget != SearchWidgetId.Text
  val c = PickerContext(model, descriptor, state, options, words, typed, sheet, matcher)
  PullUpSheet(
    words.key(descriptor.name), onClose, modifier, sheet,
    subtitle = words.count(answer == Answer.Searching, total, model.scope, state, null, failed = answer == Answer.Failed), tag = "picker-${widget.wire}",
    onLeave = onLeave,
    actions = {
      if (descriptor.isActive(state.filters)) {
        QuietButton(words.clear, "picker-clear") {
          haptics.play(Haptic.ToggleOff)
          model.clear(widget)
        }
      }
      when (widget) {
        SearchWidgetId.People -> SortMenu(model, people = true)
        SearchWidgetId.Places -> SortMenu(model, people = false)
        else -> Unit
      }
    },
    pinned = if (hasSearch) ({ SheetSearchField(typed, { typed = it }, tr(prompt ?: S.search), sheet, tag = "picker-search") }) else null,
  ) {
    when (widget) {
      SearchWidgetId.People -> PeoplePicker(c)
      SearchWidgetId.When -> WhenPicker(c)
      SearchWidgetId.Places -> PlacesPicker(c)
      SearchWidgetId.Text -> TextPicker(c)
      else -> GenericPicker(c, hint = if (widget == SearchWidgetId.Tags) (if (state.isQueryMode) S.search_mode_tags_all_hint else S.search_mode_tags_any_hint) else null)
    }
  }
}

private val PROMPTS: Map<SearchWidgetId, StringKey> by lazy {
  mapOf(SearchWidgetId.People to S.filter_search_people, SearchWidgetId.Places to S.filter_sheet_picker_search_places_hint, SearchWidgetId.Tags to S.filter_sheet_picker_search_tags_hint)
}

/** By count (the server's order) or by name, kept in the settings. */
@Composable
private fun SortMenu(model: SearchModel, people: Boolean) {
  val prefs by model.prefs.collectAsStateWithLifecycle()
  var open by remember { mutableStateOf(false) }
  val byName = if (people) prefs.peopleByName else prefs.placesByName
  val title = tr(if (people) S.sort_people_by else S.search_sort_title)
  Box {
    RoundButton(Icons.Sort, title, if (people) "people-sort" else "places-sort") { open = true }
    DropdownMenu(open, { open = false }, Modifier.testTag("picker-sort-menu")) {
      for ((name, label) in listOf(false to tr(if (people) S.search_mode_people_most_photographed else S.sort_photo_count), true to tr(S.search_mode_people_sort_name))) {
        DropdownMenuItem(
          { Text(label) },
          {
            open = false
            model.prefs { if (people) it.copy(peopleByName = name) else it.copy(placesByName = name) }
          },
          Modifier.testTag("sort-${if (name) "name" else "count"}"), leadingIcon = { RadioButton(byName == name, null) },
        )
      }
    }
  }
}

// ---- Rows

/**
 * A value of a list: its name, its count, ✓ when chosen. Greyed and not tappable where it would leave nothing.
 * [more] stands before the count's ✓: the months of a year, the cities of a country.
 */
@Composable
private fun ValueRow(name: String, count: Int?, chosen: Boolean, words: Words, tag: String, indent: Dp = 0.dp, more: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
  val empty = isEmptyChoice(count, chosen)
  ActionRow(
    null, name, tag,
    Modifier.padding(start = indent).alpha(if (empty) GREYED / DISABLED else 1f).semantics { selected = chosen }, enabled = !empty,
    trailing = {
      Text(words.number(count), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"))
      more?.invoke()
      Box(Modifier.padding(start = 8.dp).size(24.dp)) { if (chosen) Icon(Icons.Check, null, tint = MaterialTheme.colorScheme.primary) }
    },
    onClick = onClick,
  )
}

/** What `ActionRow` draws a disabled row at, which [GREYED] goes below. */
private const val DISABLED = .5f

/** "months" or "cities" with its caret: opens what is under a row. */
@Composable
private fun Opener(text: String, open: Boolean, tag: String, onClick: () -> Unit) {
  Row(
    Modifier.padding(start = 4.dp).heightIn(min = 40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(start = 4.dp)
      .semantics { stateDescription = if (open) "▾" else "▸" }.testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
    Icon(if (open) Icons.ArrowDropUp else Icons.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** A list's own loading or failing; null: it is there. */
@Composable
private fun shows(options: Options, dimension: SearchDimension, model: SearchModel, words: Words, skeleton: @Composable () -> Unit): Boolean {
  when {
    options.hasFailed(dimension) -> Column(Modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(12.dp)) {
      Notice(words.optionsFailed)
      SecondButton(words.retry, model::retry, Modifier.testTag("picker-retry"), fill = false)
    }
    options.isPending(dimension) || !options.facetsSupported && dimension != SearchDimension.Ratings && dimension != SearchDimension.MediaTypes -> skeleton()
    else -> return false
  }
  return true
}

@Composable
private fun NothingFound(typed: String, words: Words) = EmptyState(Icons.SearchOff, words.noResults, "“$typed”", Modifier.testTag("picker-nothing"))

private val SIDES = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp)

// ---- Generic

private fun dimensionOf(widget: SearchWidgetId): SearchDimension? = when (widget) {
  SearchWidgetId.Tags -> SearchDimension.Tags
  SearchWidgetId.Camera -> SearchDimension.Cameras
  SearchWidgetId.Rating -> SearchDimension.Ratings
  SearchWidgetId.MediaType -> SearchDimension.MediaTypes
  else -> null
}

/** Every other widget: its options with counts, a tree while nothing is typed, the best matches while something is. */
@Composable
private fun GenericPicker(c: PickerContext, hint: StringKey?) {
  val all = c.widget.options(c.options)
  val dimension = dimensionOf(c.widget.id)
  if (all == null) {
    if (dimension == null || !shows(c.options, dimension, c.model, c.words) { SkeletonRows(40.dp, Modifier.padding(horizontal = 10.dp)) }) SkeletonRows(40.dp, Modifier.padding(horizontal = 10.dp))
    return
  }
  val tree = c.matcher.words(c.typed).isEmpty()
  val rows = genericRows(all, c.typed, c.widget.searchable, { c.words.text(it.label) }, c.matcher)
  if (rows.isEmpty() && !tree) return NothingFound(c.typed, c.words)
  val chosen = c.chosen
  LazyColumn(Modifier.testTag("picker-list"), contentPadding = SIDES) {
    item(key = "group") {
      Group {
        for (option in rows) {
          val name = c.words.text(option.label)
          ValueRow(name, option.count, option.id in chosen, c.words, "option-$name", indent = if (option.parent != null && tree) 22.dp else 0.dp) {
            c.select(option)
          }
        }
      }
    }
    if (hint != null && chosen.isNotEmpty()) item(key = "hint") { Hint(tr(hint)) }
  }
}

@Composable
private fun Hint(text: String) = Text(text, Modifier.padding(start = 6.dp, top = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)

// ---- People

/** Faces in four columns: the page's person first, the chosen, a Recent row, the others; All, People and Pets where it tells. */
@Composable
private fun PeoplePicker(c: PickerContext) {
  val prefs by c.model.prefs.collectAsStateWithLifecycle()
  val recentIds = LocalRecentPeople.current()
  val people = c.options.people
  val list = PeopleChoices(people, c.state.filters, c.model.scope.fixedPerson(), recentIds, prefs.peopleByName, prefs.peopleType, c.typed, c.matcher)
  val counts = people.orEmpty().associate { it.filterId to it.count }
  if (people == null && shows(c.options, SearchDimension.People, c.model, c.words) { FaceSkeletons() }) return
  if (list.chosen.isEmpty() && list.matches.isEmpty() && c.matcher.words(c.typed).isNotEmpty()) return NothingFound(c.typed, c.words)
  LazyVerticalGrid(
    GridCells.Fixed(4), Modifier.testTag("picker-list"), contentPadding = SIDES, verticalArrangement = Arrangement.spacedBy(16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    if (list.showsType) full("type") { PeopleType(c, prefs.peopleType) }
    if (list.recent.isNotEmpty()) full("recent") { RecentRow(c, list.recent) }
    if (list.chosen.size >= 2) full("hint") { Hint(tr(S.search_mode_people_selected_hint)) }
    items(list.chosen, key = { "chosen:${it.filterId}" }) { pick ->
      val fixed = pick.filterId == list.fixed?.filterId
      PersonCell(c, PersonOption(pick.filterId, pick.name, counts[pick.filterId], profileId = pick.profileId, profileType = pick.profileType, profileSpaceId = pick.profileSpaceId), chosen = true, fixed = fixed)
    }
    items(list.matches, key = { it.filterId }) { PersonCell(c, it, chosen = false, fixed = false) }
  }
}

private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }

@Composable
private fun FaceSkeletons() {
  LazyVerticalGrid(GridCells.Fixed(4), Modifier.testTag("skeleton"), contentPadding = SIDES, verticalArrangement = Arrangement.spacedBy(16.dp), userScrollEnabled = false) {
    items(8) { Box(Modifier.height(104.dp), Alignment.TopCenter) { Skeleton(Modifier.size(64.dp), CircleShape) } }
  }
}

/** All, People, Pets (equal segments with a ✓), kept in the settings. */
@Composable
private fun PeopleType(c: PickerContext, type: PeopleFilter) {
  SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("people-type")) {
    PeopleFilter.entries.forEachIndexed { i, t ->
      SegmentedButton(type == t, { c.model.prefs { it.copy(peopleType = t) } }, SegmentedButtonDefaults.itemShape(i, PeopleFilter.entries.size), Modifier.testTag("people-type-${t.name}")) {
        Text(
          when (t) {
            PeopleFilter.All -> c.words.all
            PeopleFilter.People -> c.words.people
            PeopleFilter.Pets -> c.words.pets
          },
          maxLines = 1,
        )
      }
    }
  }
}

/** The seven most recently updated people the filters leave, in a row of their own. */
@Composable
private fun RecentRow(c: PickerContext, recent: List<PersonOption>) {
  Column(Modifier.testTag("people-recent")) {
    Text(c.words.recent, Modifier.padding(start = 6.dp, bottom = 8.dp).semantics { heading() }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      items(recent, key = { "recent:${it.filterId}" }) { Box(Modifier.width(72.dp)) { PersonCell(c, it, chosen = false, fixed = false) } }
    }
  }
}

/** A face, its name and count. Chosen: a gap, a `primary` ring and a tick. The page's own person cannot be tapped. */
@Composable
private fun PersonCell(c: PickerContext, person: PersonOption, chosen: Boolean, fixed: Boolean) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val empty = isEmptyChoice(person.count, chosen)
  val name = c.words.person(person.name)
  val face = person.profileId?.let { PersonFace(it, person.profileType, person.profileSpaceId) }
  Column(
    Modifier.fillMaxWidth()
      .clickable(enabled = !fixed && !empty, role = Role.Checkbox) {
        haptics.play(if (chosen) Haptic.ToggleOff else Haptic.ToggleOn)
        c.select(WidgetOption(person.filterId, WidgetText.Verbatim(person.name), person.count, face))
      }
      .alpha(if (empty) GREYED else 1f)
      .semantics(mergeDescendants = true) {
        contentDescription = listOf(name, c.words.number(person.count)).filter { it.isNotEmpty() }.joinToString(", ")
        selected = chosen
        if (fixed) stateDescription = c.words.fixedPerson
      }
      .testTag("person-${person.name}"),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
  ) {
    // The face stays 64; a chosen one gets a 3 dp gap and a 3 dp ring around it, over the cell's edges.
    Box(Modifier.size(64.dp).wrapContentSize(unbounded = true), Alignment.Center) {
      val ring = if (chosen) Modifier.border(3.dp, colors.primary, CircleShape).padding(6.dp) else Modifier.padding(6.dp)
      Box(Modifier.requiredSize(76.dp)) { FaceOf(face, 64.dp, ring, person.name, person.isPet == true) }
      if (chosen) {
        Box(
          Modifier.align(Alignment.BottomEnd).offset(x = 8.dp, y = 4.dp).size(24.dp).border(2.dp, colors.surfaceContainerLow, CircleShape).padding(2.dp).clip(CircleShape).background(colors.primary),
          Alignment.Center,
        ) { Icon(Icons.Check, null, Modifier.size(14.dp), tint = colors.onPrimary) }
      }
    }
    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    Text(c.words.number(person.count), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
  }
}

// ---- When

/**
 * Today, This week, This month, This year; the years with counts, each opening its months; a range of one's own, at the full stop.
 * One period at a time; the chosen one cleared by a tap.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhenPicker(c: PickerContext) {
  val haptics = LocalHaptics.current
  val date = c.state.filters.date
  var open by rememberSaveable { mutableStateOf(WhenChoices.initiallyOpen(date)) }
  var custom by rememberSaveable { mutableStateOf(date is DateFilter.Custom) }
  val choices = WhenChoices(c.options.months)
  fun set(tapped: DateFilter) {
    val next = WhenChoices.toggled(tapped, date)
    haptics.play(if (next == null) Haptic.ToggleOff else Haptic.ToggleOn)
    c.model.update { it.date(next) }
  }
  LazyColumn(Modifier.testTag("picker-list"), contentPadding = SIDES, verticalArrangement = Arrangement.spacedBy(16.dp)) {
    item(key = "ranges") {
      WordSegments(QuickRange.entries.map(c.words::quick), QuickRange.entries.indexOfFirst { date == DateFilter.Quick(it) }, Modifier.testTag("when-ranges"), { "range-${QuickRange.entries[it].name}" }) {
        set(DateFilter.Quick(QuickRange.entries[it]))
      }
    }
    item(key = "years") {
      if (choices.isLoading) {
        if (!shows(c.options, SearchDimension.Time, c.model, c.words) { SkeletonRows(40.dp, Modifier.padding(horizontal = 10.dp)) }) SkeletonRows(40.dp)
      } else {
        Group(Modifier.testTag("when-years")) {
          for (year in choices.years) {
            ValueRow(
              "${year.year}", year.count, date == DateFilter.Year(year.year), c.words, "year-${year.year}",
              more = { Opener(tr(S.search_mode_when_months), open == year.year, "months-${year.year}") { open = if (open == year.year) null else year.year } },
            ) { set(DateFilter.Year(year.year)) }
            if (open == year.year) MonthsGrid(c, year, date) { set(it) }
          }
        }
      }
    }
    item(key = "range") {
      Group {
        ActionRow(Icons.CalendarToday, tr(S.date_range), "when-custom", sub = (date as? DateFilter.Custom)?.let(c.words::date), selected = null) {
          custom = !custom
          if (custom) c.sheet.stop = SheetStop.Full
        }
      }
    }
    if (custom && c.sheet.stop == SheetStop.Full) item(key = "picker") { Range(c, date as? DateFilter.Custom) }
  }
}

/**
 * When's quick ranges: 40 high, an `outline` frame with 20 corners, each segment as wide as its words and what is
 * left shared out, the chosen on `secondaryContainer`, no ✓. Words too wide for one line go on two.
 */
@Composable
private fun WordSegments(labels: List<String>, chosen: Int, modifier: Modifier, tag: (Int) -> String, onPick: (Int) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val style = MaterialTheme.typography.labelLarge
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  BoxWithConstraints(modifier.fillMaxWidth()) {
    val pad = with(density) { 16.dp.roundToPx() }
    val wants = labels.map { measurer.measure(it, style, maxLines = 1).size.width + pad }
    val room = constraints.maxWidth
    // Where the words do not fit on one line, as at large text, two lines of two.
    val perLine = if (wants.sum() <= room) labels.size else (labels.size + 1) / 2
    val lines = labels.indices.chunked(perLine)
    Column(Modifier.fillMaxWidth().clip(CircleShape.takeIf { lines.size == 1 } ?: MaterialTheme.shapes.large).border(1.dp, colors.outline, CircleShape.takeIf { lines.size == 1 } ?: MaterialTheme.shapes.large)) {
      lines.forEachIndexed { row, line ->
        val lineWants = line.map { wants[it] }
        val spare = (room - lineWants.sum()).coerceAtLeast(0)
        Row(
          Modifier.fillMaxWidth().height(40.dp)
            .then(if (row > 0) Modifier.drawBehind { drawLine(colors.outline, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) } else Modifier),
        ) {
          line.forEachIndexed { k, i ->
            Box(
              Modifier.weight((lineWants[k] + spare / line.size).toFloat()).fillMaxHeight()
                .background(if (i == chosen) colors.secondaryContainer else colors.secondaryContainer.copy(alpha = 0f))
                .then(if (k > 0) Modifier.drawBehind { drawLine(colors.outline, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) } else Modifier)
                .selectable(i == chosen, role = Role.RadioButton) { onPick(i) }.padding(horizontal = 8.dp).testTag(tag(i)),
              Alignment.Center,
            ) {
              Text(labels[i], color = if (i == chosen) colors.onSecondaryContainer else colors.onSurface, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
        }
      }
    }
  }
}

/** Twelve months, 4 × 3: those without photos greyed, the chosen one filled. */
@Composable
private fun MonthsGrid(c: PickerContext, year: WhenChoices.Year, date: DateFilter?, onPick: (DateFilter) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp).testTag("months-grid-${year.year}"), Arrangement.spacedBy(8.dp)) {
    for (row in 0 until 3) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      for (k in 1..4) {
        val month = row * 4 + k
        val count = year.counts[month] ?: 0
        val chosen = date == DateFilter.Month(year.year, month)
        val empty = count == 0 && !chosen
        Column(
          Modifier.weight(1f).clip(MaterialTheme.shapes.small).background(if (chosen) colors.primary else colors.surfaceContainerHighest)
            .clickable(enabled = !empty, role = Role.Button) { onPick(DateFilter.Month(year.year, month)) }.alpha(if (empty) GREYED else 1f)
            .padding(vertical = 8.dp).semantics(mergeDescendants = true) { selected = chosen }.testTag("month-${year.year}-$month"),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          val ink = if (chosen) colors.onPrimary else colors.onSurface
          Text(c.words.monthName(month), color = ink, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
          Text(if (count > 0) c.words.number(count) else "–", color = if (chosen) colors.onPrimary else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"))
        }
      }
    }
  }
}

/** Material's range picker, inline at the full stop: the design language keeps dialogs for confirming. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Range(c: PickerContext, custom: DateFilter.Custom?) {
  fun millis(day: Long?) = day?.let { LocalDate.ofEpochDay(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
  fun day(millis: Long?) = millis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() }
  val picker = rememberDateRangePickerState(millis(custom?.from), millis(custom?.to))
  val model by rememberUpdatedState(c.model)
  LaunchedEffect(picker) {
    snapshotFlow { picker.selectedStartDateMillis to picker.selectedEndDateMillis }.collect { (start, end) ->
      val from = day(start)
      val to = day(end)
      if (from == null && to == null) return@collect
      model.update { s ->
        val now = s.filters.date as? DateFilter.Custom
        if (now?.from == from && now?.to == to) s else s.date(WhenChoices.custom(WhenChoices.custom(null, from = from), to = to))
      }
    }
  }
  DateRangePicker(picker, Modifier.fillMaxWidth().height(480.dp).testTag("when-range-picker"), title = null, headline = null, showModeToggle = false)
}

// ---- Places

/** Countries with counts, each opening its cities (indented); what is typed opens a country at the cities it matches. */
@Composable
private fun PlacesPicker(c: PickerContext) {
  val prefs by c.model.prefs.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  val place = c.state.filters.place
  var opened by remember { mutableStateOf(PlacesChoices.initiallyOpen(place)) }
  val choices = PlacesChoices(c.options.countries, place, opened, prefs.placesByName, c.typed, c.matcher)
  if (choices.isLoading && shows(c.options, SearchDimension.Places, c.model, c.words) { SkeletonRows(40.dp, Modifier.padding(horizontal = 10.dp)) }) return
  if (choices.rows.isEmpty() && c.matcher.words(c.typed).isNotEmpty()) return NothingFound(c.typed, c.words)
  fun set(tapped: PlacePick) {
    val next = PlacesChoices.toggled(tapped, place)
    haptics.play(if (next == null) Haptic.ToggleOff else Haptic.ToggleOn)
    c.model.update { it.place(next) }
  }
  LazyColumn(Modifier.testTag("picker-list"), contentPadding = SIDES) {
    item(key = "group") {
      Group {
        for (row in choices.rows) {
          val country = row.country.country
          ValueRow(
            country, row.country.count, row.isSelected, c.words, "place-$country",
            more = if (!row.canOpen) null else ({ Opener(tr(S.search_mode_place_cities), row.isOpen, "cities-$country") { opened = if (country in opened) opened - country else opened + country } }),
          ) { set(PlacePick(country)) }
          if (row.isOpen) for (city in row.cities) {
            ValueRow(city.city, city.count, place?.country == country && place.city == city.city, c.words, "place-${city.city}", indent = 22.dp) {
              set(PlacePick(country, city = city.city))
            }
          }
        }
      }
    }
  }
}

// ---- Text

/**
 * Three texts that may all be set: in the photo, the file name, the description. A text search drops the last two, so they are
 * disabled during one. Applied on the keyboard's action and when the picker closes; blank is none.
 */
@Composable
private fun TextPicker(c: PickerContext) {
  val text = c.state.filters.text
  // What the model holds now, as Clear leaves it: the fields follow it, or closing would put back what was cleared.
  var ocr by rememberSaveable(text) { mutableStateOf(text.ocr.orEmpty()) }
  var fileName by rememberSaveable(text) { mutableStateOf(text.fileName.orEmpty()) }
  var description by rememberSaveable(text) { mutableStateOf(text.description.orEmpty()) }
  val query = c.state.isQueryMode
  val model by rememberUpdatedState(c.model)
  val now by rememberUpdatedState(TextFilters(ocr.ifBlank { null }, fileName.ifBlank { null }, description.ifBlank { null }))
  fun apply() = model.update { s -> if (s.filters.text == now) s else s.text(now) }
  DisposableEffect(Unit) { onDispose { apply() } }
  Column(Modifier.padding(horizontal = 24.dp).navigationBarsPadding().testTag("picker-list"), Arrangement.spacedBy(12.dp)) {
    TextInput(tr(S.search_mode_text_ocr), ocr, "text-ocr", true, ::apply) { ocr = it }
    TextInput(tr(S.file_name_text), fileName, "text-file", !query, ::apply) { fileName = it }
    TextInput(tr(S.description), description, "text-description", !query, ::apply) { description = it }
    if (query) Hint(tr(S.search_mode_text_query_hint))
  }
}

@Composable
private fun TextInput(label: String, value: String, tag: String, enabled: Boolean, onDone: () -> Unit, onChange: (String) -> Unit) = OutlinedTextField(
  value, onChange, Modifier.fillMaxWidth().testTag(tag), enabled = enabled, label = { Text(label) }, singleLine = true, shape = MaterialTheme.shapes.large,
  keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { onDone() }),
)
