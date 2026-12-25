package de.opennoodle.gallery.ui.editing

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The one-tap looks on small pictures, and how strong the chosen one is. [look] null with [isOriginal]: the photo as it was taken. */
@Composable
fun LookPicker(
  pictures: Map<Look?, ImageBitmap>, look: Look?, isOriginal: Boolean, strength: Double, enabled: Boolean, onMove: (Double) -> Unit, onSettle: () -> Unit,
  onPick: (Look?) -> Unit,
) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
  Row(
    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
    Arrangement.spacedBy(8.dp),
  ) {
    for (each in listOf(null) + Look.entries) {
      PictureTile(lookName(each), pictures[each], if (each == null) look == null && isOriginal else look == each, enabled, "look-${each?.name ?: "Original"}") { onPick(each) }
    }
  }
  if (look != null) {
    val percent = NumberFormat.getPercentInstance(LocalStrings.current.locale.locale).format(strength / 100)
    LabelledSlider(
      tr(S.editor_strength), percent, strength, 10.0..100.0, enabled, "look-strength", { onMove(it.roundToInt().toDouble()) }, onSettle, null,
      Modifier.padding(horizontal = 20.dp),
    )
  }
}

/** A choice shown on a small picture of the photo. */
@Composable
fun PictureTile(name: String, picture: ImageBitmap?, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
  val accent = MaterialTheme.colorScheme.primary
  val shape = MaterialTheme.shapes.medium
  Column(
    Modifier.widthIn(min = 72.dp).clip(shape).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(2.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
  ) {
    val frame = Modifier.size(68.dp).clip(shape).background(LocalContentColor.current.copy(alpha = .08f))
      .then(if (selected) Modifier.border(2.5.dp, accent, shape) else Modifier)
    if (picture == null) Box(frame) else Image(picture, null, frame, contentScale = ContentScale.Crop)
    Text(name, color = if (selected) accent else LocalContentColor.current, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
  }
}

/** Null is the photo as it is. */
@Composable
fun lookName(look: Look?): String = tr(
  when (look) {
    null -> S.editor_look_original
    Look.Vivid -> S.editor_look_vivid
    Look.Warm -> S.editor_look_warm
    Look.Cool -> S.editor_look_cool
    Look.Golden -> S.editor_look_golden
    Look.Soft -> S.editor_look_soft
    Look.Film -> S.editor_look_film
    Look.Faded -> S.editor_look_faded
    Look.Dramatic -> S.editor_look_dramatic
    Look.Mono -> S.editor_look_mono
    Look.Noir -> S.editor_look_noir
  },
)

/** A slider with its name and value above it. A double tap on those puts it back ([onZero]), as a double click does on the web. */
@Composable
fun LabelledSlider(
  label: String, shown: String, value: Double, range: ClosedFloatingPointRange<Double>, enabled: Boolean, tag: String, onMove: (Double) -> Unit, onSettle: () -> Unit,
  onZero: (() -> Unit)?, modifier: Modifier = Modifier,
) {
  val zero by rememberUpdatedState(onZero)
  Column(modifier.fillMaxWidth()) {
    Row(
      Modifier.fillMaxWidth().then(if (enabled && onZero != null) Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { zero?.invoke() }) } else Modifier)
        .padding(top = 4.dp),
    ) {
      Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
      Text(shown, style = MaterialTheme.typography.labelLarge)
    }
    Slider(
      value = value.toFloat(),
      onValueChange = { onMove(it.toDouble()) },
      onValueChangeFinished = onSettle,
      valueRange = range.start.toFloat()..range.endInclusive.toFloat(),
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().testTag(tag).semantics {
        contentDescription = label
        stateDescription = shown
      },
    )
  }
}
