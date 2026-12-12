package de.opennoodle.gallery.ui.design.components

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.collections.CardDensity
import de.opennoodle.gallery.ui.design.Host
import de.opennoodle.gallery.ui.design.lastHaptic
import de.opennoodle.gallery.ui.motion.Haptic
import de.opennoodle.gallery.ui.motion.Haptics
import de.opennoodle.gallery.ui.motion.LocalHaptics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Card sizes by pinch (spec 2026-12-04 §8), as `CardDensity.swift` does them. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp-mdpi")
class CardPinchTest {
  @get:Rule val compose = createComposeRule()

  private var density by mutableStateOf(CardDensity.Medium)
  private val changes = ArrayList<CardDensity>()
  private val taps = ArrayList<Int>()
  private lateinit var view: View

  // Given a list of 200 cards under a full-width heading, as wide as the window
  private fun show(haptics: Boolean = true) {
    compose.setContent {
      Host(onView = { view = it }) {
        val own = LocalView.current
        CompositionLocalProvider(LocalHaptics provides Haptics(own) { haptics }) {
          val grid = rememberLazyGridState()
          LazyVerticalGrid(
            CardCells { density.columnsAdding(it, 120.dp, 8.dp) },
            Modifier.fillMaxSize().testTag("grid").pinchesCards(density, { density = it; changes += it }, grid) { it is Int }, grid,
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            item("heading", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(40.dp)) }
            items((0 until 200).toList(), { it }) { i ->
              Box(Modifier.fillMaxWidth().height(cardHeight(density)).background(Color.Gray).testTag("card:$i").clickable { taps += i })
            }
          }
        }
      }
    }
    compose.waitForIdle()
  }

  private fun cardHeight(density: CardDensity): Dp = when (density) {
    CardDensity.Large -> 200.dp
    CardDensity.Medium -> 120.dp
    CardDensity.Small -> 80.dp
  }

  /** Two fingers from [from] apart to [to] apart, around [at], over [millis]. */
  private fun pinch(at: Offset, from: Float, to: Float, millis: Long = 400) = compose.onNodeWithTag("grid").performTouchInput {
    pinch(at - Offset(from / 2, 0f), at - Offset(to / 2, 0f), at + Offset(from / 2, 0f), at + Offset(to / 2, 0f), millis)
  }

  @Test
  fun `a pinch steps once, below 0,8 smaller and above 1,25 larger, never past the ends`() {
    assertEquals(CardDensity.Small, CardPinchRule.step(CardDensity.Medium, .79f))
    assertNull(CardPinchRule.step(CardDensity.Medium, .8f))
    assertNull(CardPinchRule.step(CardDensity.Medium, 1.25f))
    assertEquals(CardDensity.Large, CardPinchRule.step(CardDensity.Medium, 1.26f))
    assertNull(CardPinchRule.step(CardDensity.Small, .2f))
    assertNull(CardPinchRule.step(CardDensity.Large, 3f))
  }

  @Test
  fun `the cards follow the fingers by under half, and only so far`() {
    assertEquals(1f, CardPinchRule.pull(1f), 1e-6f)
    assertEquals(1.045f, CardPinchRule.pull(1.1f), 1e-6f)
    assertEquals(1.18f, CardPinchRule.pull(2f), 1e-6f)
    assertEquals(.865f, CardPinchRule.pull(.5f), 1e-6f)
  }

  @Test
  fun `columns as the iOS app counts them`() {
    // Spaces: as many large as fit 320 each, one on a phone; each smaller one more.
    assertEquals(listOf(1, 2, 3), CardDensity.entries.map { it.columnsAdding(384.dp, 320.dp, 12.dp) })
    assertEquals(listOf(2, 3, 4), CardDensity.entries.map { it.columnsAdding(772.dp, 320.dp, 12.dp) })
    // Albums: as many medium as fit 150 each, at least two; the large half as many, the small half as many again.
    assertEquals(listOf(1, 2, 3), CardDensity.entries.map { it.columnsHalving(384.dp, 150.dp, 14.dp) })
    assertEquals(listOf(2, 4, 6), CardDensity.entries.map { it.columnsHalving(772.dp, 150.dp, 14.dp) })
  }

  @Test
  fun `pinched together the cards get smaller, with one tick, and one step however far`() {
    density = CardDensity.Large
    show()
    pinch(Offset(200f, 400f), 300f, 40f)
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Medium), changes)
    assertEquals(Haptic.Tick.constant(), view.lastHaptic)
  }

  @Test
  fun `pinched apart they get larger, one step a pinch`() {
    density = CardDensity.Small
    show()
    pinch(Offset(200f, 400f), 60f, 360f)
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Medium), changes)
    compose.mainClock.advanceTimeBy(500)
    pinch(Offset(200f, 400f), 60f, 360f)
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Medium, CardDensity.Large), changes)
  }

  @Test
  fun `a small pinch changes nothing and the cards spring back`() {
    show()
    pinch(Offset(200f, 400f), 200f, 220f)
    compose.waitForIdle()
    assertEquals(emptyList<CardDensity>(), changes)
    assertEquals(120.dp.value, compose.onNodeWithTag("card:0").getBoundsInRoot().height.value, .5f)
  }

  @Test
  fun `the cards follow the fingers while they pinch`() {
    show()
    compose.mainClock.autoAdvance = false
    compose.onNodeWithTag("grid").performTouchInput {
      down(0, Offset(100f, 400f))
      down(1, Offset(300f, 400f))
      moveTo(0, Offset(90f, 400f))
      moveTo(1, Offset(310f, 400f))
    }
    compose.mainClock.advanceTimeBy(32)
    // 220 / 200 apart: 1.1, of which the cards follow 0.45.
    val width = compose.onNodeWithTag("card:0").getBoundsInRoot().width.value
    compose.onNodeWithTag("grid").performTouchInput {
      up(0)
      up(1)
    }
    compose.mainClock.autoAdvance = true
    compose.waitForIdle()
    val rest = compose.onNodeWithTag("card:0").getBoundsInRoot().width.value
    assertEquals(1.045f, width / rest, .01f)
  }

  @Test
  fun `the card under the fingers keeps its place`() {
    show()
    // Scrolled down, so that there is room above to keep it where it is.
    compose.onNodeWithTag("grid").performScrollToIndex(41)
    val before = compose.onNodeWithTag("card:46").getBoundsInRoot()
    val at = Offset((before.left.value + before.right.value) / 2, before.top.value + 20f)
    pinch(at, 200f, 30f)
    compose.waitForIdle()
    val after = compose.onNodeWithTag("card:46").getBoundsInRoot()
    assertEquals(CardDensity.Small, density)
    // The same card is under the fingers, the point of it they held where it was.
    assertTrue("$after holds $at", at.y in after.top.value..after.bottom.value)
    assertEquals(20f / 120f, (at.y - after.top.value) / 80f, .05f)
  }

  @Test
  fun `taps wait while a pinch goes on and a moment after it`() {
    show()
    pinch(Offset(200f, 400f), 300f, 40f)
    compose.onNodeWithTag("card:0").performClick()
    assertEquals(emptyList<Int>(), taps)
    compose.mainClock.advanceTimeBy(400)
    compose.onNodeWithTag("card:0").performClick()
    assertEquals(listOf(0), taps)
  }

  @Test
  fun `no tick with the app's haptics off`() {
    show(haptics = false)
    pinch(Offset(200f, 400f), 300f, 40f)
    compose.waitForIdle()
    assertEquals(listOf(CardDensity.Small), changes)
    assertEquals(-1, view.lastHaptic)
  }
}
