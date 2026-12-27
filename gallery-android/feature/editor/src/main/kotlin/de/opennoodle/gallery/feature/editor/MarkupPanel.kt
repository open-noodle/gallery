package de.opennoodle.gallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.MarkupColor
import de.opennoodle.gallery.core.rest.editor.MarkupDraft
import de.opennoodle.gallery.core.rest.editor.MarkupFont
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupTool
import de.opennoodle.gallery.ui.design.components.ColorMixer
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.components.MixedColor
import de.opennoodle.gallery.ui.design.components.RoundButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.text.NumberFormat
import kotlin.math.roundToInt

/**
 * The tools of Markup, as on iOS: pens, an eraser, Select and the ruler, one button for the colour and one for how thick and how clear it
 * draws, and what can be put on the photo. What is selected is changed on the photo itself, in [MarkupBar]. Undo and redo are the
 * editor's own, above. While someone is [typing] only the words show. The panel is as high as [room].
 */
@Composable
internal fun MarkupPanel(desk: MarkupDesk, draft: MarkupDraft, ports: EditorPorts, enabled: Boolean, typing: Boolean, room: Dp) {
  val haptics = LocalHaptics.current
  // A text that was just added: its words are selected, so that the first letter takes their place.
  var isNew by remember { mutableStateOf(false) }
  var showsStroke by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
    if (draft.isSigning) {
      SignaturePad((room - 140.dp).coerceIn(100.dp, 150.dp), enabled, onCancel = { desk.change { it.stopSigning() } }) { made ->
        ports.signature = made
        desk.change { it.stopSigning() }
        desk.add(MarkupKind.Signature, signature = made)
        haptics.play(Haptic.Tick)
      }
    } else {
      val selected = draft.selected
      if (!typing) Tools(desk, draft, enabled) { showsStroke = true }
      val says: @Composable (Modifier) -> Unit = {
        Text(tr(hint(draft)), it.testTag("markup-hint"), style = MaterialTheme.typography.bodyMedium, color = OnPhoto.content.copy(alpha = .7f))
      }
      // In large letters it is long, and would push what can be added out of sight.
      val isLarge = LocalDensity.current.fontScale > 1.3f
      // As high for every tool, so that nothing under it moves.
      Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (selected?.kind == MarkupKind.Text) {
          key(draft.selection) { Words(desk, selected, isNew, enabled, Modifier.weight(1f)) { isNew = false } }
          if (typing) {
            val keyboard = LocalSoftwareKeyboardController.current
            SecondButton(tr(S.done), { keyboard?.hide() }, Modifier.testTag("markup-text-done"), enabled, fill = false, small = true)
          }
        } else {
          if (draft.tool.kind != null) {
            ColorButton(desk, draft, "markup-color", enabled)
            StrokeButton(desk, draft, showsStroke, { showsStroke = it }, "markup-stroke", enabled)
          }
          if (!isLarge) says(Modifier.weight(1f))
        }
      }
      val words = tr(S.editor_markup_your_text)
      if (!typing) Things(enabled) { kind ->
        desk.add(kind, if (kind == MarkupKind.Text) words else "", if (kind == MarkupKind.Signature) ports.signature else null)
        isNew = kind == MarkupKind.Text
        haptics.play(Haptic.Tick)
      }
      if (isLarge && !typing && selected?.kind != MarkupKind.Text) says(Modifier.fillMaxWidth())
    }
  }
}

private fun hint(draft: MarkupDraft): StringKey = when {
  draft.tool == MarkupTool.Eraser -> S.editor_markup_hint_eraser
  draft.tool == MarkupTool.Select -> S.editor_markup_hint_select
  draft.isRuler -> S.editor_markup_hint_ruler
  else -> S.editor_markup_hint_draw
}

@Composable
private fun Tools(desk: MarkupDesk, draft: MarkupDraft, enabled: Boolean, onStroke: () -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
  val haptics = LocalHaptics.current
  for (tool in MarkupTool.entries) {
    val isOn = draft.tool == tool
    Tool(
      toolName(tool), toolIcon(tool), isOn, "markup-${tool.name}",
      Modifier.selectable(isOn, enabled, Role.RadioButton) {
        // Once more, a pen says how thick it is, as on iOS.
        if (isOn && tool.kind != null) onStroke() else desk.act { it.choose(tool) }
        haptics.play(Haptic.Tick)
      },
    )
  }
  Tool(
    S.editor_markup_ruler, EditorIcons.Ruler, draft.isRuler, "markup-ruler",
    Modifier.toggleable(draft.isRuler, enabled, Role.Switch) { on ->
      desk.act { it.toggleRuler() }
      haptics.play(if (on) Haptic.ToggleOn else Haptic.ToggleOff)
    },
  )
}

@Composable
private fun RowScope.Tool(name: StringKey, icon: ImageVector, isOn: Boolean, tag: String, modifier: Modifier) {
  val accent = MaterialTheme.colorScheme.primary
  val shape = MaterialTheme.shapes.medium
  val label = tr(name)
  Box(
    Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag).clip(shape).background(if (isOn) accent.copy(alpha = .35f) else OnPhoto.content.copy(alpha = .08f))
      .then(if (isOn) Modifier.border(2.dp, accent, shape) else Modifier).then(modifier).semantics { contentDescription = label },
    Alignment.Center,
  ) { Icon(icon, null, Modifier.size(24.dp), tint = OnPhoto.content) }
}

/** What can be put on the photo. The shapes lie behind one button, as pictures. */
@Composable
private fun Things(enabled: Boolean, onAdd: (MarkupKind) -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
  var showsShapes by remember { mutableStateOf(false) }
  Thing(S.editor_markup_text, EditorIcons.Text, "markup-add-Text", enabled, Modifier.weight(1f)) { onAdd(MarkupKind.Text) }
  Box(Modifier.weight(1f)) {
    Thing(S.editor_markup_shapes, EditorIcons.Shapes, "markup-shapes", enabled, Modifier.fillMaxWidth()) { showsShapes = true }
    DropdownMenu(showsShapes, { showsShapes = false }) {
      for (row in SHAPES.chunked(4)) {
        Row(Modifier.padding(horizontal = 8.dp)) {
          for (kind in row) {
            RoundButton(kindIcon(kind), tr(kindName(kind)), "markup-add-${kind.name}", Modifier.padding(4.dp)) {
              showsShapes = false
              onAdd(kind)
            }
          }
        }
      }
    }
  }
  Thing(S.editor_markup_signature, EditorIcons.Signature, "markup-add-Signature", enabled, Modifier.weight(1f)) { onAdd(MarkupKind.Signature) }
}

private val SHAPES = listOf(
  MarkupKind.Box, MarkupKind.Oval, MarkupKind.Star, MarkupKind.Bubble, MarkupKind.Arrow, MarkupKind.Line, MarkupKind.Magnifier,
)

@Composable
private fun Thing(name: StringKey, icon: ImageVector, tag: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
  modifier.heightIn(min = 56.dp).testTag(tag).clip(MaterialTheme.shapes.medium).background(OnPhoto.content.copy(alpha = .08f))
    .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 4.dp, vertical = 6.dp),
  Arrangement.Center, Alignment.CenterHorizontally,
) {
  Icon(icon, null, Modifier.size(24.dp), tint = OnPhoto.content)
  Text(tr(name), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Shows the colour, of what is selected or of the tool, and opens the others. */
@Composable
private fun ColorButton(desk: MarkupDesk, draft: MarkupDraft, tag: String, enabled: Boolean, onOpen: (Boolean) -> Unit = {}) = Box {
  var isOpen by remember { mutableStateOf(false) }
  val label = tr(S.color)
  val known = MarkupColor.entries.firstOrNull { it.hex == draft.shownColor }?.let { tr(colorName(it)) } ?: draft.shownColor
  fun open(to: Boolean) {
    isOpen = to
    onOpen(to)
  }
  Box(
    Modifier.size(48.dp).testTag(tag).clip(CircleShape).clickable(enabled, role = Role.Button) { open(true) }.semantics {
      contentDescription = label
      stateDescription = known
    },
    Alignment.Center,
  ) { Box(Modifier.size(30.dp).background(rgb(draft.shownColor), CircleShape).border(2.dp, OnPhoto.content, CircleShape)) }
  DropdownMenu(isOpen, { open(false) }) { Column(Modifier.width(264.dp).padding(horizontal = 12.dp)) { Colors(desk, draft, enabled) { open(false) } } }
}

/** Opens how thick, or how large, and how clear it is. */
@Composable
private fun StrokeButton(desk: MarkupDesk, draft: MarkupDraft, isOpen: Boolean, onOpen: (Boolean) -> Unit, tag: String, enabled: Boolean) = Box {
  val isText = draft.selected?.kind == MarkupKind.Text
  RoundButton(
    if (isText) EditorIcons.TextSize else EditorIcons.Stroke, tr(if (isText) S.editor_markup_size_opacity else S.editor_markup_thickness_opacity), tag,
    tint = OnPhoto.content, enabled = enabled,
  ) { onOpen(true) }
  DropdownMenu(isOpen, { onOpen(false) }) { Column(Modifier.width(280.dp).padding(horizontal = 16.dp)) { Sliders(desk, draft, isText, enabled) } }
}

/**
 * What is selected can be changed to, floating beside it on the photo as on iOS. It goes while the drawing is moved, and stays where it
 * was while something opened from it.
 */
@Composable
internal fun MarkupBar(desk: MarkupDesk, draft: MarkupDraft, place: FramePlace, enabled: Boolean) {
  val mark = draft.selected ?: return
  if (draft.isMoving) return
  val haptics = LocalHaptics.current
  var open by remember { mutableStateOf<String?>(null) }
  val around = place.around(mark)
  var kept by remember { mutableStateOf(around) }
  if (open == null) kept = around
  Box(
    Modifier.fillMaxSize().layout { bar, room ->
      val made = bar.measure(room.copy(minWidth = 0, minHeight = 0))
      val edge = 8.dp.roundToPx()
      // Clear of the handles, which reach out of the drawing's corners.
      val gap = 14.dp.roundToPx()
      val above = kept.top.roundToInt() - gap - made.height
      val below = kept.bottom.roundToInt() + gap
      val lowest = room.maxHeight - edge - made.height
      val y = if (above >= edge) minOf(above, lowest) else if (below <= lowest) maxOf(below, edge) else edge
      val x = (kept.center.x.roundToInt() - made.width / 2).coerceIn(edge, maxOf(room.maxWidth - edge - made.width, edge))
      layout(room.maxWidth, room.maxHeight) { made.place(x, y) }
    },
  ) {
    Surface(Modifier.testTag("markup-bar"), CircleShape, OnPhoto.toastSurface, OnPhoto.content) {
      Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ColorButton(desk, draft, "markup-bar-color", enabled) { open = if (it) "color" else null }
        StrokeButton(desk, draft, open == "stroke", { open = if (it) "stroke" else null }, "markup-bar-stroke", enabled)
        if (mark.kind == MarkupKind.Text) FontButton(desk, mark, open == "font", { open = if (it) "font" else null }, enabled)
        if (mark.kind.canBeFilled) {
          val label = tr(if (mark.kind == MarkupKind.Text) S.editor_markup_text_background else S.editor_markup_fill)
          Box(
            Modifier.size(48.dp).testTag("markup-filled").clip(CircleShape).toggleable(mark.filled, enabled, Role.Switch) { on ->
              desk.act { it.setFilled(on) }
              haptics.play(Haptic.Tick)
            }.semantics { contentDescription = label },
            Alignment.Center,
          ) { Icon(if (mark.filled) EditorIcons.Filled else EditorIcons.Box, null, Modifier.size(24.dp)) }
        }
        if (mark.kind == MarkupKind.Signature) {
          RoundButton(EditorIcons.Signature, tr(S.editor_markup_new_signature), "markup-sign-again", enabled = enabled) { desk.act { it.signAgain() } }
        }
        RoundButton(Icons.Delete, tr(S.delete), "markup-delete", enabled = enabled) {
          desk.act { it.removeSelected() }
          haptics.play(Haptic.Tick)
        }
      }
    }
  }
}

@Composable
private fun FontButton(desk: MarkupDesk, mark: MarkupMark, isOpen: Boolean, onOpen: (Boolean) -> Unit, enabled: Boolean) = Box {
  val shown = mark.font ?: MarkupFont.Plain
  val name = tr(fontName(shown))
  RoundButton(EditorIcons.Text, tr(S.editor_markup_font), "markup-font", Modifier.semantics { stateDescription = name }, enabled = enabled) { onOpen(true) }
  DropdownMenu(isOpen, { onOpen(false) }) {
    for (font in MarkupFont.entries) {
      DropdownMenuItem(
        { Text(tr(fontName(font)), fontFamily = remember { FontFamily(MarkupDrawing.typeface(font)) }) },
        {
          onOpen(false)
          desk.act { it.setFont(font) }
        },
        Modifier.testTag("markup-font-${font.name}").semantics { selected = font == shown },
        trailingIcon = { if (font == shown) Icon(Icons.Check, null) },
      )
    }
  }
}

/** The colours of Markup, and any other, by three sliders. Moving one of them is one step back. */
@Composable
private fun Colors(desk: MarkupDesk, draft: MarkupDraft, enabled: Boolean, onPicked: () -> Unit) {
  val haptics = LocalHaptics.current
  val shown = draft.shownColor
  val isOwn = MarkupColor.entries.none { it.hex == shown }
  var isMixing by remember { mutableStateOf(false) }
  FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = 5) {
    for (color in MarkupColor.entries) {
      Dot(tr(colorName(color)), shown == color.hex && !isMixing, "markup-color-${color.name}", enabled, SolidColor(rgb(color.hex))) {
        isMixing = false
        desk.act { it.setColor(color.hex) }
        haptics.play(Haptic.Tick)
        onPicked()
      }
    }
    Dot(tr(S.editor_markup_any_color), isMixing || isOwn, "markup-color-any", enabled, Brush.sweepGradient(MixedColor.hues), if (isOwn) rgb(shown) else null) {
      isMixing = !isMixing
      // Something that can be seen to change with the hue.
      if (isMixing && !isOwn) desk.act { it.setColor(MarkupColor.hex(MixedColor.of(MarkupColor.rgb(shown)).start().rgb)) }
      haptics.play(Haptic.Tick)
    }
  }
  if (isMixing) {
    ColorMixer(MarkupColor.rgb(shown), "markup-color", Modifier, enabled, onSettle = { desk.change { it.setColor(it.shownColor) } }) { to ->
      desk.change { it.setColor(MarkupColor.hex(to), isDone = false) }
    }
  }
}

private fun rgb(hex: String) = Color(MarkupColor.rgb(hex) or (255 shl 24))

@Composable
private fun Dot(label: String, isOn: Boolean, tag: String, enabled: Boolean, fill: Brush, inside: Color? = null, onClick: () -> Unit) = Box(
  Modifier.size(48.dp).testTag(tag).clip(CircleShape).then(if (isOn) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
    .selectable(isOn, enabled, Role.RadioButton, onClick = onClick).semantics { contentDescription = label },
  Alignment.Center,
) {
  Box(Modifier.size(34.dp).clip(CircleShape).background(fill).border(1.dp, OnPhoto.content.copy(alpha = .4f), CircleShape), Alignment.Center) {
    if (inside != null) Box(Modifier.size(16.dp).background(inside, CircleShape))
  }
}

@Composable
private fun Sliders(desk: MarkupDesk, draft: MarkupDraft, isText: Boolean, enabled: Boolean) {
  val locale = LocalStrings.current.locale.locale
  // A photo's own size says how large a text is at first, which can be beyond what is offered.
  val range = if (isText) 15.0..250.0 else 1.0..60.0
  val width = draft.shownWidth
  LabelledSlider(
    tr(if (isText) S.editor_markup_size else S.editor_markup_thickness), NumberFormat.getIntegerInstance(locale).format(width.roundToInt()), width.coerceIn(range), range, enabled,
    "markup-width", { to -> desk.change { it.setWidth(to.roundToInt().toDouble(), isDone = false) } }, { desk.change { it.setWidth(it.shownWidth) } }, null,
  )
  LabelledSlider(
    tr(S.editor_markup_opacity), NumberFormat.getPercentInstance(locale).format(draft.shownOpacity / 100), draft.shownOpacity.coerceIn(10.0, 100.0), 10.0..100.0, enabled,
    "markup-opacity", { to -> desk.change { it.setOpacity(to.roundToInt().toDouble(), isDone = false) } }, { desk.change { it.setOpacity(it.shownOpacity) } }, null,
  )
}

/** The words of a text. All the typing until something else is touched is one step back. */
@Composable
private fun Words(desk: MarkupDesk, mark: MarkupMark, isNew: Boolean, enabled: Boolean, modifier: Modifier, onFocused: () -> Unit) {
  val text = mark.text.orEmpty()
  val focus = remember { FocusRequester() }
  var typed by remember { mutableStateOf(TextFieldValue(text, if (isNew) TextRange(0, text.length) else TextRange(text.length))) }
  LaunchedEffect(Unit) {
    if (isNew) {
      focus.requestFocus()
      onFocused()
    }
  }
  OutlinedTextField(
    // After undo it is another text than was typed.
    if (typed.text == text) typed else TextFieldValue(text, TextRange(text.length)),
    { to ->
      typed = to
      if (to.text != text) desk.change { it.setText(to.text) }
    },
    modifier.focusRequester(focus).testTag("markup-text"), enabled, label = { Text(tr(S.editor_markup_text)) }, maxLines = 3,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
  )
}

private fun toolName(tool: MarkupTool): StringKey = when (tool) {
  MarkupTool.Pen -> S.editor_markup_pen
  MarkupTool.Highlighter -> S.editor_markup_highlighter
  MarkupTool.Pencil -> S.editor_markup_pencil
  MarkupTool.Eraser -> S.editor_markup_eraser
  MarkupTool.Select -> S.editor_markup_select
}

private fun toolIcon(tool: MarkupTool): ImageVector = when (tool) {
  MarkupTool.Pen -> EditorIcons.Pen
  MarkupTool.Highlighter -> EditorIcons.Highlighter
  MarkupTool.Pencil -> EditorIcons.Markup
  MarkupTool.Eraser -> EditorIcons.Eraser
  MarkupTool.Select -> EditorIcons.Select
}

private fun kindName(kind: MarkupKind): StringKey = when (kind) {
  MarkupKind.Pen -> S.editor_markup_pen
  MarkupKind.Highlighter -> S.editor_markup_highlighter
  MarkupKind.Pencil -> S.editor_markup_pencil
  MarkupKind.Line -> S.editor_markup_line
  MarkupKind.Arrow -> S.editor_markup_arrow
  MarkupKind.Box -> S.editor_markup_box
  MarkupKind.Oval -> S.editor_markup_oval
  MarkupKind.Star -> S.editor_markup_star
  MarkupKind.Bubble -> S.editor_markup_bubble
  MarkupKind.Text -> S.editor_markup_text
  MarkupKind.Signature -> S.editor_markup_signature
  MarkupKind.Magnifier -> S.editor_markup_magnifier
}

private fun kindIcon(kind: MarkupKind): ImageVector = when (kind) {
  MarkupKind.Pen -> EditorIcons.Pen
  MarkupKind.Highlighter -> EditorIcons.Highlighter
  MarkupKind.Pencil -> EditorIcons.Markup
  MarkupKind.Line -> EditorIcons.Line
  MarkupKind.Arrow -> EditorIcons.Arrow
  MarkupKind.Box -> EditorIcons.Box
  MarkupKind.Oval -> EditorIcons.Oval
  MarkupKind.Star -> Icons.Star
  MarkupKind.Bubble -> EditorIcons.Bubble
  MarkupKind.Text -> EditorIcons.Text
  MarkupKind.Signature -> EditorIcons.Signature
  MarkupKind.Magnifier -> Icons.ZoomIn
}

private fun colorName(color: MarkupColor): StringKey = when (color) {
  MarkupColor.Red -> S.editor_markup_red
  MarkupColor.Orange -> S.editor_markup_orange
  MarkupColor.Yellow -> S.editor_markup_yellow
  MarkupColor.Green -> S.editor_markup_green
  MarkupColor.Blue -> S.editor_markup_blue
  MarkupColor.Purple -> S.editor_markup_purple
  MarkupColor.White -> S.editor_markup_white
  MarkupColor.Black -> S.editor_markup_black
}

private fun fontName(font: MarkupFont): StringKey = when (font) {
  MarkupFont.Plain -> S.editor_markup_font_plain
  MarkupFont.Round -> S.editor_markup_font_round
  MarkupFont.Serif -> S.editor_markup_font_serif
  MarkupFont.Hand -> S.editor_markup_font_hand
  MarkupFont.Typed -> S.editor_markup_font_typed
}
