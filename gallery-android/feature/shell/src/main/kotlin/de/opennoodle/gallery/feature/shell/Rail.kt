package de.opennoodle.gallery.feature.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.shell.DisplayOptions
import de.opennoodle.gallery.ui.design.shell.DisplayOptionsButton
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.GroupingPart
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring

internal val RailWidth = 92.dp

/** A phone lying down: the same places, grouping and display options, standing up. Scrolls where even that is too high. */
@Composable
internal fun Rail(
  state: BarState,
  grouping: GroupingControl?,
  display: DisplayOptions?,
  onTab: (Tab) -> Unit,
  onSearch: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val policy = LocalMotionPolicy.current
  val at = state.at(searchHasPlace = true)
  val pick = remember { Animatable(at.toFloat()) }
  LaunchedEffect(at) { pick.animateTo(at.toFloat(), policy.movement(Spring.Dock)) }
  var last by remember { mutableStateOf(grouping) }
  if (grouping != null) last = grouping
  BoxWithConstraints(modifier.fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start)).testTag("rail")) {
    val short = maxHeight < 480.dp
    val item = if (short) 48.dp else 68.dp
    // What a low window leaves, in steps a finger still finds.
    val part = if (short) ((maxHeight - item * state.places.size - 76.dp) / Grouping.entries.size).coerceIn(32.dp, 44.dp) else 44.dp
    Column(
      Modifier.width(RailWidth).verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(vertical = if (short) 4.dp else 14.dp),
      Arrangement.SpaceBetween, Alignment.CenterHorizontally,
    ) {
      Column {
        if (!short) Spacer(Modifier.height(84.dp))
        Box(Modifier.width(RailWidth).height(item * state.places.size).selectableGroup()) {
          Box(Modifier.fillMaxWidth().height(item).graphicsLayer { translationY = pick.value * item.toPx() }, Alignment.TopCenter) {
            Box(Modifier.padding(top = if (short) 5.dp else 6.dp).size(58.dp, 36.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape))
          }
          state.places.forEachIndexed { index, place ->
            key(place.tab) { RailPlace(place, index == at, short, Modifier.padding(top = item * index).height(item)) { place.tab?.let(onTab) ?: onSearch() } }
          }
        }
      }
      AnimatedVisibility(grouping != null, enter = fadeIn(policy.fade(Duration.Quick)), exit = fadeOut(policy.fade(Duration.Quick))) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
          last?.let { RailGrouping(it, part, short) }
          if (display != null) {
            Spacer(Modifier.height(if (short) 4.dp else 10.dp))
            DisplayOptionsButton(display, size = 48.dp, circle = if (short) 36.dp else 46.dp)
          }
        }
      }
    }
  }
}

@Composable
private fun RailPlace(place: Place, selected: Boolean, short: Boolean, modifier: Modifier, onTap: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  Column(
    modifier.fillMaxWidth().testTag("tab:${place.tab ?: "Search"}").selectable(selected, source, null, place.enabled, Role.Tab, onTap)
      .semantics { contentDescription = place.label }
      .focusRing(source, MaterialTheme.shapes.medium).pressed(source, Press.Control).graphicsLayer { alpha = if (place.enabled) 1f else .35f },
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Spacer(Modifier.height(if (short) 11.dp else 12.dp))
    Icon(
      if (selected) place.on else place.off, null, Modifier.size(24.dp),
      tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant,
    )
    if (!short) {
      val ink = if (selected) colors.onSurface else colors.onSurfaceVariant
      Label(place.label, MaterialTheme.typography.labelMedium, if (selected) FontWeight.Bold else FontWeight.Medium, { ink }, Modifier.padding(top = 7.dp))
    }
  }
}

@Composable
private fun RailGrouping(control: GroupingControl, height: Dp, short: Boolean) {
  val policy = LocalMotionPolicy.current
  val colors = MaterialTheme.colorScheme
  val at = remember { Animatable(control.current.ordinal.toFloat()) }
  LaunchedEffect(control.current) { at.animateTo(control.current.ordinal.toFloat(), policy.movement(Spring.Dock)) }
  val shape = RoundedCornerShape(if (short) 18.dp else 26.dp)
  Box(Modifier.width(72.dp).background(colors.surfaceContainerHigh, shape).padding(4.dp).height(height * Grouping.entries.size).selectableGroup()) {
    Box(
      Modifier.fillMaxWidth().height(height).graphicsLayer { translationY = at.value * height.toPx() }
        .background(colors.primary, RoundedCornerShape(if (short) 14.dp else 22.dp)),
    )
    for (grouping in Grouping.entries) GroupingPart(control, grouping, 13.sp, Modifier.padding(top = height * grouping.ordinal).fillMaxWidth().height(height))
  }
}
