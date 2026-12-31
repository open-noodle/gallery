package de.opennoodle.gallery.feature.editor

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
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
import de.opennoodle.gallery.core.rest.editor.CropGuide
import de.opennoodle.gallery.core.rest.editor.CropGuideChoice
import de.opennoodle.gallery.core.rest.editor.Frame
import de.opennoodle.gallery.core.rest.editor.Grip
import de.opennoodle.gallery.core.rest.editor.GuideStep
import de.opennoodle.gallery.core.rest.editor.Loupe
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import de.opennoodle.gallery.core.rest.editor.MarkupView
import de.opennoodle.gallery.core.rest.editor.Orientation
import de.opennoodle.gallery.core.rest.editor.StageZoom
import de.opennoodle.gallery.core.rest.editor.Straighten
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Where the photo as seen lies on the canvas: [rect] in pixels, and pixels of the canvas per pixel of the photo. */
internal class Placement(val rect: Rect, val scale: Float)

internal fun placement(canvas: Size, frame: CropFrame, margin: Float): Placement {
  val w = frame.shownWidth.toFloat()
  val h = frame.shownHeight.toFloat()
  val scale = min((canvas.width - 2 * margin).coerceAtLeast(1f) / w, (canvas.height - 2 * margin).coerceAtLeast(1f) / h)
  val size = Size(w * scale, h * scale)
  return Placement(Rect(Offset((canvas.width - size.width) / 2, (canvas.height - size.height) / 2), size), scale)
}

/** The same photo, zoomed on a [canvas]. It is larger itself, so what lies on it keeps its size under a finger. */
internal fun Placement.zoomed(zoom: StageZoom, canvas: Size): Placement {
  if (!zoom.isZoomed) return this
  val at = zoom.kept(StageZoom.Sides(rect.width.toDouble(), rect.height.toDouble(), canvas.width.toDouble(), canvas.height.toDouble()))
  val size = rect.size * at.scale.toFloat()
  return Placement(Rect(rect.center + Offset(at.x.toFloat(), at.y.toFloat()) - Offset(size.width / 2, size.height / 2), size), scale * at.scale.toFloat())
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
 * The photo as it will be: [picture] (the unedited one, its colours already drawn) straightened by [degrees], turned and mirrored as
 * [frame] says, the part outside the crop dimmed. With [cropping] the frame has handles and guide lines: a finger moves it ([onMove])
 * until it lets go ([onSettle]), and a screen reader moves each side as a value of its own. Two fingers zoom unless the crop [isWhole],
 * and one moves the zoomed photo where there is no [pad] to take it. A turn or a mirror plays as one spring of the whole layer. With [onTap] a tap on the photo tells where it
 * was, in parts of the photo as seen, and [tapped] is marked for a moment; for a screen reader the Focus slider does the same. [marks]
 * are drawn on the photo, with [loupes] for its magnifiers, and [pad] lies over it, told where the photo is.
 */
@Composable
internal fun PhotoCanvas(
  picture: Rendered,
  degrees: Double,
  frame: CropFrame,
  cropping: Boolean,
  isWhole: Boolean,
  guide: CropGuideChoice,
  straightening: Boolean,
  onMove: (Frame, Grip, Double, Double) -> Unit,
  onSettle: () -> Unit,
  modifier: Modifier = Modifier,
  tapped: Tapped? = null,
  onTap: ((Float, Float) -> Unit)? = null,
  marks: List<MarkupMark> = emptyList(),
  loupes: List<Loupe> = emptyList(),
  pad: (@Composable (FramePlace) -> Unit)? = null,
) {
  val density = LocalDensity.current
  val margin = with(density) { 24.dp.toPx() }
  val reach = with(density) { 24.dp.toPx() }
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val current by rememberUpdatedState(frame)
  val move by rememberUpdatedState(onMove)
  val settle by rememberUpdatedState(onSettle)
  val zooms by rememberUpdatedState(!isWhole)
  val pans by rememberUpdatedState(pad == null)
  var zoom by remember { mutableStateOf(StageZoom()) }
  LaunchedEffect(isWhole) { if (isWhole) zoom = StageZoom() }

  val tap by rememberUpdatedState(onTap)
  val mark = remember { Animatable(0f) }
  LaunchedEffect(tapped) {
    if (tapped == null) return@LaunchedEffect
    mark.snapTo(1f)
    delay(1_000)
    policy.fading { mark.animateTo(0f, policy.fade()) }
  }

  // A turn or a mirror: the new orientation is drawn at once, and the layer comes from where the old one was.
  val turn = remember { Animatable(0f) }
  val flipX = remember { Animatable(1f) }
  val flipY = remember { Animatable(1f) }
  var last by remember { mutableStateOf(frame.orientation) }
  LaunchedEffect(frame.orientation) {
    val before = last
    last = frame.orientation
    if (before == frame.orientation) return@LaunchedEffect
    zoom = StageZoom()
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

  val fingers = Modifier.pointerInput(Unit) {
    awaitEachGesture {
      awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      var isMoving = false
      var way = Offset.Zero
      do {
        // Before what lies on the photo, which sees that they are two and lets go.
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val stage = Size(size.width.toFloat(), size.height.toFloat())
        val sides = placement(stage, current, margin).rect.let { StageZoom.Sides(it.width.toDouble(), it.height.toDouble(), stage.width.toDouble(), stage.height.toDouble()) }
        val down = event.changes.count { it.pressed && it.previousPressed }
        if (zooms && down > 1) {
          isMoving = true
          val by = event.calculatePan()
          val at = event.calculateCentroid() - stage.center
          zoom = zoom.kept(sides).moved(by.x.toDouble(), by.y.toDouble(), sides).pinched(event.calculateZoom().toDouble(), at.x.toDouble(), at.y.toDouble(), sides)
        } else if (zooms && pans && down == 1 && zoom.isZoomed) {
          val by = event.calculatePan()
          way += by
          if (!isMoving && way.getDistance() > viewConfiguration.touchSlop) isMoving = true
          if (isMoving) zoom = zoom.kept(sides).moved(by.x.toDouble(), by.y.toDouble(), sides)
        }
        if (isMoving) event.changes.forEach { if (it.positionChanged()) it.consume() }
      } while (event.changes.any { it.pressed })
    }
  }

  BoxWithConstraints(modifier.fillMaxSize().clipToBounds().testTag("editor-canvas").then(fingers)) {
    val canvas = with(density) { Size(maxWidth.toPx(), maxHeight.toPx()) }
    val fitted = placement(canvas, frame, margin)
    val place = fitted.zoomed(zoom, canvas)
    val shown = frame.frame.let { Rect(place.rect.left + it.left.toFloat() * place.scale, place.rect.top + it.top.toFloat() * place.scale, place.rect.left + it.right.toFloat() * place.scale, place.rect.top + it.bottom.toFloat() * place.scale) }
    val inFrame = FramePlace(place.rect, frame.orientation, degrees, density.density)
    var dragging by remember { mutableStateOf(false) }

    Canvas(
      Modifier.fillMaxSize()
        .graphicsLayer {
          rotationZ = turn.value
          // While a quarter turn plays, the photo keeps the size it had before it.
          val sideways = abs(turn.value) % 180f
          val other = placement(Size(canvas.width, canvas.height), frame.copy(orientation = frame.orientation.turned(1)), margin).scale / fitted.scale
          val s = 1f + (other - 1f) * (min(sideways, 180f - sideways) / 90f)
          scaleX = s * flipX.value
          scaleY = s * flipY.value
        }
        .then(
          if (onTap == null) Modifier else Modifier.pointerInput(Unit) {
            detectTapGestures { at ->
              val stage = Size(size.width.toFloat(), size.height.toFloat())
              val r = placement(stage, current, margin).zoomed(zoom, stage).rect
              if (r.contains(at)) tap?.invoke((at.x - r.left) / r.width, (at.y - r.top) / r.height)
            }
          },
        )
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
              total += amount
              val p = placement(Size(size.width.toFloat(), size.height.toFloat()), current, margin)
              val g = grip ?: return@detectDragGestures
              change.consume()
              move(start!!, g, (total.x / p.scale).toDouble(), (total.y / p.scale).toDouble())
            }
          },
        ),
    ) {
      drawPhoto(picture, degrees - picture.straightened, place.rect, frame.orientation, if (loupes == picture.loupes) emptyList() else loupes)
      drawMarks(marks, inFrame)
      dim(place.rect, shown)
      if (tapped != null && mark.value > 0) {
        val side = 64.dp.toPx()
        val at = Offset(place.rect.left + tapped.x * place.rect.width - side / 2, place.rect.top + tapped.y * place.rect.height - side / 2)
        drawRoundRect(Color.Yellow, at, Size(side, side), CornerRadius(4.dp.toPx()), Stroke(2.dp.toPx()), alpha = mark.value)
      }
      if (cropping) {
        val lines = guidePath(guide.shown(dragging, straightening), guide.turn, shown)
        // Seen on a white sky too.
        drawPath(lines, Color.Black.copy(alpha = .4f), style = Stroke(2f * density.density))
        drawPath(lines, Color.White.copy(alpha = .7f), style = Stroke(.8f * density.density))
        frameLines(shown, density.density)
      }
    }
    pad?.invoke(inFrame)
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

/** [loupes]: magnifiers under a finger, which cannot wait for a picture made as the server makes it. */
private fun DrawScope.drawPhoto(picture: Rendered, degrees: Double, rect: Rect, orientation: Orientation, loupes: List<Loupe>) {
  val image = picture.image
  val sideways = orientation.isTurnedSideways
  val w = if (sideways) rect.height else rect.width
  val h = if (sideways) rect.width else rect.height
  translate(rect.center.x, rect.center.y) {
    rotate(orientation.quarterTurns * 90f, pivot = Offset.Zero) {
      scale(if (orientation.mirrored) -1f else 1f, 1f, pivot = Offset.Zero) {
        fun photo() = drawImage(
          image, srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height),
          dstOffset = IntOffset((-w / 2).roundToInt(), (-h / 2).roundToInt()), dstSize = IntSize(w.roundToInt(), h.roundToInt()),
        )
        val view = MarkupView(w.toDouble(), h.toDouble(), picture.straightened)
        fun draw() {
          photo()
          for (loupe in loupes) {
            val middle = loupe.middle(view).let { Offset(it.x.toFloat() - w / 2, it.y.toFloat() - h / 2) }
            val round = Path().apply { addOval(Rect(middle, loupe.reach(view).toFloat())) }
            clipPath(round) { scale(Loupe.ZOOM.toFloat(), pivot = middle) { photo() } }
          }
        }
        if (degrees == 0.0) draw() else clipRect(-w / 2, -h / 2, w / 2, h / 2) {
          rotate(degrees.toFloat(), pivot = Offset.Zero) {
            scale(Straighten.zoom(w.toDouble(), h.toDouble(), degrees).toFloat(), pivot = Offset.Zero) { draw() }
          }
        }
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

/** A guide laid over the crop; the ones that can lie four ways are mirrored for it. */
internal fun guidePath(guide: CropGuide, turn: Int, rect: Rect): Path {
  val way = if (guide.canTurn) turn else 0
  fun at(x: Double, y: Double) = Offset(
    if (way % 2 == 0) rect.left + x.toFloat() else rect.right - x.toFloat(),
    if (way < 2) rect.top + y.toFloat() else rect.bottom - y.toFloat(),
  )
  val path = Path()
  var fromX = 0.0
  var fromY = 0.0
  var arcs = 0
  for (step in guide.steps(rect.width.toDouble(), rect.height.toDouble())) {
    when (step) {
      is GuideStep.Move -> {
        at(step.x, step.y).let { path.moveTo(it.x, it.y) }
        fromX = step.x
        fromY = step.y
      }
      is GuideStep.Line -> {
        at(step.x, step.y).let { path.lineTo(it.x, it.y) }
        fromX = step.x
        fromY = step.y
      }
      is GuideStep.Arc -> {
        val leavesUpwards = arcs++ % 2 == 0
        val cornerX = if (leavesUpwards) fromX else step.x
        val cornerY = if (leavesUpwards) step.y else fromY
        val first = at(fromX + (cornerX - fromX) * QUARTER, fromY + (cornerY - fromY) * QUARTER)
        val second = at(step.x + (cornerX - step.x) * QUARTER, step.y + (cornerY - step.y) * QUARTER)
        val end = at(step.x, step.y)
        path.cubicTo(first.x, first.y, second.x, second.y, end.x, end.y)
        fromX = step.x
        fromY = step.y
      }
      GuideStep.Close -> path.close()
    }
  }
  return path
}

/** How far a cubic's handles reach to draw a quarter of an ellipse. */
private const val QUARTER = 0.5523

private fun DrawScope.frameLines(rect: Rect, density: Float) {
  drawRect(Color.White, rect.topLeft, rect.size, style = Stroke(1.5f * density))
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
