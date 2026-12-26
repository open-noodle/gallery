package de.opennoodle.gallery.feature.editor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.CropRatio
import de.opennoodle.gallery.core.rest.editor.EditHistory
import de.opennoodle.gallery.core.rest.editor.EditStep
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.Sheet
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.editing.kindName
import de.opennoodle.gallery.ui.editing.lookName
import java.text.NumberFormat
import kotlin.math.roundToInt

/** Every step since the editor opened, the newest first. A tap goes to it, and the photo behind shows it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HistorySheet(history: EditHistory, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
  val steps = history.steps
  Sheet(tr(S.editor_history), onDismiss) {
    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup().testTag("history-steps")) {
      items(steps.size) { row ->
        val index = steps.lastIndex - row
        StepRow(steps[index], index, isShown = index == history.position, isUndone = index > history.position) { onPick(index) }
      }
    }
  }
}

@Composable
private fun StepRow(step: EditStep?, index: Int, isShown: Boolean, isUndone: Boolean, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(
    Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("step-$index").selectable(isShown, role = Role.RadioButton, onClick = onClick)
      .alpha(if (isUndone) .5f else 1f).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(Icons.Check, null, Modifier.size(24.dp).alpha(if (isShown) 1f else 0f), tint = colors.primary)
    Text(
      stepName(step), Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.bodyLarge,
      fontWeight = if (isShown) FontWeight.SemiBold else FontWeight.Normal,
    )
    stepAmount(step)?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
  }
}

/** Null is the photo as it was opened. */
@Composable
private fun stepName(step: EditStep?): String = when (step) {
  null -> tr(S.editor_history_opened)
  EditStep.Reset -> tr(S.reset)
  EditStep.Auto -> tr(S.editor_auto)
  EditStep.Original -> lookName(null)
  is EditStep.Looked -> lookName(step.look.look)
  is EditStep.Amounted -> tr(amountName(step.amount))
  EditStep.Inverted -> tr(S.editor_adjust_invert)
  is EditStep.Straightened -> tr(S.editor_adjust_straighten)
  is EditStep.Rotated -> tr(if (step.clockwise) S.editor_rotate_right else S.editor_rotate_left)
  is EditStep.Flipped -> tr(if (step.horizontally) S.editor_flip_horizontal else S.editor_flip_vertical)
  is EditStep.Cropped -> tr(S.crop)
  EditStep.Trimmed -> tr(S.editor_trim)
  is EditStep.Marked -> tr(kindName(step.kind))
  EditStep.Sticker -> tr(S.editor_markup_sticker)
  EditStep.MarkChanged -> tr(S.editor_markup_changed)
  EditStep.MarkErased -> tr(S.editor_markup_erased)
  is EditStep.Lit, is EditStep.LightStrength -> tr(S.editor_adjust_light)
  is EditStep.Blurred -> tr(S.editor_adjust_blur)
  is EditStep.Backdrop -> tr(S.editor_adjust_backdrop)
  is EditStep.Focused -> tr(S.editor_adjust_focus)
}

/** How much of it, as its own tool writes it. */
@Composable
private fun stepAmount(step: EditStep?): String? {
  val percent = NumberFormat.getPercentInstance(LocalStrings.current.locale.locale)
  return when (step) {
    is EditStep.Looked -> percent.format(step.look.strength / 100)
    is EditStep.Amounted -> signed(step.value)
    is EditStep.Straightened -> (if (step.degrees > 0) "+" else "") + decimal(step.degrees) + "°"
    is EditStep.Cropped -> if (step.ratio == CropRatio.Free || step.ratio == CropRatio.Original) null else "${step.ratio.width}:${step.ratio.height}"
    is EditStep.Lit -> lightName(step.light)
    is EditStep.LightStrength -> percent.format(step.value / 100)
    is EditStep.Blurred -> if (step.value == 0.0) "0" else Portrait.aperture(step.value)
    is EditStep.Backdrop -> signed(step.value)
    is EditStep.Focused -> "${step.value.roundToInt()}"
    else -> null
  }
}

private fun signed(value: Double): String = value.roundToInt().let { if (it > 0) "+$it" else "$it" }
