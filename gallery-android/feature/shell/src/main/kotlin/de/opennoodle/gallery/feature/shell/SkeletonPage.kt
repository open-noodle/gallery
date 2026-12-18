package de.opennoodle.gallery.feature.shell

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.shell.Grouping
import de.opennoodle.gallery.ui.design.shell.GroupingControl
import de.opennoodle.gallery.ui.design.shell.TabHost
import de.opennoodle.gallery.ui.design.shell.TabPage
import de.opennoodle.gallery.ui.design.shell.foldsDock
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.roundToInt

/** A tab without a page yet: the layout it will have, empty. Photos, Albums, Spaces and Library register theirs instead. */
fun skeletonPage(tab: Tab) = TabPage(tab) { host -> Skeleton(host) }

@Composable
private fun Skeleton(host: TabHost) {
  val policy = LocalMotionPolicy.current
  val scroll = rememberScrollState()
  val grouping = rememberSaveable { mutableStateOf(Grouping.All) }
  val change = { to: Grouping -> grouping.value = to }
  val control = remember(grouping) {
    object : GroupingControl {
      override val current get() = grouping.value
      override fun choose(grouping: Grouping) = change(grouping)
    }
  }
  if (host.tab == Tab.Photos) LaunchedEffect(control) { host.grouping = control }
  LaunchedEffect(host) { host.taps.collect { if (it.again) scroll.animateScrollTo(0, policy.movement(Spring.Gentle)) } }
  val cell = MaterialTheme.colorScheme.surfaceContainerHigh
  val photos = host.tab == Tab.Photos
  Column(Modifier.fillMaxSize().testTag("page:${host.tab}").foldsDock(host.dock, scroll).verticalScroll(scroll)) {
    Spacer(Modifier.height(host.room.top))
    Canvas(Modifier.fillMaxWidth().height(if (photos) 2400.dp else 1800.dp)) {
      val gap = (if (photos) 2.5f else 12f).dp.toPx()
      val side = (if (photos) 0f else 14f).dp.toPx()
      val columns = ((size.width - 2 * side) / (if (photos) 100 else 170).dp.toPx()).roundToInt().coerceAtLeast(2)
      val width = (size.width - 2 * side - gap * (columns - 1)) / columns
      val radius = CornerRadius((if (photos) 7 else 26).dp.toPx())
      var y = 0f
      while (y + width <= size.height) {
        for (x in 0 until columns) drawRoundRect(cell, Offset(side + x * (width + gap), y), Size(width, width), radius)
        y += width + gap
      }
    }
    Spacer(Modifier.height(host.room.bottom))
  }
}
