package de.opennoodle.gallery.feature.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.layout.Layout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.ListMatch
import de.opennoodle.gallery.core.rest.search.ListPerson
import de.opennoodle.gallery.core.rest.search.ListQuery
import de.opennoodle.gallery.core.rest.search.ListSearch
import de.opennoodle.gallery.core.rest.search.SearchedList
import de.opennoodle.gallery.core.rest.search.TypingEffect
import de.opennoodle.gallery.core.rest.search.TypingItem
import de.opennoodle.gallery.core.rest.search.TypingText
import de.opennoodle.gallery.core.rest.search.WidgetText
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

// A list's search at the bottom (iOS `ListSearchLayer`, `ListSearchModel`): the session's field and ✕,
// and nothing else of a session: no quick bar, no typing panel. What is typed is the list's; after `@` the list's people stand on the
// field as typing's rows, and picking one adds their token.

/** What the field says on each list: its placeholder, and how a person's count ("3 albums") and token ("with Anna") read. */
class ListSearchWords(val placeholder: StringKey, val counted: StringKey? = null, val token: StringKey? = null) {
  companion object {
    fun of(list: SearchedList): ListSearchWords = when (list) {
      SearchedList.Albums -> ListSearchWords(S.search_albums, S.albums_count)
      SearchedList.Spaces -> ListSearchWords(S.spaces_search_hint, S.spaces_result_count, S.search_with_member)
      is SearchedList.People -> ListSearchWords(S.search_people)
      SearchedList.Places, SearchedList.Map -> ListSearchWords(S.search_places)
      is SearchedList.Tags -> ListSearchWords(S.search_tags)
      is SearchedList.SpaceAlbums -> ListSearchWords(S.space_albums_search_hint)
      SearchedList.Memories -> ListSearchWords(S.memories_search_placeholder)
      SearchedList.SharedLinks -> ListSearchWords(S.search_shared_links)
      SearchedList.Partners -> ListSearchWords(S.search_partners)
      is SearchedList.Folder -> ListSearchWords(S.search_this_folder)
      SearchedList.DeviceAlbums -> ListSearchWords(S.search_albums)
    }
  }
}

/**
 * The field and ✕ of the list [search] searches. [people]: whom `@` offers (an album's owners, a space's members), null on a list
 * without them. The keyboard opens at once, the first time the list shows; ✕ ([onClose]) ends the search.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ListSearchBar(search: ListSearch, people: List<ListPerson>?, onClose: () -> Unit, modifier: Modifier = Modifier) {
  val open by search.open.collectAsStateWithLifecycle()
  val now = open ?: return
  val words = Words(LocalStrings.current)
  val strings = LocalStrings.current
  val said = ListSearchWords.of(now.list)
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val keys = LocalSoftwareKeyboardController.current
  val focusing = LocalFocusManager.current
  val focus = remember { FocusRequester() }
  var isOpen by remember { mutableStateOf(false) }
  val query by rememberUpdatedState(now.query)
  val field = remember { TextFieldState("${TypingUi.MARK}${now.query.text}", TextRange(1 + now.query.text.length)) }
  fun hide() {
    focusing.clearFocus()
    keys?.hide()
  }
  fun set(next: ListQuery) {
    if (next != search.open.value?.query) search.set(next)
  }
  // The token Backspace or a tap has selected: the next Backspace, or a second tap, takes it.
  var chosen by remember { mutableStateOf<String?>(null) }
  val mark = remember(search) {
    StartMark(typed = { text ->
      if (text.isNotEmpty()) chosen = null
      search.open.value?.query?.let { if (it.text != text) set(it.copy(text = text)) }
    }, backspaced = {
      search.open.value?.query?.let { q ->
        val picked = q.tokens.firstOrNull { it.id == chosen }
        if (picked != null) {
          chosen = null
          set(q.remove(picked.id))
        } else {
          q.tokens.lastOrNull()?.let { chosen = it.id }
        }
      }
    })
  }
  // A person picked, or the list's "All albums": the field shows the text it holds now.
  LaunchedEffect(now.query.text) {
    if (field.text.toString() != "${TypingUi.MARK}${now.query.text}") field.setTextAndPlaceCursorAtEnd("${TypingUi.MARK}${now.query.text}")
  }
  // The keyboard opens at once, once: back from an item opened, the list shows without it.
  LaunchedEffect(search) { if (search.firstShow()) focus.requestFocus() }
  OnBack(BackLayer.Typing, isOpen) { hide() }
  val ime = WindowInsets.isImeVisible
  var hadIme by remember { mutableStateOf(false) }
  LaunchedEffect(ime) {
    if (hadIme && !ime && isOpen) focusing.clearFocus()
    hadIme = ime
  }
  // Typing's rows, each saying how many of the list are theirs.
  val sections = remember(people, now.query, said, strings) {
    people?.let { ListMatch.sections(it, now.query, "") }.orEmpty().map { section ->
      section.copy(
        items = section.items.map { item ->
          val count = (item.subtitle as? TypingText.Counted)?.count ?: 0
          item.copy(subtitle = said.counted?.let { TypingText.verbatim(strings.get(it, "count" to count)) })
        },
      )
    }
  }
  fun perform(effect: TypingEffect) {
    val add = effect as? TypingEffect.AddFilter ?: return
    val name = (add.option.label as? WidgetText.Verbatim)?.text ?: return
    haptics.play(Haptic.Tick)
    set(query.add(ListPerson(add.option.id, name, add.option.count ?: 0)))
  }
  val colors = MaterialTheme.colorScheme
  Box(modifier.fillMaxSize()) {
    Column(
      Modifier.align(Alignment.BottomCenter).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = 74.dp)
        .widthIn(max = 512.dp).fillMaxWidth(),
      Arrangement.Bottom,
    ) {
      AnimatedVisibility(
        isOpen && sections.isNotEmpty(), Modifier.weight(1f, fill = false),
        enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it / 4 } + fadeIn(policy.fade()),
        exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it / 4 } + fadeOut(policy.fade()),
      ) {
        Surface(
          Modifier.imePadding().padding(horizontal = 12.dp).fillMaxWidth().testTag("list-search-people"), MaterialTheme.shapes.large, colors.surfaceContainerHigh,
          shadowElevation = 9.dp, border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .35f)),
        ) {
          Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)) {
            for (section in sections) {
              section.title?.let {
                Text(words.typing(it), Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp), color = colors.primary, style = MaterialTheme.typography.labelMedium)
              }
              for (item in section.items) TypingRow(item, words, 0) { _: TypingItem, effect: TypingEffect, _ -> perform(effect) }
            }
          }
        }
      }
      Row(
        Modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 480.dp).fillMaxWidth().testTag("list-search-bar"),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
      ) {
        Surface(Modifier.weight(1f).height(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
          Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Icon(Icons.Search, null, tint = colors.onSurface)
            val scroll = rememberScrollState()
            LaunchedEffect(now.query.tokens.size, now.query.text) { scroll.animateScrollTo(scroll.maxValue) }
            // The tokens and the text in one row that scrolls sideways when full, as the session's field.
            BoxWithConstraints(Modifier.weight(1f)) {
              val room = constraints.maxWidth
              Layout(
                content = {
                  for (token in now.query.tokens) {
                    val text = said.token?.let { strings.get(it, "name" to token.name) } ?: token.name
                    TokenChip(
                      ShownToken(token.id, text, null, "list-token-${token.id}", Icons.Person, null), token.id == chosen, words,
                      { if (chosen == token.id) { chosen = null; set(query.remove(token.id)) } else chosen = token.id },
                      { chosen = null; set(query.remove(token.id)) },
                    )
                  }
                  Box(contentAlignment = Alignment.CenterStart) {
                    if (now.query.text.isEmpty() && now.query.tokens.isEmpty()) {
                      Text(strings.get(said.placeholder), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    BasicTextField(
                      field, Modifier.fillMaxWidth().testTag("list-search-field").focusRequester(focus).onFocusChanged { isOpen = it.isFocused },
                      inputTransformation = mark,
                      textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                      cursorBrush = SolidColor(colors.primary),
                      keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Search),
                      onKeyboardAction = {
                        // `@` with one person offered picks them, and the keyboard stays; otherwise it goes.
                        if (query.people != null) {
                          val rows = sections.firstOrNull()?.items.orEmpty()
                          rows.singleOrNull()?.primary?.let(::perform)
                        } else {
                          hide()
                        }
                      },
                      lineLimits = TextFieldLineLimits.SingleLine,
                    )
                  }
                },
                modifier = Modifier.horizontalScroll(scroll),
              ) { measurables, _ ->
                val gap = 6.dp.roundToPx()
                val chips = measurables.dropLast(1).map { it.measure(Constraints()) }
                val used = chips.sumOf { it.width + gap }
                val width = maxOf(room - used, 96.dp.roundToPx())
                val text = measurables.last().measure(Constraints(minWidth = width, maxWidth = width))
                val height = maxOf(text.height, chips.maxOfOrNull { it.height } ?: 0)
                layout(used + width, height) {
                  var x = 0
                  for (chip in chips) {
                    chip.placeRelative(x, (height - chip.height) / 2)
                    x += chip.width + gap
                  }
                  text.placeRelative(x, (height - text.height) / 2)
                }
              }
            }
            // The text and every person, in one tap (issue 1420).
            if (now.query.text.isNotEmpty() || now.query.tokens.isNotEmpty()) RoundButton(Icons.Close, words.clearAll, "list-search-clear-text") { set(ListQuery()) }
          }
        }
        Surface(Modifier.size(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
          RoundButton(Icons.Close, words.close, "list-search-close", Modifier.size(56.dp)) {
            hide()
            onClose()
          }
        }
      }
    }
  }
}

@Composable
private fun ring() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
