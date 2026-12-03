package de.opennoodle.gallery.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.SlideshowLook
import de.opennoodle.gallery.core.api.SlideshowOrder
import de.opennoodle.gallery.core.api.SlideshowSettings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlin.math.roundToInt

/**
 * A slideshow's settings (`slideshow_settings.dart`): repeat, each photo's time, the look, the order, and whether videos play.
 * In the Viewer settings and in the slideshow's own sheet, so that a change is seen at once.
 */
@Composable
fun SlideshowOptions(settings: SlideshowSettings, onChange: ((SlideshowSettings) -> SlideshowSettings) -> Unit, modifier: Modifier = Modifier) {
  val haptics = LocalHaptics.current
  Column(modifier.fillMaxWidth().testTag("slideshow-options")) {
    Text(tr(S.slideshow), Modifier.padding(vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Switched(tr(S.slideshow_repeat), tr(S.slideshow_repeat_description), settings.repeat, "slideshow-repeat") { on -> onChange { it.copy(repeat = on) } }
    Switched(tr(S.slideshow_play_videos), tr(S.slideshow_play_videos_description), settings.playVideos, "slideshow-videos") { on -> onChange { it.copy(playVideos = on) } }
    val seconds = settings.slideSeconds
    val label = "${tr(S.duration)}: ${tr(S.setting_notifications_notify_seconds, "count" to seconds)}"
    Text(label, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge)
    val range = SlideshowSettings.SLIDE_SECONDS
    Slider(
      seconds.toFloat(),
      { value ->
        val now = value.roundToInt()
        if (now != seconds) {
          haptics.play(Haptic.Tick)
          onChange { it.copy(seconds = now) }
        }
      },
      Modifier.testTag("slideshow-seconds").semantics { contentDescription = label },
      valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first) / STEP - 1,
    )
    Group(tr(S.look)) {
      for ((look, name) in listOf(SlideshowLook.Contain to S.contain, SlideshowLook.Cover to S.cover, SlideshowLook.Blurred to S.blurred_background)) {
        Picked(name, settings.look == look, "slideshow-look:${look.name}") { onChange { it.copy(look = look) } }
      }
    }
    Group(tr(S.direction)) {
      for ((order, name) in listOf(SlideshowOrder.Forward to S.forward, SlideshowOrder.Backward to S.backward, SlideshowOrder.Shuffle to S.shuffle)) {
        Picked(name, settings.order == order, "slideshow-order:${order.name}") { onChange { it.copy(order = order) } }
      }
    }
  }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
  Text(title, Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
  Column(Modifier.selectableGroup()) { content() }
}

@Composable
private fun Switched(title: String, subtitle: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
  val haptics = LocalHaptics.current
  Row(
    Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, role = Role.Switch) {
      haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
      onChange(it)
    }.testTag(tag).padding(vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge)
      Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null, Modifier.clearAndSetSemantics { })
  }
}

@Composable
private fun Picked(name: StringKey, selected: Boolean, tag: String, onClick: () -> Unit) {
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).testTag(tag),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
  ) {
    RadioButton(selected, null, Modifier.clearAndSetSemantics { })
    Text(tr(name), style = MaterialTheme.typography.bodyLarge)
  }
}

/** Flutter's slider moves in fives. */
private const val STEP = 5
