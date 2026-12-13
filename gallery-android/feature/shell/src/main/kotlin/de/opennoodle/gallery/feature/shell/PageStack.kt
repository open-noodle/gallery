package de.opennoodle.gallery.feature.shell

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import de.opennoodle.gallery.core.model.ShownPage
import de.opennoodle.gallery.ui.design.shell.BackLayer
import de.opennoodle.gallery.ui.design.shell.LocalBackDepth
import de.opennoodle.gallery.ui.design.shell.OnBack
import de.opennoodle.gallery.ui.design.shell.OnBackGesture
import de.opennoodle.gallery.ui.design.shell.PageBarIcons
import de.opennoodle.gallery.ui.motion.BackCurve
import de.opennoodle.gallery.ui.motion.LocalMotionPolicy
import de.opennoodle.gallery.ui.motion.MotionPolicy
import de.opennoodle.gallery.ui.motion.Spring
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** How far a back gesture has pulled what it would leave. */
@Stable
internal class BackPull {
  val amount = Animatable(0f)
  var fromRight by mutableStateOf(false)

  /** Along the platform's curve, under the finger also when motion is reduced. */
  suspend fun follow(progress: Float, right: Boolean) {
    fromRight = right
    amount.snapTo(BackCurve.transform(progress))
  }

  /** Let go at the edge: back with the speed it has. */
  fun recoil(scope: CoroutineScope, policy: MotionPolicy) {
    scope.launch { amount.animateTo(0f, policy.movement(Spring.Recoil)) }
  }

  fun scale() = 1 - .1f * amount.value

  fun shift(density: Float) = (if (fromRight) -8 else 8) * density * amount.value * (1 - .3f * amount.value)
}

@Stable
private class Entry(val shown: ShownPage, open: Float) {
  val open = Animatable(open)

  /** Only fades when motion is reduced. */
  val soft = Animatable(open)
  val pull = BackPull()
  var closing by mutableStateOf(false)
  val covers by derivedStateOf { !closing && this.open.value > .995f && soft.value > .995f && pull.amount.value == 0f }
}

/** The pages there are, and the one that is leaving. */
@Stable
private class Stack(private var pages: List<ShownPage>) {
  val entries = mutableStateListOf<Entry>().apply { addAll(pages.map { Entry(it, 1f) }) }

  fun follow(now: List<ShownPage>, onGone: (Any) -> Unit) {
    if (now == pages) return
    pages = now
    val wanted = now.mapTo(HashSet()) { it.page.id }
    val gone = entries.filter { it.shown.page.id !in wanted && !it.closing }
    // Of several that go at once only the one on top is seen.
    for (entry in gone.dropLast(1)) {
      entries -= entry
      onGone(entry.shown.page.id)
    }
    gone.lastOrNull()?.closing = true
    for (page in now) if (entries.none { it.shown.page.id == page.page.id }) entries += Entry(page, 0f)
  }
}

/**
 * The pages above the tabs. A page comes in from its end and leaves the same way, at once and from wherever it is; what it
 * covers is not drawn. Only the upper two are composed, the others keep their state.
 */
@Composable
internal fun PageStack(
  pages: List<ShownPage>,
  onLeave: (Int) -> Unit,
  modifier: Modifier = Modifier,
  isCovered: () -> Boolean = { false },
  beneath: @Composable (covered: () -> Boolean) -> Unit,
  content: @Composable (ShownPage) -> Unit,
) {
  val policy = LocalMotionPolicy.current
  val scope = rememberCoroutineScope()
  val states = rememberSaveableStateHolder()
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  val stack = remember { Stack(pages) }
  // In the same frame, so that a page starts to move at once.
  stack.follow(pages, states::removeState)
  val entries = stack.entries
  var width by remember { mutableFloatStateOf(0f) }
  for (entry in entries) key(entry) {
    LaunchedEffect(entry.closing) {
      if (!entry.closing) {
        launch { policy.fading { entry.soft.animateTo(1f, policy.fade()) } }
        entry.open.animateTo(1f, policy.movement(Spring.ChromeOut))
      } else {
        launch { entry.pull.amount.animateTo(0f, policy.movement(Spring.ChromeOut)) }
        if (policy.reduced) policy.fading { entry.soft.animateTo(0f, policy.fade()) }
        entry.open.animateTo(0f, policy.movement(Spring.ChromeOut))
        entries -= entry
        states.removeState(entry.shown.page.id)
      }
    }
  }
  Box(modifier.fillMaxSize().layout { measurable, constraints ->
    width = constraints.maxWidth.toFloat()
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
  }) {
    // Back while the last page still leaves must not leave the app with it.
    OnBack(BackLayer.Tab, entries.any { it.closing }) { }
    beneath { isCovered() || entries.any { it.covers } }
    entries.forEachIndexed { index, entry ->
      if (index >= entries.size - 2) key(entry.shown.page.id) {
        val page = pages.firstOrNull { it.page.id == entry.shown.page.id } ?: entry.shown
        Box(
          Modifier.fillMaxSize().layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { if (!isCovered() && entries.drop(index + 1).none { it.covers }) placeable.place(0, 0) }
          },
        ) {
          Canvas(Modifier.fillMaxSize()) {
            drawRect(Color.Black, alpha = (.28f * entry.open.value * (1 - entry.pull.amount.value * .5f)).coerceIn(0f, 1f))
          }
          Box(
            Modifier.fillMaxSize().graphicsLayer {
              val pull = entry.pull.amount.value
              val open = entry.open.value
              scaleX = entry.pull.scale()
              scaleY = entry.pull.scale()
              translationX = entry.pull.shift(density) + (if (policy.reduced) 0 else if (rtl) -1 else 1) * (1 - open) * width * .12f
              alpha = if (policy.reduced) entry.soft.value else (open * 1.4f).coerceIn(0f, 1f)
              if (pull > 0f) {
                shape = RoundedCornerShape((30 * pull).dp)
                clip = true
              }
            }.pointerInput(Unit) { }.testTag("page:${page.page.route}"),
          ) {
            CompositionLocalProvider(LocalBackDepth provides index + 1) {
              // Whatever the page beneath said about the bars' icons, this one has the theme's unless it says otherwise.
              PageBarIcons()
              OnBackGesture(BackLayer.Page, !entry.closing) { gesture ->
                try {
                  gesture.collect { entry.pull.follow(it.progress, it.fromRight) }
                } catch (e: CancellationException) {
                  entry.pull.recoil(scope, policy)
                  throw e
                }
                onLeave(page.page.id)
              }
              states.SaveableStateProvider(page.page.id) { content(page) }
            }
          }
        }
      }
    }
  }
}
