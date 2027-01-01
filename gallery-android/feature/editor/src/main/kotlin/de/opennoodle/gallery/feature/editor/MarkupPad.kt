package de.opennoodle.gallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.MarkupCanvas
import de.opennoodle.gallery.core.rest.editor.MarkupDraft
import de.opennoodle.gallery.core.rest.editor.MarkupDrawer
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupPoint
import de.opennoodle.gallery.core.rest.editor.MarkupTool
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.core.rest.editor.Signature
import de.opennoodle.gallery.ui.design.components.MainButton
import de.opennoodle.gallery.ui.design.components.SecondButton
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The tools of Markup over the editor's history: what the history shows is what they change. */
@Stable
internal class MarkupDesk(private val session: EditSession) {
  private var held by mutableStateOf(MarkupDraft())

  private val ready get() = session.state.value as? EditorState.Ready

  /** After undo, redo or a reset, what those left. */
  val draft: MarkupDraft get() = held.showing(ready?.draft?.marks.orEmpty())

  fun change(by: (MarkupDraft) -> MarkupDraft) {
    val now = draft
    val next = by(now)
    held = next
    if (next.marks != now.marks || next.isOpen != now.isOpen) session.draw(next.marks, next.isOpen)
  }

  /** Ends typing, which is a step of its own. */
  fun finish() = change(MarkupDraft::finishText)

  /** Something else than typing. */
  fun act(by: (MarkupDraft) -> MarkupDraft) {
    finish()
    change(by)
  }

  /** Puts something in the middle of what the crop keeps. A signature that was not made yet is drawn first. */
  fun add(kind: MarkupKind, words: String = "", signature: Signature? = null) {
    val now = ready ?: return
    val size = now.size ?: return
    val canvas = MarkupDrawing.canvas(now.draft.markupView(size.width.toDouble(), size.height.toDouble()))
    act { it.add(kind, now.draft.keptOf(canvas.view), canvas, words, signature) }
  }

  /** Another tool of the editor is shown. */
  fun leave() = act { it.choose(if (it.tool.kind == null) MarkupTool.Pen else it.tool) }
}

internal fun markupDrawer(on: CoroutineDispatcher) = MarkupDrawer { marks, view, longest -> withContext(on) { MarkupDrawing.upload(marks, view, longest) } }

/**
 * Where the photo's frame lies on the canvas: the whole photo as seen is [rect], in pixels, and the frame is that before its quarter
 * turns. A unit of the frame is a dp, as a point is on iOS, so that a finger does the same on both.
 */
internal data class FramePlace(val rect: Rect, val orientation: Orientation, val degrees: Double, val density: Float) {
  private val width = if (orientation.isTurnedSideways) rect.height else rect.width
  private val height = if (orientation.isTurnedSideways) rect.width else rect.height
  val view = MarkupView((width / density).toDouble(), (height / density).toDouble(), degrees, orientation)

  fun toFrame(at: Offset): MarkupPoint {
    var from = at - rect.center
    repeat(orientation.quarterTurns.mod(4)) { from = Offset(from.y, -from.x) }
    return MarkupPoint(((from.x + width / 2) / density).toDouble(), ((from.y + height / 2) / density).toDouble())
  }

  /** A place of the frame on the canvas, in pixels. */
  fun toCanvas(at: MarkupPoint): Offset {
    var from = Offset(at.x.toFloat() * density - width / 2, at.y.toFloat() * density - height / 2)
    repeat(orientation.quarterTurns.mod(4)) { from = Offset(-from.y, from.x) }
    return from + rect.center
  }

  /** What [mark] takes on the canvas with the frame around it, upright however the photo is turned. */
  fun around(mark: MarkupMark): Rect {
    val box = MarkupDrawing.canvas(view).box(mark)
    val more = edge(mark, view)
    val a = toCanvas(MarkupPoint(box.x - more, box.y - more))
    val b = toCanvas(MarkupPoint(box.x + box.width + more, box.y + box.height + more))
    return Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
  }

  fun DrawScope.inFrame(draw: DrawScope.() -> Unit) = withTransform({
    translate(rect.center.x, rect.center.y)
    rotate(orientation.quarterTurns * 90f, Offset.Zero)
    translate(-width / 2, -height / 2)
    // The canvas has a density too.
    val dp = this@FramePlace.density
    scale(dp, dp, Offset.Zero)
  }, draw)
}

/** How far the frame of what is selected is from it. */
private fun edge(mark: MarkupMark, view: MarkupView) = (if (mark.kind == MarkupKind.Text) 0.0 else mark.width * view.unit) / 2 + 6

/** What is drawn on the photo, over it. */
internal fun DrawScope.drawMarks(marks: List<MarkupMark>, place: FramePlace) {
  if (marks.isEmpty()) return
  with(place) {
    inFrame {
      clipRect(0f, 0f, view.width.toFloat(), view.height.toFloat()) {
        drawIntoCanvas { MarkupDrawing.draw(marks, MarkupDrawing.canvas(view), it.nativeCanvas) }
      }
    }
  }
}

/** How near a drawing has to be touched, in dp, and how near a handle. */
private const val SLACK = 16.0
private const val REACH = 22.0

/** How long a finger rests until its line becomes the shape it looks like. */
private const val HOLD_MS = 550L

/** Takes the drawing while Markup is shown, and shows what is selected. A second finger takes back what the first began. */
@Composable
internal fun MarkupPad(desk: MarkupDesk, draft: MarkupDraft, place: FramePlace, enabled: Boolean) {
  val haptics = LocalHaptics.current
  val label = tr(S.editor_markup_canvas)
  val accent = MaterialTheme.colorScheme.primary
  val focus = remember { FocusRequester() }
  val canvas = remember(place) { MarkupDrawing.canvas(place.view) }
  val at by rememberUpdatedState(place)
  val on by rememberUpdatedState(canvas)

  // The keys are for what was just added too, before anyone touches it. A text has a field of its own.
  LaunchedEffect(draft.selection) {
    if (enabled && draft.selected != null && draft.selected?.kind != MarkupKind.Text) focus.requestFocus()
  }
  LaunchedEffect(draft.growing) {
    if (draft.growing == null) return@LaunchedEffect
    delay(HOLD_MS)
    val before = desk.draft.marks
    desk.change { it.neatened(on) }
    if (desk.draft.marks != before) haptics.play(Haptic.Tick)
  }

  Canvas(
    Modifier.fillMaxSize().testTag("markup-pad").semantics { contentDescription = label }
      .focusRequester(focus)
      .onKeyEvent { enabled && moved(it, desk, on) }
      .focusable(enabled)
      .then(
        if (!enabled) Modifier else Modifier.pointerInput(desk) {
          awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            desk.act { it.press(at.toFrame(down.position), SLACK, REACH, on) }
            // Whoever types goes on typing.
            if (desk.draft.selected?.kind != MarkupKind.Text) focus.requestFocus()
            try {
              while (true) {
                val event = awaitPointerEvent()
                if (event.changes.count { it.pressed } > 1) {
                  desk.change { it.cancel() }
                  // Nothing more until all fingers are up.
                  do {
                    val fingers = awaitPointerEvent().changes
                  } while (fingers.any { it.pressed })
                  break
                }
                val finger = event.changes.firstOrNull { it.id == down.id }
                if (finger == null || !finger.pressed) break
                if (finger.positionChanged()) {
                  finger.consume()
                  desk.change { it.drag(at.toFrame(finger.position), SLACK, on) }
                }
              }
            } finally {
              desk.change { it.release() }
            }
          }
        },
      ),
  ) {
    val mark = draft.selected ?: return@Canvas
    with(place) {
      inFrame {
        val box = canvas.box(mark)
        val around = edge(mark, canvas.view).toFloat()
        val corner = Offset(box.x.toFloat() - around, box.y.toFloat() - around)
        val size = Size(box.width.toFloat() + 2 * around, box.height.toFloat() + 2 * around)
        // Seen on a white sky too.
        drawRoundRect(Color.Black.copy(alpha = .5f), corner, size, CornerRadius(3f), Stroke(3f))
        drawRoundRect(Color.White, corner, size, CornerRadius(3f), Stroke(1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f))))
        for (handle in draft.handles(canvas)) {
          val middle = Offset(handle.place.x.toFloat(), handle.place.y.toFloat())
          drawCircle(accent, 9f, middle)
          drawCircle(Color.White, 9f, middle, style = Stroke(2f))
        }
      }
    }
  }
}

/** The arrows of a keyboard move what is selected, and Delete takes it away. */
private fun moved(event: KeyEvent, desk: MarkupDesk, canvas: MarkupCanvas): Boolean {
  if (event.type != KeyEventType.KeyDown || desk.draft.selected == null) return false
  val step = if (event.isShiftPressed) 10.0 else 2.0
  when (event.key) {
    Key.DirectionLeft -> desk.act { it.nudge(-step, 0.0, canvas) }
    Key.DirectionRight -> desk.act { it.nudge(step, 0.0, canvas) }
    Key.DirectionUp -> desk.act { it.nudge(0.0, -step, canvas) }
    Key.DirectionDown -> desk.act { it.nudge(0.0, step, canvas) }
    Key.Delete, Key.Backspace -> desk.act { it.removeSelected() }
    else -> return false
  }
  return true
}

/** Where a signature is drawn. It is kept on this device only. */
@Composable
internal fun SignaturePad(height: Dp, enabled: Boolean, onCancel: () -> Unit, onUse: (Signature) -> Unit) {
  var lines by remember { mutableStateOf(emptyList<List<MarkupPoint>>()) }
  val signature = remember(lines) { Signature.drawn(lines) }
  val label = tr(S.editor_markup_signature)
  Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
    Text(tr(S.editor_markup_signature_hint), style = MaterialTheme.typography.bodyMedium, color = OnPhoto.content.copy(alpha = .7f))
    // Above the box, which is low on a small phone.
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
      SecondButton(tr(S.cancel), onCancel, Modifier.testTag("signature-cancel"), enabled, fill = false, small = true)
      Spacer(Modifier.weight(1f))
      SecondButton(tr(S.clear), { lines = emptyList() }, Modifier.testTag("signature-clear"), enabled && lines.isNotEmpty(), fill = false, small = true)
      MainButton(tr(S.editor_markup_signature_use), { signature?.let(onUse) }, Modifier.testTag("signature-use"), enabled && signature != null, fill = false, small = true)
    }
    Canvas(
      Modifier.fillMaxWidth().height(height).clip(MaterialTheme.shapes.medium).background(Color.White).testTag("signature-pad").semantics { contentDescription = label }
        .then(
          if (!enabled) Modifier else Modifier.pointerInput(Unit) {
            awaitEachGesture {
              val down = awaitFirstDown()
              // The panel does not scroll while a finger signs.
              down.consume()
              fun place(at: Offset) = MarkupPoint(at.x.toDouble(), at.y.toDouble())
              lines = lines + listOf(listOf(place(down.position)))
              while (true) {
                val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                if (finger == null || !finger.pressed) break
                if (finger.positionChanged()) {
                  finger.consume()
                  lines = lines.dropLast(1) + listOf(lines.last() + place(finger.position))
                }
              }
            }
          },
        ),
    ) {
      val wide = 3.dp.toPx()
      for (line in lines) {
        val places = line.map { Offset(it.x.toFloat(), it.y.toFloat()) }
        if (places.size == 1) drawCircle(Color.Black, wide / 2, places[0])
        places.zipWithNext { from, to -> drawLine(Color.Black, from, to, wide, StrokeCap.Round) }
      }
    }
  }
}
