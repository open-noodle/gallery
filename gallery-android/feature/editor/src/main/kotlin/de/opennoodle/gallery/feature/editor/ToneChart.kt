package de.opennoodle.gallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.ToneChannel
import de.opennoodle.gallery.core.rest.editor.Tones
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.editing.LocalDrawing
import kotlinx.coroutines.withContext

/** The three ways the histogram is drawn. */
internal enum class ToneView(val title: StringKey) {
  Colors(S.editor_histogram_colors), Brightness(S.editor_histogram_brightness), Separate(S.editor_histogram_separate)
}

/** Without the colours in [missing]; null keeps all of them. */
internal fun toneFilter(missing: Set<ToneChannel>): ColorFilter? {
  if (missing.isEmpty()) return null
  fun part(channel: ToneChannel) = if (channel in missing) 0f else 1f
  return ColorFilter.lighting(Color(part(ToneChannel.Red), part(ToneChannel.Green), part(ToneChannel.Blue)), Color.Black)
}

/** The histogram of the photo as it looks now, and the switches for its three colours (`ToneChart.svelte` of the web). */
@Composable
internal fun ToneChart(open: OpenEdit, adjust: Adjust, enabled: Boolean, modifier: Modifier = Modifier) {
  val drawing = LocalDrawing.current
  val samples = open.samples
  val colours = adjust.colours()
  val tones by produceState<Tones?>(null, samples, colours) { samples?.small?.let { value = withContext(drawing) { it.tones(colours) } } }
  val kept = ToneChannel.entries - open.hiddenTones
  val view = open.toneView
  val name = tr(S.editor_histogram)
  val state = tr(view.title)
  Column(modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
    Canvas(
      Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(OnPhoto.content.copy(alpha = .06f)).padding(8.dp).height(64.dp)
        // The curves blend with each other and not with what is under them.
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .testTag("histogram").semantics {
          contentDescription = name
          stateDescription = state
        },
    ) {
      val counted = tones ?: return@Canvas
      val rows: List<List<Pair<List<Double>, Color>>> = when (view) {
        // Where the colours lie on each other they add up, to white.
        ToneView.Colors -> Tones.highest(kept.map { counted[it] }).let { highest -> listOf(kept.map { Tones.heights(counted[it], highest) to toneColor(it) }) }
        ToneView.Brightness -> listOf(listOf(Tones.heights(counted.brightness, Tones.highest(listOf(counted.brightness))) to Color.LightGray))
        ToneView.Separate -> kept.map { listOf(Tones.heights(counted[it], Tones.highest(listOf(counted[it]))) to toneColor(it)) }
      }
      val room = size.height / rows.size.coerceAtLeast(1)
      val gap = if (rows.size > 1) 2.dp.toPx() else 0f
      rows.forEachIndexed { row, curves ->
        val bottom = room * (row + 1)
        for ((heights, color) in curves) {
          val path = Path().apply {
            moveTo(0f, bottom)
            // Dark on the left in every language.
            heights.forEachIndexed { tone, part -> lineTo(size.width * tone / 255, bottom - part.toFloat() * (room - gap)) }
            lineTo(size.width, bottom)
            close()
          }
          drawPath(path, color, blendMode = BlendMode.Screen)
        }
      }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
      Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        for (channel in ToneChannel.entries) {
          FilterChip(
            selected = channel in kept, onClick = { open.toggle(channel) }, enabled = enabled, label = { Text(tr(toneName(channel)), maxLines = 1, softWrap = false) },
            leadingIcon = { Box(Modifier.size(10.dp).background(toneColor(channel), CircleShape)) },
            modifier = Modifier.heightIn(min = 48.dp).testTag("channel-${channel.name}"),
          )
        }
      }
      ViewMenu(view, enabled) { open.toneView = it }
    }
    if (open.hiddenTones.isNotEmpty()) {
      Text(
        tr(S.editor_channels_hint), Modifier.testTag("channels-hint"), style = MaterialTheme.typography.bodySmall, color = OnPhoto.content.copy(alpha = .7f),
      )
    }
  }
}

@Composable
private fun ViewMenu(view: ToneView, enabled: Boolean, onPick: (ToneView) -> Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    RoundButton(EditorIcons.More, tr(S.editor_histogram_view), "histogram-view", tint = OnPhoto.content, enabled = enabled) { open = true }
    DropdownMenu(open, { open = false }) {
      for (choice in ToneView.entries) {
        DropdownMenuItem(
          { Text(tr(choice.title)) },
          {
            open = false
            onPick(choice)
          },
          Modifier.testTag("histogram-${choice.name}").semantics { selected = choice == view },
          trailingIcon = if (choice == view) ({ Icon(Icons.Check, null) }) else null,
        )
      }
    }
  }
}

private fun toneName(channel: ToneChannel): StringKey = when (channel) {
  ToneChannel.Red -> S.editor_channel_red
  ToneChannel.Green -> S.editor_channel_green
  ToneChannel.Blue -> S.editor_channel_blue
}

/** These are the colours that are counted, not ones of the app's theme; the web and the iPhone app draw the same. */
private fun toneColor(channel: ToneChannel): Color = when (channel) {
  ToneChannel.Red -> Color(208, 44, 44)
  ToneChannel.Green -> Color(31, 154, 53)
  ToneChannel.Blue -> Color(45, 95, 224)
}
