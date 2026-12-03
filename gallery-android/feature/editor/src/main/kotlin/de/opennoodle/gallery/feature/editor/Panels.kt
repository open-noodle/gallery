package de.opennoodle.gallery.feature.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.CropRatio
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import kotlin.math.roundToInt

/** Turns, mirrors and shapes (`_TransformControls`, `_AspectRatioSelector`). */
@Composable
internal fun CropPanel(
  ratio: CropRatio,
  enabled: Boolean,
  onTurn: (Int) -> Unit,
  onFlipHorizontally: () -> Unit,
  onFlipVertically: () -> Unit,
  onRatio: (CropRatio) -> Unit,
) {
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
      Row {
        ToolButton(EditorIcons.RotateLeft, S.editor_rotate_left, enabled, "rotate-left") { onTurn(-1) }
        ToolButton(EditorIcons.RotateRight, S.editor_rotate_right, enabled, "rotate-right") { onTurn(1) }
      }
      Row {
        ToolButton(EditorIcons.Flip, S.editor_flip_horizontal, enabled, "flip-horizontal", onClick = onFlipHorizontally)
        ToolButton(EditorIcons.Flip, S.editor_flip_vertical, enabled, "flip-vertical", turned = true, onClick = onFlipVertically)
      }
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      for (choice in CropRatio.entries) {
        FilterChip(
          selected = choice == ratio,
          onClick = { onRatio(choice) },
          enabled = enabled,
          label = { Text(ratioName(choice)) },
          modifier = Modifier.heightIn(min = 48.dp).testTag("ratio-${choice.name}"),
        )
      }
    }
  }
}

@Composable
internal fun ratioName(ratio: CropRatio): String = when (ratio) {
  CropRatio.Free -> tr(S.crop_aspect_ratio_free)
  CropRatio.Original -> tr(S.crop_aspect_ratio_original)
  CropRatio.Square -> tr(S.crop_aspect_ratio_square)
  else -> "${ratio.width}:${ratio.height}"
}

@Composable
private fun ToolButton(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  label: StringKey,
  enabled: Boolean,
  tag: String,
  turned: Boolean = false,
  onClick: () -> Unit,
) {
  RoundButton(icon, tr(label), tag, if (turned) Modifier.rotate(90f) else Modifier, OnPhoto.content, enabled, onClick)
}

/**
 * Exposure, contrast and saturation from -100 to 100, and invert (`AdjustPanel.svelte`). A slider under a finger is one step of
 * undo once it is let go.
 */
@Composable
internal fun AdjustPanel(adjust: Adjust, enabled: Boolean, onMove: (Adjust) -> Unit, onSettle: () -> Unit, onChange: (Adjust) -> Unit) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Amount(S.editor_adjust_exposure, adjust.exposure, enabled, "exposure", { onMove(adjust.copy(exposure = it)) }, onSettle)
    Amount(S.editor_adjust_contrast, adjust.contrast, enabled, "contrast", { onMove(adjust.copy(contrast = it)) }, onSettle)
    Amount(S.editor_adjust_saturation, adjust.saturation, enabled, "saturation", { onMove(adjust.copy(saturation = it)) }, onSettle)
    val label = tr(S.editor_adjust_invert)
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
        contentDescription = label
        role = Role.Switch
        toggleableState = ToggleableState(adjust.invert)
      },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      Switch(adjust.invert, { onChange(adjust.copy(invert = it)) }, Modifier.testTag("invert"), enabled = enabled)
    }
  }
}

@Composable
private fun Amount(name: StringKey, value: Double, enabled: Boolean, tag: String, onMove: (Double) -> Unit, onSettle: () -> Unit) {
  val label = tr(name)
  val shown = value.roundToInt().let { if (it > 0) "+$it" else "$it" }
  Column(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
      Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
      Text(shown, style = MaterialTheme.typography.labelLarge)
    }
    Slider(
      value = value.toFloat(),
      onValueChange = { onMove(it.roundToInt().toDouble()) },
      onValueChangeFinished = onSettle,
      valueRange = -100f..100f,
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().testTag(tag).semantics {
        contentDescription = label
        stateDescription = shown
      },
    )
  }
}

/** Below every tool: back to the photo as it was taken. It removes the edits: red. */
@Composable
internal fun ResetRow(enabled: Boolean, onReset: () -> Unit) {
  ActionRow(EditorIcons.Reset, tr(S.editor_reset_all_changes), "reset", Modifier.padding(top = 4.dp), enabled = enabled, danger = true, onClick = onReset)
}
