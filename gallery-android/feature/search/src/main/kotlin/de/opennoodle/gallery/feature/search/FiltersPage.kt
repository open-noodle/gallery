package de.opennoodle.gallery.feature.search

import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.opennoodle.gallery.core.rest.search.Filters
import de.opennoodle.gallery.core.rest.search.PackedWidget
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.activeWidgets
import de.opennoodle.gallery.ui.design.components.LargePage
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
 * The Filters page (search spec 4.3, O2; iOS `FiltersPage`): every filter as a widget on a grid of four columns (two at large text),
 * where [SearchLayout]'s packer puts it, in the standard [LargePage]. Values inside a widget apply at once; anywhere else on it opens
 * its picker over the page ([onPicker]), or flips a toggle. It grows out of the Filters button ([origin], in the window) and "Show N
 * photos" closes it onto the results ([onClose]); Back shrinks it back into the button as the gesture goes. It names no widget: it
 * draws the layout through the catalogue.
 */
@Composable
fun FiltersPage(model: SearchModel, origin: Rect?, onClose: () -> Unit, onPicker: (SearchWidgetId) -> Unit, modifier: Modifier = Modifier) {
  val words = Words(LocalStrings.current)
  val haptics = LocalHaptics.current
  val state by model.state.collectAsStateWithLifecycle()
  val options by model.options.collectAsStateWithLifecycle()
  val states by model.widgetStates.collectAsStateWithLifecycle()
  val layout by model.layout.collectAsStateWithLifecycle()
  val answer by model.answer.collectAsStateWithLifecycle()
  val total by model.total.collectAsStateWithLifecycle()
  val columns = gridColumns()
  val entries = layout.drawn { it in states }
  val packed = SearchLayout.pack(entries, columns)
  Grown(origin, onClose, modifier.testTag("filters-page")) { close ->
    CompositionLocalProvider(LocalTabRoot provides null, LocalTitleSlot provides null) {
      LargePage(
        tr(S.filters), onBack = close,
        actions = {
          if (state.activeWidgets(model.scope).isNotEmpty()) {
            QuietButton(words.clear, "filters-clear") {
              haptics.play(Haptic.Tick)
              model.update { it.copy(filters = Filters()) }
            }
          }
        },
      ) {
        val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Column(
          Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = largePageTop(), bottom = bottom + SHOW_ROOM).padding(horizontal = 24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Box(Modifier.widthIn(max = MAX_WIDTH).fillMaxWidth()) {
            WidgetGrid(packed, columns, cellHeight()) { p, place ->
              val shown = states[p.id] ?: return@WidgetGrid
              WidgetCard(model, WidgetEntry(p.id, p.size), shown, state, options, words, isEditing = false, onOpen = { onPicker(p.id) }, modifier = place)
            }
          }
        }
        // "Show N photos" over a short fade of the page's colour (10.4: 52 high, 24 at the sides, 40 from the bottom).
        val surface = MaterialTheme.colorScheme.surface
        Box(
          Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(SHOW_FADE + bottom)
            .background(Brush.verticalGradient(0f to surface.copy(alpha = 0f), .4f to surface)),
        )
        val busy = answer == Answer.Searching || total == null
        MainButton(
          if (busy) words.searching else tr(S.search_mode_show_photos, "count" to (total ?: 0)),
          {
            haptics.play(Haptic.Tick)
            close()
          },
          Modifier.align(Alignment.BottomCenter).widthIn(max = MAX_WIDTH).padding(start = 24.dp, end = 24.dp, bottom = bottom + 16.dp).testTag("filters-show"),
        )
      }
    }
  }
}

/** Four columns, two from 1.5 times the text (4.3), with the same mapping of sizes. */
@Composable
internal fun gridColumns(): Int = if (LocalDensity.current.fontScale >= LARGE_TEXT) 2 else 4

/** A row of the grid: 64 dp (A8), growing with the text so that the widgets' words fit. */
@Composable
internal fun cellHeight(): Dp = CELL * LocalDensity.current.fontScale.coerceIn(1f, 2f)

/**
 * The page's grid (10.4): each widget at its packed cell, [cell] high with 8 dp between, the columns sharing the width. A widget that
 * moves or changes size goes there on `Snappy`.
 */
@Composable
internal fun WidgetGrid(packed: List<PackedWidget>, columns: Int, cell: Dp, item: @Composable (PackedWidget, Modifier) -> Unit) {
  val policy = LocalMotionPolicy.current
  BoxWithConstraints(Modifier.fillMaxWidth().testTag("filters-grid")) {
    val pitch = (maxWidth + GAP) / columns
    val rows = packed.maxOfOrNull { it.row + it.rows } ?: 0
    val height by animateDpAsState(if (rows == 0) 0.dp else cell * rows + GAP * (rows - 1), policy.movement(Spring.Snappy), label = "grid")
    Box(Modifier.fillMaxWidth().height(height)) {
      for (p in packed) key(p.id) {
        val x by animateDpAsState(pitch * p.column, policy.movement(Spring.Snappy), label = "x")
        val y by animateDpAsState((cell + GAP) * p.row, policy.movement(Spring.Snappy), label = "y")
        val w by animateDpAsState(pitch * p.columns - GAP, policy.movement(Spring.Snappy), label = "w")
        val h by animateDpAsState((cell + GAP) * p.rows - GAP, policy.movement(Spring.Snappy), label = "h")
        item(p, Modifier.offset { IntOffset(x.roundToPx(), y.roundToPx()) }.size(w, h))
      }
    }
  }
}

/**
 * The page growing out of the Filters button as a container transform on `Photo` (4.3), and going back into it when it closes. Back
 * previews that: the page shrinks towards the button with the gesture, and comes back if the gesture is cancelled. Escape closes it
 * too. Without a button to grow from, or with reduced motion, it fades.
 */
@Composable
private fun Grown(origin: Rect?, onClose: () -> Unit, modifier: Modifier, content: @Composable (close: () -> Unit) -> Unit) {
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
  fun close() {
    if (leaving) return
    leaving = true
    scope.launch {
      policy.fading { grown.animateTo(0f, policy.movement(Spring.Photo)) }
      closed()
    }
  }
  OnBackGesture(BackLayer.Filters, !leaving) { gesture ->
    val from = grown.value
    try {
      gesture.collect { grown.snapTo(from * (1f - it.progress * BACK_SHRINK)) }
    } catch (e: CancellationException) {
      scope.launch { grown.animateTo(1f, policy.movement(Spring.Photo)) }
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
          close()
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
/** The Filters button's round corner, which the page starts from. */
private val CORNER = 24.dp
/** How far a back gesture shrinks the page towards the button before it is let go. */
private const val BACK_SHRINK = .15f
