package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.Options
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.PlacePick
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.QuickRange
import de.opennoodle.gallery.core.rest.search.SearchCapabilities
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.Section
import de.opennoodle.gallery.core.rest.search.Suggestion
import de.opennoodle.gallery.core.rest.search.SuggestionMatcher
import de.opennoodle.gallery.core.rest.search.TagPick
import de.opennoodle.gallery.core.rest.search.WordsIn
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** A section in a system trace; nothing outside one. */
internal inline fun <T> trace(name: String, block: () -> T): T {
  android.os.Trace.beginSection(name)
  try {
    return block()
  } finally {
    android.os.Trace.endSection()
  }
}

/** Stands before the cursor while a query is set, so that a soft keyboard reports a deletion in a field that looks empty. */
private const val GUARD = "​"

/** The field, what it offers, the chips and the count. */
@Composable
internal fun Head(
  model: SearchModel,
  state: SearchState,
  options: Options,
  capabilities: SearchCapabilities?,
  answer: Answer,
  total: Int?,
  online: Boolean,
  words: Words,
  wide: Boolean,
  paneOpen: Boolean,
  onSheet: (Sheet) -> Unit,
  onPane: () -> Unit,
  modifier: Modifier,
) {
  Column(modifier.background(MaterialTheme.colorScheme.surface).statusBarsPadding().padding(top = 8.dp)) {
    // Above the chips, which the lines lie over.
    Column(Modifier.zIndex(1f)) { Field(model, state, options, capabilities, online, words, wide, paneOpen, onSheet, onPane) }
    Chips(model, state, options, online, words, onSheet)
    CountLine(model, state, answer, total, words)
  }
}

/** The field and what it offers: typing recomposes this alone, not the chips and the count below it. */
@Composable
private fun Field(
  model: SearchModel,
  state: SearchState,
  options: Options,
  capabilities: SearchCapabilities?,
  online: Boolean,
  words: Words,
  wide: Boolean,
  paneOpen: Boolean,
  onSheet: (Sheet) -> Unit,
  onPane: () -> Unit,
) {
  val haptics = LocalHaptics.current
  val focus = LocalFocusManager.current
  val hasToken = state.query != Query.None
  var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(if (hasToken) GUARD else "", TextRange(if (hasToken) 1 else 0))) }
  var focused by remember { mutableStateOf(false) }
  var taken by remember { mutableStateOf(false) }
  val typed = field.text.removePrefix(GUARD)
  val matcher = remember(words, capabilities) {
    SuggestionMatcher(words.monthNames, QuickRange.entries.associateWith(words::quick), smartSearch = capabilities.smart(), ocr = capabilities?.ocr == true)
  }
  val suggestions = remember(typed, options, matcher, state.isQueryMode) { trace("search:match") { matcher.match(typed, options, state.isQueryMode) } }
  val recent by model.recent.collectAsStateWithLifecycle()

  fun setTyped(text: String) {
    val guard = if (state.query != Query.None) GUARD else ""
    field = TextFieldValue(guard + text, TextRange(guard.length + text.length))
  }

  fun done() {
    // A keyboard commits its composing text once more as the field loses its focus (SwiftKey): until the field has the focus
    // again, what comes from the keyboard is that, and is not taken.
    taken = true
    setTyped("")
    focus.clearFocus()
  }

  fun take(suggestion: Suggestion) {
    haptics.play(Haptic.ToggleOn)
    when (suggestion) {
      is Suggestion.Person -> suggestion.person.let { p -> model.update { s -> if (s.filters.people.any { it.filterId == p.filterId }) s else s.togglePerson(PersonPick(p.filterId, p.name, p.profileId, p.profileType, p.profileSpaceId)) } }
      is Suggestion.Tag -> model.update { s -> if (s.filters.tags.any { it.id == suggestion.tag.id }) s else s.toggleTag(TagPick(suggestion.tag.id, suggestion.tag.value)) }
      is Suggestion.Place -> model.update { it.place(PlacePick(suggestion.country, city = suggestion.city)) }
      is Suggestion.Date -> model.update { it.date(suggestion.date) }
      is Suggestion.Smart -> model.submit(suggestion.text)
      is Suggestion.Words -> model.update { s ->
        val text = s.filters.text
        s.text(
          when (suggestion.where) {
            WordsIn.Photo -> text.copy(ocr = suggestion.text)
            WordsIn.FileName -> text.copy(fileName = suggestion.text)
            WordsIn.Description -> text.copy(description = suggestion.text)
          },
        )
      }
    }
    done()
  }

  /** Enter: `@` and `#` take the first line; other text is the query, or where the server has no smart search, the first words line. */
  fun submit() {
    val text = typed.trim()
    when {
      text.isEmpty() -> done()
      text.startsWith("@") || text.startsWith("#") -> suggestions.all.firstOrNull()?.let(::take) ?: done()
      capabilities.smart() -> take(Suggestion.Smart(text))
      else -> suggestions.words.firstOrNull()?.let(::take) ?: done()
    }
  }

  OnBack(BackLayer.Selection, focused) { focus.clearFocus() }

    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Surface(Modifier.weight(1f).heightIn(min = 56.dp), RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton({ model.leave() }, Modifier.testTag("search-leave")) { Icon(Icons.Back, tr(S.back)) }
          when (val query = state.query) {
            is Query.Text -> Token(query.text, words.remove(query.text)) { model.update { it.clearQuery() }; setTyped(typed) }
            is Query.SimilarTo -> Token(tr(S.search_mode_similar_to), tr(S.search_mode_remove_similar)) { model.update { it.clearQuery() }; setTyped(typed) }
            Query.None -> Unit
          }
          Box(Modifier.weight(1f).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
            if (typed.isEmpty()) {
              Text(
                if (!online) words.needsServer else words.hint(model.scope, hasToken), color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
              )
            }
            BasicTextField(
              field,
              { value ->
                if (taken) return@BasicTextField
                // The guard went: a deletion in what looks empty takes the query away.
                if (hasToken && !value.text.startsWith(GUARD)) {
                  model.update { it.clearQuery() }
                  field = TextFieldValue(value.text, TextRange(value.text.length))
                } else {
                  field = value
                }
              },
              Modifier.fillMaxWidth().graphicsLayer().testTag("search-field").onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) taken = false
              }.semantics {
                contentDescription = words.hint(model.scope, hasToken)
              },
              enabled = online,
              singleLine = true,
              textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
              cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
              keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
              keyboardActions = KeyboardActions(onSearch = { submit() }),
            )
          }
          if (typed.isNotEmpty()) IconButton({ setTyped("") }) { Icon(Icons.Close, tr(S.clear)) }
          val set = extras(state, model.scope).size
          IconButton({ if (wide) onPane() else onSheet(Sheet.Filters) }, Modifier.testTag("search-filters").semantics { stateDescription = if (wide && paneOpen) "✓" else "" }) {
            BadgedBox({ if (set > 0) Badge { Text("$set") } }) { Icon(Icons.Tune, if (set > 0) "${words.filters}, $set" else words.filters) }
          }
        }
      }
    }
    if (focused) {
      // Over what lies below, taking no room: the chips, the count and the grid neither move nor lay out anew as lines come and go.
      Box(
        Modifier.layout { measurable, constraints ->
          val placeable = measurable.measure(constraints)
          layout(placeable.width, 0) { placeable.place(0, 0) }
        },
      ) {
        Lines(typed, suggestions, recent, words, ::take, onRecent = { text -> setTyped(""); focus.clearFocus(); model.submit(text) }, onForget = model::forget, onType = { setTyped(it) })
      }
    }
}

@Composable
private fun Token(text: String, remove: String, onRemove: () -> Unit) {
  InputChip(
    true, onRemove, { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(120.dp)) },
    trailingIcon = { Icon(Icons.Close, remove, Modifier.size(18.dp)) }, modifier = Modifier.testTag("search-token"),
  )
}

/** What typing offers, under the field; with nothing typed, the recent searches and how to name someone or a tag. */
@Composable
private fun Lines(
  typed: String,
  suggestions: de.opennoodle.gallery.core.rest.search.Suggestions,
  recent: List<String>,
  words: Words,
  take: (Suggestion) -> Unit,
  onRecent: (String) -> Unit,
  onForget: (String) -> Unit,
  onType: (String) -> Unit,
) {
  // A plain column: a few lines, which keep their places as the text changes, so a key press composes and measures only what
  // changed. A lazy list composed them all anew each time, inside its measuring.
  Surface(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth(), RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()).testTag("search-lines")) {
      if (typed.isBlank()) {
        if (recent.isNotEmpty()) Text(tr(S.recent_searches), Modifier.padding(16.dp, 12.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        for (text in recent) key("recent:$text") {
          Row(Modifier.fillMaxWidth().clickable { onRecent(text) }.heightIn(min = 48.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Clock, null, Modifier.size(20.dp))
            Text(text, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton({ onForget(text) }) { Icon(Icons.Close, tr(S.search_mode_forget_recent, "text" to text)) }
          }
        }
        Line(null, "@", words.people, null) { onType("@") }
        Line(null, "#", words.tags, null) { onType("#") }
        return@Column
      }
      for ((i, s) in suggestions.all.withIndex()) key(i) {
        when (s) {
          is Suggestion.Smart -> Line(Icons.Search, "", tr(S.search_mode_smart_search, "query" to s.text), tr(S.search_mode_smart_search_subtitle)) { take(s) }
          is Suggestion.Person -> Line(null, "@", s.person.name, s.person.count?.let { "$it" }) { take(s) }
          is Suggestion.Tag -> Line(null, "#", s.tag.value, s.tag.count?.let { "$it" }) { take(s) }
          is Suggestion.Place -> Line(Icons.Photos, "", s.city ?: s.country, listOfNotNull(if (s.city != null) s.country else null, s.count?.toString()).joinToString(" · ").ifEmpty { null }) { take(s) }
          is Suggestion.Date -> Line(Icons.Clock, "", words.date(s.date), s.count?.toString()) { take(s) }
          is Suggestion.Words -> Line(null, "T", "\"${s.text}\"", words.where(s.where)) { take(s) }
        }
      }
      if (suggestions.isEmpty && !suggestions.loading) Line(null, "", tr(S.search_mode_nothing_matches), null) {}
      if (suggestions.failed) Line(null, "!", tr(S.search_mode_options_failed), null) {}
    }
  }
}

@Composable
private fun Line(icon: androidx.compose.ui.graphics.vector.ImageVector?, sign: String, text: String, second: String?, onClick: () -> Unit) {
  Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    // Plain letters or an icon: signs outside the font cost a search through the fallback fonts.
    if (icon != null) Icon(icon, null, Modifier.width(28.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
    else Text(sign, Modifier.width(28.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
    Column(Modifier.weight(1f)) {
      Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis)
      if (second != null) Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

/** People, When, Places, Tags, then what else is set, then Clear all. Hidden where the screen has none; grey where nothing is left. */
@Composable
private fun Chips(model: SearchModel, state: SearchState, options: Options, online: Boolean, words: Words, onSheet: (Sheet) -> Unit) {
  val haptics = LocalHaptics.current
  Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp).testTag("search-chips"), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    if (options.facetsSupported) {
      val f = state.filters
      val main = listOf(
        Triple(Sheet.People, Section.People, f.people.joinToString { it.name }.ifEmpty { null }),
        Triple(Sheet.When, Section.When, f.date?.takeIf { it !is de.opennoodle.gallery.core.rest.search.DateFilter.Custom }?.let(words::date)),
        Triple(Sheet.Places, Section.Places, f.place?.let { it.city ?: it.country }),
        Triple(Sheet.Tags, Section.Tags, f.tags.joinToString(" ") { "#${it.value}" }.ifEmpty { null }),
      )
      for ((sheet, section, value) in main) {
        val shown = model.sectionState(section, state, options)
        if (shown == SectionState.Hidden) continue
        val name = when (sheet) {
          Sheet.People -> words.people
          Sheet.When -> words.`when`
          Sheet.Places -> words.places
          else -> words.tags
        }
        FilterChip(
          value != null, { onSheet(sheet) }, { Text(value ?: name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn190()) },
          Modifier.testTag("chip:${sheet.name}").semantics { contentDescription = listOfNotNull(name, value).joinToString(", ") },
          enabled = online && (shown == SectionState.Available || value != null),
          trailingIcon = if (value == null) null else ({
            Icon(
              Icons.Close, words.remove(value),
              Modifier.size(18.dp).clickable {
                haptics.play(Haptic.ToggleOff)
                model.update {
                  when (sheet) {
                    Sheet.People -> it.clearPeople()
                    Sheet.When -> it.date(null)
                    Sheet.Places -> it.place(null)
                    else -> it.clearTags()
                  }
                }
              },
            )
          }),
          colors = FilterChipDefaults.filterChipColors(),
        )
      }
    }
    for (extra in extras(state, model.scope)) {
      val label = words.extra(extra, state)
      InputChip(
        true, { onSheet(Sheet.Filters) }, { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn190()) },
        Modifier.testTag("chip:${extra.name}"), enabled = online,
        trailingIcon = {
          Icon(Icons.Close, words.remove(label), Modifier.size(18.dp).clickable {
            haptics.play(Haptic.ToggleOff)
            model.update { it.without(extra) }
          })
        },
      )
    }
    if (activeCount(state, model.scope) >= 2) {
      TextButton({ haptics.play(Haptic.ToggleOff); model.update { it.cleared() } }, Modifier.testTag("search-clear-all")) { Text(words.clearAll) }
    }
  }
}

private fun Modifier.widthIn190() = widthIn(max = 190.dp)

@Composable
private fun CountLine(model: SearchModel, state: SearchState, answer: Answer, total: Int?, words: Words) {
  var ordering by remember { mutableStateOf(false) }
  Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    val text = when (answer) {
      Answer.Searching -> words.searching
      Answer.Failed -> words.failed
      Answer.Offline -> words.needsServer
      else -> total?.let { words.total(it, state.isQueryMode) } ?: words.searching
    }
    Text(
      text, Modifier.weight(1f).testTag("search-count").semantics { liveRegion = LiveRegionMode.Polite },
      style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2,
    )
    val orderTitle = "${tr(S.search_sort_title)}, ${words.order(state.order)}"
    Box {
      TextButton({ ordering = true }, Modifier.testTag("search-order").semantics { contentDescription = orderTitle }) {
        Text(words.order(state.order))
      }
      DropdownMenu(ordering, { ordering = false }) {
        val orders = if (state.isQueryMode) SearchOrder.entries else listOf(SearchOrder.Newest, SearchOrder.Oldest)
        for (order in orders) {
          DropdownMenuItem({ Text(words.order(order)) }, {
            ordering = false
            model.update { it.order(order) }
          }, leadingIcon = { if (order == state.order) Icon(Icons.Check, null) else Spacer(Modifier.size(24.dp)) })
        }
      }
    }
  }
}
