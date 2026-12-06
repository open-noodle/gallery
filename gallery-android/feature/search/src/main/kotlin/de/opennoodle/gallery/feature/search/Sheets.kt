package de.opennoodle.gallery.feature.search

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.image.ImageSubject
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.search.AlbumFilter
import de.opennoodle.gallery.core.rest.search.CameraPick
import de.opennoodle.gallery.core.rest.search.DateFilter
import de.opennoodle.gallery.core.rest.search.MediaFilter
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.PersonOption
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.QuickRange
import de.opennoodle.gallery.core.rest.search.SearchDimension
import de.opennoodle.gallery.core.rest.search.SearchKind
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.Section
import de.opennoodle.gallery.core.rest.search.SuggestionMatcher
import de.opennoodle.gallery.core.rest.search.TagPick
import de.opennoodle.gallery.core.rest.search.TextFilters
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.components.SwitchRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** The faces of people, as the app gets them. */
val LocalSearchFaces = staticCompositionLocalOf<suspend (ImageSubject.Face, Int) -> Bitmap?> { { _, _ -> null } }

/** One of the sheets. Everything applies at once; the button only closes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilterSheet(open: Sheet, model: SearchModel, state: SearchState, options: Options, words: Words, onClose: () -> Unit) {
  val total by model.total.collectAsStateWithLifecycle()
  val answer by model.answer.collectAsStateWithLifecycle()
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = open == Sheet.Filters || open == Sheet.When)
  // design: the sheets share their sections with the wide pane, which bring their own sides and titles
  ModalBottomSheet(onClose, Modifier.testTag("sheet:${open.name}"), sheetState) {
    Column(Modifier.navigationBarsPadding()) {
      LazyColumn(Modifier.weight(1f, fill = false)) {
        when (open) {
          Sheet.People -> people(model, state, options, words)
          Sheet.When -> time(model, state, options, words)
          Sheet.Places -> places(model, state, options, words)
          Sheet.Tags -> tags(model, state, options, words)
          Sheet.Filters -> filters(model, state, options, words)
        }
      }
      MainButton(
        when (answer) {
          Answer.Searching -> words.searching
          Answer.Nothing -> words.noMatches
          else -> total?.let { tr(S.search_mode_show_photos, "count" to it) } ?: words.searching
        },
        onClose, Modifier.padding(16.dp).testTag("sheet-show"),
      )
    }
  }
}

/** Every filter beside the photos, on a wide window. */
@Composable
internal fun Pane(model: SearchModel, state: SearchState, options: Options, words: Words, modifier: Modifier) {
  Surface(modifier.padding(8.dp), MaterialTheme.shapes.large, MaterialTheme.colorScheme.surfaceContainer) {
    LazyColumn(Modifier.testTag("search-pane")) {
      for (section in listOf(Section.People, Section.When, Section.Places, Section.Tags)) {
        val shown = model.sectionState(section, state, options)
        if (shown == SectionState.Hidden || !options.facetsSupported) continue
        item(key = "title:$section") { Title(sectionName(section, words)) }
        when (section) {
          Section.People -> people(model, state, options, words, most = 8)
          Section.When -> time(model, state, options, words)
          Section.Places -> places(model, state, options, words)
          else -> tags(model, state, options, words)
        }
      }
      filters(model, state, options, words)
    }
  }
}

private fun sectionName(section: Section, words: Words) = when (section) {
  Section.People -> words.people
  Section.When -> words.`when`
  Section.Places -> words.places
  else -> words.tags
}

@Composable
private fun Title(text: String, trailing: (@Composable () -> Unit)? = null) {
  Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    trailing?.invoke()
  }
}

/** A list's own state of loading or failing. */
private fun LazyListScope.status(options: Options, dimension: SearchDimension, model: SearchModel) {
  when {
    options.hasFailed(dimension) -> item {
      Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(tr(S.search_mode_options_failed), Modifier.weight(1f))
        SecondButton(tr(S.retry), model::retry, Modifier.testTag("retry:${dimension.name}"), fill = false)
      }
    }
    options.isPending(dimension) -> item { Text(tr(S.loading), Modifier.padding(20.dp).alpha(.6f)) }
  }
}

private fun count(n: Int?) = n?.let { "%,d".format(it) }

@Composable
private fun Search(value: String, hint: String, onChange: (String) -> Unit) {
  OutlinedTextField(value, onChange, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), placeholder = { Text(hint) }, singleLine = true, shape = CircleShape)
}

// ---- People

private fun LazyListScope.people(model: SearchModel, state: SearchState, options: Options, words: Words, most: Int = Int.MAX_VALUE) {
  item(key = "people") { PeopleSection(model, state, options, words, most) }
  status(options, SearchDimension.People, model)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeopleSection(model: SearchModel, state: SearchState, options: Options, words: Words, most: Int) {
  val prefs by model.prefs.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  var find by rememberSaveable { mutableStateOf("") }
  var all by rememberSaveable { mutableStateOf(false) }
  val fixed = model.scope.fixedPerson()
  val picked = state.filters.people.map { it.filterId }.toSet()
  val hasPets = options.people.orEmpty().any { it.isPet == true }
  // Nothing moves while something is picked from the list: the order is the server's, or by name.
  val listed = remember(options.people, prefs.peopleByName, prefs.peopleType, find) {
    val people = options.people.orEmpty().filter {
      when (prefs.peopleType) {
        PeopleFilter.All -> true
        PeopleFilter.People -> it.isPet != true
        PeopleFilter.Pets -> it.isPet == true
      }
    }
    val sorted = if (prefs.peopleByName) people.sortedBy { SuggestionMatcher.fold(it.name) } else people
    if (find.isBlank()) sorted else SuggestionMatcher.rank(sorted, find, { listOf(it.name) }, { it.count })
  }
  Column(Modifier.testTag("people-section")) {
    Search(find, tr(S.filter_search_people)) { find = it }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
      if (hasPets && options.hasCounts) {
        SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
          PeopleFilter.entries.forEachIndexed { i, type ->
            SegmentedButton(prefs.peopleType == type, { model.prefs { it.copy(peopleType = type) } }, SegmentedButtonDefaults.itemShape(i, 3)) {
              Text(when (type) { PeopleFilter.All -> tr(S.all); PeopleFilter.People -> tr(S.people); PeopleFilter.Pets -> tr(S.pets) })
            }
          }
        }
      } else {
        Spacer(Modifier.weight(1f))
      }
      QuietButton(if (prefs.peopleByName) tr(S.search_mode_people_sort_name) else tr(S.search_mode_people_most_photographed), "people-order") {
        model.prefs { it.copy(peopleByName = !it.peopleByName) }
      }
    }
    if (picked.size > 1) Text(tr(S.search_mode_people_selected_hint), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
    FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      val shown = if (all) listed else listed.take(most)
      for (person in shown) {
        val isFixed = fixed?.filterId == person.filterId
        PersonCell(person, isFixed || person.filterId in picked, isFixed) {
          haptics.play(if (person.filterId in picked) Haptic.ToggleOff else Haptic.ToggleOn)
          model.update { it.togglePerson(PersonPick(person.filterId, person.name, person.profileId, person.profileType, person.profileSpaceId)) }
        }
      }
    }
    if (listed.size > most && !all) QuietButton(tr(S.search_mode_show_more, "count" to (listed.size - most)), "people-more", Modifier.padding(horizontal = 12.dp)) { all = true }
    if (options.people?.isEmpty() == true) Text(tr(S.search_mode_people_none), Modifier.padding(20.dp))
  }
}

@Composable
private fun PersonCell(person: PersonOption, picked: Boolean, fixed: Boolean, onToggle: () -> Unit) {
  val faces = LocalSearchFaces.current
  val side = with(LocalDensity.current) { 64.dp.roundToPx() }
  var face by remember(person.profileId) { mutableStateOf<Bitmap?>(null) }
  LaunchedEffect(person.profileId) {
    val id = person.profileId?.let(RemoteId::parse) ?: return@LaunchedEffect
    val space = if (person.profileType == "space-person") person.profileSpaceId?.let(RemoteId::parse) else null
    face = faces(ImageSubject.Face(id, space), side)
  }
  val state = when {
    fixed -> tr(S.search_mode_person_fixed)
    picked -> "✓"
    else -> ""
  }
  Column(
    Modifier.width(84.dp).clip(MaterialTheme.shapes.medium)
      .toggleable(picked, enabled = !fixed, role = Role.Checkbox) { onToggle() }
      .semantics { contentDescription = listOfNotNull(person.name, count(person.count)).joinToString(", "); stateDescription = state }
      .padding(vertical = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Box(
      Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .then(if (picked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
      contentAlignment = Alignment.Center,
    ) {
      face?.let { Image(it.asImageBitmap(), null, Modifier.size(64.dp), contentScale = ContentScale.Crop) }
        ?: Text(person.name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
    }
    Text(person.name.ifEmpty { "…" }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    count(person.count)?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
  }
}

// ---- When

private fun LazyListScope.time(model: SearchModel, state: SearchState, options: Options, words: Words) {
  item(key = "when") { WhenSection(model, state, options, words) }
  status(options, SearchDimension.Time, model)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WhenSection(model: SearchModel, state: SearchState, options: Options, words: Words) {
  val haptics = LocalHaptics.current
  val date = state.filters.date
  var opened by rememberSaveable { mutableStateOf<Int?>((date as? DateFilter.Month)?.year) }
  fun set(filter: DateFilter?) {
    haptics.play(if (filter == null || filter == date) Haptic.ToggleOff else Haptic.ToggleOn)
    model.update { it.date(if (filter == date) null else filter) }
  }
  Column(Modifier.testTag("when-section")) {
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      for (range in QuickRange.entries) FilterChip(date == DateFilter.Quick(range), { set(DateFilter.Quick(range)) }, { Text(words.quick(range)) })
    }
    val years = options.months.orEmpty().groupBy { it.year }.toSortedMap(reverseOrder())
    // Decades from two on.
    val decades = years.keys.map { it / 10 * 10 }.distinct()
    if (decades.size >= 2) {
      FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (decade in decades) {
          val n = years.filterKeys { it / 10 * 10 == decade }.values.sumOf { m -> m.sumOf { it.count } }
          FilterChip(date == DateFilter.Decade(decade), { set(DateFilter.Decade(decade)) }, { Text("${decade}s · ${count(n)}") })
        }
      }
    }
    if (years.isNotEmpty()) Text(tr(S.search_mode_when_hint), Modifier.padding(20.dp, 8.dp), style = MaterialTheme.typography.labelLarge)
    for ((year, months) in years) {
      val n = months.sumOf { it.count }
      Row(
        Modifier.fillMaxWidth().selectable(date == DateFilter.Year(year), role = Role.RadioButton) { set(DateFilter.Year(year)) }.heightIn(min = 48.dp).padding(start = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text("$year", Modifier.weight(1f), style = if (date == DateFilter.Year(year)) MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.primary) else MaterialTheme.typography.titleMedium)
        Text(count(n).orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        QuietButton(tr(S.search_mode_when_months), "months:$year", Modifier.semantics { stateDescription = if (opened == year) "▾" else "▸" }) { opened = if (opened == year) null else year }
      }
      if (opened == year) {
        val byMonth = months.associate { it.month to it.count }
        FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (m in 1..12) {
            val c = byMonth[m] ?: 0
            val chosen = date == DateFilter.Month(year, m)
            FilterChip(chosen, { set(DateFilter.Month(year, m)) }, { Text("${words.monthName(m)} ${if (c > 0) count(c) else ""}".trim()) }, enabled = c > 0 || chosen)
          }
        }
      }
    }
    Ends(model, state, words)
  }
}

/** From and To, either open; the other end follows where they would cross. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Ends(model: SearchModel, state: SearchState, words: Words) {
  val custom = state.filters.date as? DateFilter.Custom
  var picking by rememberSaveable { mutableStateOf<Int?>(null) }
  Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    for ((end, label) in listOf(0 to tr(S.filter_from), 1 to tr(S.filter_to))) {
      val day = if (end == 0) custom?.from else custom?.to
      FilterChip(day != null, { picking = end }, { Text(day?.let { "$label ${words.day(it)}" } ?: label) })
    }
  }
  val end = picking ?: return
  val start = (if (end == 0) custom?.from else custom?.to)?.let { LocalDate.ofEpochDay(it).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }
  val picker = rememberDatePickerState(start)
  DatePickerDialog(
    { picking = null },
    {
      QuietButton(tr(S.select), "date-ok") {
        val chosen = picker.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() }
        model.update { s ->
          val now = s.filters.date as? DateFilter.Custom ?: DateFilter.Custom()
          var from = if (end == 0) chosen else now.from
          var to = if (end == 1) chosen else now.to
          if (from != null && to != null && from > to) if (end == 0) to = from else from = to
          s.date(if (from == null && to == null) null else DateFilter.Custom(from, to))
        }
        picking = null
      }
    },
    dismissButton = { QuietButton(tr(S.cancel), "date-cancel") { picking = null } },
  ) { DatePicker(picker) }
}

// ---- Places

private fun LazyListScope.places(model: SearchModel, state: SearchState, options: Options, words: Words) {
  item(key = "places") { PlacesSection(model, state, options) }
  status(options, SearchDimension.Places, model)
}

@Composable
private fun PlacesSection(model: SearchModel, state: SearchState, options: Options) {
  val prefs by model.prefs.collectAsStateWithLifecycle()
  val haptics = LocalHaptics.current
  var find by rememberSaveable { mutableStateOf("") }
  val place = state.filters.place
  var opened by rememberSaveable { mutableStateOf(place?.country) }
  val countries = remember(options.countries, prefs.placesByName, find) {
    val all = options.countries.orEmpty().let { if (prefs.placesByName) it.sortedBy { c -> SuggestionMatcher.fold(c.country) } else it }
    if (find.isBlank()) all else all.filter { c -> SuggestionMatcher.rank(listOf(c.country) + c.cities.orEmpty().map { it.city }, find, { listOf(it) }, { null }).isNotEmpty() }
  }
  fun set(pick: PlacePick) {
    haptics.play(if (pick == place) Haptic.ToggleOff else Haptic.ToggleOn)
    model.update { it.place(if (pick == place) null else pick) }
  }
  Column(Modifier.testTag("places-section")) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.weight(1f)) { Search(find, tr(S.filter_sheet_picker_search_places_hint)) { find = it } }
      QuietButton(if (prefs.placesByName) tr(S.search_mode_people_sort_name) else tr(S.search_mode_people_most_photographed), "places-order") {
        model.prefs { it.copy(placesByName = !it.placesByName) }
      }
    }
    for (c in countries) {
      val chosen = place == PlacePick(c.country)
      Row(Modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton) { set(PlacePick(c.country)) }.heightIn(min = 48.dp).padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(c.country, Modifier.weight(1f), color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        Text(count(c.count).orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        val cities = c.cities.orEmpty()
        if (cities.isNotEmpty()) {
          QuietButton(tr(S.search_mode_place_cities), "cities:${c.country}", Modifier.semantics { stateDescription = if (opened == c.country || find.isNotBlank()) "▾" else "▸" }) {
            opened = if (opened == c.country) null else c.country
          }
        } else {
          Spacer(Modifier.width(16.dp))
        }
      }
      if (opened == c.country || find.isNotBlank()) {
        val cities = c.cities.orEmpty().let { if (prefs.placesByName) it.sortedBy { x -> SuggestionMatcher.fold(x.city) } else it }
          .let { if (find.isBlank()) it else SuggestionMatcher.rank(it, find, { x -> listOf(x.city) }, { x -> x.count }) }
        for (city in cities) {
          val pick = PlacePick(c.country, city = city.city)
          Row(Modifier.fillMaxWidth().selectable(place == pick, role = Role.RadioButton) { set(pick) }.heightIn(min = 44.dp).padding(start = 44.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(city.city, Modifier.weight(1f), color = if (place == pick) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(count(city.count).orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
    if (options.countries?.isEmpty() == true || (find.isNotBlank() && countries.isEmpty())) Text(tr(S.search_mode_places_none), Modifier.padding(20.dp))
  }
}

// ---- Tags

private fun LazyListScope.tags(model: SearchModel, state: SearchState, options: Options, words: Words) {
  item(key = "tags") { TagsSection(model, state, options, words) }
  status(options, SearchDimension.Tags, model)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsSection(model: SearchModel, state: SearchState, options: Options, words: Words) {
  val haptics = LocalHaptics.current
  var find by rememberSaveable { mutableStateOf("") }
  val picked = state.filters.tags.map { it.id }.toSet()
  val tags = options.tags.orEmpty().let { if (find.isBlank()) it else SuggestionMatcher.rank(it, find, { t -> listOf(t.value) }, { t -> t.count }) }
  Column(Modifier.testTag("tags-section")) {
    Search(find, tr(S.filter_sheet_picker_search_tags_hint)) { find = it }
    if (picked.size >= 2 || (picked.isNotEmpty() && state.isQueryMode)) {
      Text(tr(if (state.isQueryMode) S.search_mode_tags_all_hint else S.search_mode_tags_any_hint), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
      for (tag in tags) {
        FilterChip(tag.id in picked, {
          haptics.play(if (tag.id in picked) Haptic.ToggleOff else Haptic.ToggleOn)
          model.update { it.toggleTag(TagPick(tag.id, tag.value)) }
        }, { Text(listOfNotNull("#${tag.value}", count(tag.count)).joinToString(" · ")) })
      }
    }
    if (options.tags?.isEmpty() == true) Text(tr(S.search_mode_tags_none), Modifier.padding(20.dp))
    if (model.sectionState(Section.Untagged, state, options) != SectionState.Hidden) {
      Toggle(words.extra(Extra.Untagged, state), state.filters.untagged, model.sectionState(Section.Untagged, state, options) != SectionState.Greyed || state.filters.untagged) {
        model.update { s -> s.untagged(it) }
      }
    }
  }
}

// ---- Filters

private fun LazyListScope.filters(model: SearchModel, state: SearchState, options: Options, words: Words) {
  item(key = "filters") { FiltersSection(model, state, options, words) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiltersSection(model: SearchModel, state: SearchState, options: Options, words: Words) {
  val prefs by model.prefs.collectAsStateWithLifecycle()
  val f = state.filters
  var managing by rememberSaveable { mutableStateOf(false) }
  // Hidden sections are the Filters page's Hidden widgets now, and folding is no longer kept (Android search spec D10).
  val layout = remember(prefs.searchLayout) { SearchLayout.read(prefs.searchLayout) }
  val hidden = layout.hidden.toSet()
  var foldedNow by rememberSaveable { mutableStateOf(emptyList<String>()) }
  fun Section.wire() = SearchWidgetId.entries.first { it.descriptor.section == this }.wire
  Column(Modifier.testTag("filters-section")) {
    Title(words.filters) { IconButton({ managing = !managing }) { Icon(Icons.Settings, tr(S.search_mode_manage_sections)) } }
    if (managing) {
      for (name in FILTER_SECTIONS) {
        val section = Section.valueOf(name)
        if (section in model.scope.fixed) continue
        val id = SearchWidgetId.entries.first { it.descriptor.section == section }
        Toggle(sectionTitle(section, words), id.wire !in hidden, true) { shown ->
          model.prefs { p -> SearchLayout.read(p.searchLayout).let { if (shown) it.restore(id) { true } else it.hide(id) { true } }.let { p.copy(searchLayout = it.toStore) } }
        }
      }
      HorizontalDivider()
    }
    for (name in FILTER_SECTIONS) {
      val section = Section.valueOf(name)
      val shown = model.sectionState(section, state, options)
      // A section hidden by choice still shows while it holds a filter.
      if (shown == SectionState.Hidden || (section.wire() in hidden && !isSet(section, state))) continue
      val enabled = shown == SectionState.Available
      val folded = name in foldedNow
      Row(
        Modifier.fillMaxWidth().clickable { foldedNow = if (folded) foldedNow - name else foldedNow + name }.heightIn(min = 48.dp).padding(horizontal = 20.dp)
          .semantics { stateDescription = if (folded) "▸" else "▾" },
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(sectionTitle(section, words), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
        if (folded && isSet(section, state)) Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
      }
      if (folded) continue
      Box(Modifier.alpha(if (enabled || isSet(section, state)) 1f else .4f)) {
        when (section) {
          Section.Favorites -> Toggle(tr(S.search_mode_favorites_only), f.favoritesOnly, enabled || f.favoritesOnly) { on -> model.update { it.favoritesOnly(on) } }
          Section.MediaType -> {
            val counts = options.mediaTypes.orEmpty().associate { it.type to it.count }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
              MediaFilter.entries.forEachIndexed { i, media ->
                val n = when (media) {
                  MediaFilter.All -> counts.values.filterNotNull().takeIf { it.isNotEmpty() }?.sum()
                  MediaFilter.Photos -> counts[SearchKind.Image]
                  MediaFilter.Videos -> counts[SearchKind.Video]
                }
                SegmentedButton(f.media == media, { model.update { it.media(media) } }, SegmentedButtonDefaults.itemShape(i, 3), enabled = enabled || f.media != MediaFilter.All) {
                  Text(listOfNotNull(words.media(media), count(n)).joinToString(" · "), maxLines = 1)
                }
              }
            }
          }
          Section.Rating -> FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (stars in 1..5) {
              val n = options.ratings?.filter { it.rating >= stars }?.mapNotNull { it.count }?.takeIf { options.hasCounts }?.sum()
              FilterChip(f.minRating == stars, { model.update { it.minRating(if (f.minRating == stars) null else stars) } }, {
                Text(listOfNotNull(tr(S.filter_chip_rating, "rating" to stars), count(n)).joinToString(" · "))
              }, enabled = enabled || f.minRating != null)
            }
          }
          Section.Camera -> Cameras(model, state, options, words)
          Section.Albums -> SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            AlbumFilter.entries.forEachIndexed { i, album ->
              SegmentedButton(f.album == album, { model.update { it.album(album) } }, SegmentedButtonDefaults.itemShape(i, 3), enabled = enabled || f.album != AlbumFilter.Any) {
                Text(words.album(album), maxLines = 1)
              }
            }
          }
          Section.Text -> Texts(model, state, words)
          Section.Archived -> Toggle(tr(S.search_mode_archived_only), f.archivedOnly, true) { on -> model.update { it.archivedOnly(on) } }
          Section.Untagged -> Toggle(tr(S.search_mode_untagged_only), f.untagged, enabled || f.untagged) { on -> model.update { it.untagged(on) } }
          else -> Unit
        }
      }
    }
    if (SearchWidgetId.When.wire !in hidden || state.filters.date is DateFilter.Custom) {
      Text(tr(S.date_range), Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
      Ends(model, state, words)
    }
    Spacer(Modifier.heightIn(min = 16.dp))
  }
}


/** In the order of the sheet. */
private val FILTER_SECTIONS = listOf(Section.Favorites, Section.MediaType, Section.Rating, Section.Camera, Section.Albums, Section.Text, Section.Archived, Section.Untagged).map { it.name }

private fun sectionTitle(section: Section, words: Words): String = when (section) {
  Section.Favorites -> words.favorites
  Section.MediaType -> words.photoOrVideo
  Section.Rating -> words.rating
  Section.Camera -> words.camera
  Section.Albums -> words.albums
  Section.Text -> words.text
  Section.Archived -> words.archived
  Section.Untagged -> words.untagged
  Section.People -> words.people
  Section.When -> words.`when`
  Section.Places -> words.places
  Section.Tags -> words.tags
}

@Composable
private fun Toggle(text: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
  SwitchRow(null, text, null, on, "toggle:$text", Modifier.padding(horizontal = 2.dp), enabled = enabled, onChange = onChange)
}

/** Five makes, then the rest on request; a chosen one past five shows too. Models of a make at once. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Cameras(model: SearchModel, state: SearchState, options: Options, words: Words) {
  var more by rememberSaveable { mutableStateOf(false) }
  val camera = state.filters.camera
  val makes = options.cameras.orEmpty()
  val shown = if (more) makes else makes.take(5) + makes.drop(5).filter { it.make == camera?.make }
  Column {
    for (make in shown) {
      val chosen = camera?.make == make.make
      Row(Modifier.fillMaxWidth().selectable(camera == CameraPick(make.make), role = Role.RadioButton) {
        model.update { it.camera(if (camera == CameraPick(make.make)) null else CameraPick(make.make)) }
      }.heightIn(min = 48.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (chosen && camera.model == null) words.extra(Extra.Camera, state) else make.make, Modifier.weight(1f))
        Text(count(make.count).orEmpty(), color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
      if (chosen) {
        FlowRow(Modifier.padding(start = 36.dp, end = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (m in make.models.orEmpty()) {
            val pick = CameraPick(make.make, m.model)
            FilterChip(camera == pick, { model.update { it.camera(if (camera == pick) CameraPick(make.make) else pick) } }, { Text(listOfNotNull(m.model, count(m.count)).joinToString(" · ")) })
          }
        }
      }
    }
    if (makes.size > 5) QuietButton(if (more) tr(S.show_less) else tr(S.search_mode_show_more, "count" to (makes.size - 5)), "cameras-more", Modifier.padding(horizontal = 12.dp)) { more = !more }
  }
}

/** Written in the photo, file name, description: all three may be set. A query rests the last two, and says why. */
@Composable
private fun Texts(model: SearchModel, state: SearchState, words: Words) {
  val text = state.filters.text
  val query = state.isQueryMode
  Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    for ((name, value, change) in listOf<Triple<String, String?, (String) -> TextFilters>>(
      Triple(tr(S.search_mode_text_ocr), text.ocr) { text.copy(ocr = it.ifBlank { null }) },
      Triple(tr(S.file_name_text), text.fileName) { text.copy(fileName = it.ifBlank { null }) },
      Triple(tr(S.description), text.description) { text.copy(description = it.ifBlank { null }) },
    )) {
      val rests = query && name != tr(S.search_mode_text_ocr)
      OutlinedTextField(value.orEmpty(), { v -> model.update { it.text(change(v)) } }, Modifier.fillMaxWidth(), label = { Text(name) }, singleLine = true, enabled = !rests)
    }
    if (query) Text(tr(S.search_mode_text_query_hint), style = MaterialTheme.typography.bodySmall)
  }
}

/** Which sheet is open. */
enum class Sheet { People, When, Places, Tags, Filters }

/** From here the filters stand beside the photos. */
internal val WIDE = 700.dp
internal val PANE = 360.dp

internal fun de.opennoodle.gallery.core.rest.search.SearchCapabilities?.smart() = this?.smartSearch == true
