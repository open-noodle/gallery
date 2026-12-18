package de.opennoodle.gallery.feature.search

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import de.opennoodle.gallery.core.rest.search.SearchQuickBar
import de.opennoodle.gallery.ui.design.components.Confirm
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.ToastHost
import de.opennoodle.gallery.ui.design.shell.OnBack
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.activeWidgets
import de.opennoodle.gallery.ui.design.components.LargePage
import de.opennoodle.gallery.ui.design.grid.AddRow
import de.opennoodle.gallery.ui.design.grid.EditFrames
import de.opennoodle.gallery.ui.design.grid.EditGestures
import de.opennoodle.gallery.ui.design.grid.EditHeading
import de.opennoodle.gallery.ui.design.grid.EditWords
import de.opennoodle.gallery.ui.design.grid.Gap
import de.opennoodle.gallery.ui.design.grid.GridWords
import de.opennoodle.gallery.ui.design.grid.HideBadge
import de.opennoodle.gallery.ui.design.grid.LiftedCopy
import de.opennoodle.gallery.ui.design.grid.ResetRow
import de.opennoodle.gallery.ui.design.grid.ResizeHandle
import de.opennoodle.gallery.ui.design.grid.SizePill
import de.opennoodle.gallery.ui.design.grid.WidgetGrid
import de.opennoodle.gallery.ui.design.grid.WidgetMenu
import de.opennoodle.gallery.ui.design.grid.editFrame
import de.opennoodle.gallery.ui.design.grid.holdForMenu
import de.opennoodle.gallery.ui.design.grid.inert
import de.opennoodle.gallery.ui.design.grid.liftingWidgets
import de.opennoodle.gallery.ui.design.grid.overlapped
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.QuietButton
import de.opennoodle.gallery.ui.design.components.largePageTop
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.LocalTabRoot
import de.opennoodle.gallery.ui.design.shell.LocalTitleSlot
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The Filters page (iOS `FiltersPage`): every filter as a widget on a grid of four columns (two at large text),
 * where [SearchLayout]'s packer puts it, in the standard [LargePage]. Values inside a widget apply at once; anywhere else on it opens
 * its picker over the page ([onPicker]), or flips a toggle. It grows out of the Filters button ([origin], in the window) and "Show N
 * photos" closes it onto the results ([onClose]); Back shrinks it back into the button as the gesture goes. It names no widget: it
 * draws the layout through the catalogue.
 *
 * Edit (or a widget's long-press menu, or a long press on a quick filter: [startsEditing]) arranges it: widgets move, change
 * size and hide; the search bar's quick filters are arranged above them; Hidden and Reset below. Each change is saved at once as
 * `searchLayout` ([LayoutEditor]); Hide and Reset offer Undo in a toast.
 */
@Composable
fun FiltersPage(
  model: SearchModel, origin: Rect?, onClose: () -> Unit, onPicker: (SearchWidgetId) -> Unit, modifier: Modifier = Modifier, startsEditing: Boolean = false,
) {
  val strings = LocalStrings.current
  val words = Words(strings)
  // The engine's words and tags: exactly the Filters page's own.
  val gridWords = GridWords(
    PAGE, { words.key(it.name) }, words::sizeLabel, words::sizeSpoken, tr(S.search_edit_filters), tr(S.size), tr(S.search_edit_hide),
    tr(S.search_edit_reset_layout_ask),
  )
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val scope = rememberCoroutineScope()
  val state by model.state.collectAsStateWithLifecycle()
  val options by model.options.collectAsStateWithLifecycle()
  val states by model.widgetStates.collectAsStateWithLifecycle()
  val answer by model.answer.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val columns = gridColumns()
  val cell = cellHeight()
  val editor = remember(model) { LayoutEditor(model.layout.value) { next -> model.prefs { it.copy(searchLayout = next.toStore) } } }
  val gestures = remember(model) { EditGestures<SearchWidgetId>(density, haptics) }
  val scroll = rememberScrollState()
  var editing by remember { mutableStateOf(startsEditing) }
  var addsQuick by remember { mutableStateOf(false) }
  var refused by remember { mutableStateOf(false) }
  var asksReset by remember { mutableStateOf(false) }
  var menu by remember { mutableStateOf<SearchWidgetId?>(null) }
  var announcement by remember { mutableStateOf("") }
  var page by remember { mutableStateOf(Offset.Zero) }
  val toasts = remember { SnackbarHostState() }
  editor.shown = states.keys
  editor.columns = columns
  gestures.columns = columns
  gestures.cell = cell
  gestures.gap = GAP
  gestures.inset = OUTSET
  gestures.scroll = scroll
  gestures.dropped = { order -> editor.arrange(order) }
  gestures.resized = { id, size -> editor.resize(id, size) }
  gestures.stepped = { id -> editor.stepSize(id) }
  val base = editor.layout.drawn { it in states }
  val entries = gestures.entries(base)
  val packed = SearchLayout.pack(entries, columns)
  val undo = tr(S.undo)
  fun toast(text: String, before: SearchLayout) {
    scope.launch {
      toasts.currentSnackbarData?.dismiss()
      if (toasts.showSnackbar(text, undo, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) editor.restoreTo(before)
    }
  }
  fun enter() {
    haptics.play(Haptic.Tick)
    menu = null
    editing = true
  }
  // Never in the middle of a drag.
  fun leave() {
    if (gestures.isBusy) return
    editing = false
    addsQuick = false
    refused = false
  }
  fun hide(id: SearchWidgetId) {
    haptics.play(Haptic.Tick)
    menu = null
    val before = editor.hide(id) ?: return
    toast(strings.get(S.search_edit_hidden_toast, "name" to words.key(id.descriptor.name)), before)
  }
  fun addQuick(id: SearchWidgetId) {
    if (editor.addQuick(id)) {
      haptics.play(Haptic.Tick)
    } else {
      haptics.play(Haptic.Reject)
      refused = true
    }
  }
  LaunchedEffect(editor.isQuickFull) { if (!editor.isQuickFull) refused = false }
  // Edit mode entered by carrying a widget out of its menu: the quick filters come in above the grid, which stays under the finger.
  var anchor by remember { mutableStateOf<Float?>(null) }
  LaunchedEffect(anchor) {
    val was = anchor ?: return@LaunchedEffect
    withFrameNanos { }
    withFrameNanos { }
    scroll.dispatchRawDelta(gestures.origin.y - was)
    anchor = null
  }
  EditFrames(gestures)
  OnBack(BackLayer.Editing, editing && !gestures.isBusy) { leave() }
  Grown(origin, onClose, modifier.testTag("filters-page"), canClose = !editing, onEscape = { if (editing) leave() else it() }) { close ->
    CompositionLocalProvider(LocalTabRoot provides null, LocalTitleSlot provides null) {
      LargePage(
        tr(S.filters), onBack = { if (editing) leave() else close() },
        modifier = Modifier.onGloballyPositioned { page = it.positionInRoot() },
        actions = {
          if (!editing && state.activeWidgets(model.scope).isNotEmpty()) {
            QuietButton(words.clear, "filters-clear") {
              haptics.play(Haptic.Tick)
              model.update { it.copy(filters = Filters()) }
            }
          }
          if (editing) {
            RoundButton(Icons.Check, tr(S.done), "filters-done", tint = MaterialTheme.colorScheme.primary) { leave() }
          } else {
            RoundButton(Icons.Edit, tr(S.edit), "filters-edit") { enter() }
          }
        },
      ) {
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Column(
          Modifier.fillMaxSize()
            // A tap on empty space leaves edit mode; a scroll does not.
            .pointerInput(Unit) {
              awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                val up = waitForUpOrCancellation()
                if (up != null && !up.isConsumed && editing) leave()
              }
            }
            .verticalScroll(scroll).onGloballyPositioned { gestures.viewport = it.boundsInRoot() }
            .padding(top = largePageTop() - OUTSET, bottom = bottom + if (editing) 48.dp else SHOW_ROOM),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          // What follows stands in the grid's empty edge (the badges' room), so that the heading keeps its own 8 dp.
          if (editing) Column(Modifier.widthIn(max = MAX_WIDTH + 48.dp).fillMaxWidth().overlapped(bottom = OUTSET).padding(start = 24.dp, end = 24.dp, top = OUTSET)) {
            run {
              EditHeading(tr(S.search_edit_quick_title), first = true)
              QuickEditRow(editor, words) { announcement = it }
              val addable = SearchWidgetId.entries.filter { it in states && it !in editor.layout.quickIds }
              if (addable.isNotEmpty()) {
                Group(Modifier.padding(top = 8.dp)) {
                  AddRow(tr(S.search_edit_add_quick), "quick-add", null, editor.isQuickFull, primary = true, onAdd = {
                    haptics.play(Haptic.Tick)
                    addsQuick = !addsQuick
                  })
                  if (addsQuick) for (id in addable) AddRow(words.key(id.descriptor.name), "quick-add-${id.wire}", id.descriptor.symbol.icon(), editor.isQuickFull, { addQuick(id) })
                }
              }
              if (editor.isQuickFull) LimitNote(tr(S.search_edit_quick_full, "count" to SearchQuickBar.MOST), refused)
              EditHeading(tr(S.search_edit_widgets))
            }
          }
          // The badges reach 20 dp past the grid's edges: the grid leaves that room around it, so that their touches are inside it.
          Box(
            Modifier.widthIn(max = MAX_WIDTH + OUTSET * 2).fillMaxWidth().padding(horizontal = 24.dp - OUTSET).onGloballyPositioned { gestures.grid = it }
              .liftingWidgets(gestures, { gestures.entries(editor.layout.drawn { it in editor.shown }) }, { editing }),
          ) {
            WidgetGrid(packed, columns, cell, PAGE, GAP, inset = OUTSET) { p, place ->
              val shown = states[p.id] ?: return@WidgetGrid
              val entry = WidgetEntry(p.id, p.size)
              val name = words.key(p.id.descriptor.name)
              var slot by remember { mutableStateOf<LayoutCoordinates?>(null) }
              Box(
                place.onGloballyPositioned { slot = it }
                  .editFrame(
                    editing && gestures.lift?.id != p.id, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium,
                    resizing = gestures.resize?.takeIf { it.moved }?.id == p.id, accent = MaterialTheme.colorScheme.primary,
                  )
                  .holdForMenu(
                    isEditing = { editing },
                    at = { slot },
                    onMenu = {
                      haptics.play(Haptic.LongPress)
                      menu = p.id
                    },
                    onDragOut = { finger ->
                      menu = null
                      anchor = gestures.origin.y
                      editing = true
                      gestures.began(gestures.entries(editor.layout.drawn { it in editor.shown }), p.id, finger)
                    },
                    onMove = gestures::moved,
                    onUp = gestures::drop,
                  ),
              ) {
                if (gestures.lift?.id == p.id) {
                  Gap("$PAGE-gap")
                } else {
                  WidgetCard(
                    model, entry, shown, state, options, words, isEditing = editing, onOpen = { onPicker(p.id) }, modifier = Modifier.fillMaxSize(),
                    editing = if (!editing) null else EditWords(
                      words.sizeSpoken(entry.size, columns),
                      listOf(
                        CustomAccessibilityAction(words.moveEarlier) { editor.moveEarlier(p.id)?.let { announcement = words.position(name, it) } != null },
                        CustomAccessibilityAction(words.moveLater) { editor.moveLater(p.id)?.let { announcement = words.position(name, it) } != null },
                        CustomAccessibilityAction(words.moveToStart) { editor.moveToStart(p.id)?.let { announcement = words.position(name, it) } != null },
                        CustomAccessibilityAction(words.moveToEnd) { editor.moveToEnd(p.id)?.let { announcement = words.position(name, it) } != null },
                        CustomAccessibilityAction(tr(S.search_edit_hide)) { hide(p.id); true },
                      ),
                    ),
                  )
                  if (editing) Box(Modifier.matchParentSize().inert())
                }
                WidgetMenu(
                  menu == p.id, { menu = null }, entry, columns, gridWords,
                  onEdit = ::enter,
                  onSize = { size ->
                    menu = null
                    editor.resize(p.id, size)
                  },
                  onHide = { hide(p.id) },
                ) {
                  // Add to search bar or Remove from search bar, Add greyed while the bar is full.
                  val onBar: () -> Unit = {
                    menu = null
                    if (p.id in editor.layout.quickIds) editor.removeQuick(p.id) else addQuick(p.id)
                  }
                  if (p.id in editor.layout.quickIds) {
                    DropdownMenuItem({ Text(tr(S.search_edit_remove_from_bar)) }, onBar, Modifier.testTag("menu-bar"), leadingIcon = { Icon(Icons.RemoveCircle, null) })
                  } else {
                    DropdownMenuItem(
                      { Text(tr(S.search_edit_add_to_bar)) }, onBar, Modifier.testTag("menu-bar"), enabled = !editor.isQuickFull,
                      leadingIcon = { Icon(Icons.AddCircle, null) },
                    )
                  }
                }
              }
            }
            // The − and the handles over every widget, the handles last: where two touch areas overlap, the handle wins.
            if (editing) {
              for (handles in listOf(false, true)) {
                WidgetGrid(packed, columns, cell, PAGE, GAP, inset = OUTSET, grow = OUTSET) { p, place ->
                  if (gestures.lift?.id == p.id) return@WidgetGrid
                  val entry = WidgetEntry(p.id, p.size)
                  Box(place) {
                    if (!handles) {
                      Box(Modifier.align(Alignment.TopStart)) { HideBadge(words.key(p.id.descriptor.name), p.id, gridWords) { hide(p.id) } }
                    } else if (p.id.descriptor.sizes.size > 1) {
                      BoxWithConstraints(Modifier.matchParentSize()) {
                        // The widget in the handle's square: this place is the widget grown by OUTSET, the square at its bottom end.
                        val corner = 48.dp - OUTSET
                        val frame = DpRect(OUTSET + 48.dp - maxWidth, OUTSET + 48.dp - maxHeight, corner, corner)
                        Box(Modifier.align(Alignment.BottomEnd)) {
                          ResizeHandle(gestures, entry, columns, gridWords, frame, GAP) { size ->
                            editor.resize(p.id, size)
                            announcement = words.sizeSpoken(size, columns)
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
          }
          if (editing) {
            Column(Modifier.widthIn(max = MAX_WIDTH + 48.dp).fillMaxWidth().overlapped(top = OUTSET).padding(horizontal = 24.dp)) {
              val hidden = editor.layout.hiddenIds { it in states }
              if (hidden.isNotEmpty()) {
                EditHeading(tr(S.search_edit_hidden))
                Group {
                  for (id in hidden) {
                    AddRow(
                      words.key(id.descriptor.name), "restore-${id.wire}", id.descriptor.symbol.icon(), dim = false,
                      badge = tr(S.search_edit_new).takeIf { id in editor.layout.isNew },
                      onAdd = {
                        haptics.play(Haptic.Tick)
                        editor.restore(id)
                      },
                    )
                  }
                }
              }
              ResetRow(gridWords) { asksReset = true }
            }
          }
        }
        LiftedCopy(gestures, page, gridWords) {
          val id = gestures.lift?.id
          val shown = id?.let { states[it] }
          if (id != null && shown != null) {
            WidgetCard(model, WidgetEntry(id, gestures.lift!!.order.first { it.id == id }.size), shown, state, options, words, isEditing = true, onOpen = {}, modifier = Modifier.fillMaxSize())
          }
        }
        gestures.sizeLabel?.let { size ->
          SizePill(words.sizeLabel(size, columns), gridWords, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 8.dp))
        }
        if (!editing) {
          // "Show N photos" over a short fade of the page's colour (52 high, 24 at the sides, 40 from the bottom).
          val surface = MaterialTheme.colorScheme.surface
          Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(SHOW_FADE + bottom)
              .background(Brush.verticalGradient(0f to surface.copy(alpha = 0f), .4f to surface)),
          )
          val busy = answer == Answer.Searching || total == null
          // A failed answer is no wait: the button reads Show, and the page beneath says what failed and offers Retry.
          MainButton(
            when {
              answer == Answer.Failed -> words.show
              busy -> words.searching
              else -> tr(S.search_mode_show_photos, "count" to (total ?: 0))
            },
            {
              haptics.play(Haptic.Tick)
              close()
            },
            Modifier.align(Alignment.BottomCenter).widthIn(max = MAX_WIDTH).padding(start = 24.dp, end = 24.dp, bottom = bottom + 16.dp).testTag("filters-show"),
          )
        }
        // A toast stands 100 dp from the bottom, 40 in edit mode.
        ToastHost(toasts, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + if (editing) 4.dp else 64.dp))
        // TalkBack hears where a widget went, and the size a handle took.
        Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = announcement })
      }
    }
  }
  if (asksReset) {
    Confirm(
      tr(S.search_edit_reset_layout), tr(S.search_edit_reset_message), tr(S.reset),
      onConfirm = {
        asksReset = false
        haptics.play(Haptic.Confirm)
        editor.reset()?.let { before -> toast(strings.get(S.search_edit_reset_done), before) }
      },
      onDismiss = { asksReset = false },
      danger = true,
    )
  }
}

/** Four columns, two from 1.5 times the text, with the same mapping of sizes. */
@Composable
internal fun gridColumns(): Int = if (LocalDensity.current.fontScale >= LARGE_TEXT) 2 else 4

/** A row of the grid: 64 dp, growing with the text so that the widgets' words fit. */
@Composable
internal fun cellHeight(): Dp = CELL * LocalDensity.current.fontScale.coerceIn(1f, 2f)

/**
 * The page growing out of the Filters button as a container transform on `Photo`, and going back into it when it closes. Back
 * previews that: the page shrinks towards the button with the gesture, and comes back if the gesture is cancelled. Escape closes it
 * too ([onEscape]). Without a button to grow from, or with reduced motion, it fades.
 */
@Composable
private fun Grown(
  origin: Rect?, onClose: () -> Unit, modifier: Modifier,
  /** False in edit mode: neither Back nor Escape closes the page then. */
  canClose: Boolean = true,
  /** Escape: closes the page with what it is given, or leaves edit mode. */
  onEscape: (close: () -> Unit) -> Unit = { it() },
  content: @Composable (close: () -> Unit) -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val closed by rememberUpdatedState(onClose)
  val grown = remember { Animatable(0f) }
  var leaving by remember { mutableStateOf(false) }
  var page by remember { mutableStateOf<Rect?>(null) }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) {
    runCatching { focus.requestFocus() }
    policy.fading { grown.animateTo(1f, policy.movement(Spring.Photo)) }
  }
  // A close that started ends closed. Its shrink can be cut short (a back gesture that was under way moves or is cancelled after the
  // arrow closed the page), and the page then goes at once: left open with [leaving] set, neither its arrow nor Back would close it.
  fun close() {
    if (leaving) return
    leaving = true
    scope.launch {
      try {
        policy.fading { grown.animateTo(0f, policy.movement(Spring.Photo)) }
      } finally {
        closed()
      }
    }
  }
  val escape by rememberUpdatedState(onEscape)
  OnBackGesture(BackLayer.Filters, !leaving && canClose) { gesture ->
    val from = grown.value
    try {
      gesture.collect { if (!leaving) grown.snapTo(from * (1f - it.progress * BACK_SHRINK)) }
    } catch (e: CancellationException) {
      // Back to full size, unless the page is closing by now.
      if (!leaving) scope.launch { grown.animateTo(1f, policy.movement(Spring.Photo)) }
      throw e
    }
    close()
  }
  val corner = with(LocalDensity.current) { CORNER.toPx() }
  Box(
    modifier.fillMaxSize().onGloballyPositioned { page = it.boundsInRoot() }
      .graphicsLayer {
        val p = grown.value
        val at = page
        val button = origin
        if (button != null && at != null && at.width > 0f && !policy.reduced) {
          // From the button's box to the page's, scaled from the top start.
          transformOrigin = TransformOrigin(0f, 0f)
          scaleX = lerp(button.width / at.width, 1f, p)
          scaleY = lerp(button.height / at.height, 1f, p)
          translationX = lerp(button.left - at.left, 0f, p)
          translationY = lerp(button.top - at.top, 0f, p)
          val radius = lerp(corner / scaleX.coerceAtLeast(.01f), 0f, p.coerceIn(0f, 1f))
          shape = RoundedCornerShape(radius)
          clip = true
        } else {
          alpha = p.coerceIn(0f, 1f)
        }
      }
      .background(MaterialTheme.colorScheme.surface)
      .focusRequester(focus).focusable()
      .onPreviewKeyEvent { event ->
        if (event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
          escape(::close)
          true
        } else {
          false
        }
      },
  ) {
    // The page's contents come in once it has grown a little, as a container transform fades them through.
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = ((grown.value - .2f) / .5f).coerceIn(0f, 1f) }) { content(::close) }
  }
}

/** From this font scale the grid has two columns. */
internal const val LARGE_TEXT = 1.5f
private val CELL = 64.dp
internal val GAP = 8.dp
private val MAX_WIDTH = 480.dp
private val SHOW_ROOM = 112.dp
private val SHOW_FADE = 112.dp
/** How far edit mode's badges reach past a widget: their 48 dp touch areas, centred 8 dp outside its corner. */
private val OUTSET = 20.dp
/** The Filters button's round corner, which the page starts from. */
private val CORNER = 24.dp
/** How far a back gesture shrinks the page towards the button before it is let go. */
private const val BACK_SHRINK = .15f
