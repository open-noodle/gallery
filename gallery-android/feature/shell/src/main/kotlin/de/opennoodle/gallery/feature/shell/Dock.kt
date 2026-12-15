package de.opennoodle.gallery.feature.shell

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlin.math.abs
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.FittingText
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.DisplayOptions
import de.opennoodle.gallery.ui.design.shell.DisplayOptionsButton
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.GroupingRow
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.roundToInt

/**
 * The tab bar, with the grouping row above it where [grouping] is there. Scrolling folds both into one row; all geometry
 * hangs on one spring. [steady]: a tablet's bar is small enough to stay, so neither row folds and search is one of its places.
 */
@Composable
internal fun Dock(
  state: BarState,
  grouping: GroupingControl?,
  display: DisplayOptions?,
  folded: Boolean,
  steady: Boolean,
  onTab: (Tab) -> Unit,
  onSearch: () -> Unit,
  /** The circle while folded, or in search. */
  onCircle: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val one = !steady && (folded || state.searching)
  val at = state.at(searchHasPlace = steady)
  val hasRow = grouping != null && !(steady && state.searching)
  val fold = remember { Animatable(if (one) 1f else 0f) }
  val row = remember { Animatable(if (hasRow) 1f else 0f) }
  val search = remember { Animatable(if (state.searching && !steady) 1f else 0f) }
  val pick = remember { Animatable(at.toFloat()) }
  // A finger held on the tabs: where it is, in places (see DockGeometry.at), and the lens it raises.
  var held by remember { mutableStateOf<Float?>(null) }
  val lens = remember { Animatable(0f) }
  val scope = rememberCoroutineScope()
  val haptics = LocalHaptics.current
  val tabChosen = rememberUpdatedState(onTab)
  val searchChosen = rememberUpdatedState(onSearch)
  LaunchedEffect(one) { fold.animateTo(if (one) 1f else 0f, policy.movement(Spring.Dock)) }
  LaunchedEffect(hasRow) { row.animateTo(if (hasRow) 1f else 0f, policy.movement(Spring.Dock)) }
  LaunchedEffect(state.searching, steady) { search.animateTo(if (state.searching && !steady) 1f else 0f, policy.movement(Spring.Dock)) }
  val holding = held != null
  LaunchedEffect(at, holding) { if (!holding) pick.animateTo(at.toFloat(), policy.movement(Spring.Dock)) }
  LaunchedEffect(holding) { lens.animateTo(if (holding) 1f else 0f, policy.movement(Spring.Dock)) }
  if (one && holding) held = null
  // The row keeps its words while it fades.
  var lastGrouping by remember { mutableStateOf(grouping) }
  if (grouping != null) lastGrouping = grouping
  var lastDisplay by remember { mutableStateOf(display) }
  if (display != null || hasRow) lastDisplay = display

  Box(modifier.fillMaxWidth().padding(horizontal = DockSide).testTag("dock"), Alignment.Center) {
    BoxWithConstraints(Modifier.widthIn(max = if (steady) SteadyDockWidth else DockWidth).fillMaxWidth()) {
      val density = LocalDensity.current
      val places = state.places
      val dock = remember(constraints.maxWidth, places.size, state.hasSearch, density) {
        DockGeometry(constraints.maxWidth.toFloat(), places.size, state.hasSearch, density.density)
      }
      val labels = dockLabels(places.map { it.label }, dock.slot)
      Box(Modifier.fillMaxWidth().height(with(density) { dock.height.toDp() })) {
        // Under the tabs' pill until it comes out of it.
        if (state.hasSearch) Glass({ dock.search(fold.value, search.value) }, { if (fold.value > .02f) (1 - search.value).coerceIn(0f, 1f) else 0f }, "dock-search")
        Glass({ dock.tabs(fold.value) }, { 1f }, "dock-tabs")
        Box(
          Modifier.place { dock.highlight(pick.value, fold.value) }.testTag("dock-highlight").graphicsLayer {
            alpha = (1 - fold.value * 2.2f).coerceIn(0f, 1f)
            val scale = mix(1f, .6f, fold.value) * (1 + LensGrowth * lens.value)
            scaleX = scale
            scaleY = scale
          }.background(colors.secondaryContainer, RoundedCornerShape(HighlightRadius)),
        )
        // Every place, Search too, as on iOS: letting go on it opens search, as its tap does.
        val tabs = places.indices.toList()
        val shown = held?.let { tabs.closestTo(it) } ?: at
        Box(
          Modifier.fillMaxSize().selectableGroup().then(
            if (one || tabs.isEmpty()) Modifier else Modifier.pointerInput(dock, places, steady) {
              holdAndSlide(
                dock, tabs,
                onHeld = { place, moved ->
                  val before = held?.let(tabs::closestTo)
                  if (before != null && before != tabs.closestTo(place)) haptics.play(Haptic.Tick)
                  held = place
                  // Put down, it goes to the tab under the finger; slid, it stays under the finger, held to the tabs.
                  val to = if (moved) place.coerceIn(tabs.first().toFloat(), tabs.last().toFloat()) else tabs.closestTo(place).toFloat()
                  scope.launch { pick.animateTo(to, policy.movement(if (moved) Spring.Density else Spring.Dock)) }
                },
                onLet = { place, slid ->
                  held = null
                  if (slid && place != null) places[tabs.closestTo(place)].let { if (it.enabled) it.tab?.let(tabChosen.value) ?: searchChosen.value() }
                },
              )
            },
          ),
        ) {
          places.forEachIndexed { index, place ->
            key(place.tab) {
              DockPlace(
                place, labels, selected = index == at, lit = index == shown && (steady || holding || place.tab != null), compact = one, searching = state.searching && !steady,
                { dock.place(index, fold.value) }, { fold.value }, { search.value },
              ) {
                when {
                  steady -> place.tab?.let(onTab) ?: onSearch()
                  place.tab == null -> onSearch()
                  one -> onCircle()
                  else -> onTab(place.tab)
                }
              }
            }
          }
        }
        lastGrouping?.let { control ->
          val tail = { if (lastDisplay == null) 0f else (1 - fold.value).coerceIn(0f, 1f) }
          Glass({ dock.row(fold.value, search.value) }, { row.value.coerceIn(0f, 1f) }, "dock-row") {
            GroupingRow(control, Modifier.fillMaxSize().then(if (hasRow) Modifier else Modifier.clearAndSetSemantics { }), tail)
          }
          // Apart from the row, so that its menu opens from it.
          lastDisplay?.let { options ->
            if (hasRow) Box(
              Modifier.place { dock.row(fold.value, search.value).let { Rect(it.right - it.height, it.top, it.right, it.bottom) } }.graphicsLayer {
                alpha = (row.value * (1 - fold.value * 2.4f)).coerceIn(0f, 1f)
                val scale = mix(1f, .6f, fold.value)
                scaleX = scale
                scaleY = scale
              }.then(if (one) Modifier.clearAndSetSemantics { } else Modifier),
            ) { DisplayOptionsButton(options, enabled = !one) }
          }
        }
      }
    }
  }
}

@Composable
private fun BoxScope.DockPlace(
  place: Place,
  /** One size for every label, as iOS's tab bar has: see [dockLabels]. */
  labelStyle: TextStyle,
  selected: Boolean,
  lit: Boolean,
  /** The tabs are one circle. */
  compact: Boolean,
  searching: Boolean,
  rect: () -> Rect,
  fold: () -> Float,
  search: () -> Float,
  onTap: () -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val isSearch = place.tab == null
  val source = remember { MutableInteractionSource() }
  val on = animateFloatAsState(if (lit) 1f else 0f, policy.fade(Duration.Quick), label = "on")
  // What has faded into the circle, or left for the row, cannot be pressed and is not read out.
  val gone = compact && if (isSearch) searching else !selected
  val circle = compact && !isSearch
  val unfold = tr(S.expand)
  Box(
    Modifier.place(rect).graphicsLayer {
      val hidden = if (!selected && !isSearch) (fold() * 2.4f).coerceIn(0f, 1f) else 0f
      alpha = (1 - hidden) * (if (isSearch) (1 - search()).coerceIn(0f, 1f) else 1f) * (if (place.enabled) 1f else .35f)
      val scale = 1 - .45f * hidden
      scaleX = scale
      scaleY = scale
    }.then(
      if (gone) Modifier.clearAndSetSemantics { } else Modifier.testTag("tab:${place.tab ?: "Search"}")
        .selectable(selected, source, null, place.enabled, Role.Tab, onTap)
        .semantics {
          contentDescription = place.label
          if (circle) onClick(unfold) { onTap(); true }
        }.focusRing(source, CircleShape).pressed(source, Press.Control),
    ),
    Alignment.Center,
  ) {
    val ink = { lerp(colors.onSurfaceVariant, colors.onSecondaryContainer, on.value) }
    Icon(if (selected) place.on else place.off, null, Modifier.size(26.dp).graphicsLayer { translationY = -8.dp.toPx() * (1 - fold()) }, tint = ink())
    Label(
      place.label, labelStyle, if (selected) FontWeight.SemiBold else FontWeight.Medium, ink,
      Modifier.padding(horizontal = LabelSide).graphicsLayer {
        translationY = 14.dp.toPx()
        alpha = (1 - fold() * 2.6f).coerceIn(0f, 1f)
        val scale = mix(1f, .8f, fold())
        scaleX = scale
        scaleY = scale
      },
    )
  }
}

/** A tab's name: smaller than Material's labelSmall and without its 0.5sp tracking, which spreads German names past their place. */
// design: the tab bar's own label size, as iOS's; no typography role is this small or this tight.
private val DockLabel = TextStyle(fontSize = 10.sp, letterSpacing = 0.sp)

/**
 * The labels' style: [DockLabel], made smaller for all of them alike when one would not fit its place ([slot] px less [LabelSide]
 * on each side), so that the bar reads as one row of words. Measured in the selected weight, the widest.
 */
@Composable
private fun dockLabels(labels: List<String>, slot: Float): TextStyle {
  val measurer = rememberTextMeasurer()
  // As iOS's tab bar: the system's font size leaves the labels as they are until it is large ([FixedUpTo]), and only then do they grow.
  val fontScale = LocalDensity.current.fontScale
  val size = DockLabel.fontSize * (maxOf(fontScale, FixedUpTo) / FixedUpTo / fontScale)
  // design: the label's size follows the font scale only past FixedUpTo, as iOS's tab bar does.
  val base = LocalTextStyle.current.merge(DockLabel).copy(fontSize = size, fontWeight = FontWeight.SemiBold, lineHeight = 1.2.em)
  val room = slot - with(LocalDensity.current) { LabelSide.toPx() } * 2
  val scale = labels.minOfOrNull { label ->
    val width = measurer.measure(label, base, maxLines = 1, softWrap = false).size.width
    if (width <= 0) 1f else room / width
  }?.coerceIn(.5f, 1f) ?: 1f
  // design: shrunk alike for every tab so the widest name keeps to its place on one line.
  return DockLabel.copy(fontSize = size * scale)
}

/** The system font scale up to which the dock's labels keep their size. */
private const val FixedUpTo = 1.3f

/** One line that shrinks before it is cut, and never grows out of its place, however large the font. */
@Composable
internal fun Label(text: String, style: TextStyle, weight: FontWeight, ink: ColorProducer, modifier: Modifier = Modifier) {
  Box(modifier.height(22.dp), Alignment.Center) {
    FittingText(text, LocalTextStyle.current.merge(style).copy(fontWeight = weight, lineHeight = 1.2.em), ink)
  }
}

/** How much the highlight grows under a held finger, like iOS's glass lens. */
private const val LensGrowth = .06f

/** Of these places, the one nearest [place]. */
private fun List<Int>.closestTo(place: Float) = minBy { abs(it - place) }

/**
 * A finger held on the tabs, and slid along them: as iOS's tab bar, the highlight goes under it at once and follows it, and
 * letting go selects the tab under it. A tap is left to the tab's own click, which also serves the screen reader; once the
 * finger slides past the touch slop the slide takes over and the click is cancelled. [onHeld]: where the finger is, in places,
 * and whether it has slid yet. [onLet]: where it was let go, or null where it left the bar (then nothing is selected), and
 * whether it slid.
 */
private suspend fun PointerInputScope.holdAndSlide(
  dock: DockGeometry,
  tabs: List<Int>,
  onHeld: (place: Float, moved: Boolean) -> Unit,
  onLet: (place: Float?, slid: Boolean) -> Unit,
) = awaitEachGesture {
  val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
  val bar = dock.tabs(0f)
  if (down.position.y < bar.top) return@awaitEachGesture
  onHeld(dock.at(down.position.x), false)
  // Far enough above the bar, the finger has left it: letting go there keeps the tab that was selected.
  val away = bar.top - bar.height
  var slid = false
  var last = down.position
  while (true) {
    val event = awaitPointerEvent(PointerEventPass.Initial)
    val change = event.changes.firstOrNull { it.id == down.id }
    if (change == null) { onLet(null, false); break }
    if (!change.pressed) {
      if (slid) change.consume()
      onLet(if (last.y < away) null else dock.at(last.x), slid)
      break
    }
    last = change.position
    if (!slid && abs(change.position.x - down.position.x) > viewConfiguration.touchSlop) slid = true
    if (slid) {
      change.consume()
      onHeld(dock.at(change.position.x), true)
    }
  }
}

/** Sized and placed from a spring, in the layout phase. */
internal fun Modifier.place(rect: () -> Rect) = layout { measurable, constraints ->
  val r = rect()
  val placeable = measurable.measure(Constraints.fixed(r.width.roundToInt().coerceAtLeast(1), r.height.roundToInt().coerceAtLeast(1)))
  layout(constraints.maxWidth, constraints.maxHeight) { placeable.placeRelative(r.left.roundToInt(), r.top.roundToInt()) }
}

/** A tinted pill. Takes the touches that miss what lies on it. Not placed while nothing of it shows. */
@Composable
private fun Glass(rect: () -> Rect, shown: () -> Float, tag: String, content: @Composable BoxScope.() -> Unit = {}) {
  val colors = MaterialTheme.colorScheme
  Box(
    Modifier.layout { measurable, constraints ->
      val r = rect()
      val visible = shown() > 0f
      val placeable = measurable.measure(Constraints.fixed(r.width.roundToInt().coerceAtLeast(1), r.height.roundToInt().coerceAtLeast(1)))
      layout(constraints.maxWidth, constraints.maxHeight) { if (visible) placeable.placeRelative(r.left.roundToInt(), r.top.roundToInt()) }
    }.testTag(tag).graphicsLayer {
      alpha = shown()
      shadowElevation = 9.dp.toPx() * shown()
      shape = CircleShape
      clip = true
    }.drawBehind { drawRect(colors.surfaceContainerHigh) }
      .border(1.dp, colors.outlineVariant.copy(alpha = .35f), CircleShape)
      .pointerInput(Unit) { },
    content = content,
  )
}
