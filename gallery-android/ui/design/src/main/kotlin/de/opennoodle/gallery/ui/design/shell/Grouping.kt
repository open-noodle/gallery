package de.opennoodle.gallery.ui.design.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.roundToInt

enum class Grouping(val label: StringKey) {
  Years(S.timeline_grouping_years), Months(S.timeline_grouping_months), All(S.timeline_grouping_all)
}

/** A page's own. [current] is snapshot state. */
interface GroupingControl {
  val current: Grouping

  fun choose(grouping: Grouping)
}

/** Years, Months, All with a sliding highlight. [tail]: how much room its end keeps free, 0 to 1 of a round button's. */
@Composable
fun GroupingRow(control: GroupingControl, modifier: Modifier = Modifier, tail: () -> Float = { 0f }) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val at = remember { Animatable(control.current.ordinal.toFloat()) }
  // On the index, not on pixels: the row narrows while the dock folds.
  LaunchedEffect(control.current) { at.animateTo(control.current.ordinal.toFloat(), policy.movement(Spring.Dock)) }
  Box(modifier.selectableGroup()) {
    Box(
      Modifier.layout { measurable, constraints ->
        val part = (constraints.maxWidth - TAIL.toPx() * tail()) / Grouping.entries.size
        val pad = 4.dp.toPx()
        val highlight = measurable.measure(
          Constraints.fixed((part - pad * 2).roundToInt().coerceAtLeast(1), (constraints.maxHeight - pad * 2).roundToInt().coerceAtLeast(1)),
        )
        layout(constraints.maxWidth, constraints.maxHeight) { highlight.placeRelative((at.value * part + pad).roundToInt(), pad.roundToInt()) }
      }.background(colors.primary, CircleShape),
    )
    for (grouping in Grouping.entries) {
      GroupingPart(
        control, grouping, 14.sp,
        Modifier.layout { measurable, constraints ->
          val part = (constraints.maxWidth - TAIL.toPx() * tail()) / Grouping.entries.size
          val box = measurable.measure(Constraints.fixed(part.roundToInt().coerceAtLeast(1), constraints.maxHeight))
          layout(constraints.maxWidth, constraints.maxHeight) { box.placeRelative((grouping.ordinal * part).roundToInt(), 0) }
        },
      )
    }
  }
}

/** One of the three, in a row or in the rail. Its words shrink before they are cut. */
@Composable
fun GroupingPart(control: GroupingControl, grouping: Grouping, size: TextUnit, modifier: Modifier = Modifier) {
  val policy = LocalMotionPolicy.current
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val selected = control.current == grouping
  val on = animateFloatAsState(if (selected) 1f else 0f, policy.fade(Duration.Quick), label = "on")
  Box(
    modifier.testTag("grouping:$grouping").selectable(selected, source, null, role = Role.Tab) {
      if (!selected) {
        haptics.play(Haptic.Tick)
        control.choose(grouping)
      }
    }.focusRing(source, CircleShape).pressed(source, Press.Control).padding(horizontal = 4.dp),
    Alignment.Center,
  ) {
    BasicText(
      tr(grouping.label), style = LocalTextStyle.current.copy(fontSize = size, lineHeight = 1.2.em, fontWeight = FontWeight.SemiBold),
      color = ColorProducer { lerp(colors.onSurfaceVariant, colors.onPrimary, on.value) },
      maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(5.sp, size, .5.sp),
    )
  }
}

private val TAIL = 44.dp
