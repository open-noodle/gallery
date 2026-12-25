package de.opennoodle.gallery.ui.editing

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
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
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import java.text.NumberFormat
import kotlin.math.roundToInt

/**
 * The tools of Markup, as on iOS: pens, an eraser, Select and the ruler, stickers, and Add for everything else. Undo and redo are
 * the page's own, above.
 */
@Composable
fun MarkupPanel(desk: MarkupDesk, draft: MarkupDraft, enabled: Boolean) {
  val haptics = LocalHaptics.current
  // A text that was just added: its words are selected, so that the first letter takes their place.
  var isNew by remember { mutableStateOf(false) }
  var isPicking by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
    if (draft.isSigning) {
      SignaturePad(enabled, onCancel = { desk.change { it.stopSigning() } }) { made ->
        desk.sign(made)
        haptics.play(Haptic.Tick)
      }
    } else {
      val selected = draft.selected
      Tools(desk, draft, enabled)
      val hint = hint(draft)
      val says: @Composable (Modifier) -> Unit = { modifier ->
        if (hint != null) Text(tr(hint), modifier.testTag("markup-hint"), style = MaterialTheme.typography.bodyMedium, color = LocalContentColor.current.copy(alpha = .7f))
      }
      // Large letters need the whole width.
      val isLarge = LocalDensity.current.fontScale > 1.3f
      if (isLarge) says(Modifier.fillMaxWidth())
      Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (isLarge || hint == null) Spacer(Modifier.weight(1f)) else says(Modifier.weight(1f))
        val words = tr(S.editor_markup_your_text)
        RoundButton(MarkupIcons.Sticker, tr(S.editor_markup_sticker), "markup-stickers", enabled = enabled) { isPicking = true }
        AddMenu(desk.added, enabled) { kind ->
          desk.add(kind, if (kind == MarkupKind.Text) words else "")
          isNew = kind == MarkupKind.Text
          haptics.play(Haptic.Tick)
        }
      }
      if (selected?.kind == MarkupKind.Text && !selected.isSticker) key(draft.selection) {
        Words(desk, selected, isNew, enabled) { isNew = false }
      }
      if (selected != null || draft.tool.kind != null) {
        // An emoji has its own colours, and so has an uploaded sticker.
        if (selected?.hasOwnColors != true) Colors(desk, draft, enabled)
        Sliders(desk, draft, selected?.kind?.isSized == true, enabled)
      }
      if (selected != null) Selected(desk, selected, enabled)
    }
  }
  if (isPicking) {
    fun picked(add: () -> Unit) {
      isPicking = false
      add()
      haptics.play(Haptic.Tick)
    }
    StickerSheet(desk, { isPicking = false }, { id -> picked { desk.addPicture(id) } }) { sticker -> picked { desk.add(sticker) } }
  }
}

private fun hint(draft: MarkupDraft): StringKey? = when {
  draft.tool == MarkupTool.Eraser -> S.editor_markup_hint_eraser
  draft.tool == MarkupTool.Select -> if (draft.selected == null) S.editor_markup_hint_select else null
  draft.isRuler -> S.editor_markup_hint_ruler
  else -> S.editor_markup_hint_draw
}

@Composable
private fun Tools(desk: MarkupDesk, draft: MarkupDraft, enabled: Boolean) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
  val haptics = LocalHaptics.current
  for (tool in MarkupTool.entries) {
    val isOn = draft.tool == tool
    Tool(
      toolName(tool), toolIcon(tool), isOn, "markup-${tool.name}",
      Modifier.selectable(isOn, enabled, Role.RadioButton) {
        desk.act { it.choose(tool) }
        haptics.play(Haptic.Tick)
      },
    )
  }
  Tool(
    S.editor_markup_ruler, MarkupIcons.Ruler, draft.isRuler, "markup-ruler",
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
    Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag).clip(shape).background(if (isOn) accent.copy(alpha = .35f) else LocalContentColor.current.copy(alpha = .08f))
      .then(if (isOn) Modifier.border(2.dp, accent, shape) else Modifier).then(modifier).semantics { contentDescription = label },
    Alignment.Center,
  ) { Icon(icon, null, Modifier.size(24.dp), tint = LocalContentColor.current) }
}

@Composable
private fun AddMenu(kinds: List<MarkupKind>, enabled: Boolean, onAdd: (MarkupKind) -> Unit) {
  var isOpen by remember { mutableStateOf(false) }
  Box {
    SecondButton(tr(S.add), { isOpen = true }, Modifier.testTag("markup-add"), enabled, icon = Icons.Add, fill = false, small = true)
    DropdownMenu(isOpen, { isOpen = false }) {
      for (kind in kinds) {
        DropdownMenuItem(
          { Text(tr(kindName(kind))) },
          {
            isOpen = false
            onAdd(kind)
          },
          Modifier.testTag("markup-add-${kind.name}"), leadingIcon = { Icon(kindIcon(kind), null) },
        )
      }
    }
  }
}

/** The colours of Markup, and any other, by three sliders. Moving one of them is one step back. */
@Composable
private fun Colors(desk: MarkupDesk, draft: MarkupDraft, enabled: Boolean) {
  val haptics = LocalHaptics.current
  val shown = draft.shownColor
  val isOwn = MarkupColor.entries.none { it.hex == shown }
  var isMixing by remember { mutableStateOf(false) }
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp)) {
    for (color in MarkupColor.entries) {
      Dot(tr(colorName(color)), shown == color.hex && !isMixing, "markup-color-${color.name}", enabled, SolidColor(rgb(color.hex))) {
        isMixing = false
        desk.act { it.setColor(color.hex) }
        haptics.play(Haptic.Tick)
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
  Box(Modifier.size(34.dp).clip(CircleShape).background(fill).border(1.dp, LocalContentColor.current.copy(alpha = .4f), CircleShape), Alignment.Center) {
    if (inside != null) Box(Modifier.size(16.dp).background(inside, CircleShape))
  }
}

@Composable
private fun Sliders(desk: MarkupDesk, draft: MarkupDraft, isText: Boolean, enabled: Boolean) {
  val locale = LocalStrings.current.locale.locale
  // The shape of a photo says how large a text is at first, which can be beyond what is offered.
  val range = if (isText) MarkupMark.TEXT_SIZES else 1.0..60.0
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

/** The words of a text and their font. All the typing until something else is touched is one step back. */
@Composable
private fun Words(desk: MarkupDesk, mark: MarkupMark, isNew: Boolean, enabled: Boolean, onFocused: () -> Unit) {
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
    Modifier.fillMaxWidth().focusRequester(focus).testTag("markup-text"), enabled, label = { Text(tr(S.editor_markup_text)) }, maxLines = 3,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
  )
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    for (font in MarkupFont.entries) {
      FilterChip(
        selected = (mark.font ?: MarkupFont.Plain) == font, onClick = { desk.act { it.setFont(font) } }, enabled = enabled,
        label = { Text(tr(fontName(font)), fontFamily = remember { FontFamily(MarkupDrawing.typeface(font)) }) },
        modifier = Modifier.heightIn(min = 48.dp).testTag("markup-font-${font.name}"),
      )
    }
  }
}

@Composable
private fun Selected(desk: MarkupDesk, mark: MarkupMark, enabled: Boolean) {
  val haptics = LocalHaptics.current
  if (mark.kind.canBeFilled && !mark.isSticker) {
    val label = tr(if (mark.kind == MarkupKind.Text) S.editor_markup_text_background else S.editor_markup_fill)
    Row(
      Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
        contentDescription = label
        role = Role.Switch
        toggleableState = ToggleableState(mark.filled)
      },
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      Switch(mark.filled, { on -> desk.act { it.setFilled(on) } }, Modifier.testTag("markup-filled"), enabled = enabled)
    }
  }
  Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    SecondButton(
      tr(S.delete),
      {
        desk.act { it.removeSelected() }
        haptics.play(Haptic.Tick)
      },
      Modifier.testTag("markup-delete"), enabled, icon = Icons.Delete, fill = false, small = true,
    )
    if (mark.kind == MarkupKind.Signature) {
      SecondButton(
        tr(S.editor_markup_new_signature), { desk.act { it.signAgain() } }, Modifier.testTag("markup-sign-again"), enabled, icon = MarkupIcons.Signature, fill = false,
        small = true,
      )
    }
  }
}

private fun toolName(tool: MarkupTool): StringKey = when (tool) {
  MarkupTool.Pen -> S.editor_markup_pen
  MarkupTool.Highlighter -> S.editor_markup_highlighter
  MarkupTool.Pencil -> S.editor_markup_pencil
  MarkupTool.Eraser -> S.editor_markup_eraser
  MarkupTool.Select -> S.editor_markup_select
}

private fun toolIcon(tool: MarkupTool): ImageVector = when (tool) {
  MarkupTool.Pen -> MarkupIcons.Pen
  MarkupTool.Highlighter -> MarkupIcons.Highlighter
  MarkupTool.Pencil -> MarkupIcons.Pencil
  MarkupTool.Eraser -> MarkupIcons.Eraser
  MarkupTool.Select -> MarkupIcons.Select
}

fun kindName(kind: MarkupKind): StringKey = when (kind) {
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
  MarkupKind.Picture -> S.editor_markup_picture
  MarkupKind.Lens -> S.editor_markup_lens
}

private fun kindIcon(kind: MarkupKind): ImageVector = when (kind) {
  MarkupKind.Pen -> MarkupIcons.Pen
  MarkupKind.Highlighter -> MarkupIcons.Highlighter
  MarkupKind.Pencil -> MarkupIcons.Pencil
  MarkupKind.Line -> MarkupIcons.Line
  MarkupKind.Arrow -> MarkupIcons.Arrow
  MarkupKind.Box -> MarkupIcons.Box
  MarkupKind.Oval -> MarkupIcons.Oval
  MarkupKind.Star -> Icons.Star
  MarkupKind.Bubble -> MarkupIcons.Bubble
  MarkupKind.Text -> MarkupIcons.Text
  MarkupKind.Signature -> MarkupIcons.Signature
  MarkupKind.Magnifier -> Icons.ZoomIn
  // Not in the menu.
  MarkupKind.Picture, MarkupKind.Lens -> MarkupIcons.Sticker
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
