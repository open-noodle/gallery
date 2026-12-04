package de.opennoodle.gallery.ui.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.tr
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.LocalHaptics
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/** What a pinch of a list of cards does, as the iOS app's `CardDensity.swift`: the same threshold as the timeline's levels. */
object CardPinchRule {
  const val SMALLER = .8f
  const val BIGGER = 1.25f

  /** Taps wait this long after a pinch: its fingers do not lift at once. */
  const val TAPS_AFTER_MS = 350L

  /** Where a pinch of [g] times the fingers' first distance goes from [density], if anywhere. */
  fun step(density: CardDensity, g: Float): CardDensity? = when {
    g < SMALLER -> density.smaller
    g > BIGGER -> density.bigger
    else -> null
  }

  /** How far the cards follow the fingers before a step: under half, and only so far. */
  fun pull(g: Float): Float = 1f + (g.coerceIn(.7f, 1.4f) - 1f) * .45f
}

/** As many large cards as fit [large] wide each (at least one); each smaller size one more. Spaces. */
fun CardDensity.columnsAdding(width: Dp, large: Dp, gap: Dp): Int {
  val fit = max(1, ((width + gap) / (large + gap)).toInt())
  return when (this) {
    CardDensity.Large -> fit
    CardDensity.Medium -> fit + 1
    CardDensity.Small -> fit + 2
  }
}

/** As many medium cards as fit [medium] wide each (at least two); the large half as many, the small half as many again. Albums. */
fun CardDensity.columnsHalving(width: Dp, medium: Dp, gap: Dp): Int {
  val fit = max(2, ((width + gap) / (medium + gap)).toInt())
  return when (this) {
    CardDensity.Large -> max(1, fit / 2)
    CardDensity.Medium -> fit
    CardDensity.Small -> fit + max(1, fit / 2)
  }
}

/** Columns of equal width, as many as [count] says for the width there is. */
class CardCells(private val count: (Dp) -> Int) : GridCells {
  override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
    val n = count(availableSize.toDp()).coerceAtLeast(1)
    val room = availableSize - spacing * (n - 1)
    val each = room / n
    val left = room % n
    return List(n) { each + if (it < left) 1 else 0 }
  }
}

/**
 * On the grid of a list of cards: a pinch apart makes them bigger, together smaller, one step a pinch with a tick, and the card
 * under the fingers keeps its place. While the fingers pinch the cards follow them a little and spring back after; taps wait
 * during a pinch and [CardPinchRule.TAPS_AFTER_MS] after. [isCard] tells the cards from the rest by their key.
 */
@Composable
fun Modifier.pinchesCards(density: CardDensity, onChange: (CardDensity) -> Unit, grid: LazyGridState, isCard: (Any) -> Boolean = { true }): Modifier {
  val haptics = LocalHaptics.current
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val pull = remember { Animatable(1f) }
  var origin by remember { mutableStateOf(TransformOrigin.Center) }
  val current by rememberUpdatedState(density)
  val change by rememberUpdatedState(onChange)
  val cards by rememberUpdatedState(isCard)

  /** The card under [at] (or the nearest) keeps the point of it that was there. */
  suspend fun step(to: CardDensity, at: Offset) {
    val before = grid.layoutInfo
    fun top(item: LazyGridItemInfo, start: Int) = (item.offset.y - start).toFloat()
    val shown = before.visibleItemsInfo.filter { cards(it.key) }
    val hit = shown.firstOrNull {
      val y = top(it, before.viewportStartOffset)
      at.x >= it.offset.x && at.x < it.offset.x + it.size.width && at.y >= y && at.y < y + it.size.height
    } ?: shown.minByOrNull {
      abs(it.offset.x + it.size.width / 2f - at.x) + abs(top(it, before.viewportStartOffset) + it.size.height / 2f - at.y)
    }
    val held = hit?.let { ((at.y - top(it, before.viewportStartOffset)) / it.size.height).coerceIn(0f, 1f) }
    change(to)
    if (hit == null || held == null) return
    // Until the new size is laid out: a card of another size is no longer as wide or as high.
    for (frame in 0 until LAYOUT_FRAMES) {
      withFrameNanos { }
      if (grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == hit.key }?.size != hit.size) break
    }
    grid.scrollToItem(hit.index)
    val after = grid.layoutInfo
    val item = after.visibleItemsInfo.firstOrNull { it.key == hit.key } ?: return
    val now = top(item, after.viewportStartOffset)
    grid.scrollBy(now - (at.y - held * item.size.height))
  }

  // Outside the layer, so that the fingers are measured as they are on the screen.
  return this.pointerInput(grid) {
    var heldUntil = 0L
    awaitEachGesture {
      val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      var holds = first.uptimeMillis < heldUntil
      if (holds) first.consume()
      var pinching = false
      var stepped = false
      var span = 1f
      var center = Offset.Zero
      var last = first.uptimeMillis
      do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val down = event.changes.filter { it.pressed }
        last = event.changes.maxOf { it.uptimeMillis }
        if (!pinching && down.size >= 2) {
          pinching = true
          holds = true
          span = distance(down).coerceAtLeast(1f)
          center = centroid(down)
          origin = TransformOrigin((center.x / size.width).coerceIn(0f, 1f), (center.y / size.height).coerceIn(0f, 1f))
        }
        if (pinching && !stepped && down.size >= 2) {
          val g = distance(down) / span
          val to = CardPinchRule.step(current, g)
          if (to != null) {
            stepped = true
            haptics.play(Haptic.Tick)
            scope.launch { pull.animateTo(1f, policy.movement(Spring.Density)) }
            scope.launch { step(to, center) }
          } else {
            scope.launch { pull.snapTo(CardPinchRule.pull(g)) }
          }
        }
        if (holds) event.changes.forEach(PointerInputChange::consume)
      } while (event.changes.any { it.pressed })
      if (pinching) {
        heldUntil = last + CardPinchRule.TAPS_AFTER_MS
        scope.launch { pull.animateTo(1f, policy.movement(Spring.Recoil)) }
      }
    }
  }.graphicsLayer {
    scaleX = pull.value
    scaleY = pull.value
    transformOrigin = origin
  }
}

private const val LAYOUT_FRAMES = 6

private fun distance(down: List<PointerInputChange>): Float = (down[0].position - down[1].position).getDistance()

private fun centroid(down: List<PointerInputChange>): Offset = (down[0].position + down[1].position) / 2f

/** The same three sizes for whoever cannot pinch: a part of the page's sort sheet. */
@Composable
fun CardSizeChoice(density: CardDensity, onChoose: (CardDensity) -> Unit, modifier: Modifier = Modifier) {
  val haptics = LocalHaptics.current
  Column(modifier.fillMaxWidth()) {
    GroupHeading(tr(S.cleanup_tile_size))
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("card-density")) {
      CardDensity.entries.forEachIndexed { i, one ->
        SegmentedButton(
          one == density,
          {
            if (one != density) {
              haptics.play(Haptic.Tick)
              onChoose(one)
            }
          },
          SegmentedButtonDefaults.itemShape(i, CardDensity.entries.size), Modifier.testTag("card-density:${one.name}"),
        ) { Text(cardSizeLabel(one), maxLines = 1, overflow = TextOverflow.Ellipsis) }
      }
    }
  }
}

@Composable
fun cardSizeLabel(density: CardDensity): String = when (density) {
  CardDensity.Large -> tr(S.cleanup_tile_size_large)
  CardDensity.Medium -> tr(S.cleanup_tile_size_medium)
  CardDensity.Small -> tr(S.cleanup_tile_size_small)
}
