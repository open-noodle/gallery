package de.opennoodle.gallery.feature.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.rest.search.Query
import de.opennoodle.gallery.core.rest.search.SearchOrder
import de.opennoodle.gallery.core.rest.search.SearchState
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.withouts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.key
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.design.components.EmptyState
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Notice
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.flow.MutableStateFlow

/** How the open search stands, for its chrome. */
internal class Told(val busy: Boolean, val failed: Boolean, val nothing: Boolean, val total: Int?, val ranked: Boolean)

@Composable
private fun told(model: SearchModel): Told {
  val answer by model.answer.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val index by model.index.collectAsStateWithLifecycle()
  val state by model.state.collectAsStateWithLifecycle()
  val shown by (index?.state ?: remember { MutableStateFlow(TimelineState.Loading) }).collectAsStateWithLifecycle()
  val size = (shown as? TimelineState.Ready)?.snapshot?.size
  return Told(
    busy = answer == Answer.Searching, failed = answer == Answer.Failed, nothing = answer == Answer.Nothing,
    total = total ?: size.takeIf { answer == Answer.Shown || answer == Answer.Nothing },
    ranked = state.order == SearchOrder.Relevance,
  )
}

/**
 * The bottom of a search (search spec 4.1): the field, 56 dp, with the query's token and the page's placeholder, and the round ✕
 * that ends the search, which hides the keyboard instead while it is up. Return asks for photos that look like the text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchBar(model: SearchModel, onClose: () -> Unit, modifier: Modifier = Modifier, selected: Int = 0) {
  val words = Words(LocalStrings.current)
  val state by model.state.collectAsStateWithLifecycle()
  var text by rememberSaveable(model) { mutableStateOf("") }
  val keys = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val keyboard = WindowInsets.isImeVisible
  val colors = MaterialTheme.colorScheme
  Row(
    modifier.navigationBarsPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 480.dp).fillMaxWidth().testTag("search-bar"),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
  ) {
    Surface(Modifier.weight(1f).height(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
      Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.Search, null, tint = colors.onSurfaceVariant)
        val query = state.query
        if (query is Query.Text && text.isEmpty()) {
          InputChip(
            selected = false, onClick = { model.update { it.clearQuery() } },
            label = { Text(query.text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(Icons.Close, words.remove(query.text), Modifier.size(18.dp)) },
            modifier = Modifier.testTag("search-token"),
          )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
          if (text.isEmpty() && !(query is Query.Text)) {
            Text(words.hint(model.scope, selected = selected), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          BasicTextField(
            text, { text = it }, Modifier.fillMaxWidth().testTag("search-field"), singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
              onSearch = {
                // Never with empty text (6.1).
                if (text.isNotBlank()) {
                  model.submit(text)
                  text = ""
                }
                keys?.hide()
              },
            ),
          )
        }
        if (text.isNotEmpty()) RoundButton(Icons.Close, words.clearAll, "search-clear-text", Modifier.size(40.dp)) { text = "" }
      }
    }
    Surface(Modifier.size(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
      if (keyboard) {
        RoundButton(Icons.KeyboardHide, tr(S.search_hide_keyboard), "search-hide-keyboard", Modifier.size(56.dp)) {
          focus.clearFocus()
          keys?.hide()
        }
      } else {
        RoundButton(Icons.Close, words.close, "search-close", Modifier.size(56.dp), onClick = onClose)
      }
    }
  }
}

/**
 * The bottom of a search with its filters (search spec 4.1, 4.2, 4.3): the quick bar above the field and its ✕, the Filters page over
 * everything while it is open, and a widget's picker over both while one is open. The bar gives way while the keyboard is up. An open
 * picker and the Filters page are not kept across process death (5.4).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchControls(
  model: SearchModel, onClose: () -> Unit, modifier: Modifier = Modifier, selected: Int = 0,
  /** The picker open at first, for pictures. */
  opened: SearchWidgetId? = null,
  /** The Filters page open at first, and in edit mode, for pictures. */
  filtersOpened: Boolean = false,
  filtersEditing: Boolean = false,
) {
  var picker by remember(model) { mutableStateOf(opened) }
  var filters by remember(model) { mutableStateOf(filtersOpened) }
  // Opened by a long press on a quick filter: in edit mode.
  var editing by remember(model) { mutableStateOf(filtersEditing) }
  var button by remember { mutableStateOf<Rect?>(null) }
  val keyboard = WindowInsets.isImeVisible
  val policy = LocalMotionPolicy.current
  Box(modifier.fillMaxSize()) {
    Column(Modifier.align(Alignment.BottomCenter).widthIn(max = 512.dp).fillMaxWidth()) {
      AnimatedVisibility(
        !keyboard && selected == 0, Modifier.padding(start = 16.dp, top = 2.dp),
        enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it / 2 } + fadeIn(policy.fade()),
        exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it / 2 } + fadeOut(policy.fade()),
      ) {
        QuickBar(
          model, { editing = false; filters = true }, { picker = it }, onEdit = { editing = true; filters = true }, onFiltersAt = { button = it },
        )
      }
      SearchBar(model, onClose, selected = selected)
    }
    if (filters) key(editing) { FiltersPage(model, button, onClose = { filters = false }, onPicker = { picker = it }, startsEditing = editing) }
    picker?.let { open -> key(open) { SearchPicker(model, open, { if (picker == open) picker = null }) } }
  }
}

/**
 * What lies over the page's photos while it is searched (search spec 4.1, A5): the previous answer dimmed while the next is asked,
 * a failure with Retry, or "nothing matches" with Clear filters in place of the page's own empty state.
 */
@Composable
fun SearchMessages(model: SearchModel, modifier: Modifier = Modifier) {
  val words = Words(LocalStrings.current)
  val told = told(model)
  val state by model.state.collectAsStateWithLifecycle()
  val colors = MaterialTheme.colorScheme
  when {
    told.failed -> Box(modifier.fillMaxSize().padding(24.dp), Alignment.Center) {
      Column(Modifier.widthIn(max = 440.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        Notice(words.cannotRead)
        SecondButton(words.retry, model::retry, Modifier.testTag("search-retry"), fill = false)
      }
    }
    told.nothing -> Box(modifier.fillMaxSize().background(colors.surface).testTag("search-nothing")) {
      // One button (A5): the filter to drop that brings back the most photos, where the loaded options can count it; else Clear filters.
      val options by model.options.collectAsStateWithLifecycle()
      val without = state.withouts(model.scope, options).firstOrNull()
      if (without != null) {
        val widget = without.widget.descriptor
        EmptyState(
          Icons.Search, words.noMatches, words.zeroResults, actionTag = "search-without-${widget.id.wire}",
          action = tr(S.search_without_filter, "name" to words.values(widget.accessibilityValue(state.filters)), "count" to without.count),
          onAction = { model.clear(widget.id) },
        )
      } else {
        EmptyState(
          Icons.Search, words.noMatches, words.zeroResults, action = words.clearFilters.takeIf { !state.isEmpty }, actionTag = "search-clear",
          onAction = { model.update { SearchState() } },
        )
      }
    }
    // The last answer stays, dimmed to 0.45, under what is asked now.
    told.busy -> Box(modifier.fillMaxSize().background(colors.surface.copy(alpha = DIMMED)).testTag("search-busy").semantics { liveRegion = LiveRegionMode.Polite })
  }
}

/**
 * The count in the page's title (search spec O1): "Searching…", "412 photos", "38 matches", "· Months" outside All. Its menu chooses
 * Show (Years, Months, All, where the page has them; only All while sorted by relevance) and Sort.
 */
@Composable
fun SearchCount(model: SearchModel, grouping: GroupingControl?, modifier: Modifier = Modifier) {
  val words = Words(LocalStrings.current)
  val haptics = LocalHaptics.current
  val told = told(model)
  val state by model.state.collectAsStateWithLifecycle()
  var open by remember { mutableStateOf(false) }
  val shown = grouping?.current?.takeIf { it != Grouping.All && !told.ranked }?.let { tr(it.label) }
  // Relevance has no dates: All, and the earlier choice again once it is left.
  var before by rememberSaveable { mutableStateOf<Grouping?>(null) }
  LaunchedEffect(told.ranked, grouping) {
    if (grouping == null) return@LaunchedEffect
    if (told.ranked && grouping.current != Grouping.All) {
      before = grouping.current
      grouping.choose(Grouping.All)
    } else if (!told.ranked) {
      before?.let(grouping::choose)
      before = null
    }
  }
  Box(modifier) {
    Row(
      Modifier.clickable(role = Role.Button, onClickLabel = words.show) { open = true }.testTag("search-count"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(
        words.count(told.busy, told.total, model.scope, state, shown), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"), maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Icon(Icons.ArrowDropDown, null)
    }
    DropdownMenu(open, { open = false }, Modifier.testTag("search-count-menu")) {
      if (grouping != null) {
        Heading(words.show)
        for (choice in Grouping.entries) {
          val enabled = !told.ranked || choice == Grouping.All
          Choice(tr(choice.label), grouping.current == choice, enabled, if (!enabled) words.sortedByRelevance else null, "search-show-${choice.name}") {
            haptics.play(Haptic.Tick)
            grouping.choose(choice)
            open = false
          }
        }
      }
      Heading(words.sortTitle)
      for (order in SearchOrder.entries.filter { it != SearchOrder.Relevance || state.isQueryMode }) {
        Choice(words.order(order), state.order == order, true, null, "search-sort-${order.name}") {
          haptics.play(Haptic.Tick)
          model.update { it.order(order) }
          open = false
        }
      }
    }
  }
}

@Composable
private fun Heading(text: String) =
  Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Choice(text: String, selected: Boolean, enabled: Boolean, note: String?, tag: String, onClick: () -> Unit) = DropdownMenuItem(
  text = {
    Column {
      Text(text)
      if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  },
  onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag),
  leadingIcon = { RadioButton(selected, null, enabled = enabled) },
)

/** The dock's ring: 1 dp of outlineVariant at 0.35 (`Dock.kt` Glass). */
@Composable
private fun ring() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))

/** The last answer's photos under a new question: dimmed to 0.45 (iOS `Approved.Search.dimmed`). */
private const val DIMMED = .55f
