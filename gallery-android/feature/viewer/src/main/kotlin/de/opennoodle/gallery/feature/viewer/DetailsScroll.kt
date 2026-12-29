package de.opennoodle.gallery.feature.viewer

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollScope
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.viewer.DetailsPage
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlin.math.roundToInt

/**
 * How far the page of one picture is scrolled, in pixels. The picture is drawn that much further up, and its details lie in a scroller over
 * it: this one number places both.
 */
@Stable
internal class PageDetails(shape: DetailsPage, at: Int) {
  /** Where the details begin and the page stops. */
  var shape by mutableStateOf(shape)
    private set
  val scroll = ScrollState(at)

  /** What a finger on the picture pulls the page with, whose scroller was not there to take it; null when none does. */
  private var pull by mutableStateOf<Any?>(null)
  val isPulled get() = pull != null

  /** Where it was left, while what the server says of the picture is still on its way and the page is not that long yet. */
  private var wanted by mutableStateOf(at.takeIf { it >= shape.stop.roundToInt() })

  val stop get() = shape.stop.roundToInt()

  /** 0 the picture alone, 1 at the stop or further. */
  val openness get() = (scroll.value / stop.toFloat()).coerceIn(0f, 1f)

  /** Beyond its stop, by this much. */
  val beyond get() = ((wanted ?: scroll.value) - stop).coerceAtLeast(0)

  /** At its stop or further. */
  val isOpen get() = shape.isOpen(scroll.value.toFloat())

  /** Its details are open, or on their way. */
  val isUp get() = isPulled || scroll.value > 0

  /** At once, where nobody sees it. */
  fun jump(to: Int) {
    scroll.dispatchRawDelta((to - scroll.value).toFloat())
    // Until it was laid out once, a page takes any position.
    wanted = to.takeIf { it >= stop && (scroll.maxValue == Int.MAX_VALUE || it > scroll.maxValue) }
  }

  /** The window or the picture's shape is another: it stays as far into its details as it was. */
  fun fits(new: DetailsPage) {
    if (new == shape) return
    val was = beyond.takeIf { isOpen }
    shape = new
    if (was != null) jump(stop + was)
  }

  suspend fun goTo(to: Int, spring: FiniteAnimationSpec<Float>) {
    wanted = null
    scroll.scroll { glide(scroll.value, to, 0f, spring) }
  }

  /** [by]: this pull, and no later one, ends with [released]. What still moved the page stops. */
  suspend fun grab(by: Any) {
    pull = by
    scroll.stopScroll(MutatePriority.UserInput)
  }

  /** The finger is gone, or the page is not in front any more. Null: whichever it was. */
  fun released(by: Any? = null) {
    if (by == null || pull === by) pull = null
  }

  /** Lets the page go that a finger on the picture pulled, or something else left between its stops. */
  suspend fun letGo(speed: Float, fling: FlingBehavior) = scroll.scroll {
    // From here on it is the scroller that moves it: once that is back at the picture, it is not in the way of the next touch.
    pull = null
    with(fling) { performFling(speed) }
  }

  /** Takes it to where it was left, as the page gets longer, while its scroller is there. A finger or a button that moves it ends that. */
  suspend fun arrive() = snapshotFlow { Triple(wanted, scroll.maxValue, isPulled || scroll.isScrollInProgress) }.collect { (to, most, moves) ->
    if (to == null || most == Int.MAX_VALUE) return@collect
    if (!moves) scroll.dispatchRawDelta((to.coerceAtMost(most) - scroll.value).toFloat())
    if (moves || to <= most) wanted = null
  }
}

/** To [to] with a spring. What the page did not take, at either end, is not made up for when the spring swings back. */
private suspend fun ScrollScope.glide(from: Int, to: Int, speed: Float, spring: FiniteAnimationSpec<Float>) {
  var at = from.toFloat()
  AnimationState(at, speed).animateTo(to.toFloat(), spring) { at += scrollBy(value - at) }
}

/**
 * How a page moves. It is there within a pixel of its goal: the rest would take half as long again, unseen, and a page that still moves takes
 * the next touch for itself, so that a swipe sideways or a tap would be lost.
 */
internal fun MotionPolicy.ofPage(spring: Spring = Spring.Photo): FiniteAnimationSpec<Float> = movement(spring, visible = 1f)

/** The details of every picture one swipes to: all of them are open, or none is. */
@Stable
internal class ViewerDetails(isOpen: Boolean = false, private val left: MutableMap<RowKey, Int> = HashMap()) {
  /** Set as soon as it is known that a page comes to rest with its details open. */
  var isOpen by mutableStateOf(isOpen)
    private set
  private val pages = HashMap<RowKey, PageDetails>()

  fun open() {
    isOpen = true
  }

  /** Where they were left is forgotten. */
  fun close() {
    isOpen = false
    left.clear()
  }

  /** Where the page of [row] begins. */
  fun at(row: RowKey, shape: DetailsPage): Int = if (isOpen) shape.stop.roundToInt() + (left[row] ?: 0) else 0

  fun came(row: RowKey, page: PageDetails) {
    pages[row] = page
  }

  fun went(row: RowKey, page: PageDetails) {
    if (pages[row] !== page) return
    keep(row, page)
    pages.remove(row)
  }

  private fun keep(row: RowKey, page: PageDetails) {
    if (isOpen && page.beyond > 0) left[row] = page.beyond else left.remove(row)
  }

  companion object {
    val Saver = Saver<ViewerDetails, LongArray>(
      save = { details ->
        for ((row, page) in details.pages) details.keep(row, page)
        longArrayOf(if (details.isOpen) 1 else 0) + details.left.flatMap { (row, beyond) -> listOf(row.high, row.low, beyond.toLong()) }
      },
      restore = { saved ->
        ViewerDetails(saved[0] == 1L, saved.drop(1).chunked(3).associateTo(HashMap()) { (high, low, beyond) -> RowKey(high, low) to beyond.toInt() })
      },
    )
  }
}

/** Lets a page go by the rules of [DetailsPage]. [onRest] is told whether it will rest with its details open, before it goes there. */
internal class DetailsFling(
  private val details: PageDetails,
  private val free: FlingBehavior,
  private val decay: DecayAnimationSpec<Float>,
  private val spring: FiniteAnimationSpec<Float>,
  private val onRest: (Boolean) -> Unit,
) : FlingBehavior {
  override suspend fun ScrollScope.performFling(initialVelocity: Float): Float {
    val at = details.scroll.value.toFloat()
    val to = details.shape.rest(at, initialVelocity, decay.calculateTargetValue(at, initialVelocity))
    onRest(to != 0f)
    if (to == null) return with(free) { performFling(initialVelocity) }
    glide(details.scroll.value, to.roundToInt(), initialVelocity, spring)
    return 0f
  }
}

@Composable
internal fun rememberDetailsFling(details: PageDetails, onRest: (Boolean) -> Unit): FlingBehavior {
  val free = ScrollableDefaults.flingBehavior()
  val decay = rememberSplineBasedDecay<Float>()
  val policy = LocalMotionPolicy.current
  return remember(details, free, decay, policy) { DetailsFling(details, free, decay, policy.ofPage(), onRest) }
}
