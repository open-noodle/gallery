package de.opennoodle.gallery.feature.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.opennoodle.gallery.core.rest.editor.CropFrame
import de.opennoodle.gallery.core.rest.editor.Frame
import de.opennoodle.gallery.core.rest.editor.Grip
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the photo as seen lies on the canvas: [rect] in pixels, and pixels of the canvas per pixel of the photo. */
internal class Placement(val rect: Rect, val scale: Float)

internal fun placement(canvas: Size, frame: CropFrame, margin: Float): Placement {
  val w = frame.shownWidth.toFloat()
  val h = frame.shownHeight.toFloat()
  val scale = min((canvas.width - 2 * margin).coerceAtLeast(1f) / w, (canvas.height - 2 * margin).coerceAtLeast(1f) / h)
  val size = Size(w * scale, h * scale)
  return Placement(Rect(Offset((canvas.width - size.width) / 2, (canvas.height - size.height) / 2), size), scale)
}

/** Which grip is under [at], the corners first, then the sides, then the frame itself; null outside. */
internal fun gripAt(at: Offset, shown: Rect, reach: Float): Grip? {
  val nearLeft = abs(at.x - shown.left) <= reach
  val nearRight = abs(at.x - shown.right) <= reach
  val nearTop = abs(at.y - shown.top) <= reach
  val nearBottom = abs(at.y - shown.bottom) <= reach
  val withinX = at.x in shown.left - reach..shown.right + reach
  val withinY = at.y in shown.top - reach..shown.bottom + reach
  return when {
    nearLeft && nearTop -> Grip.TopLeft
    nearRight && nearTop -> Grip.TopRight
    nearLeft && nearBottom -> Grip.BottomLeft
    nearRight && nearBottom -> Grip.BottomRight
    nearTop && withinX -> Grip.Top
    nearBottom && withinX -> Grip.Bottom
    nearLeft && withinY -> Grip.Left
    nearRight && withinY -> Grip.Right
    shown.contains(at) -> Grip.Whole
    else -> null
  }
}

/**
 * The photo as it will be: [picture] (the unedited one, its colours already drawn) turned and mirrored as [frame] says, the part
 * outside the crop dimmed. With [cropping] the frame has handles: a finger moves it ([onMove]) until it lets go ([onSettle]), and a
 * screen reader moves each side as a value of its own. A turn or a mirror plays as one spring of the whole layer.
 */
@Composable
internal fun PhotoCanvas(
  picture: ImageBitmap,
  frame: CropFrame,
  cropping: Boolean,
  onMove: (Frame, Grip, Double, Double) -> Unit,
  onSettle: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val margin = with(density) { 24.dp.toPx() }
  val reach = with(density) { 24.dp.toPx() }
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val current by rememberUpdatedState(frame)
  val move by rememberUpdatedState(onMove)
  val settle by rememberUpdatedState(onSettle)

  // A turn or a mirror: the new orientation is drawn at once, and the layer comes from where the old one was.
  val turn = remember { Animatable(0f) }
  val flipX = remember { Animatable(1f) }
  val flipY = remember { Animatable(1f) }
  var last by remember { mutableStateOf(frame.orientation) }
  LaunchedEffect(frame.orientation) {
    val before = last
    last = frame.orientation
    if (before == frame.orientation) return@LaunchedEffect
    when (val kind = change(before, frame.orientation)) {
      is Change.Turn -> {
        turn.snapTo(-90f * kind.quarters)
        turn.animateTo(0f, policy.movement(Spring.Photo))
      }
      Change.Horizontal -> {
        flipX.snapTo(-1f)
        flipX.animateTo(1f, policy.movement(Spring.Photo))
      }
      Change.Vertical -> {
        flipY.snapTo(-1f)
        flipY.animateTo(1f, policy.movement(Spring.Photo))
      }
      Change.Other -> Unit
    }
  }

  BoxWithConstraints(modifier.fillMaxSize().testTag("editor-canvas")) {
    val canvas = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
    val place = placement(canvas, frame, margin)
    val shown = frame.frame.let { Rect(place.rect.left + it.left.toFloat() * place.scale, place.rect.top + it.top.toFloat() * place.scale, place.rect.left + it.right.toFloat() * place.scale, place.rect.top + it.bottom.toFloat() * place.scale) }
    var dragging by remember { mutableStateOf(false) }

    Canvas(
      Modifier.fillMaxSize()
        .graphicsLayer {
          rotationZ = turn.value
          // While a quarter turn plays, the photo keeps the size it had before it.
          val sideways = abs(turn.value) % 180f
          val other = placement(Size(canvas.width, canvas.height), frame.copy(orientation = frame.orientation.turned(1)), margin).scale / place.scale
          val s = 1f + (other - 1f) * (min(sideways, 180f - sideways) / 90f)
          scaleX = s * flipX.value
          scaleY = s * flipY.value
        }
        .then(
          if (!cropping) Modifier else Modifier.pointerInput(Unit) {
            var start: Frame? = null
            var grip: Grip? = null
            var total = Offset.Zero
            detectDragGestures(
              onDragStart = { at ->
                val p = placement(Size(size.width.toFloat(), size.height.toFloat()), current, margin)
                val f = current.frame
                val r = Rect(p.rect.left + f.left.toFloat() * p.scale, p.rect.top + f.top.toFloat() * p.scale, p.rect.left + f.right.toFloat() * p.scale, p.rect.top + f.bottom.toFloat() * p.scale)
                grip = gripAt(at, r, reach)
                start = f
                total = Offset.Zero
                if (grip != null) {
                  dragging = true
                  haptics.play(Haptic.DragStart)
                }
              },
              onDragEnd = {
                if (grip != null) settle()
                grip = null
                dragging = false
              },
              onDragCancel = {
                if (grip != null) settle()
                grip = null
                dragging = false
              },
            ) { change, amount ->
              val g = grip ?: return@detectDragGestures
              change.consume()
              total += amount
              val scale = placement(Size(size.width.toFloat(), size.height.toFloat()), current, margin).scale
              move(start!!, g, (total.x / scale).toDouble(), (total.y / scale).toDouble())
            }
          },
        ),
    ) {
      drawPhoto(picture, place.rect, frame.orientation)
      dim(place.rect, shown)
      if (cropping) frameLines(shown, dragging, density.density)
    }
    if (cropping) Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) { Handles(shown, frame, onMove = move, onSettle = settle) }
  }
}

private sealed interface Change {
  data class Turn(val quarters: Int) : Change
  data object Horizontal : Change
  data object Vertical : Change
  data object Other : Change
}

private fun change(from: Orientation, to: Orientation): Change = when (to) {
  from.turned(1) -> Change.Turn(1)
  from.turned(-1) -> Change.Turn(-1)
  from.flippedHorizontally() -> Change.Horizontal
  from.flippedVertically() -> Change.Vertical
  else -> Change.Other
}

private fun DrawScope.drawPhoto(picture: ImageBitmap, rect: Rect, orientation: Orientation) {
  val sideways = orientation.isTurnedSideways
  val w = if (sideways) rect.height else rect.width
  val h = if (sideways) rect.width else rect.height
  translate(rect.center.x, rect.center.y) {
    rotate(orientation.quarterTurns * 90f, pivot = Offset.Zero) {
      scale(if (orientation.mirrored) -1f else 1f, 1f, pivot = Offset.Zero) {
        drawImage(picture, srcOffset = IntOffset.Zero, srcSize = IntSize(picture.width, picture.height), dstOffset = IntOffset((-w / 2).roundToInt(), (-h / 2).roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()))
      }
    }
  }
}

private val Shade = Color.Black.copy(alpha = .6f)

/** Four bands around what is kept, on whole pixels, so that no seam between two of them shows lighter. */
private fun DrawScope.dim(all: Rect, kept: Rect) {
  val l = kept.left.roundToInt().toFloat()
  val t = kept.top.roundToInt().toFloat()
  val r = kept.right.roundToInt().toFloat()
  val b = kept.bottom.roundToInt().toFloat()
  val al = all.left.roundToInt().toFloat()
  val at = all.top.roundToInt().toFloat()
  val ar = all.right.roundToInt().toFloat()
  val ab = all.bottom.roundToInt().toFloat()
  drawRect(Shade, Offset(al, at), Size(ar - al, (t - at).coerceAtLeast(0f)))
  drawRect(Shade, Offset(al, b), Size(ar - al, (ab - b).coerceAtLeast(0f)))
  drawRect(Shade, Offset(al, t), Size((l - al).coerceAtLeast(0f), b - t))
  drawRect(Shade, Offset(r, t), Size((ar - r).coerceAtLeast(0f), b - t))
}

private fun DrawScope.frameLines(rect: Rect, thirds: Boolean, density: Float) {
  drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(1.5f * density))
  if (thirds) {
    for (i in 1..2) {
      val x = rect.left + rect.width * i / 3
      val y = rect.top + rect.height * i / 3
      drawLine(Color.White.copy(alpha = .6f), Offset(x, rect.top), Offset(x, rect.bottom), density)
      drawLine(Color.White.copy(alpha = .6f), Offset(rect.left, y), Offset(rect.right, y), density)
    }
  }
  val arm = 18f * density
  val width = 4f * density
  for ((corner, dx, dy) in listOf(Triple(rect.topLeft, 1f, 1f), Triple(rect.topRight, -1f, 1f), Triple(rect.bottomLeft, 1f, -1f), Triple(rect.bottomRight, -1f, -1f))) {
    drawLine(Color.White, corner, corner + Offset(arm * dx, 0f), width)
    drawLine(Color.White, corner, corner + Offset(0f, arm * dy), width)
  }
}

/**
 * The four sides as a screen reader finds them: each a value from 0 to 100 percent of the photo as seen, set as any slider is.
 * A finger uses the canvas; these take no touches of their own.
 */
@Composable
private fun Handles(shown: Rect, frame: CropFrame, onMove: (Frame, Grip, Double, Double) -> Unit, onSettle: () -> Unit) {
  val density = LocalDensity.current
  val f = frame.frame
  val sides = listOf(
    Triple(Grip.Top, "top", f.top / frame.shownHeight) to Offset(shown.center.x, shown.top),
    Triple(Grip.Bottom, "bottom", f.bottom / frame.shownHeight) to Offset(shown.center.x, shown.bottom),
    Triple(Grip.Left, "left", f.left / frame.shownWidth) to Offset(shown.left, shown.center.y),
    Triple(Grip.Right, "right", f.right / frame.shownWidth) to Offset(shown.right, shown.center.y),
  )
  val box = 48.dp
  val half = with(density) { (box / 2).toPx() }
  for ((side, at) in sides) {
    val (grip, name, fraction) = side
    val label = tr(S.editor_handle_edge, "edge" to name)
    Box(
      Modifier
        .absoluteOffset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }
        .size(box)
        .testTag("crop-$name")
        .semantics {
          contentDescription = label
          stateDescription = "${(fraction * 100).roundToInt()}%"
          progressBarRangeInfo = ProgressBarRangeInfo(fraction.toFloat(), 0f..1f, steps = 0)
          setProgress { target ->
            val horizontal = grip == Grip.Left || grip == Grip.Right
            val delta = (target - fraction) * if (horizontal) frame.shownWidth else frame.shownHeight
            onMove(f, grip, if (horizontal) delta else 0.0, if (horizontal) 0.0 else delta)
            onSettle()
            true
          }
        },
    )
  }
}
