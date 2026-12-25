package de.opennoodle.gallery.feature.editor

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.AdjustSupport
import de.opennoodle.gallery.core.rest.editor.Amount
import de.opennoodle.gallery.core.rest.editor.AppliedLook
import de.opennoodle.gallery.core.rest.editor.CropGuide
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.CropRatio
import de.opennoodle.gallery.core.rest.editor.EditDraft
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.Portrait
import de.opennoodle.gallery.core.rest.editor.PortraitAim
import de.opennoodle.gallery.core.rest.editor.PortraitLight
import de.opennoodle.gallery.ui.design.components.ActionRow
import de.opennoodle.gallery.ui.design.components.ChoiceSheet
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.NumberFormat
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

/** Straightening, drawing the crop and the lines over it. [degrees] is null where the server cannot straighten. */
@Composable
internal fun LevelPanel(
  degrees: Double?,
  said: Straightened?,
  drawing: Boolean,
  guide: CropGuideChoice,
  enabled: Boolean,
  onMove: (Double) -> Unit,
  onSettle: () -> Unit,
  onStraighten: () -> Unit,
  onDraw: () -> Unit,
  onGuide: (CropGuideChoice) -> Unit,
) {
  var choosing by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(4.dp)) {
    if (degrees != null) {
      val shown = decimal(degrees) + "°"
      LabelledSlider(
        tr(S.editor_adjust_straighten), shown, degrees, Adjust.STRAIGHTEN, enabled, "straighten", onMove, onSettle, { onMove(0.0); onSettle() },
        Modifier.padding(horizontal = 20.dp),
      )
    }
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
      if (degrees != null) {
        SecondButton(
          tr(S.editor_straighten_auto), onStraighten, Modifier.testTag("straighten-auto"), enabled, icon = EditorIcons.Straighten, fill = false, small = true,
        )
      }
      FilterChip(
        selected = drawing, onClick = onDraw, enabled = enabled, label = { Text(tr(S.editor_draw_box)) },
        leadingIcon = { Icon(EditorIcons.DrawBox, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("draw-box"),
      )
      val name = guideName(guide.guide)
      SecondButton(
        tr(S.editor_guides), { choosing = true }, Modifier.testTag("guides").semantics { stateDescription = name }, enabled, icon = EditorIcons.Guides,
        fill = false, small = true,
      )
      if (guide.guide.canTurn) RoundButton(EditorIcons.Flip, tr(S.editor_guide_turn), "guide-turn", Modifier, OnPhoto.content, enabled) { onGuide(guide.turned()) }
    }
    val hint = when {
      drawing -> S.editor_draw_box_hint
      said == Straightened.Already -> S.editor_straighten_already
      said == Straightened.Unclear -> S.editor_straighten_unclear
      else -> null
    }
    if (hint != null) {
      Text(
        tr(hint), Modifier.padding(horizontal = 20.dp, vertical = 4.dp).testTag("crop-hint").semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = OnPhoto.content.copy(alpha = .7f),
      )
    }
  }
  if (choosing) {
    val names = CropGuide.entries.associateWith { guideName(it) }
    ChoiceSheet(
      tr(S.editor_guides), CropGuide.entries, { names.getValue(it) },
      onPick = {
        if (it != guide.guide) onGuide(CropGuideChoice(it))
        choosing = false
      },
      onDismiss = { choosing = false }, selected = guide.guide, tag = { it.wire },
    )
  }
}

@Composable
private fun guideName(guide: CropGuide): String = tr(
  when (guide) {
    CropGuide.Thirds -> S.editor_guide_thirds
    CropGuide.Golden -> S.editor_guide_golden
    CropGuide.Squares -> S.editor_guide_squares
    CropGuide.Center -> S.editor_guide_center
    CropGuide.Diagonal -> S.editor_guide_diagonal
    CropGuide.Triangle -> S.editor_guide_triangle
    CropGuide.Spiral -> S.editor_guide_spiral
    CropGuide.None -> S.editor_guide_none
  },
)

/** Auto and the one-tap looks, each shown on the photo itself. A strength under a finger is one step of undo once it is let go. */
@Composable
internal fun LooksPanel(draft: EditDraft, samples: Samples?, enabled: Boolean, onMove: (AppliedLook) -> Unit, onSettle: () -> Unit, onPick: (Look?) -> Unit, onAuto: () -> Unit) {
  val invert = draft.adjust.invert
  val drawing = LocalDrawing.current
  val pictures by produceState(emptyMap<Look?, ImageBitmap>(), samples, invert) {
    val small = samples?.small ?: return@produceState
    value = withContext(drawing) {
      (listOf(null) + Look.entries).associateWith { small.picture(it?.adjust(100.0, invert) ?: Adjust(invert = invert)) }
    }
  }
  val chosen = draft.look
  Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
      Arrangement.spacedBy(8.dp),
    ) {
      for (look in listOf(null) + Look.entries) {
        LookTile(lookName(look), pictures[look], if (look == null) chosen == null && draft.isOriginal else chosen?.look == look, enabled, "look-${look?.name ?: "Original"}") { onPick(look) }
      }
    }
    if (chosen != null) {
      val percent = NumberFormat.getPercentInstance(LocalStrings.current.locale.locale).format(chosen.strength / 100)
      LabelledSlider(
        tr(S.editor_strength), percent, chosen.strength, 10.0..100.0, enabled, "look-strength", { onMove(chosen.copy(strength = it.roundToInt().toDouble())) },
        onSettle, null, Modifier.padding(horizontal = 20.dp),
      )
    }
    AutoButton(enabled && samples != null, Modifier.padding(horizontal = 20.dp), onAuto)
  }
}

/**
 * Blur and light by how near things are (the web's Portrait). It opens once the server has the photo's depth map, which it makes the
 * first time.
 */
@Composable
internal fun PortraitPanel(
  portrait: Portrait, depth: Depth, samples: Samples?, showsDepth: Boolean, enabled: Boolean, onRetry: () -> Unit, onMove: ((Portrait) -> Portrait) -> Unit,
  onSettle: () -> Unit, onLight: (PortraitLight) -> Unit, onShowDepth: () -> Unit,
) {
  if (depth !is Depth.Ready) {
    val failed = depth == Depth.Failed
    Column(
      Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp),
    ) {
      Text(tr(if (failed) S.editor_depth_failed else S.editor_depth_loading), Modifier.testTag("depth-state"), style = MaterialTheme.typography.bodyLarge)
      if (failed) SecondButton(tr(S.retry), onRetry, Modifier.testTag("depth-retry"), enabled, fill = false, small = true)
      else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    return
  }
  val drawing = LocalDrawing.current
  // Only what is lit decides what the pictures show.
  val aim = if (portrait.isActive) PortraitAim(portrait.focus, portrait.lightX, portrait.lightY, portrait.lightSize) else depth.aim
  val pictures by produceState(emptyMap<PortraitLight, ImageBitmap>(), samples, depth, aim) {
    val small = samples?.small ?: return@produceState
    // A moving Focus draws them once it rests.
    if (value.isNotEmpty()) delay(150)
    value = withContext(drawing) { small.lights(depth.map, aim) }
  }
  Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(2.dp)) {
    Text(
      tr(S.editor_portrait_hint), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium, color = OnPhoto.content.copy(alpha = .7f),
    )
    Row(
      Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
      Arrangement.spacedBy(8.dp),
    ) {
      for (light in PortraitLight.entries) {
        LookTile(lightName(light), pictures[light], portrait.light == light, enabled, "light-${light.name}") { onLight(light) }
      }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(2.dp)) {
      if (portrait.hasLight) {
        val percent = NumberFormat.getPercentInstance(LocalStrings.current.locale.locale).format(portrait.lightStrength / 100)
        LabelledSlider(
          tr(S.editor_strength), percent, portrait.lightStrength, 10.0..100.0, enabled, "light-strength",
          { to -> onMove { it.copy(lightStrength = to.roundToInt().toDouble()) } }, onSettle, null,
        )
      }
      LabelledSlider(
        tr(S.editor_adjust_blur), if (portrait.blur == 0.0) "0" else Portrait.aperture(portrait.blur), portrait.blur, Portrait.PERCENT, enabled, "blur",
        { to -> onMove { it.copy(blur = to.roundToInt().toDouble()) } }, onSettle, { onMove { it.copy(blur = 0.0) }; onSettle() },
      )
      LabelledSlider(
        tr(S.editor_adjust_backdrop), portrait.backdrop.roundToInt().let { if (it > 0) "+$it" else "$it" }, portrait.backdrop, Portrait.EITHER_WAY, enabled,
        "backdrop", { to -> onMove { it.copy(backdrop = to.roundToInt().toDouble()) } }, onSettle, { onMove { it.copy(backdrop = 0.0) }; onSettle() },
      )
      LabelledSlider(
        tr(S.editor_adjust_focus), "${aim.focus.roundToInt()}", aim.focus, Portrait.PERCENT, enabled && portrait.isActive, "focus",
        { to -> onMove { it.copy(focus = to.roundToInt().toDouble()) } }, onSettle, null,
      )
      FilterChip(
        selected = showsDepth, onClick = onShowDepth, enabled = enabled, label = { Text(tr(S.editor_depth_show)) },
        leadingIcon = { Icon(EditorIcons.Depth, null, Modifier.size(18.dp)) }, modifier = Modifier.heightIn(min = 48.dp).testTag("show-depth"),
      )
    }
  }
}

@Composable
private fun lightName(light: PortraitLight): String = tr(
  when (light) {
    PortraitLight.Natural -> S.editor_portrait_natural
    PortraitLight.Studio -> S.editor_portrait_studio
    PortraitLight.Contour -> S.editor_portrait_contour
    PortraitLight.Stage -> S.editor_portrait_stage
    PortraitLight.StageMono -> S.editor_portrait_stageMono
    PortraitLight.HighKey -> S.editor_portrait_highKey
  },
)

@Composable
private fun LookTile(name: String, picture: ImageBitmap?, selected: Boolean, enabled: Boolean, tag: String, onClick: () -> Unit) {
  val accent = MaterialTheme.colorScheme.primary
  val shape = MaterialTheme.shapes.medium
  Column(
    Modifier.widthIn(min = 72.dp).clip(shape).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).testTag(tag).padding(2.dp),
    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
  ) {
    val frame = Modifier.size(68.dp).clip(shape).background(OnPhoto.content.copy(alpha = .08f))
      .then(if (selected) Modifier.border(2.5.dp, accent, shape) else Modifier)
    if (picture == null) Box(frame) else Image(picture, null, frame, contentScale = ContentScale.Crop)
    Text(name, color = if (selected) accent else OnPhoto.content, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
  }
}

@Composable
private fun lookName(look: Look?): String = tr(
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

@Composable
private fun AutoButton(enabled: Boolean, modifier: Modifier, onAuto: () -> Unit) =
  SecondButton(tr(S.editor_auto), onAuto, modifier.testTag("auto"), enabled, icon = EditorIcons.Auto, fill = false, small = true)

/**
 * The colour sliders and invert (the web's Everything panel). An older server knows only the first three, and has no Auto. A slider
 * under a finger is one step of undo once it is let go.
 */
@Composable
internal fun AdjustPanel(
  adjust: Adjust, support: AdjustSupport, enabled: Boolean, canAuto: Boolean, onMove: (Adjust) -> Unit, onSettle: () -> Unit, onChange: (Adjust) -> Unit,
  onAuto: () -> Unit,
) {
  @Composable
  fun slider(amount: Amount) {
    val value = adjust[amount]
    val shown = value.roundToInt().let { if (it > 0) "+$it" else "$it" }
    LabelledSlider(
      tr(amountName(amount)), shown, value, amount.range, enabled, amount.wire, { onMove(adjust.with(amount, it.roundToInt().toDouble())) }, onSettle,
      { onChange(adjust.with(amount, 0.0)) },
    )
  }

  @Composable
  fun group(title: StringKey, vararg amounts: Amount) {
    Text(tr(title), Modifier.padding(top = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall)
    for (amount in amounts) slider(amount)
  }

  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (support.looks) {
      AutoButton(enabled && canAuto, Modifier, onAuto)
      group(S.editor_light, Amount.Exposure, Amount.Contrast, Amount.Highlights, Amount.Shadows)
      group(S.color, Amount.Saturation, Amount.Vibrance, Amount.Warmth, Amount.Tint)
      group(S.editor_effects, Amount.Fade, Amount.Vignette)
    } else {
      for (amount in Amount.entries) if (amount.isFirst) slider(amount)
    }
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

private fun amountName(amount: Amount): StringKey = when (amount) {
  Amount.Exposure -> S.editor_adjust_exposure
  Amount.Contrast -> S.editor_adjust_contrast
  Amount.Saturation -> S.editor_adjust_saturation
  Amount.Highlights -> S.editor_adjust_highlights
  Amount.Shadows -> S.editor_adjust_shadows
  Amount.Warmth -> S.editor_adjust_warmth
  Amount.Tint -> S.editor_adjust_tint
  Amount.Vibrance -> S.editor_adjust_vibrance
  Amount.Fade -> S.editor_adjust_fade
  Amount.Vignette -> S.editor_adjust_vignette
}

/** One digit after the point, as the language writes it. */
@Composable
private fun decimal(value: Double): String = NumberFormat.getNumberInstance(LocalStrings.current.locale.locale).apply {
  minimumFractionDigits = 1
  maximumFractionDigits = 1
}.format(value)

/** A slider with its name and value above it. A double tap on those puts it back ([onZero]), as a double click does on the web. */
@Composable
internal fun LabelledSlider(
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

/** Below every tool: back to the photo as it was taken. It removes the edits: red. */
@Composable
internal fun ResetRow(enabled: Boolean, onReset: () -> Unit) {
  ActionRow(EditorIcons.Reset, tr(S.editor_reset_all_changes), "reset", Modifier.padding(top = 4.dp), enabled = enabled, danger = true, onClick = onReset)
}
