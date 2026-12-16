package de.opennoodle.gallery.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.grid.GridEntry
import de.opennoodle.gallery.core.model.grid.GridSpacing
import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.WidgetGridLayout
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.ui.design.components.Icons
import de.opennoodle.gallery.ui.design.grid.EditFrames
import de.opennoodle.gallery.ui.design.grid.EditGestures
import de.opennoodle.gallery.ui.design.grid.Gap
import de.opennoodle.gallery.ui.design.grid.GridEditor
import de.opennoodle.gallery.ui.design.grid.GridSpacingDp
import de.opennoodle.gallery.ui.design.grid.GridWords
import de.opennoodle.gallery.ui.design.grid.HideBadge
import de.opennoodle.gallery.ui.design.grid.LiftedCopy
import de.opennoodle.gallery.ui.design.grid.ResizeHandle
import de.opennoodle.gallery.ui.design.grid.SpacedWidgetGrid
import de.opennoodle.gallery.ui.design.grid.WidgetMenu
import de.opennoodle.gallery.ui.design.grid.editFrame
import de.opennoodle.gallery.ui.design.grid.holdForMenu
import de.opennoodle.gallery.ui.design.grid.inert
import de.opennoodle.gallery.ui.design.grid.liftingWidgets
import de.opennoodle.gallery.ui.design.strings.LocalStrings
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.Strings
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics

// Edit mode of the Collections page (#1425; iOS `CollectionsEditing`): the shared widget engine's lift, gap, handle, − and menu over the
// page's grid, with the page's own parts: a pin's Put back and Unpin, Place on page from the Pinned row, Hidden and Reset under the
// grid. Every change is saved at once through the model (`libraryLayout`); Hide, Unpin and Reset say so with an Undo.

/** What the Collections page says in edit mode: the shared keys iOS uses, and test tags `collections-…`. */
internal fun collectionsWords(strings: Strings): GridWords = GridWords(
  "collections", { strings.get(COLLECTIONS_KEYS[it.name] ?: S.library_pinned) }, { size, columns -> sized(strings, S.search_edit_size_label, size, columns) },
  { size, columns -> sized(strings, S.search_edit_size_value, size, columns) }, strings.get(S.library_edit_page), strings.get(S.size),
  strings.get(S.search_edit_hide), strings.get(S.search_edit_reset_layout_ask),
)

private fun sized(strings: Strings, key: de.opennoodle.gallery.ui.design.strings.StringKey, size: WidgetSize, columns: Int): String {
  val (c, r) = size.span(columns)
  val name = when (size) {
    WidgetSize.Tile -> S.search_widget_size_tile
    WidgetSize.Strip -> S.search_widget_size_strip
    WidgetSize.Small -> S.search_widget_size_small
    WidgetSize.Row -> S.search_widget_size_row
    WidgetSize.Medium -> S.search_widget_size_medium
    WidgetSize.Large -> S.search_widget_size_large
    WidgetSize.ExtraLarge -> S.search_widget_size_xlarge
  }
  return strings.get(key, "size" to strings.get(name), "columns" to c, "rows" to r)
}

/** What edit mode needs of the page around the grid. */
internal class CollectionsEdit(
  val isEditing: Boolean,
  val onEditing: (Boolean) -> Unit,
  val list: LazyListState,
  /** Says [String] to TalkBack (a move's new place). */
  val announce: (String) -> Unit,
  /** "{name} hidden" and the like, with an Undo that runs what is given. */
  val toast: (String, () -> Unit) -> Unit,
  /** What the size label says while a handle is dragged; null once it is let go. */
  val onSizing: (String?) -> Unit = {},
  /** Where the page shows its content, in the window: a widget carried near its edges scrolls it. */
  val viewport: Rect = Rect.Zero,
)

/**
 * The page's widgets as [CollectionsGrid] draws them, with edit mode over them: a long press opens a widget's menu (and carried on,
 * lifts it into edit mode); in edit mode each widget has its −, its resize handle where it has sizes, and TalkBack's moves.
 */
@Composable
internal fun EditableCollectionsGrid(
  model: LibraryModel, layout: CollectionsLayout, context: CollectionsContext, edit: CollectionsEdit, width: Dp, names: (CollectionsWidgetId) -> String,
  widget: @Composable (CollectionsWidgetId, WidgetSize) -> Unit,
) {
  val strings = LocalStrings.current
  val words = remember(strings) { collectionsWords(strings) }
  val density = LocalDensity.current
  val haptics = LocalHaptics.current
  val columns = CollectionsGridNumbers.columns(width)
  val cell = CollectionsGridNumbers.cell()
  val spacing = GridSpacingDp(cell, CollectionsGridNumbers.GAP, 0.dp, CollectionsGridNumbers.LEAD, CollectionsGridNumbers.INSET)
  val isShown = layout.isShown(context)
  val editor = remember(layout) { GridEditor<CollectionsWidgetId, CollectionsLayout>(layout, emptySet(), model::setLayout) }
  val gestures = remember(model) { EditGestures<CollectionsWidgetId>(density, haptics) }
  val base = layout.grid.inPackedOrder(columns, isShown).drawn(isShown)
  editor.shown = base.mapTo(HashSet()) { it.id }
  editor.columns = columns
  gestures.columns = columns
  gestures.cell = cell
  gestures.gap = CollectionsGridNumbers.GAP
  with(density) { gestures.spacing = GridSpacing(cell.toPx().toDouble(), spacing.gap.toPx().toDouble(), 0.0, spacing.lead.toPx().toDouble(), spacing.inset.toPx().toDouble()) }
  gestures.scroll = edit.list
  gestures.viewport = edit.viewport
  gestures.dropped = { order -> editor.arrange(order) }
  gestures.resized = { id, size -> editor.resize(id, size) }
  gestures.stepped = { id -> editor.stepSize(id) }
  val entries = gestures.entries(base)
  val packed = CollectionsLayout.pack(entries, columns)
  var menu by remember { mutableStateOf<CollectionsWidgetId?>(null) }
  var origin by remember { mutableStateOf(Offset.Zero) }
  val editing = edit.isEditing
  // The touch handlers below outlive edit mode's start and a size change (a handle's tap): they read both as they are now, not as they
  // were when the handler started, or a hold in edit mode opens the menu instead of lifting, and a widget lifted after a resize is
  // carried by its old size and its drop is lost.
  val editingNow by rememberUpdatedState(editing)
  val baseNow by rememberUpdatedState(base)
  EditFrames(gestures)
  val sizing = gestures.sizeLabel?.let { words.sizeLabel(it, columns) }
  SideEffect { edit.onSizing(sizing) }

  fun remove(id: CollectionsWidgetId) {
    haptics.play(Haptic.Tick)
    menu = null
    when (id) {
      is CollectionsWidgetId.Pin -> Pins.read(listOf(id.text)).firstOrNull()?.let { route ->
        val undo = model.unpinUndoably(route)
        edit.toast(strings.get(S.search_edit_hidden_toast, "name" to names(id)), undo)
      }
      is CollectionsWidgetId.Section -> editor.hide(id)?.let { before -> edit.toast(strings.get(S.search_edit_hidden_toast, "name" to names(id))) { model.setLayout(before) } }
    }
  }

  Box(
    Modifier.fillMaxWidth().onGloballyPositioned {
      gestures.grid = it
      origin = it.positionInRoot()
    }.liftingWidgets(gestures, { gestures.entries(baseNow) }, { editingNow }),
  ) {
    SpacedWidgetGrid(packed, columns, spacing, "collections", animate = editing, onPlaced = { placed -> gestures.bandHeights = placed.bands.mapValues { it.value.toDouble() } }) { p ->
      val id = p.id
      val entry = GridEntry(id, p.size)
      val name = names(id)
      val lifted = gestures.lift?.id == id
      var slot by remember { mutableStateOf<LayoutCoordinates?>(null) }
      val frame = Modifier.onGloballyPositioned { slot = it }
        .editFrame(editing && !lifted, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium, resizing = gestures.resize?.takeIf { it.moved }?.id == id, accent = MaterialTheme.colorScheme.primary)
        .holdForMenu(
          isEditing = { editingNow }, at = { slot },
          onMenu = {
            haptics.play(Haptic.LongPress)
            menu = id
          },
          onDragOut = { finger ->
            menu = null
            edit.onEditing(true)
            gestures.began(gestures.entries(baseNow), id, finger)
          },
          onMove = gestures::moved, onUp = gestures::drop,
        )
        .then(
          if (!editing) Modifier else Modifier.semantics {
            stateDescription = words.sizeSpoken(p.size, columns)
            customActions = listOf(
              CustomAccessibilityAction(strings.get(S.library_move_earlier)) { editor.moveEarlier(id)?.let { edit.announce(position(strings, name, it)) } != null },
              CustomAccessibilityAction(strings.get(S.library_move_later)) { editor.moveLater(id)?.let { edit.announce(position(strings, name, it)) } != null },
              CustomAccessibilityAction(strings.get(S.search_edit_move_to_start)) { editor.moveToStart(id)?.let { edit.announce(position(strings, name, it)) } != null },
              CustomAccessibilityAction(strings.get(S.search_edit_move_to_end)) { editor.moveToEnd(id)?.let { edit.announce(position(strings, name, it)) } != null },
              CustomAccessibilityAction(if (id is CollectionsWidgetId.Pin) strings.get(S.library_unpin) else words.hide) { remove(id); true },
            )
          },
        )
      if (p.isBand) {
        Box(frame.testTag("collections-${id.wire}")) {
          // A band is as tall as its shelf draws; lifted, its place keeps that height under the gap.
          Column(Modifier.alpha(if (lifted) 0f else 1f)) { widget(id, p.size) }
          if (editing) Box(Modifier.matchParentSize().inert())
          if (lifted) Box(Modifier.matchParentSize()) { Gap("collections-gap") }
          Decorations(editing && !lifted, id, entry, columns, words, gestures, editor, name, ::remove)
          Menu(menu == id, { menu = null }, model, layout, context, editor, entry, columns, words, edit, ::remove)
        }
      } else {
        Box(frame.fillMaxSize().testTag("collections-${id.wire}")) {
          if (lifted) Gap("collections-gap") else widget(id, p.size)
          if (editing) Box(Modifier.matchParentSize().inert())
          Decorations(editing && !lifted, id, entry, columns, words, gestures, editor, name, ::remove)
          Menu(menu == id, { menu = null }, model, layout, context, editor, entry, columns, words, edit, ::remove)
        }
      }
    }
    LiftedCopy(gestures, origin, words) { gestures.lift?.let { l -> l.order.firstOrNull { it.id == l.id }?.let { widget(it.id, it.size) } } }
  }
}

/** The − at the top start and, where the widget has sizes, the handle at the bottom end. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Decorations(
  on: Boolean, id: CollectionsWidgetId, entry: GridEntry<CollectionsWidgetId>, columns: Int, words: GridWords, gestures: EditGestures<CollectionsWidgetId>,
  editor: GridEditor<CollectionsWidgetId, CollectionsLayout>, name: String, remove: (CollectionsWidgetId) -> Unit,
) {
  if (!on) return
  Box(Modifier.align(Alignment.TopStart).offset((-20).dp, (-20).dp)) { HideBadge(name, id, words) { remove(id) } }
  if (id.grid.sizes.size > 1) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
      // The widget in the handle's square: that square stands 32 in from its bottom end corner.
      val corner = 32.dp
      val frame = androidx.compose.ui.unit.DpRect(corner - maxWidth, corner - maxHeight, corner, corner)
      Box(Modifier.align(Alignment.BottomEnd).offset(16.dp, 16.dp)) {
        ResizeHandle(gestures, entry, columns, words, frame, CollectionsGridNumbers.GAP) { editor.resize(id, it) }
      }
    }
  }
}

/** A widget's long-press menu: the engine's (Edit page, Size, Hide), and for a pin Put back in Pinned row and Unpin in place of Hide. */
@Composable
private fun Menu(
  open: Boolean, onDismiss: () -> Unit, model: LibraryModel, layout: CollectionsLayout, context: CollectionsContext,
  editor: GridEditor<CollectionsWidgetId, CollectionsLayout>, entry: GridEntry<CollectionsWidgetId>, columns: Int, words: GridWords, edit: CollectionsEdit,
  remove: (CollectionsWidgetId) -> Unit,
) {
  if (!open) return
  val id = entry.id
  WidgetMenu(
    true, onDismiss, entry, columns, words,
    onEdit = {
      onDismiss()
      edit.onEditing(true)
    },
    onSize = {
      editor.resize(id, it)
      onDismiss()
    },
    onHide = { remove(id) },
    extra = {
      // Not into a hidden row, where it would be out of sight.
      if (id is CollectionsWidgetId.Pin && !layout.hidesRow) {
        DropdownMenuItem({ Text(tr(S.library_put_back_in_row)) }, {
          onDismiss()
          model.putBack(id.text)
        }, Modifier.testTag("menu-put-back"), leadingIcon = { Icon(LibraryIcons.Pin, null) })
      }
    },
  )
}

/** "People, position 3 of 11", after a move. */
private fun position(strings: Strings, name: String, at: WidgetGridLayout.Position) =
  strings.get(S.search_edit_position, "name" to name, "index" to at.index, "count" to at.count)

/** Under the grid in edit mode: Hidden (each with its +), and Reset, asked first and undoable. */
@Composable
internal fun CollectionsEditFoot(model: LibraryModel, layout: CollectionsLayout, context: CollectionsContext, names: (CollectionsWidgetId) -> String, edit: CollectionsEdit) {
  val strings = LocalStrings.current
  val words = remember(strings) { collectionsWords(strings) }
  val haptics = LocalHaptics.current
  var asks by remember { mutableStateOf(false) }
  val hidden = layout.hiddenIds(context).filterIsInstance<CollectionsWidgetId.Section>()
  Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).testTag("collections-edit-foot")) {
    if (hidden.isNotEmpty()) {
      de.opennoodle.gallery.ui.design.grid.EditHeading(tr(S.search_edit_hidden))
      de.opennoodle.gallery.ui.design.components.Group {
        for (id in hidden) {
          de.opennoodle.gallery.ui.design.grid.AddRow(names(id), "collections-restore-${id.wire}", null, false, {
            haptics.play(Haptic.Tick)
            model.setLayout(layout.restore(id, context))
          })
        }
      }
    }
    de.opennoodle.gallery.ui.design.grid.ResetRow(words) { asks = true }
  }
  if (asks) {
    de.opennoodle.gallery.ui.design.components.Confirm(
      tr(S.search_edit_reset_layout_ask), tr(S.library_reset_message), tr(S.search_edit_reset_layout),
      onConfirm = {
        asks = false
        haptics.play(Haptic.Confirm)
        val before = layout
        model.resetLayout()
        edit.toast(strings.get(S.search_edit_reset_done)) { model.setLayout(before) }
      },
      onDismiss = { asks = false },
      danger = true,
    )
  }
}

