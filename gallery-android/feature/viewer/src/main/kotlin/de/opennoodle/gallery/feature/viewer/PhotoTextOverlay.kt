package de.opennoodle.gallery.feature.viewer

import android.graphics.RectF
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.ui.design.theme.OnPhoto
import de.opennoodle.gallery.ui.motion.Duration
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The text the server read in the photo shown, and whether it is shown over it (`asset_viewer.provider.dart`, `showingOcr`): one
 * viewer's, off again for every other photo, a picture of a stack included. Main thread.
 */
@Stable
internal class TextState {
  /** The photo [lines] are of. */
  var asset by mutableStateOf<RemoteId?>(null)
    private set
  var lines by mutableStateOf(emptyList<PhotoText>())
    private set
  var on by mutableStateOf(false)
    private set

  /** The box whose words are shown, by its place in [lines]. */
  var selected by mutableStateOf<Int?>(null)
    private set

  /** What was read of [asset]: another photo starts with the text off; text that changed leaves no box chosen. */
  fun read(asset: RemoteId?, lines: List<PhotoText>) {
    if (asset != this.asset) on = false
    if (asset != this.asset || lines != this.lines) selected = null
    this.asset = asset
    this.lines = lines
    if (lines.isEmpty()) on = false
  }

  fun has(asset: RemoteId?) = asset != null && asset == this.asset && lines.isNotEmpty()

  fun toggle() {
    on = !on
    selected = null
  }

  /** A box tapped or chosen with TalkBack, or none: the same box again lets go of it. */
  fun choose(index: Int?) {
    selected = if (index == null || index == selected) null else index
  }
}

/** Where the photo is drawn: its fitted size [fitWidth] × [fitHeight] times [scale], its middle at ([cx], [cy]). */
internal fun placedRect(cx: Float, cy: Float, fitWidth: Float, fitHeight: Float, scale: Float, out: RectF): RectF {
  out.set(cx - fitWidth * scale / 2, cy - fitHeight * scale / 2, cx + fitWidth * scale / 2, cy + fitHeight * scale / 2)
  return out
}

/** The corners of [line] on the screen, x and y by turns, where the photo is drawn in [shown]. */
internal fun quadOn(line: PhotoText, shown: RectF, out: FloatArray): FloatArray {
  fun x(share: Float) = shown.left + share * shown.width()
  fun y(share: Float) = shown.top + share * shown.height()
  out[0] = x(line.x1); out[1] = y(line.y1)
  out[2] = x(line.x2); out[3] = y(line.y2)
  out[4] = x(line.x3); out[5] = y(line.y3)
  out[6] = x(line.x4); out[7] = y(line.y4)
  return out
}

/** The turn of a box's first side, along its text, in degrees: what its words are turned by. */
internal fun angleOf(q: FloatArray): Float = Math.toDegrees(atan2(q[3] - q[1], q[2] - q[0]).toDouble()).toFloat()

/** Whether ([x], [y]) is inside the four corners [q]: by its own shape, which may be turned, not the rectangle around it. */
internal fun inQuad(q: FloatArray, x: Float, y: Float): Boolean {
  var inside = false
  var j = 3
  for (i in 0 until 4) {
    val xi = q[i * 2]
    val yi = q[i * 2 + 1]
    val xj = q[j * 2]
    val yj = q[j * 2 + 1]
    if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
    j = i
  }
  return inside
}

/** The box under ([x], [y]): the one drawn last where boxes overlap, as it is on top. */
internal fun lineAt(lines: List<PhotoText>, shown: RectF, x: Float, y: Float): Int? {
  val q = FloatArray(8)
  for (i in lines.indices.reversed()) if (inQuad(quadOn(lines[i], shown, q), x, y)) return i
  return null
}

/** The rectangle around [q]. */
private fun bounds(q: FloatArray, out: RectF): RectF {
  out.set(min(min(q[0], q[2]), min(q[4], q[6])), min(min(q[1], q[3]), min(q[5], q[7])), max(max(q[0], q[2]), max(q[4], q[6])), max(max(q[1], q[3]), max(q[5], q[7])))
  return out
}

/**
 * The text over the photo (`ocr_overlay.widget.dart`): the photo dimmed but for its boxes of text, each outlined, and the chosen
 * one's words to select and copy. [place] says where the photo is drawn now, or null while it is not still on the screen (flying
 * in or out); everything is read where it is drawn and laid out, so zooming and moving compose nothing. Taps are the page's own
 * ([TextState.choose] through [lineAt]), so that pinching and moving the photo go on as without it. For TalkBack every box is a
 * node of its words, which chooses it.
 */
@Composable
internal fun TextOverlay(state: TextState, place: (RectF) -> RectF?) {
  val policy = LocalMotionPolicy.current
  val shown by animateFloatAsState(if (state.on) 1f else 0f, policy.fade(Duration.Quick), label = "text")
  if (!state.on && shown == 0f) return
  val lines = state.lines
  val colors = MaterialTheme.colorScheme
  val at = remember { RectF() }
  val q = remember { FloatArray(8) }
  val scrim = remember { Path() }
  val box = remember { Path() }
  Canvas(Modifier.fillMaxSize().testTag("viewer-text").clearAndSetSemantics { }) {
    val photo = place(at) ?: return@Canvas
    // The whole screen, less each box: even-odd, so that the photo shows through them.
    scrim.reset()
    scrim.fillType = PathFillType.EvenOdd
    scrim.addRect(Rect(0f, 0f, size.width, size.height))
    for (line in lines) scrim.quad(quadOn(line, photo, q))
    drawPath(scrim, Color.Black.copy(alpha = SCRIM * shown))
    val stroke = Stroke(OUTLINE.toPx())
    lines.forEachIndexed { i, line ->
      box.reset()
      box.quad(quadOn(line, photo, q))
      val chosen = i == state.selected
      if (chosen) drawPath(box, colors.primary.copy(alpha = CHOSEN * shown))
      drawPath(box, (if (chosen) colors.primary else colors.secondary).copy(alpha = shown), style = stroke)
    }
  }
  if (!state.on) return
  lines.forEachIndexed { i, line ->
    Box(
      Modifier.boxOf(line, place).testTag("viewer-text-line").semantics {
        contentDescription = line.text
        selected = i == state.selected
        onClick {
          state.choose(i)
          true
        }
      },
    )
  }
  state.selected?.let(lines::getOrNull)?.let { Label(it, place) }
}

/** Laid out on the rectangle around [line]'s box, where the photo is now: for its TalkBack node. */
private fun Modifier.boxOf(line: PhotoText, place: (RectF) -> RectF?): Modifier {
  val q = FloatArray(8)
  val at = RectF()
  val around = RectF()
  fun around(): RectF? = place(at)?.let { bounds(quadOn(line, it, q), around) }
  // Unbounded, from the top left: a zoomed box reaches past the screen, and a box larger than its constraints would be centred.
  return wrapContentSize(Alignment.TopStart, unbounded = true).offset { around()?.let { IntOffset(it.left.roundToInt(), it.top.roundToInt()) } ?: IntOffset.Zero }.layout { measurable, _ ->
    val r = around()
    val w = r?.width()?.roundToInt()?.coerceAtLeast(0) ?: 0
    val h = r?.height()?.roundToInt()?.coerceAtLeast(0) ?: 0
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) { placeable.place(0, 0) }
  }
}

/** The chosen box's words in the middle of it, turned as it is, to select and copy (Flutter's `SelectableText`). */
@Composable
private fun Label(line: PhotoText, place: (RectF) -> RectF?) {
  val q = remember { FloatArray(8) }
  val at = remember { RectF() }
  val around = remember { RectF() }
  Box(
    Modifier.fillMaxSize().layout { measurable, constraints ->
      val photo = place(at)
      if (photo != null) bounds(quadOn(line, photo, q), around)
      val placeable = measurable.measure(Constraints(maxWidth = max(LABEL_LEAST.roundToPx(), around.width().roundToInt()).coerceAtMost(constraints.maxWidth)))
      layout(constraints.maxWidth, constraints.maxHeight) {
        if (photo == null) return@layout
        val angle = angleOf(q)
        placeable.placeWithLayer((around.centerX() - placeable.width / 2f).roundToInt(), (around.centerY() - placeable.height / 2f).roundToInt()) { rotationZ = angle }
      }
    },
  ) {
    SelectionContainer(Modifier.testTag("viewer-text-label")) {
      Text(
        line.text,
        Modifier.background(OnPhoto.scrim, MaterialTheme.shapes.small).padding(horizontal = 4.dp, vertical = 2.dp),
        color = OnPhoto.content, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
      )
    }
  }
}

private fun Path.quad(q: FloatArray) {
  moveTo(q[0], q[1])
  lineTo(q[2], q[3])
  lineTo(q[4], q[5])
  lineTo(q[6], q[7])
  close()
}

/** Flutter's `Colors.black54`. */
private const val SCRIM = .54f
private const val CHOSEN = .45f
private val OUTLINE = 2.dp
private val LABEL_LEAST = 50.dp
