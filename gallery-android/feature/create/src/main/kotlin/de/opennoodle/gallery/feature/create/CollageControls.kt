package de.opennoodle.gallery.feature.create

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import de.opennoodle.gallery.core.model.create.Collage
import de.opennoodle.gallery.core.model.create.CollageFont
import de.opennoodle.gallery.core.model.create.CollageLayout
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.CollagePage
import de.opennoodle.gallery.core.model.create.CollageTitlePlace
import de.opennoodle.gallery.ui.design.components.Press
import de.opennoodle.gallery.ui.design.components.focusRing
import de.opennoodle.gallery.ui.design.components.pressed
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

/** Layout, shape, background, spacing, corners and title. */
@Composable
internal fun CollageControls(model: CollageModel, naming: FocusRequester) {
  val maker = model.maker
  val design = maker.design
  Choices(S.collage_layout) {
    CollageLayout.entries.forEachIndexed { index, layout ->
      Chip(design.layout == layout, tr(S.collage_layout_number, "number" to index + 1), "collage-layout-${layout.id}", { model.change { it.withLayout(layout) } }) {
        LayoutPicture(layout, maker)
      }
    }
  }
  Choices(S.collage_shape) {
    for ((label, ratio) in Collage.shapes) {
      Chip(design.ratio == ratio, label, "collage-shape-$label", { model.change { it.with(it.design.copy(ratio = ratio)) } }) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Box(Modifier.size(24.dp), Alignment.Center) {
            Box(Modifier.aspectRatio(ratio.toFloat(), matchHeightConstraintsFirst = ratio < 1).border(2.dp, MaterialTheme.colorScheme.onSurface, MaterialTheme.shapes.extraSmall))
          }
          Text(label, style = MaterialTheme.typography.labelSmall)
        }
      }
    }
  }
  Colors(S.collage_background, design.background, Collage.backgrounds, S.collage_background_number, "collage-background") { background ->
    model.change { it.with(it.design.copy(background = background)) }
  }
  Amount(S.collage_spacing, design.gap, 0.0..40.0, "collage-spacing") { gap -> model.change { it.with(it.design.copy(gap = gap)) } }
  Amount(S.collage_corners, design.corners, 0.0..80.0, "collage-corners") { corners -> model.change { it.with(it.design.copy(corners = corners)) } }
  OutlinedTextField(
    design.title, { title -> model.change { it.with(it.design.copy(title = title.take(80))) } },
    Modifier.fillMaxWidth().padding(horizontal = Side).focusRequester(naming).testTag("collage-title"), label = { Text(tr(S.collage_title)) }, singleLine = true,
    keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
  )
  if (design.page.hasTitle) TitleControls(model)
}

@Composable
private fun TitleControls(model: CollageModel) {
  val design = model.maker.design
  Several {
    for (place in CollageTitlePlace.entries) {
      Word(design.titlePlace == place, tr(nameOf(place)), "collage-title-${place.id}") { model.change { it.with(it.design.copy(titlePlace = place)) } }
    }
  }
  Amount(S.collage_title_size, design.titleSize, Collage.titleSizes, "collage-title-size") { size -> model.change { it.with(it.design.copy(titleSize = size)) } }
  Several {
    for (font in CollageFont.entries) {
      Word(design.titleFont == font, tr(nameOf(font)), "collage-font-${font.id}", remember(font) { FontFamily(CollageDrawing.typeface(font)) }) {
        model.change { it.with(it.design.copy(titleFont = font)) }
      }
    }
  }
  Colors(
    S.collage_title_color, design.titleColor, titleColors, S.collage_color_number, "collage-color", CollageDrawing.inkOn(design.background),
    { model.change { it.with(it.design.copy(titleColor = null)) } },
  ) { color -> model.change { it.with(it.design.copy(titleColor = color)) } }
}

/** The web's, in its order. */
private val titleColors = listOf(0xFFFFFF, 0x18191C, 0xC2410C, 0xB91C1C, 0x1D4ED8, 0x15803D)

private fun nameOf(place: CollageTitlePlace): StringKey = when (place) {
  CollageTitlePlace.Below -> S.collage_title_below
  CollageTitlePlace.Above -> S.collage_title_above
  CollageTitlePlace.Free -> S.collage_title_free
}

private fun nameOf(font: CollageFont): StringKey = when (font) {
  CollageFont.Plain -> S.collage_font_plain
  CollageFont.Serif -> S.collage_font_serif
  CollageFont.Hand -> S.collage_font_hand
  CollageFont.Typed -> S.collage_font_typed
}

/** Some colors and any other. With [onAutomatic] there can be none, which is then shown as [automatic]. */
@Composable
private fun Colors(
  title: StringKey, color: Int?, colors: List<Int>, name: StringKey, tag: String, automatic: Int = 0, onAutomatic: (() -> Unit)? = null, onPick: (Int) -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  var isMixing by rememberSaveable { mutableStateOf(false) }
  Choices(title) {
    if (onAutomatic != null) {
      Word(color == null, tr(S.collage_color_auto), "$tag-auto") {
        isMixing = false
        onAutomatic()
      }
    }
    colors.forEachIndexed { index, one ->
      Chip(color == one && !isMixing, tr(name, "number" to index + 1), "$tag-$index", {
        isMixing = false
        onPick(one)
      }, isRound = true) { Swatch(Modifier.background(Color(CollageDrawing.opaque(one)), CircleShape)) }
    }
    Chip(isMixing || (color != null && color !in colors), tr(S.collage_any_color), "$tag-any", {
      isMixing = !isMixing
      if (isMixing && (color == null || color in colors)) onPick(Mixed.of(color ?: automatic).start().rgb)
    }, isRound = true) {
      Swatch(Modifier.background(Brush.sweepGradient(Mixed.hues), CircleShape))
      if (color != null && color !in colors) Box(Modifier.size(16.dp).background(Color(CollageDrawing.opaque(color)), CircleShape))
    }
  }
  if (isMixing && color != null) Mixer(color, tag, onPick)
}

@Composable
private fun Swatch(modifier: Modifier) = Box(Modifier.size(34.dp).then(modifier).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))

/** A color as it is mixed: [hue] in degrees, the others from 0 to 1. */
private data class Mixed(val hue: Float, val saturation: Float, val brightness: Float) {
  val rgb: Int get() = android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, brightness)) and 0xFFFFFF

  /** Something that can be seen to change with the hue: a gray does not. */
  fun start() = if (saturation < .05f) Mixed(210f, .6f, maxOf(brightness, .7f)) else this

  companion object {
    val hues = List(7) { Color.hsv(it * 60f, 1f, 1f) }

    fun of(rgb: Int): Mixed = FloatArray(3).also { android.graphics.Color.colorToHSV(CollageDrawing.opaque(rgb), it) }.let { (hue, saturation, brightness) -> Mixed(hue, saturation, brightness) }
  }
}

/** Any color, by three sliders: Android has no picker of its own. */
@Composable
private fun Mixer(color: Int, tag: String, onPick: (Int) -> Unit) {
  // Black has no hue, and a file's color not all of one: what the sliders say is kept as long as it is this color.
  var last by remember { mutableStateOf(Mixed.of(color)) }
  val now = last.takeIf { it.rgb == color } ?: Mixed.of(color)
  fun mix(next: Mixed) {
    last = next
    onPick(next.rgb)
  }
  Column(Modifier.fillMaxWidth().padding(horizontal = Side)) {
    Shade(S.color_hue, now.hue, 360f, "$tag-hue", Mixed.hues) { mix(now.copy(hue = it)) }
    Shade(S.editor_adjust_saturation, now.saturation, 1f, "$tag-saturation", listOf(0f, 1f).map { Color.hsv(now.hue, it, now.brightness) }) { mix(now.copy(saturation = it)) }
    Shade(S.color_brightness, now.brightness, 1f, "$tag-brightness", listOf(0f, 1f).map { Color.hsv(now.hue, now.saturation, it) }) { mix(now.copy(brightness = it)) }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Shade(name: StringKey, value: Float, most: Float, tag: String, shades: List<Color>, onMove: (Float) -> Unit) = Column {
  val label = tr(name)
  // A slider turns around with the language, a gradient does not.
  val inOrder = if (LocalLayoutDirection.current == LayoutDirection.Rtl) shades.reversed() else shades
  Text(label, style = MaterialTheme.typography.bodyMedium)
  Slider(
    value, onMove, Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label }, valueRange = 0f..most,
    track = {
      Box(Modifier.fillMaxWidth().height(14.dp).background(Brush.horizontalGradient(inOrder), CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
    },
  )
}

@Composable
private fun Choices(title: StringKey, content: @Composable () -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
  Text(tr(title), Modifier.padding(horizontal = Side).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
  Several(content)
}

/** One of several, in a row that goes on beyond the edge. */
@Composable
private fun Several(content: @Composable () -> Unit) = Row(
  Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = Side), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) { content() }

@Composable
private fun Word(isOn: Boolean, label: String, tag: String, font: FontFamily? = null, onClick: () -> Unit) {
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val shape = MaterialTheme.shapes.small
  Box(
    Modifier.heightIn(min = 48.dp).testTag(tag).focusRing(source, shape).pressed(source, Press.Control).clip(shape).background(colors.surfaceContainerHighest)
      .then(if (isOn) Modifier.border(3.dp, colors.primary, shape) else Modifier)
      .selectable(isOn, source, null, role = Role.RadioButton) {
        haptics.play(Haptic.Tick)
        onClick()
      }
      .padding(horizontal = 14.dp),
    Alignment.Center,
  ) { Text(label, maxLines = 1, style = MaterialTheme.typography.bodyLarge, fontFamily = font) }
}

@Composable
private fun Chip(isOn: Boolean, label: String, tag: String, onClick: () -> Unit, isRound: Boolean = false, content: @Composable () -> Unit) {
  val haptics = LocalHaptics.current
  val colors = MaterialTheme.colorScheme
  val source = remember { MutableInteractionSource() }
  val shape: Shape = if (isRound) CircleShape else MaterialTheme.shapes.small
  Box(
    Modifier.size(if (isRound) 48.dp else 64.dp).testTag(tag).focusRing(source, shape).pressed(source, Press.Control).clip(shape)
      .then(if (isRound) Modifier else Modifier.background(colors.surfaceContainerHighest))
      .then(if (isOn) Modifier.border(3.dp, colors.primary, shape) else Modifier)
      .selectable(isOn, source, null, role = Role.RadioButton) {
        haptics.play(Haptic.Tick)
        onClick()
      }
      .semantics(mergeDescendants = true) { contentDescription = label },
    Alignment.Center,
  ) { content() }
}

@Composable
private fun LayoutPicture(layout: CollageLayout, maker: CollageMaker) {
  // The layout alone: without the title's room and what was pulled.
  val page = CollagePage(maker.design.ratio, 30.0, false)
  val frames = remember(layout, maker.chosen.size, page) { Collage.frames(layout, maker.chosen.size, page) }
  val ink = MaterialTheme.colorScheme.onSurfaceVariant
  val ground = MaterialTheme.colorScheme.surfaceContainerHighest
  Box(Modifier.size(46.dp), Alignment.Center) {
    Canvas(Modifier.aspectRatio(page.ratio.toFloat(), matchHeightConstraintsFirst = page.ratio < 1)) {
      val scale = size.width / Collage.PAGE_WIDTH.toFloat()
      for (frame in frames) {
        val place = Offset(frame.box.x.toFloat() * scale, frame.box.y.toFloat() * scale)
        val large = Size(frame.box.width.toFloat() * scale, frame.box.height.toFloat() * scale)
        rotate(frame.turn.toFloat(), Offset(place.x + large.width / 2, place.y + large.height / 2)) {
          frame.rim?.let { drawCircle(ground, large.width / 2 + it.toFloat() * scale, Offset(place.x + large.width / 2, place.y + large.height / 2)) }
          val outline = frame.outline
          when {
            outline != null -> translate(place.x, place.y) { drawOutline(Corners(outline, frame.box).createOutline(large, layoutDirection, this), ink) }
            frame.isRound -> drawOval(ink, place, large)
            else -> drawRoundRect(ink, place, large, CornerRadius(1.5.dp.toPx()))
          }
        }
      }
    }
  }
}

@Composable
private fun Amount(name: StringKey, value: Double, range: ClosedFloatingPointRange<Double>, tag: String, onMove: (Double) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = Side)) {
  val label = tr(name)
  Text(label, style = MaterialTheme.typography.titleMedium)
  Slider(value.toFloat(), { onMove(it.toDouble()) }, Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label }, valueRange = range.start.toFloat()..range.endInclusive.toFloat())
}
