package de.opennoodle.gallery.ui.design.shell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.Flow

/**
 * What back leaves, last first (4.8). A page's own layers come before the page. [Sheet] is a search's picker (search spec 5.1),
 * which goes before the selection and the search; [Filters] is search's Filters page and [Editing] its edit mode, between the two.
 * [Typing], the keyboard and its panel, goes before all of them.
 */
enum class BackLayer { Tab, Page, Search, Selection, Filters, Editing, Sheet, Typing, Viewer, Details, Zoom }

/** A back gesture on its way. [fromRight]: it started at the right edge of the screen. */
data class BackGesture(val progress: Float, val fromRight: Boolean = false)

/**
 * Who gets the next back gesture: the layer of the uppermost page, whatever was composed when. Nobody: the app is left, and
 * the system plays that.
 */
@Stable
class BackOrder {
  internal class Waiting(val depth: Int, val layer: BackLayer, val handle: suspend (Flow<BackGesture>) -> Unit)

  private val waiting = mutableStateListOf<Waiting>()

  private val first: Waiting? get() = waiting.maxWithOrNull(compareBy<Waiting> { it.depth }.thenBy { it.layer })

  val isWaited: Boolean get() = waiting.isNotEmpty()

  /** The layer back would leave now. */
  val next: BackLayer? get() = first?.layer

  /** [gesture] ends when it is let go, and is cancelled when it is. */
  suspend fun go(gesture: Flow<BackGesture>) {
    // Whoever it starts with gets it to its end, also when something else opens meanwhile.
    first?.handle(gesture) ?: gesture.collect { }
  }

  internal fun add(one: Waiting) {
    waiting += one
  }

  internal fun remove(one: Waiting) {
    waiting -= one
  }
}

val LocalBackOrder = staticCompositionLocalOf { BackOrder() }

/** 0 in a tab, and one more with every page above it. */
val LocalBackDepth = compositionLocalOf { 0 }

/**
 * [handle] follows the gesture's progress and leaves when it ends. When the gesture is cancelled, its collection throws a
 * cancellation, which has to be passed on.
 */
@Composable
fun OnBackGesture(layer: BackLayer, enabled: Boolean = true, handle: suspend (Flow<BackGesture>) -> Unit) {
  val order = LocalBackOrder.current
  val depth = LocalBackDepth.current
  val current by rememberUpdatedState(handle)
  val one = remember(order, depth, layer) { BackOrder.Waiting(depth, layer) { current(it) } }
  if (enabled) {
    DisposableEffect(one) {
      order.add(one)
      onDispose { order.remove(one) }
    }
  }
}

/** For what has no preview: [leave] when the gesture ends. */
@Composable
fun OnBack(layer: BackLayer, enabled: Boolean = true, leave: () -> Unit) = OnBackGesture(layer, enabled) { gesture ->
  gesture.collect { }
  leave()
}
