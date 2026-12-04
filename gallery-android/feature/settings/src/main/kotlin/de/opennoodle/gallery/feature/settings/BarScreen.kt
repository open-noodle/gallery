package de.opennoodle.gallery.feature.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.Bar
import de.opennoodle.gallery.core.model.BarArrangement
import de.opennoodle.gallery.core.model.BarOffers
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.ui.design.components.FittingText
import de.opennoodle.gallery.ui.design.components.FormPage
import de.opennoodle.gallery.ui.design.components.Group
import de.opennoodle.gallery.ui.design.components.GroupHeading
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.shell.icon
import de.opennoodle.gallery.ui.design.shell.label
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlin.math.roundToInt

/**
 * The places of the bar and their order (spec 6, iOS `BarScreen`): the bar as it will look, then its places with handles to drag
 * them along it and buttons to take them out, the Library and Search locked where they are, and the other places with a button to
 * put them in. [wide]: the bar of a window with room both ways, which is arranged apart. Each change is saved at once.
 */
@Composable
fun BarScreen(
  settings: AppSettings,
  offers: BarOffers,
  wide: Boolean,
  onChange: ((AppSettings) -> AppSettings) -> Unit,
  onBack: (() -> Unit)?,
  modifier: Modifier = Modifier,
) {
  val haptics = LocalHaptics.current
  val bar = BarArrangement.of(Bar.parse(if (wide) settings.barWide else settings.bar), wide, settings.spacesInDock, offers)
  // A place that did not fit: the footer says why, in red, until there is room again.
  var refused by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(bar.isFull) { if (!bar.isFull) refused = false }
  fun change(next: BarArrangement?) {
    if (next == null) return
    haptics.play(Haptic.Tick)
    val names = Bar.names(next.chosen)
    onChange { if (wide) it.copy(barWide = names) else it.copy(bar = names) }
  }
  fun add(tab: Tab) {
    if (bar.isFull) {
      haptics.play(Haptic.Reject)
      refused = true
    } else {
      change(bar.add(tab))
    }
  }
  FormPage(modifier, tr(S.setting_nav_bar), onBack) {
    Preview(bar, ::change)
    Column {
      GroupHeading(tr(S.setting_nav_bar_in))
      Group(Modifier.testTag("bar-in")) {
        Fixed(Tab.Photos.icon, tr(Tab.Photos.label), "bar-row:${Tab.Photos}")
        InBar(bar, ::change)
        Fixed(Icons.Search, tr(S.search), "bar-row:Search")
      }
      Footer(tr(S.setting_nav_bar_fixed), "bar-fixed")
    }
    if (bar.others.isNotEmpty()) Column {
      GroupHeading(tr(S.setting_nav_bar_more))
      Group(Modifier.testTag("bar-more")) {
        for (tab in bar.others) Other(tab, dim = bar.isFull) { add(tab) }
      }
      val red by animateColorAsState(
        if (refused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, LocalMotionPolicy.current.fade(), label = "full",
      )
      Footer(tr(S.setting_nav_bar_full, "count" to bar.limit), "bar-full", red, refused)
    }
  }
}

/** The bar as the shell draws it: one capsule, the Library lit, Search last. TalkBack moves and removes its places from here too. */
@Composable
private fun Preview(bar: BarArrangement, change: (BarArrangement?) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val earlier = tr(S.library_move_earlier)
  val later = tr(S.library_move_later)
  val remove = tr(S.remove)
  Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(colors.surfaceContainer).padding(10.dp)) {
    Row(
      Modifier.fillMaxWidth().height(64.dp).clip(CircleShape).background(colors.surfaceContainerHighest).padding(horizontal = 4.dp).testTag("bar-preview"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      for (tab in bar.places) {
        val movable = tab != Tab.Photos
        val label = tr(tab.label)
        PreviewItem(
          tab.icon, label, lit = tab == Tab.Photos,
          Modifier.weight(1f).testTag("bar-item:$tab").semantics {
            if (movable) customActions = listOf(
              CustomAccessibilityAction(earlier) { bar.shift(tab, -1)?.also(change) != null },
              CustomAccessibilityAction(later) { bar.shift(tab, 1)?.also(change) != null },
              CustomAccessibilityAction(remove) { bar.remove(tab)?.also(change) != null },
            )
          },
        )
      }
      PreviewItem(Icons.Search, tr(S.search), lit = false, Modifier.weight(1f).testTag("bar-item:Search"))
    }
  }
}

@Composable
private fun PreviewItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, lit: Boolean, modifier: Modifier) {
  val colors = MaterialTheme.colorScheme
  val ink = if (lit) colors.primary else colors.onSurface
  Column(modifier.semantics(mergeDescendants = true) { contentDescription = label }, horizontalAlignment = Alignment.CenterHorizontally) {
    Icon(icon, null, Modifier.size(22.dp), tint = ink)
    Box(Modifier.height(18.dp).padding(horizontal = 2.dp).clearAndSetSemantics { }, Alignment.Center) {
      FittingText(label, MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), { ink })
    }
  }
}

/** The places between the Library and Search: dragged by their handles, taken out by their buttons. */
@Composable
private fun InBar(bar: BarArrangement, change: (BarArrangement?) -> Unit) {
  val haptics = LocalHaptics.current
  var dragged by remember { mutableStateOf<Tab?>(null) }
  var offset by remember { mutableFloatStateOf(0f) }
  var height by remember { mutableIntStateOf(1) }
  val earlier = tr(S.library_move_earlier)
  val later = tr(S.library_move_later)
  val remove = tr(S.remove)
  val middle = bar.places.drop(1)
  for ((i, tab) in middle.withIndex()) key(tab) {
    val at by rememberUpdatedState(i)
    val current by rememberUpdatedState(bar)
    val last by rememberUpdatedState(middle.lastIndex)
    // Where it would go if it were let go now; each new place ticks.
    var aim by remember { mutableIntStateOf(i) }
    Row(
      Modifier.fillMaxWidth().heightIn(min = 56.dp).zIndex(if (dragged == tab) 1f else 0f).graphicsLayer { if (dragged == tab) translationY = offset }
        .background(if (dragged == tab) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
        .onSizeChanged { height = it.height }.testTag("bar-row:$tab")
        .semantics(mergeDescendants = true) {
          customActions = buildList {
            if (i > 0) add(CustomAccessibilityAction(earlier) { bar.shift(tab, -1)?.also(change) != null })
            if (i < middle.lastIndex) add(CustomAccessibilityAction(later) { bar.shift(tab, 1)?.also(change) != null })
            add(CustomAccessibilityAction(remove) { bar.remove(tab)?.also(change) != null })
          }
        }
        .padding(start = 4.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        Modifier.size(48.dp).testTag("bar-drag:$tab").clearAndSetSemantics { }.pointerInput(tab) {
          detectVerticalDragGestures(
            onDragStart = {
              dragged = tab
              offset = 0f
              aim = at
              haptics.play(Haptic.DragStart)
            },
            onDragEnd = {
              dragged = null
              // The Library is at 0 of the bar, so a place of the middle is one further.
              if (aim != at) change(current.move(tab, aim + 1))
            },
            onDragCancel = { dragged = null },
          ) { pointer, amount ->
            pointer.consume()
            offset += amount
            val to = (at + (offset / height).roundToInt()).coerceIn(0, last)
            if (to != aim) {
              aim = to
              haptics.play(Haptic.Tick)
            }
          }
        },
        Alignment.Center,
      ) { Icon(SettingsIcons.Drag, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
      Icon(tab.icon, null, Modifier.padding(start = 2.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      Text(
        tr(tab.label), Modifier.weight(1f).padding(start = 18.dp, end = 8.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
        maxLines = 1, overflow = TextOverflow.Ellipsis,
      )
      RoundButton(SettingsIcons.RemoveCircle, "${tr(S.remove)} ${tr(tab.label)}", "bar-remove:$tab", tint = MaterialTheme.colorScheme.error) { change(bar.remove(tab)) }
    }
  }
  LaunchedEffect(bar.places) { dragged = null }
}

/** The Library and Search: always there, where they are. */
@Composable
private fun Fixed(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag).semantics(mergeDescendants = true) { }.padding(start = 18.dp, end = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(label, Modifier.weight(1f).padding(start = 18.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    Icon(SettingsIcons.Lock, null, Modifier.size(18.dp).testTag("$tag:lock"), tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** A place that is not in the bar; a tap puts it in, before Search. */
@Composable
private fun Other(tab: Tab, dim: Boolean, onAdd: () -> Unit) {
  val add = tr(S.add)
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("bar-add:$tab").clickable(role = Role.Button, onClickLabel = add, onClick = onAdd)
      .padding(start = 16.dp, end = 18.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      SettingsIcons.AddCircle, null, Modifier.size(26.dp),
      tint = if (dim) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.primary,
    )
    Icon(tab.icon, null, Modifier.padding(start = 16.dp).size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(tr(tab.label), Modifier.weight(1f).padding(start = 18.dp), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
  }
}

@Composable
private fun Footer(text: String, tag: String, color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant, refused: Boolean = false) {
  Text(
    text,
    Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp).testTag(tag).semantics {
      // Said again when a place did not fit.
      liveRegion = LiveRegionMode.Polite
      if (refused) error(text)
    },
    style = MaterialTheme.typography.bodySmall, color = color,
  )
}
