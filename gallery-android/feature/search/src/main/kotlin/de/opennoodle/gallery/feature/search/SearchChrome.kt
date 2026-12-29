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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import de.opennoodle.gallery.core.rest.search.TypingModel
import de.opennoodle.gallery.core.rest.search.withouts
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.OnBack
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.key
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import de.opennoodle.gallery.ui.design.components.Confirm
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import androidx.compose.material3.SnackbarHostState
import de.opennoodle.gallery.ui.design.components.ToastHost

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
 * The bottom of a search: the field, 56 dp, with the filters' tokens and the page's placeholder, and the round ✕
 * that ends the search, which hides the keyboard instead while typing is open with anything asked, typed or selected. Return runs
 * what typing says. [typing] is the session's; without it the field has one of its own.
 */
@Composable
fun SearchBar(model: SearchModel, onClose: () -> Unit, modifier: Modifier = Modifier, selected: Int = 0, typing: TypingModel? = null) {
  val work = rememberCoroutineScope()
  val ui = remember(typing) { TypingUi(typing ?: TypingModel(work)) }
  SearchBar(model, onClose, ui, modifier, selected)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchBar(model: SearchModel, onClose: () -> Unit, ui: TypingUi, modifier: Modifier = Modifier, selected: Int = 0) {
  val words = Words(LocalStrings.current)
  val text by ui.model.text.collectAsStateWithLifecycle()
  val panel by ui.model.panel.collectAsStateWithLifecycle()
  val state by model.state.collectAsStateWithLifecycle()
  val keys = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val colors = MaterialTheme.colorScheme
  val hide = rememberHide()
  // Back closes the keyboard first, back to the bar with the tokens kept. The system's own Back hides a soft keyboard by
  // itself: typing closes with it.
  OnBack(BackLayer.Typing, ui.isOpen, hide)
  // The search moved to another page: the keyboard goes, and the page shows what it found.
  var searched by remember { mutableStateOf(model) }
  LaunchedEffect(model) {
    if (searched !== model) hide()
    searched = model
  }
  val ime = WindowInsets.isImeVisible
  var hadIme by remember { mutableStateOf(false) }
  LaunchedEffect(ime) {
    if (hadIme && !ime && ui.isOpen) focus.clearFocus()
    hadIme = ime
  }
  LaunchedEffect(ui.isOpen) { if (!ui.isOpen) ui.model.closePanel() }
  // An action ran, or an add was done: the keyboard goes and the results show.
  LaunchedEffect(ui) { ui.model.finished.collect { hide() } }
  // The dock's Search and the selection bar's: typing opens at once, after the keyboard went for the page the search opened on.
  val wanted by ui.model.wanted.collectAsStateWithLifecycle()
  LaunchedEffect(model, wanted) {
    if (!wanted) return@LaunchedEffect
    androidx.compose.runtime.withFrameNanos { }
    ui.focus.requestFocus()
    keys?.show()
    ui.model.opened()
  }
  Row(
    modifier.navigationBarsPadding().imePadding()
      .padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 480.dp).fillMaxWidth().testTag("search-bar"),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
  ) {
    Surface(Modifier.weight(1f).height(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
      Row(Modifier.padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.Search, null, tint = colors.onSurface)
        TypingField(model, ui, selected, hide, Modifier.weight(1f))
        // The text and every filter, in one tap: the way to start the search over (issue 1420). The round button beside the field
        // closes search.
        if (text.isNotEmpty() || !state.isEmpty) {
          RoundButton(Icons.Close, words.clearAll, "search-clear-text") {
            ui.model.type("")
            model.update { SearchState() }
          }
        }
      }
    }
    Surface(Modifier.size(56.dp), CircleShape, colors.surfaceContainerHigh, shadowElevation = 9.dp, border = ring()) {
      // An unused search is left in one tap, though it opened with the keyboard.
      val unused = text.isEmpty() && panel == null && state.isEmpty && selected == 0
      if (ui.isOpen && !unused) {
        RoundButton(Icons.KeyboardHide, words.hideKeyboard, "search-hide-keyboard", Modifier.size(56.dp), onClick = hide)
      } else {
        RoundButton(Icons.Close, words.close, "search-close", Modifier.size(56.dp)) {
          hide()
          onClose()
        }
      }
    }
  }
}

/**
 * A photo opened over the page that is searched puts the keyboard away, which stood on the photo. It is not back when the photo is
 * closed; what is typed and every filter are. [isOpen] reads snapshot state.
 */
@Composable
fun PhotoPutsKeyboardAway(typing: TypingModel, isOpen: () -> Boolean) {
  val reads by rememberUpdatedState(isOpen)
  LaunchedEffect(typing) { snapshotFlow { reads() }.collect { if (it) typing.scrolled() } }
}

/**
 * The bottom of a search with its filters: the quick bar above the field and its ✕, while typing the panel on it until something is
 * typed and then in its place, the Filters page over everything while it is open, and a widget's picker over all of them while one
 * is open. [typing] is the session's. An open picker, panel or Filters page is not kept across process death.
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
  typing: TypingModel? = null,
  /** What moves dropped, said in a toast above the bar. */
  dropped: Flow<SearchDropped> = emptyFlow(),
  /** What actions from the field came to, said the same way. */
  said: Flow<String> = emptyFlow(),
  /** "Add all 6,000 results?" while it is asked. */
  asking: SearchQuestion? = null,
  /** The selection's bar, standing where the quick bar was while photos are selected; null: none, the field stays alone. */
  selectionBar: (@Composable () -> Unit)? = null,
) {
  var picker by remember(model) { mutableStateOf(opened) }
  var filters by remember(model) { mutableStateOf(filtersOpened) }
  // Opened by a long press on a quick filter: in edit mode.
  var editing by remember(model) { mutableStateOf(filtersEditing) }
  var button by remember { mutableStateOf<Rect?>(null) }
  val work = rememberCoroutineScope()
  val ui = remember(typing) { TypingUi(typing ?: TypingModel(work)) }
  val keyboard = WindowInsets.isImeVisible
  val policy = LocalMotionPolicy.current
  val hide = rememberHide()
  val text by ui.model.text.collectAsStateWithLifecycle()
  val panel by ui.model.panel.collectAsStateWithLifecycle()
  val hasRoom = hasRoomForQuickBar()
  // A filter opened from above the keyboard puts it away, and gives it back as it closes; opened without it, it leaves it down.
  val keys = LocalSoftwareKeyboardController.current
  var resumes by remember(model) { mutableStateOf(false) }
  fun cover() {
    if (ui.isOpen) resumes = true
    hide()
  }
  fun uncover() {
    if (!resumes) return
    resumes = false
    ui.focus.requestFocus()
    keys?.show()
  }
  Box(modifier.fillMaxSize()) {
    Column(
      // The panel stands at most up to the Header's foot (y 106).
      Modifier.align(Alignment.BottomCenter).fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).padding(top = 74.dp)
        .widthIn(max = 512.dp).fillMaxWidth().rising(),
      Arrangement.Bottom,
    ) {
      AnimatedVisibility(
        ui.isOpen, Modifier.weight(1f, fill = false),
        enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it / 4 } + fadeIn(policy.fade()),
        exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it / 4 } + fadeOut(policy.fade()),
      ) { TypingPanel(model, ui, selected) }
      AnimatedVisibility(
        !keyboard && !ui.isOpen && selected > 0 && selectionBar != null, Modifier.align(Alignment.CenterHorizontally),
        enter = slideInVertically(policy.movement(Spring.ChromeIn)) { it / 2 } + fadeIn(policy.fade()),
        exit = slideOutVertically(policy.movement(Spring.ChromeOut)) { it / 2 } + fadeOut(policy.fade()),
      ) { selectionBar?.invoke() }
      AnimatedVisibility(
        selected == 0 && hasRoom && (!ui.isOpen || (text.isEmpty() && panel == null)), Modifier.padding(start = 16.dp, top = 8.dp),
        // Its height comes and goes with it: the panel on it does not jump as it takes its place.
        enter = expandVertically(policy.movement(Spring.ChromeOut), Alignment.Top, clip = false) + fadeIn(policy.fade()),
        exit = shrinkVertically(policy.movement(Spring.ChromeOut), Alignment.Top, clip = false) + fadeOut(policy.fade()),
      ) {
        // A toggle leaves the keyboard up; a picker and the Filters page put it away while they are open.
        QuickBar(
          model, { cover(); editing = false; filters = true }, { cover(); picker = it }, onEdit = { cover(); editing = true; filters = true },
          onFiltersAt = { button = it },
        )
      }
      SearchBar(model, onClose, ui, selected = selected)
    }
    val toasts = remember { SnackbarHostState() }
    val strings = LocalStrings.current
    LaunchedEffect(dropped) { dropped.collect { toasts.showSnackbar(Words(strings).dropped(it)) } }
    LaunchedEffect(said) { said.collect { toasts.showSnackbar(it) } }
    // 8 dp above the quick bar: 166 dp from the screen's foot, with the gesture inset's 24.
    ToastHost(toasts, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 142.dp))
    FlightLayer(ui)
    // The keyboard is asked for as the last of them starts to leave, so that it rises while they go. Asked again once closed: a tap on
    // the same filter while it leaves puts the keyboard away, and does not open it again.
    if (filters) key(editing) {
      FiltersPage(
        model, button, onClose = { filters = false; if (picker == null) uncover() }, onPicker = { picker = it }, startsEditing = editing,
        onLeave = { if (picker == null) uncover() },
      )
    }
    picker?.let { open ->
      key(open) {
        SearchPicker(
          model, open, onLeave = { if (picker == open && !filters) uncover() },
          onClose = {
            if (picker == open) {
              picker = null
              if (!filters) uncover()
            }
          },
        )
      }
    }
    // Declining leaves the panel as it was and adds nothing.
    asking?.let { question ->
      val words = Words(strings)
      Confirm(
        words.addAllAsk(question.count), "", words.add, onConfirm = { question.answer.complete(true) }, onDismiss = { question.answer.complete(false) },
      )
    }
  }
}

/** The focus out of the field and the keyboard away. */
@Composable
private fun rememberHide(): () -> Unit {
  val keys = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  return remember(keys, focus) {
    {
      focus.clearFocus()
      keys?.hide()
    }
  }
}

/** The window has the height for the quick bar over the field and the keyboard: a phone lying down with it up does not. */
@Composable
private fun hasRoomForQuickBar(): Boolean {
  val density = LocalDensity.current
  val window = LocalWindowInfo.current
  val ime = WindowInsets.ime
  val has by remember(density, window, ime) {
    derivedStateOf { window.containerSize.height - ime.getBottom(density) >= with(density) { WITH_QUICK_BAR.roundToPx() } }
  }
  return has
}

/** The page's title and the status bar, the quick bar, the field. */
private val WITH_QUICK_BAR = (74 + 24 + 64 + 72).dp

/** Rises into place and fades in as search opens, once; with reduced motion it only fades. */
@Composable
internal fun Modifier.rising(): Modifier {
  val policy = LocalMotionPolicy.current
  val risen = remember { Animatable(if (policy.reduced) 1f else 0f) }
  val shown = remember { Animatable(0f) }
  LaunchedEffect(Unit) {
    launch { risen.animateTo(1f, policy.movement(Spring.ChromeIn)) }
    policy.fading { shown.animateTo(1f, policy.fade()) }
  }
  return offset { IntOffset(0, ((1 - risen.value) * RISE.toPx()).roundToInt()) }.graphicsLayer { alpha = shown.value.coerceIn(0f, 1f) }
}

/** How far below its place the field starts. */
private val RISE = 56.dp

/**
 * What lies over the page's photos while it is searched: the previous answer dimmed while the next is asked,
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
      // One button: the filter to drop that brings back the most photos, where the loaded options can count it; else Clear filters.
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
 * The count in the page's title: "Searching…", "412 photos", "38 matches", "· Months" outside All. Its menu chooses
 * Show (Years, Months, All, where the page has them; only All while sorted by relevance) and Sort. With photos selected it reads "12 selected".
 */
@Composable
fun SearchCount(
  model: SearchModel, grouping: GroupingControl?, modifier: Modifier = Modifier, selected: Int = 0,
  /** The page's own count while it shows its own photos, the search asking nothing yet; null: the search's. */
  ownCount: Int? = null,
) {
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
        // While photos are selected it counts them.
        when {
          selected > 0 -> words.selected(selected)
          ownCount != null -> words.count(false, ownCount, model.scope, state, shown)
          else -> words.count(told.busy, told.total, model.scope, state, shown, failed = told.failed)
        },
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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
