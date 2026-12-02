package de.opennoodle.gallery.ui.design.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** One thing to choose. [exclusive] with the others of its group; otherwise switched on and off by itself, or just done ([isAction]). */
class DisplayOption(
  val label: String,
  val icon: ImageVector,
  val on: Boolean,
  val exclusive: Boolean,
  val isAction: Boolean = false,
  val enabled: Boolean = true,
  val choose: () -> Unit,
)

/** [title] null: options without one. */
class DisplayGroup(val title: String?, val options: List<DisplayOption>)

/** What a timeline shows and how. [icon] and [narrowed] tell on the button that not everything is shown. */
class DisplayOptions(val groups: List<DisplayGroup>, val icon: ImageVector = Icons.Tune, val narrowed: Boolean = false)

/** The round button, [size] large around the prototype's circle of [circle], and the menu that opens from it. */
@Composable
fun DisplayOptionsButton(options: DisplayOptions, modifier: Modifier = Modifier, size: Dp = 46.dp, circle: Dp = 34.dp, enabled: Boolean = true) {
  var open by rememberSaveable { mutableStateOf(false) }
  val source = remember { MutableInteractionSource() }
  val colors = MaterialTheme.colorScheme
  val label = tr(S.display_options)
  Box(
    modifier.size(size).testTag("display-options")
      .clickable(source, null, enabled, role = Role.Button) { open = true }
      .semantics { contentDescription = label }
      .focusRing(source, CircleShape).pressed(source, Press.Control),
    Alignment.Center,
  ) {
    Box(Modifier.size(circle).background(if (options.narrowed) colors.primary else colors.surfaceContainerHighest, CircleShape), Alignment.Center) {
      Icon(options.icon, null, Modifier.size(20.dp), tint = if (options.narrowed) colors.onPrimary else colors.onSurfaceVariant)
    }
    Menu(options, open) { open = false }
  }
}

@Composable
private fun Menu(options: DisplayOptions, open: Boolean, close: () -> Unit) {
  val haptics = LocalHaptics.current
  DropdownMenu(open, close, Modifier.semantics { testTagsAsResourceId = true }, shape = RoundedCornerShape(24.dp), offset = DpOffset(0.dp, 10.dp)) {
    options.groups.forEachIndexed { index, group ->
      if (index > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp))
      group.title?.let {
        Text(it, Modifier.padding(horizontal = 18.dp, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
      }
      for (option in group.options) {
        val tint = if (option.on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        DropdownMenuItem(
          { Text(option.label, fontWeight = if (option.on) FontWeight.Bold else FontWeight.Normal) },
          {
            // What is done may be done again; what plays, the grid does itself.
            if (option.isAction) return@DropdownMenuItem option.choose()
            haptics.play(if (option.exclusive || !option.on) Haptic.ToggleOn else Haptic.ToggleOff)
            option.choose()
            close()
          },
          Modifier.testTag("display:${option.label}").semantics {
            if (option.isAction) {
              role = Role.Button
            } else if (option.exclusive) {
              role = Role.RadioButton
              selected = option.on
            } else {
              role = Role.Switch
              toggleableState = ToggleableState(option.on)
            }
          },
          enabled = option.enabled,
          leadingIcon = { Icon(option.icon, null, tint = tint) },
          trailingIcon = { if (option.on) Icon(Icons.Check, null, tint = tint) },
        )
      }
    }
  }
}
