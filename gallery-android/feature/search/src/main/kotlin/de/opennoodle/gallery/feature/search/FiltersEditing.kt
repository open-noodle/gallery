package de.opennoodle.gallery.feature.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.search.Autoscroll
import de.opennoodle.gallery.core.rest.search.GapChooser
import de.opennoodle.gallery.core.rest.search.GridGeometry
import de.opennoodle.gallery.core.rest.search.GridPoint
import de.opennoodle.gallery.core.rest.search.PackedWidget
import de.opennoodle.gallery.core.rest.search.SearchLayout
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetEntry
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.grid.EditNumbers
import de.opennoodle.gallery.ui.design.grid.Gap
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.hypot

// The Filters page's own parts of edit mode (iOS `FiltersEditing.swift`): the search bar's quick filters, arranged above the widgets.
// Everything else edit mode draws (the lift, the gap, the badges, the handles, the menu, Hidden and Reset) is the widget grid's
// engine's (`ui:design`'s `grid`, #1425).

/** The prefix of the Filters page's test tags, which the engine's parts take too. */
internal const val PAGE = "filters"

// ---- The quick filters in edit mode (BarScreen's rows)

/**
 * The search bar's quick filters: the Filters symbol fixed first at half alpha, then each icon, 40 dp on
 * `surfaceContainerHigh`, with a 20 dp red −. An icon held 150 ms is carried along the row, by the same gap rule as the widgets;
 * its place shows the dashed gap.
 */
@Composable
internal fun QuickEditRow(editor: LayoutEditor, words: Words, announce: (String) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val haptics = LocalHaptics.current
  val density = LocalDensity.current
  val pitchDp = ICON + 4.dp
  val pitch = with(density) { pitchDp.toPx() }
  var lifted by remember { mutableStateOf<SearchWidgetId?>(null) }
  var order by remember { mutableStateOf<List<SearchWidgetId>?>(null) }
  var dx by remember { mutableStateOf(0f) }
  var from by remember { mutableStateOf(0) }
  var gap by remember { mutableStateOf<GapChooser?>(null) }
  val shown = order ?: editor.quick
  // Every frame while an icon is held, as the widgets' gap: it moves once a place has stayed nearest long enough, finger moving or not.
  val held = lifted
  LaunchedEffect(held) {
    if (held == null) return@LaunchedEffect
    while (true) {
      withFrameNanos { now ->
        val chooser = gap ?: return@withFrameNanos
        val line = order ?: return@withFrameNanos
        val centre = from * pitch + dx
        val distances = line.indices.map { kotlin.math.abs(centre - it * pitch).toDouble() }
        if (chooser.update(distances, now / 1e6)) {
          haptics.play(Haptic.FastTick)
          order = line.toMutableList().apply { remove(held); add(chooser.index, held) }
        }
      }
    }
  }
  val current by rememberUpdatedState(editor.quick)
  Box(
    Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(MaterialTheme.shapes.medium).background(colors.surfaceContainer)
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          // The Filters symbol stands first; a − takes its own taps.
          val start = ((down.position.x - SIDE.toPx()) / pitch).toInt() - 1
          val ids = current
          if (start !in ids.indices) return@awaitEachGesture
          val slop = EditNumbers.SLOP.toPx()
          val early = withTimeoutOrNull(EditNumbers.HOLD_MS) {
            while (true) {
              val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull true
              if (!change.pressed || (change.position - down.position).getDistance() > slop) return@withTimeoutOrNull true
            }
            @Suppress("UNREACHABLE_CODE")
            true
          }
          if (early != null) return@awaitEachGesture
          val id = ids[start]
          haptics.play(Haptic.DragStart)
          lifted = id
          order = ids
          from = start
          dx = 0f
          gap = GapChooser(start, EditNumbers.GAP_LEAD.toPx().toDouble(), EditNumbers.GAP_DELAY_MS)
          while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            change.consume()
            if (!change.pressed) break
            dx = change.position.x - down.position.x
          }
          haptics.play(Haptic.End)
          val to = (order ?: ids).indexOf(id)
          lifted = null
          order = null
          gap = null
          if (to != start) editor.moveQuick(id, to)
        }
      }
      .testTag("filters-quick"),
  ) {
    Row(Modifier.padding(horizontal = SIDE, vertical = 12.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
      Box(Modifier.size(ICON).alpha(.5f), Alignment.Center) { Icon(Icons.FilterList, null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
      for (id in shown) key(id) {
        val widget = id.descriptor
        val name = words.key(widget.name)
        if (lifted == id) {
          Box(Modifier.size(ICON)) { Gap("$PAGE-gap", Modifier, CircleShape) }
        } else {
          Box(
            Modifier.size(ICON).clip(CircleShape).background(colors.surfaceContainerHigh)
              .semantics {
                contentDescription = name
                customActions = listOf(
                  CustomAccessibilityAction(words.moveEarlier) { editor.quickEarlier(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveLater) { editor.quickLater(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveToStart) { editor.quickToStart(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.moveToEnd) { editor.quickToEnd(id)?.let { announce(words.position(name, it)) } != null },
                  CustomAccessibilityAction(words.removeWord) { editor.removeQuick(id); true },
                )
              }
              .testTag("quick-edit-${id.wire}"),
            Alignment.Center,
          ) { Icon(widget.symbol.icon(), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
        }
      }
    }
    // The − of each icon, over the row so that its touches reach it outside the icon (20 dp at −6, −6).
    if (lifted == null) {
      shown.forEachIndexed { k, id ->
        key(id) {
          Box(
            Modifier.offset(SIDE + pitchDp * (k + 1) - 6.dp - 6.dp, 12.dp - 6.dp - 6.dp).size(32.dp).clip(CircleShape)
              .clickable(role = Role.Button) {
                haptics.play(Haptic.Tick)
                editor.removeQuick(id)
              }
              .semantics { contentDescription = "${words.removeWord} ${words.key(id.descriptor.name)}" }.testTag("quick-remove-${id.wire}"),
            Alignment.Center,
          ) {
            Box(Modifier.size(20.dp).clip(CircleShape).background(colors.surface), Alignment.Center) {
              Icon(Icons.RemoveCircle, null, Modifier.size(20.dp), tint = colors.error)
            }
          }
        }
      }
    }
    // The lifted icon, under the finger along the row.
    lifted?.let { id ->
      Box(
        Modifier.offset { IntOffset((SIDE.toPx() + pitch * (from + 1) + dx).toInt(), 12.dp.roundToPx()) }.size(ICON)
          .graphicsLayer {
            scaleX = EditNumbers.LIFT
            scaleY = EditNumbers.LIFT
            shadowElevation = EditNumbers.LIFT_SHADOW.toPx()
            shape = CircleShape
            clip = true
          }
          .background(colors.surfaceContainerHigh),
        Alignment.Center,
      ) { Icon(id.descriptor.symbol.icon(), null, Modifier.size(24.dp), tint = colors.onSurfaceVariant) }
    }
  }
}

private val SIDE = 8.dp
private val ICON = 40.dp

/** The five-limit note: `onSurfaceVariant`, `error` once an add was refused, said again then (polite live region). */
@Composable
internal fun LimitNote(text: String, refused: Boolean) {
  val colors = MaterialTheme.colorScheme
  Text(
    text,
    Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp).testTag("filters-quick-full").semantics {
      liveRegion = LiveRegionMode.Polite
      if (refused) error(text)
    },
    style = MaterialTheme.typography.bodySmall, color = if (refused) colors.error else colors.onSurfaceVariant,
  )
}

